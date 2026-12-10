#!/bin/sh
# Dumps the accounts database (custom format) to /var/backups/dedoom-accounts; keeps the newest 14.
# Root only. The dump holds scrypt hashes, wrapped keys and phone-encrypted backups: nothing
# readable, but still kept root-only. Prints the file name, never its contents.
set -eu
umask 077
DIR=/var/backups/dedoom-accounts
install -d -m 700 -o root -g root "$DIR"
f="$DIR/dedoom_accounts-$(date -u +%Y%m%dT%H%M%SZ).dump"
PGPASSFILE=/etc/dedoom-accounts/migrate.pgpass pg_dump -h 127.0.0.1 -U dedoom_migrate -d dedoom_accounts \
  --format=custom --file="$f.part"
pg_restore --list "$f.part" > /dev/null   # readable as a dump
mv "$f.part" "$f"
ls -1t "$DIR"/dedoom_accounts-*.dump | tail -n +15 | xargs -r rm -f
echo "$f"
