#!/usr/bin/env bash
# WebDisplay restore. Safe by default; live data is touched only at the very end.
#
#   ops/restore.sh --list                         list backups (newest first)
#   ops/restore.sh <backup.sql.gz.enc>            CHECK ONLY (nothing live is touched)
#   ops/restore.sh <backup.sql.gz.enc> --apply    check, then replace the live data
#
# Order with --apply:
#   1-3  checksums; restore the database into a scratch database and compare every
#        table (row count, columns, hash of full contents) with the manifest; unpack the documents into a staging folder and count them
#   4    you type RESTORE; a safety backup of the current data is taken
#   5    the live database is replaced and compared with the manifest
#        -> on ANY failure it is put back automatically from the safety backup
#   6    the documents folder is swapped with the staging folder (two renames)
#        -> on failure the old folder is put back and the database rolled back too;
#           if the folder cannot be put back, the script says so and prints where
#           your documents are and the exact commands to recover them by hand
#
# Stop the WebDisplay app before --apply, and start it again afterwards.
# RESTORE_SIMULATE_FAILURE=db|swap|swap-putback makes step 5 or 6 fail on purpose,
# to practise the rollback (swap-putback: the swap AND putting the folder back fail).
. "$(cd "$(dirname "$0")" && pwd)/lib.sh"

if [ "${1:-}" = "--list" ] || [ -z "${1:-}" ]; then
    echo "Backups in $BACKUP_DIR (newest first):"
    ls -1t "$BACKUP_DIR"/webdisplay-*.sql.gz.enc 2>/dev/null | sed 's|.*/|  |' || echo "  (none)"
    [ -z "${1:-}" ] && echo "Usage: ops/restore.sh <backup.sql.gz.enc> [--apply]"
    exit 0
fi

DUMP="$1"; MODE="${2:-check}"
[ -f "$DUMP" ] || DUMP="$BACKUP_DIR/$1"
case "$DUMP" in
    *.docs.tar.gz.enc) DUMP="${DUMP%.docs.tar.gz.enc}.sql.gz.enc"; say "Using the database backup that goes with it: $(basename "$DUMP")" ;;
    *.manifest)        DUMP="${DUMP%.manifest}.sql.gz.enc";        say "Using the database backup that goes with it: $(basename "$DUMP")" ;;
esac
[ -f "$DUMP" ] || die "Backup not found: $1 (pass the .sql.gz.enc file; see ops/restore.sh --list)"
MANIFEST="${DUMP%.sql.gz.enc}.manifest"
[ -f "$MANIFEST" ] || die "Manifest not found next to the backup: $MANIFEST"
[ -f "$BACKUP_KEY_FILE" ] || die "Backup key not found: $BACKUP_KEY_FILE (restore it from your safe copy)."
mget() { grep "^$1=" "$MANIFEST" | head -1 | cut -d= -f2-; }

STAMP="$(date '+%Y%m%d-%H%M%S')"
STAGING="$DOCUMENTS_DIR.restore-staging-$STAMP"
cleanup_restore() {
    sql -e "DROP DATABASE IF EXISTS \`$VERIFY_DB\`" 2>/dev/null || true
    # keep the staging folder if the documents could not be put back (it is the backup's copy)
    [ "${KEEP_STAGING:-no}" = no ] && [ -d "$STAGING" ] && rm -rf "$STAGING"
    rm -f "$MYCNF"
    return 0
}
trap cleanup_restore EXIT

say "1/6 Checking the backup files have not changed since they were made..."
[ "$(crypto sha256 "$DUMP")" = "$(mget db_sha256)" ] || die "Checksum does not match the manifest: the backup file was changed or damaged. Nothing was changed."
DOCS=""
if [ -n "$(mget docs_file)" ]; then
    DOCS="$(dirname "$DUMP")/$(mget docs_file)"
    [ -f "$DOCS" ] || die "Document archive missing: $DOCS. Nothing was changed."
    [ "$(crypto sha256 "$DOCS")" = "$(mget docs_sha256)" ] || die "Document archive checksum does not match. Nothing was changed."
elif [ "$(mget docs_referenced)" != "0" ] && [ -n "$(mget docs_referenced)" ]; then
    die "This backup has no document archive although its database refers to $(mget docs_referenced) document(s). Nothing was changed."
fi

say "2/6 Restoring into scratch database '$VERIFY_DB' and comparing it with the manifest..."
load_into "$VERIFY_DB" "$DUMP" || die "Restore into the scratch database failed. Nothing was changed."
EXPECTED="$(grep -E '^(rows\.|schema\.|content\.|balance_total=|schema_version=)' "$MANIFEST" | sort)"
if ! grep -q '^content\.' "$MANIFEST"; then
    say "    Note: this backup was made before content hashes were added; only row counts,"
    say "    balance total and schema version can be compared."
    KEYS='^(rows\.|balance_total=|schema_version=)'
