#!/bin/sh
# Restores a dump into a throwaway database and compares it with the sums backup.sh recorded when it
# made that dump (row counts and a checksum of every table's rows, same snapshot as the dump), so
# changes to the live database since then don't matter. Then drops the throwaway database. The live
# database isn't touched. Root only.
#
#   restore_check.sh <decrypted file>.dump <file>.dump.age.sums
#
# Backups are age-encrypted (backup.sh): decrypt first where the age identity is, e.g.
#   age -d -i <identity> -o /root/check.dump <file>.dump.age
# The .sums file lies next to the .dump.age (it isn't encrypted: counts and hashes only).
set -eu
[ $# -eq 2 ] && [ -s "$1" ] && [ -s "$2" ] || {
  echo "usage: restore_check.sh <decrypted>.dump <file>.dump.age.sums   (the .sums backup.sh wrote with it)"
  exit 2
}
DUMP=$1
SUMS=$2
HERE=$(cd "$(dirname "$0")" && pwd)
PY=${DEDOOM_PYTHON:-python3}
T=dedoom_accounts_restorecheck   # the only database this script creates or drops
head -n 1 "$SUMS" | grep -q '^# de-doom backup sums v1' || { echo "$SUMS isn't a de-doom sums file"; exit 2; }
sudo -u postgres dropdb --if-exists "$T"
sudo -u postgres createdb -T template0 "$T"
sudo -u postgres pg_restore --dbname="$T" --no-owner --no-privileges --exit-on-error < "$DUMP"
copy=$(cd / && sudo -u postgres "$PY" -I "$HERE/dump_sums.py" sums "dbname=$T")
sudo -u postgres dropdb "$T"
want=$(grep -v '^#' "$SUMS")
got=$(printf '%s\n' "$copy" | grep -v '^#')
# Counts per table, side by side; the hashes stay out of the output.
echo "recorded: $(printf '%s\n' "$want" | awk '{printf "%s=%s ", $1, $2}')"
echo "restored: $(printf '%s\n' "$got" | awk '{printf "%s=%s ", $1, $2}')"
if [ "$want" = "$got" ]; then
  echo "RESTORE CHECK OK (counts and checksums match the backup's)"
else
  printf '%s\n' "$want" > "/tmp/restorecheck.want.$$"
  printf '%s\n' "$got" | diff "/tmp/restorecheck.want.$$" - | sed -n 's/^\([<>]\) \([^ ]*\) \([0-9]*\) .*/\1 \2 (\3 rows)/p' \
    | sed 's/^</  recorded:/; s/^>/  restored:/' || true
  rm -f "/tmp/restorecheck.want.$$"
  echo "RESTORE CHECK FAILED"
  exit 1
fi
