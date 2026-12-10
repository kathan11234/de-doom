#!/bin/sh
# Restores a dump into a throwaway database and compares it with the live one: row counts and
# a checksum of every table's rows. Then drops the throwaway database. The live database is only
# read. Root only. Usage: restore_check.sh /var/backups/dedoom-accounts/<file>.dump
set -eu
DUMP=$1
T=dedoom_accounts_restorecheck   # the only database this script creates or drops
PG="sudo -u postgres psql -X -q -At -v ON_ERROR_STOP=1"
sudo -u postgres dropdb --if-exists "$T"
sudo -u postgres createdb -T template0 "$T"
sudo -u postgres pg_restore --dbname="$T" --no-owner --no-privileges --exit-on-error < "$DUMP"
Q="SELECT string_agg(t || '=' || n || ':' || h, ' ' ORDER BY t) FROM (
  SELECT 'accounts' t, count(*) n, md5(coalesce(string_agg(x::text, ',' ORDER BY x.id), '')) h FROM dedoom.accounts x UNION ALL
  SELECT 'credentials', count(*), md5(coalesce(string_agg(x::text, ',' ORDER BY x.account_id), '')) FROM dedoom.credentials x UNION ALL
  SELECT 'recovery', count(*), md5(coalesce(string_agg(x::text, ',' ORDER BY x.account_id), '')) FROM dedoom.recovery x UNION ALL
  SELECT 'sessions', count(*), md5(coalesce(string_agg(x::text, ',' ORDER BY x.id), '')) FROM dedoom.sessions x UNION ALL
  SELECT 'backups', count(*), md5(coalesce(string_agg(x::text, ',' ORDER BY x.account_id), '')) FROM dedoom.backups x UNION ALL
  SELECT 'backup_versions', count(*), md5(coalesce(string_agg(x::text, ',' ORDER BY x.account_id, x.rev), '')) FROM dedoom.backup_versions x UNION ALL
  SELECT 'auth_events', count(*), md5(coalesce(string_agg(x::text, ',' ORDER BY x.id), '')) FROM dedoom.auth_events x UNION ALL
  SELECT 'schema_migrations', count(*), md5(coalesce(string_agg(x.version || x.sha256, ',' ORDER BY x.version), '')) FROM dedoom.schema_migrations x) s"
live=$($PG -d dedoom_accounts -c "$Q")
copy=$($PG -d "$T" -c "$Q")
sudo -u postgres dropdb "$T"
echo "live:     $(echo "$live" | sed 's/:[0-9a-f]\{20\}/:/g')"
echo "restored: $(echo "$copy" | sed 's/:[0-9a-f]\{20\}/:/g')"
[ "$live" = "$copy" ] && echo "RESTORE CHECK OK (counts and checksums match)" || { echo "RESTORE CHECK FAILED"; exit 1; }
