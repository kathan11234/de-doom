#!/bin/sh
# Restores a dump into a throwaway database and compares it with the live one: row counts and
# a checksum of every table's rows. Then drops the throwaway database. The live database is only
# read. Root only. Usage: restore_check.sh <decrypted file>.dump
# Backups are age-encrypted (backup.sh): decrypt first where the age identity is, e.g.
#   age -d -i <identity> -o /root/check.dump <file>.dump.age
set -eu
DUMP=$1
T=dedoom_accounts_restorecheck   # the only database this script creates or drops
PG="sudo -u postgres psql -X -q -At -v ON_ERROR_STOP=1"
sudo -u postgres dropdb --if-exists "$T"
sudo -u postgres createdb -T template0 "$T"
sudo -u postgres pg_restore --dbname="$T" --no-owner --no-privileges --exit-on-error < "$DUMP"
# Every table in schema dedoom: row count and a checksum of its rows (so new tables are covered).
Q="SELECT string_agg(format('SELECT %L t, count(*) n, md5(coalesce(string_agg(x::text, %L ORDER BY x::text), %L)) h FROM dedoom.%I x', c.relname, ',', '', c.relname), ' UNION ALL ' ORDER BY c.relname)
   FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'dedoom' AND c.relkind = 'r'"
sums() { # database -> "table=count:hash ..." for every table
  q=$($PG -d "$1" -c "$Q")
  $PG -d "$1" -c "SELECT string_agg(t || '=' || n || ':' || h, ' ' ORDER BY t) FROM ($q) s"
}
live=$(sums dedoom_accounts)
copy=$(sums "$T")
sudo -u postgres dropdb "$T"
echo "live:     $(echo "$live" | sed 's/:[0-9a-f]\{20\}/:/g')"
echo "restored: $(echo "$copy" | sed 's/:[0-9a-f]\{20\}/:/g')"
[ "$live" = "$copy" ] && echo "RESTORE CHECK OK (counts and checksums match)" || { echo "RESTORE CHECK FAILED"; exit 1; }