else
    KEYS='^(rows\.|schema\.|content\.|balance_total=|schema_version=)'
fi
db_matches() {  # db_matches <db>: the database's fingerprint equals the manifest's
    local fp
    fp="$(fingerprint "$1")" || return 1
    [ "$(printf '%s\n' "$fp" | grep -E "$KEYS" | sort)" = "$EXPECTED" ]
}
show_differences() {  # names of tables that differ; never any data
    local fp
    fp="$(fingerprint "$1" 2>/dev/null)" || { say "    (the database could not be read to compare it)"; return 0; }
    diff <(printf '%s\n' "$EXPECTED") <(printf '%s\n' "$fp" | grep -E "$KEYS" | sort) \
        | sed -n 's/^[<>] \([^=]*\)=.*/    differs: \1/p' | sort -u || true
}
if ! db_matches "$VERIFY_DB"; then
    show_differences "$VERIFY_DB"
    die "The restored data does not match the backup's manifest (tables listed above). Nothing was changed."
fi
say "    Every table matches: row counts, column definitions and a hash of its full contents."

say "3/6 Unpacking the documents into a staging folder and counting them..."
if [ -n "$DOCS" ]; then
    mkdir -p "$STAGING"; chmod 700 "$STAGING" 2>/dev/null || true
    crypto decrypt "$BACKUP_KEY_FILE" "$DOCS" - | tar -C "$STAGING" -xzf - \
        || die "The document archive could not be unpacked. Nothing was changed."
    N="$(count_files "$STAGING")"
    [ "$N" -eq "$(mget docs_count)" ] || die "Unpacked $N documents, the manifest says $(mget docs_count). Nothing was changed."
fi
say "    CHECK PASSED: $(mget tables) tables, balance total $(mget balance_total), schema version $(mget schema_version), $(mget docs_count) documents."
[ "$(mget docs_missing)" != "0" ] && [ -n "$(mget docs_missing)" ] && say "    Note: when this backup was made, $(mget docs_missing) referenced document(s) were already missing (see the manifest)."

if [ "$MODE" != "--apply" ]; then
    say "Check only: nothing live was changed. Re-run with --apply to restore."
    exit 0
fi

echo
echo "  This REPLACES database '$DB_NAME' and the documents folder with the backup from $(mget created_at)."
echo "  Make sure the WebDisplay app is STOPPED. A safety backup of the current data is taken first."
if [ "${RESTORE_CONFIRM:-}" != "RESTORE" ]; then
    printf '  Type RESTORE to continue: '
    read -r answer
    [ "$answer" = "RESTORE" ] || die "Cancelled. Nothing was changed."
fi

say "4/6 Safety backup of the current data..."
SAFETY_DUMP=""
if [ -n "$(sql -e "SELECT 1 FROM information_schema.schemata WHERE schema_name='$DB_NAME'")" ]; then
    WD_SAFETY_BACKUP=yes "$OPS_DIR/backup.sh" --label "before-restore-$STAMP" \
        || die "Safety backup failed, so nothing was restored."
    SAFETY_DUMP="$(ls -1t "$BACKUP_DIR"/webdisplay-*-before-restore-"$STAMP".sql.gz.enc | head -1)"
else
    say "    Database '$DB_NAME' does not exist (nothing to save)."
fi

DB_ROLLBACK_MSG=""
rollback_db() {  # puts the database back from the safety backup and checks it; sets DB_ROLLBACK_MSG
    if [ -z "$SAFETY_DUMP" ]; then
        say "    There was no database before the restore; nothing to roll back to."
        DB_ROLLBACK_MSG="There was no database before the restore, so none was put back."
        return 0
    fi
    say "    ROLLING BACK: putting the database back from the safety backup..."
    local safety_manifest="${SAFETY_DUMP%.sql.gz.enc}.manifest" want got
    want="$(grep -E '^(rows\.|schema\.|content\.)' "$safety_manifest" | sort)"
    if load_into "$DB_NAME" "$SAFETY_DUMP" && got="$(fingerprint "$DB_NAME")" \
        && [ "$(printf '%s\n' "$got" | grep -E '^(rows\.|schema\.|content\.)' | sort)" = "$want" ]; then
        say "    Database is back to how it was before the restore (every table's contents checked)."
        DB_ROLLBACK_MSG="Database rolled back and checked."
    else
        say "    !!! DATABASE ROLLBACK FAILED. The database may be incomplete."
        say "    !!! Your pre-restore data is in the safety backup: $SAFETY_DUMP"
        say "    !!! Put it back with: ops/restore.sh $(basename "$SAFETY_DUMP") --apply"
        DB_ROLLBACK_MSG="DATABASE ROLLBACK FAILED - see the instructions above."
    fi
}

