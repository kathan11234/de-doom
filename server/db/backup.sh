#!/bin/sh
# Dumps the database (custom format), checks the dump reads, encrypts it to the backup public key
# with age, and keeps the newest 14 encrypted files in /var/backups/dedoom-accounts. The plain dump
# never stays on disk. If /etc/dedoom-accounts/backup.env sets DEDOOM_BACKUP_COPY (an rsync
# destination), the new file is copied there. Root only. Prints file names, never contents.
#
# Before dumping, a pre-flight check: age must be 1.3 or newer (the backup key is post-quantum,
# age1pq1...; older age can't use it) and must encrypt a test string to the key, else it stops.
#
# Next to each <name>.dump.age goes <name>.dump.age.sums: every table's row count and a checksum of
# its rows, taken from the same snapshot as the dump (dump_sums.py). No row content. restore_check.sh
# compares a restored copy with it.
#
# Each run records its result in /var/lib/dedoom-accounts/backup-status.json (backup_status.py), which
# the owner's app shows (GET /a/backup-status). A failure exits non-zero, so the unit's OnFailure=
# alert runs too.
#
# The age identity (private key) is kept off this server by the owner; restore with
#   age -d -i <identity> -o x.dump <file>.dump.age  then  restore_check.sh x.dump <file>.dump.age.sums
set -eu
umask 077
HERE=$(cd "$(dirname "$0")" && pwd)
ETC=${DEDOOM_ETC:-/etc/dedoom-accounts}
DIR=${DEDOOM_BACKUP_DIR:-/var/backups/dedoom-accounts}
DB=${DEDOOM_BACKUP_DB:-dedoom_accounts}
AGE=${DEDOOM_AGE:-age}
PY=${DEDOOM_PYTHON:-python3}
PUB="$ETC/backup.age.pub"
STEP="starting"
f=

status() { "$PY" -I "$HERE/backup_status.py" "$@"; }
fail() { # stops the backup with a reason the owner sees
  echo "BACKUP FAILED: $*" >&2
  STEP=reported
  status failure "$*" || echo "WARNING: couldn't record the failure in the backup status" >&2
  exit 1
}
cleanup() {
  rc=$?
  [ -z "$f" ] || rm -f "$f.part" "$f.age.part" "$f.sums.part"
  if [ "$rc" -ne 0 ] && [ "$STEP" != reported ]; then
    echo "BACKUP FAILED while $STEP" >&2
    status failure "backup failed while $STEP (exit $rc)" || echo "WARNING: couldn't record the failure" >&2
  fi
}
trap cleanup EXIT
trap 'exit 1' INT TERM HUP   # dash runs the EXIT trap only through exit

[ -s "$PUB" ] || fail "no $PUB: refusing to write a plain dump"

# Pre-flight: the age that will encrypt the dump can use this key.
STEP="checking age"
command -v "$AGE" > /dev/null 2>&1 || fail "age not found ($AGE): install age 1.3 or newer as /usr/local/bin/age"
v=$("$AGE" --version 2>/dev/null | head -n 1) || v=
v=${v#v}
major=${v%%.*}
minor=${v#*.}
minor=${minor%%.*}
case "$major.$minor" in
  *[!0-9.]*|.*|*.) fail "can't read the age version ('$v'): need age 1.3 or newer as /usr/local/bin/age" ;;
esac
if [ "$major" -lt 1 ] || { [ "$major" -eq 1 ] && [ "$minor" -lt 3 ]; }; then
  fail "age $v is too old for the post-quantum backup key: need 1.3 or newer as /usr/local/bin/age"
fi
if ! out=$(printf 'de-doom backup pre-flight\n' | "$AGE" -a -R "$PUB" 2>&1); then
  fail "age $v can't encrypt to $PUB: $(printf '%s' "$out" | head -n 1)"
fi
case "$out" in
  "-----BEGIN AGE ENCRYPTED FILE-----"*) ;;
  *) fail "age $v gave no encrypted output for $PUB" ;;
esac

DEDOOM_BACKUP_COPY=
[ -f "$ETC/backup.env" ] && . "$ETC/backup.env"
STEP="preparing $DIR"
mkdir -p "$DIR" && chmod 700 "$DIR"
rm -f "$DIR"/*.part   # a run that was killed may have left a plain dump
f="$DIR/dedoom_accounts-$(date -u +%Y%m%dT%H%M%SZ).dump"

STEP="dumping the database"
DEDOOM_PG_MIGRATE=${DEDOOM_PG_MIGRATE:-"host=${PGHOST:-127.0.0.1} port=${PGPORT:-5432} dbname=$DB user=${PGUSER:-dedoom_migrate}"}
PGPASSFILE=${PGPASSFILE:-$ETC/migrate.pgpass}
export DEDOOM_PG_MIGRATE PGPASSFILE
"$PY" -I "$HERE/dump_sums.py" dump "$f.part" "$f.sums.part"
STEP="checking the dump"
pg_restore --list "$f.part" > /dev/null   # readable as a dump
STEP="encrypting the dump"
"$AGE" -R "$PUB" -o "$f.age.part" "$f.part"
rm -f "$f.part"
mv "$f.sums.part" "$f.age.sums"
mv "$f.age.part" "$f.age"
STEP="removing old backups"
ls -1t "$DIR"/dedoom_accounts-*.dump.age | tail -n +15 | xargs -r rm -f
for s in "$DIR"/dedoom_accounts-*.dump.age.sums; do
  if [ -e "$s" ] && [ ! -e "${s%.sums}" ]; then rm -f "$s"; fi
done
echo "$f.age"
warning=
if [ -n "$DEDOOM_BACKUP_COPY" ]; then
  STEP="copying off the server"
  rsync -q "$f.age" "$f.age.sums" "$DEDOOM_BACKUP_COPY"
  echo "copied to $DEDOOM_BACKUP_COPY"
else
  warning="no off-server copy configured (DEDOOM_BACKUP_COPY in $ETC/backup.env)"
  echo "WARNING: $warning"
fi
STEP="recording the result"
status success --file "$(basename "$f.age")" ${warning:+--warning "$warning"}
STEP=done
