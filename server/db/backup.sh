#!/bin/sh
# Dumps the database (custom format), checks the dump reads, encrypts it to the backup public key
# with age, and keeps the newest 14 encrypted files in /var/backups/dedoom-accounts. The plain dump
# never stays on disk. If /etc/dedoom-accounts/backup.env sets DEDOOM_BACKUP_COPY (an rsync
# destination), the new file is copied there. Root only. Prints file names, never contents.
#
# The age identity (private key) is kept off this server by the owner; restore with
#   age -d -i <identity> -o x.dump <file>.dump.age  then  restore_check.sh x.dump
set -eu
umask 077
ETC=${DEDOOM_ETC:-/etc/dedoom-accounts}
DIR=${DEDOOM_BACKUP_DIR:-/var/backups/dedoom-accounts}
DB=${DEDOOM_BACKUP_DB:-dedoom_accounts}
PUB="$ETC/backup.age.pub"
[ -s "$PUB" ] || { echo "no $PUB: refusing to write a plain dump"; exit 1; }
DEDOOM_BACKUP_COPY=
[ -f "$ETC/backup.env" ] && . "$ETC/backup.env"
install -d -m 700 "$DIR"
rm -f "$DIR"/*.part   # a run that was killed may have left a plain dump
f="$DIR/dedoom_accounts-$(date -u +%Y%m%dT%H%M%SZ).dump"
trap 'rm -f "$f.part" "$f.age.part"' EXIT
trap 'exit 1' INT TERM HUP   # dash runs the EXIT trap only through exit
PGPASSFILE=${PGPASSFILE:-$ETC/migrate.pgpass} pg_dump -h "${PGHOST:-127.0.0.1}" -U "${PGUSER:-dedoom_migrate}" -d "$DB" \
  --format=custom --file="$f.part"
pg_restore --list "$f.part" > /dev/null   # readable as a dump
age -R "$PUB" -o "$f.age.part" "$f.part"
rm -f "$f.part"
mv "$f.age.part" "$f.age"
ls -1t "$DIR"/dedoom_accounts-*.dump.age | tail -n +15 | xargs -r rm -f
echo "$f.age"
if [ -n "$DEDOOM_BACKUP_COPY" ]; then
  rsync -q "$f.age" "$DEDOOM_BACKUP_COPY"
  echo "copied to $DEDOOM_BACKUP_COPY"
else
  echo "WARNING: no off-server copy configured (DEDOOM_BACKUP_COPY in $ETC/backup.env)"
fi
