#!/usr/bin/env bash
# WebDisplay encrypted backup: database + customer documents.
#
#   ops/backup.sh            make a backup, prove it restores, update LAST_BACKUP
#   ops/backup.sh --label X  same, with X in the file name
#
# The backup FAILS (nothing kept, LAST_BACKUP unchanged) if the database refers
# to customer documents but the documents folder is missing or unreadable.
# Documents the database refers to that are missing from the folder are listed
# in the manifest, and the dashboard shows the backup as incomplete.
#
# Schedule hourly with cron, e.g.:   7 * * * *  /path/to/webdisplay/ops/backup.sh >> ~/webdisplay-backups/backup.log 2>&1
. "$(cd "$(dirname "$0")" && pwd)/lib.sh"

LABEL="auto"
[ "${1:-}" = "--label" ] && LABEL="${2:-manual}"
# Used only by restore.sh for its safety copy of the (possibly damaged) current data.
SAFETY="${WD_SAFETY_BACKUP:-no}"

# ---- backup key: an existing key is never replaced. A new one is created only on a
# genuinely fresh setup, i.e. when no earlier encrypted backups can be found, because
# earlier backups can only ever be read with the key they were made with.
earlier_backups() {  # prints where earlier backups were found; fails if a location cannot be checked
    local d found=""
    for d in "$BACKUP_DIR" "$HOME/webdisplay-backups"; do
        [ -e "$d" ] || [ -L "$d" ] || continue
        [ -d "$d" ] && [ -r "$d" ] && [ -x "$d" ] \
            || die "Cannot check $d for earlier backups (not a readable folder), so no new backup key was created."
        local hits
        hits="$(find "$d" -maxdepth 2 \( -name 'webdisplay-*.enc' -o -name 'webdisplay-*.manifest' -o -name 'LAST_BACKUP' \) -print 2>/dev/null)" \
            || die "Cannot read everything in $d to check for earlier backups, so no new backup key was created."
        [ -n "$hits" ] && found="$found $d"
    done
    printf '%s' "$found"
}
if [ -e "$BACKUP_KEY_FILE" ] || [ -L "$BACKUP_KEY_FILE" ]; then
    [ -f "$BACKUP_KEY_FILE" ] && [ -r "$BACKUP_KEY_FILE" ] \
        || die "The backup key $BACKUP_KEY_FILE exists but is not a readable file. Fix it; it is never replaced automatically."
else
    KEY_PARENT="$(dirname "$BACKUP_KEY_FILE")"
    if [ -e "$KEY_PARENT" ] && { [ ! -d "$KEY_PARENT" ] || [ ! -x "$KEY_PARENT" ] || [ ! -r "$KEY_PARENT" ]; }; then
        die "Cannot check whether the backup key exists in $KEY_PARENT (not a readable folder). No new key was created."
    fi
    FOUND="$(earlier_backups)" || exit 1
    if [ -n "$FOUND" ]; then
        die "The backup key $BACKUP_KEY_FILE is MISSING, but earlier encrypted backups exist in:$FOUND
    Those backups can only be read with the ORIGINAL key, so no new key was created and no backup was made.
    Put the original key back at $BACKUP_KEY_FILE from your safe copy (password manager / USB), then run this again.
    Only if the original key is truly lost: move the old backups out of those folders (they cannot be
    restored without it) and run this again to start fresh with a new key."
    fi
    crypto genkey "$BACKUP_KEY_FILE"
    say "IMPORTANT: no earlier backups were found, so a new backup key was created. Store a copy of $BACKUP_KEY_FILE somewhere safe."
fi
mkdir -p "$BACKUP_DIR"
chmod 700 "$BACKUP_DIR" 2>/dev/null || true
case "$(cd "$(dirname "$BACKUP_KEY_FILE")" && pwd)/" in
    "$(cd "$BACKUP_DIR" && pwd)/"*) die "The backup key must not be inside BACKUP_DIR." ;;
esac
[ -n "$(sql -e "SELECT 1 FROM information_schema.schemata WHERE schema_name='$DB_NAME'")" ] \
    || die "Database '$DB_NAME' does not exist (check DB_NAME in ops/backup.env)."

# ---- documents must be there before anything is written
REFS="$(doc_refs "$DB_NAME")"
REF_COUNT=0; [ -n "$REFS" ] && REF_COUNT="$(printf '%s\n' "$REFS" | wc -l | tr -d ' ')"
if [ ! -d "$DOCUMENTS_DIR" ] || [ ! -r "$DOCUMENTS_DIR" ] || [ ! -x "$DOCUMENTS_DIR" ]; then
    if [ "$REF_COUNT" -gt 0 ] && [ "$SAFETY" != "yes" ]; then
        die "The database refers to $REF_COUNT customer document(s) but the documents folder $DOCUMENTS_DIR is missing or unreadable. No backup was made. Fix DOCUMENTS_DIR in ops/backup.env."
    fi
    say "Documents folder $DOCUMENTS_DIR not found ($REF_COUNT document(s) referenced)."
    HAVE_DOCS=no
else
    HAVE_DOCS=yes
fi
MISSING_LIST=""
if [ "$REF_COUNT" -gt 0 ]; then
    MISSING_LIST="$(printf '%s\n' "$REFS" | while IFS= read -r f; do [ -f "$f" ] || echo "$f"; done)"
