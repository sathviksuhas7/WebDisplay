# Shared helpers for backup.sh and restore.sh (bash 3.2+, macOS and Linux).
set -euo pipefail

OPS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
[ -f "$OPS_DIR/backup.env" ] && . "$OPS_DIR/backup.env"

DB_HOST="${DB_HOST:-127.0.0.1}"
DB_PORT="${DB_PORT:-3306}"
DB_NAME="${DB_NAME:-webdisplay_db}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/webdisplay-backups}"
BACKUP_KEY_FILE="${BACKUP_KEY_FILE:-$HOME/.webdisplay/backup.key}"
DOCUMENTS_DIR="${DOCUMENTS_DIR:-$HOME/webdisplay-secure-storage/id-documents}"
KEEP_DAYS="${KEEP_DAYS:-14}"
VERIFY_DB="${DB_NAME}_backup_verify"

say()  { printf '%s %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*"; }
die()  { say "ERROR: $*" >&2; exit 1; }

need() { command -v "$1" >/dev/null 2>&1 || die "'$1' is not installed or not on PATH."; }
need mysql; need mysqldump; need java; need gzip; need tar

crypto() { java "$OPS_DIR/BackupCrypto.java" "$@"; }

# Credentials go in a private temp file, never on the command line.
MYCNF="$(mktemp "${TMPDIR:-/tmp}/wdbk.XXXXXX")"
chmod 600 "$MYCNF"
printf '[client]\nhost=%s\nport=%s\nuser=%s\npassword="%s"\n' "$DB_HOST" "$DB_PORT" "$DB_USER" "$DB_PASSWORD" > "$MYCNF"
WORK=""
cleanup() { rm -f "$MYCNF"; [ -n "$WORK" ] && rm -rf "$WORK"; return 0; }
trap cleanup EXIT

sql()  { mysql --defaults-extra-file="$MYCNF" -N -B "$@"; }

sha256_stdin() {  # sha256 of stdin, hex only (Linux: sha256sum, macOS: shasum)
    if command -v sha256sum >/dev/null 2>&1; then sha256sum | cut -d' ' -f1; else shasum -a 256 | cut -d' ' -f1; fi
}

# A hash of one table's full contents. Only the hash is printed, never any data.
# Every column is written as N (NULL) or v<value>; the mysql client escapes tabs,
# newlines and backslashes, so each row is exactly one unambiguous line. Rows are
# sorted bytewise (LC_ALL=C), so the hash does not depend on row order, and
# time_zone is fixed so TIMESTAMP columns read the same on any day or server.
table_hash() {
    local db="$1" t="$2" cols
    cols="$(sql -e "SET SESSION group_concat_max_len=1048576; SELECT GROUP_CONCAT(CONCAT('COALESCE(CONCAT(''v'',\`', REPLACE(column_name,'\`','\`\`'), '\`),''N'')') ORDER BY ordinal_position SEPARATOR ',') FROM information_schema.columns WHERE table_schema='$db' AND table_name='$t'")" || return 1
    [ -n "$cols" ] && [ "$cols" != "NULL" ] || return 1
    ( set -o pipefail
      sql --quick "$db" -e "SET SESSION time_zone='+00:00'; SELECT $cols FROM \`$t\`" \
        | LC_ALL=C sort | sha256_stdin )
}

# A hash of one table's column definitions (name, type, nullability, default, order).
schema_hash() {
    local db="$1" t="$2"
    sql -e "SELECT ordinal_position, column_name, column_type, is_nullable, COALESCE(column_default,'<none>'), extra FROM information_schema.columns WHERE table_schema='$db' AND table_name='$t' ORDER BY ordinal_position" \
        | sha256_stdin
}

# For every table: row count, column-definition hash and full content hash; plus
# the balance total and schema version. Contains no customer data, only numbers
# and hashes, so it is safe in the manifest and on screen. Fails loudly if any
# table cannot be read, rather than recording an empty hash.
fingerprint() {
    local db="$1" t h
    for t in $(sql -e "SELECT table_name FROM information_schema.tables WHERE table_schema='$db' AND table_type='BASE TABLE' ORDER BY table_name"); do
        printf 'rows.%s=%s\n' "$t" "$(sql "$db" -e "SELECT COUNT(*) FROM \`$t\`")"
        h="$(schema_hash "$db" "$t")" || { say "ERROR: could not read the columns of table $t" >&2; return 1; }
        printf 'schema.%s=%s\n' "$t" "$h"
        h="$(table_hash "$db" "$t")" || { say "ERROR: could not read table $t to hash it" >&2; return 1; }
        printf 'content.%s=%s\n' "$t" "$h"
    done
    if [ -n "$(sql -e "SELECT 1 FROM information_schema.tables WHERE table_schema='$db' AND table_name='accounts'")" ]; then
        printf 'balance_total=%s\n' "$(sql "$db" -e "SELECT COALESCE(SUM(balance),0) FROM accounts")"
    fi
    if [ -n "$(sql -e "SELECT 1 FROM information_schema.tables WHERE table_schema='$db' AND table_name='flyway_schema_history'")" ]; then
        printf 'schema_version=%s\n' "$(sql "$db" -e "SELECT version FROM flyway_schema_history WHERE success=1 AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")"
    fi
}

# Every stored document path the database refers to (one per line).
doc_refs() {
    local db="$1" q=""
    if [ -n "$(sql -e "SELECT 1 FROM information_schema.tables WHERE table_schema='$db' AND table_name='customer_id_documents'")" ]; then
        q="SELECT file_path FROM customer_id_documents WHERE file_path IS NOT NULL AND file_path<>''"
    fi
    if [ -n "$(sql -e "SELECT 1 FROM information_schema.tables WHERE table_schema='$db' AND table_name='customer_address_change_requests'")" ]; then
        [ -n "$q" ] && q="$q UNION ALL "
        q="${q}SELECT proof_storage_path FROM customer_address_change_requests WHERE proof_storage_path IS NOT NULL AND proof_storage_path<>''"
    fi
    [ -n "$q" ] && sql "$db" -e "$q" || true
}

count_files() { [ -d "$1" ] && find "$1" -type f | wc -l | tr -d ' ' || echo 0; }

load_into() {  # load_into <db> <encrypted dump>
    local db="$1" dump="$2"
    sql -e "DROP DATABASE IF EXISTS \`$db\`; CREATE DATABASE \`$db\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
    crypto decrypt "$BACKUP_KEY_FILE" "$dump" - | gunzip -c | mysql --defaults-extra-file="$MYCNF" "$db"
}