say "5/6 Replacing database '$DB_NAME'..."
if [ "${RESTORE_SIMULATE_FAILURE:-}" = "db" ]; then
    sql -e "DROP DATABASE IF EXISTS \`$DB_NAME\`; CREATE DATABASE \`$DB_NAME\`;"
    say "    (simulated failure while loading the database)"
    rollback_db; die "Restore stopped at step 5. Documents were not touched. $DB_ROLLBACK_MSG"
fi
if ! load_into "$DB_NAME" "$DUMP" || ! db_matches "$DB_NAME"; then
    show_differences "$DB_NAME"
    rollback_db; die "Restore stopped at step 5. Documents were not touched. $DB_ROLLBACK_MSG"
fi

say "6/6 Swapping in the restored documents..."
OLD_DOCS="$DOCUMENTS_DIR.before-restore-$STAMP"
KEEP_STAGING=no
if [ -n "$DOCS" ]; then
    MOVED_OLD=no
    if [ -e "$DOCUMENTS_DIR" ]; then
        if mv "$DOCUMENTS_DIR" "$OLD_DOCS" && [ ! -e "$DOCUMENTS_DIR" ] && [ -d "$OLD_DOCS" ]; then
            MOVED_OLD=yes
        else
            rollback_db
            die "Could not move the current documents folder aside, so the documents were not changed ($DOCUMENTS_DIR). $DB_ROLLBACK_MSG"
        fi
    fi
    # mv onto a path that exists would put the folder INSIDE it, so the target must not exist.
    if [ "${RESTORE_SIMULATE_FAILURE:-}" = "swap" ] || [ "${RESTORE_SIMULATE_FAILURE:-}" = "swap-putback" ] \
        || [ -e "$DOCUMENTS_DIR" ] || ! mv "$STAGING" "$DOCUMENTS_DIR"; then
        say "    (documents swap failed)"
        DOCS_MSG="There was no documents folder before the restore; none was put back."
        if [ "$MOVED_OLD" = yes ]; then
            PUTBACK=no
            if [ "${RESTORE_SIMULATE_FAILURE:-}" != "swap-putback" ] && [ ! -e "$DOCUMENTS_DIR" ] \
                && mv "$OLD_DOCS" "$DOCUMENTS_DIR" && [ -d "$DOCUMENTS_DIR" ] && [ ! -e "$OLD_DOCS" ]; then
                PUTBACK=yes
            fi
            if [ "$PUTBACK" = yes ]; then
                say "    Documents folder put back: $DOCUMENTS_DIR"
                DOCS_MSG="Documents folder put back."
            else
                KEEP_STAGING=yes
                say "    !!! COULD NOT PUT THE DOCUMENTS FOLDER BACK."
                say "    !!! The app's documents folder is now MISSING or WRONG: $DOCUMENTS_DIR"
                say "    !!! Your documents from before the restore are safe in:"
                say "    !!!     $OLD_DOCS"
                say "    !!! The documents from the backup are in:"
                say "    !!!     $STAGING"
                say "    !!! To recover by hand (with the app stopped):"
                say "    !!!   1. If $DOCUMENTS_DIR exists, rename it out of the way:"
                say "    !!!        mv \"$DOCUMENTS_DIR\" \"$DOCUMENTS_DIR.broken-$STAMP\""
                say "    !!!   2. Put your documents back:"
                say "    !!!        mv \"$OLD_DOCS\" \"$DOCUMENTS_DIR\""
                say "    !!!   3. Check the files are there, then start the app."
                DOCS_MSG="DOCUMENTS WERE NOT PUT BACK - follow the instructions above."
            fi
        fi
        rollback_db
        die "Restore stopped at step 6. $DOCS_MSG $DB_ROLLBACK_MSG"
    fi
    N="$(count_files "$DOCUMENTS_DIR")"
    [ "$N" -eq "$(mget docs_count)" ] || say "    WARNING: $N documents in place, the backup has $(mget docs_count). Check $DOCUMENTS_DIR."
fi

say "RESTORE COMPLETE. Database and documents are back to $(mget created_at)."
[ -d "$OLD_DOCS" ] && say "Previous documents kept in $OLD_DOCS (delete it once everything is checked)."
say "Start the app and run the checks in docs/INCIDENT-RUNBOOK.md."