fi
MISSING=0; [ -n "$MISSING_LIST" ] && MISSING="$(printf '%s\n' "$MISSING_LIST" | wc -l | tr -d ' ')"
[ "$MISSING" -gt 0 ] && say "WARNING: $MISSING document(s) the database refers to are missing from the folder (listed in the manifest)."

STAMP="$(date '+%Y%m%d-%H%M%S')"
NAME="webdisplay-$STAMP-$LABEL"
WORK="$(mktemp -d "${TMPDIR:-/tmp}/wdbk-work.XXXXXX")"
DB_OUT="$BACKUP_DIR/$NAME.sql.gz.enc"
DOCS_OUT="$BACKUP_DIR/$NAME.docs.tar.gz.enc"
MANIFEST="$BACKUP_DIR/$NAME.manifest"

say "Backing up database '$DB_NAME'..."
# --single-transaction: a consistent snapshot without stopping the app.

mysqldump --defaults-extra-file="$MYCNF" --single-transaction --quick --routines --triggers \
    --set-gtid-purged=OFF --no-tablespaces --hex-blob --default-character-set=utf8mb4 "$DB_NAME" \
    | gzip -c | crypto encrypt "$BACKUP_KEY_FILE" - "$WORK/db.enc"

DOC_COUNT=0
if [ "$HAVE_DOCS" = yes ]; then
    say "Backing up documents in $DOCUMENTS_DIR..."
    DOC_COUNT="$(count_files "$DOCUMENTS_DIR")"
    tar -C "$DOCUMENTS_DIR" -czf - . | crypto encrypt "$BACKUP_KEY_FILE" - "$WORK/docs.enc"
fi

# Prove the backup restores: load it into a scratch database and record exactly
# what it contains (row counts plus a hash of every table's full contents).
# restore.sh later checks a restore against these.
say "Verifying: restoring into scratch database '$VERIFY_DB'..."
load_into "$VERIFY_DB" "$WORK/db.enc" || die "The new backup could not be restored. Nothing was kept."
FINGERPRINT="$(fingerprint "$VERIFY_DB")" || die "Could not fingerprint the verified backup. Nothing was kept."
sql -e "DROP DATABASE IF EXISTS \`$VERIFY_DB\`"
TABLES="$(printf '%s\n' "$FINGERPRINT" | grep -c '^rows\.' || true)"
[ "$TABLES" -gt 0 ] || die "The backup contains no tables. Nothing was kept."
if [ -f "$WORK/docs.enc" ]; then
    IN_ARCHIVE="$(crypto decrypt "$BACKUP_KEY_FILE" "$WORK/docs.enc" - | tar -tzf - | grep -v '/$' | wc -l | tr -d ' ')"
    [ "$IN_ARCHIVE" -eq "$DOC_COUNT" ] || die "Document archive is incomplete ($IN_ARCHIVE of $DOC_COUNT files). Nothing was kept."
fi

mv "$WORK/db.enc" "$DB_OUT"
[ -f "$WORK/docs.enc" ] && mv "$WORK/docs.enc" "$DOCS_OUT"
{
    echo "created_at_epoch=$(date +%s)"
    echo "created_at=$(date '+%Y-%m-%dT%H:%M:%S%z')"
    echo "database=$DB_NAME"
    echo "label=$LABEL"
    echo "db_file=$(basename "$DB_OUT")"
    echo "db_sha256=$(crypto sha256 "$DB_OUT")"
    if [ -f "$DOCS_OUT" ]; then
        echo "docs_file=$(basename "$DOCS_OUT")"
        echo "docs_sha256=$(crypto sha256 "$DOCS_OUT")"
    fi
    echo "docs_count=$DOC_COUNT"
    echo "docs_referenced=$REF_COUNT"
    echo "docs_missing=$MISSING"
    [ "$MISSING" -gt 0 ] && printf '%s\n' "$MISSING_LIST" | sed 's/^/missing_document=/'
    echo "tables=$TABLES"
    printf '%s\n' "$FINGERPRINT"
} > "$MANIFEST"
chmod 600 "$DB_OUT" "$MANIFEST" 2>/dev/null || true
[ -f "$DOCS_OUT" ] && chmod 600 "$DOCS_OUT" 2>/dev/null || true

SIZE="$(wc -c < "$DB_OUT" | tr -d ' ')"
if [ "$SAFETY" != "yes" ]; then
    TMP_STATUS="$BACKUP_DIR/.LAST_BACKUP.tmp"
    {
        echo "created_at_epoch=$(date +%s)"
        echo "file=$(basename "$DB_OUT")"
        echo "size_bytes=$SIZE"
        echo "verified=yes"
        echo "documents_missing=$MISSING"
    } > "$TMP_STATUS"
    mv "$TMP_STATUS" "$BACKUP_DIR/LAST_BACKUP"   # atomic: the app never reads half a file
fi

# Retention (never deletes the backup just made).
find "$BACKUP_DIR" -maxdepth 1 -type f -name 'webdisplay-*' -mtime +"$KEEP_DAYS" ! -name "$NAME*" -print -delete \
    | sed 's/^/Deleted old backup: /' || true

say "Backup OK: $(basename "$DB_OUT") ($SIZE bytes, $TABLES tables, $DOC_COUNT documents$( [ "$MISSING" -gt 0 ] && echo ", $MISSING referenced document(s) MISSING")) - restore verified."
