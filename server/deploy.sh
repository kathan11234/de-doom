#!/bin/sh
# Installs the de-doom API (accounts /a/*, app data /v1/*, push, backups) from this checkout. Run ON the
# server, as root, by the owner:
#
#   sudo sh server/deploy.sh [TARGET]          TARGET: $DEDOOM_TARGET, else /opt/dedoom-accounts
#   DRY_RUN=1 sh server/deploy.sh [TARGET]     prints what it would do; changes nothing
#
# Files: those in server/deploy-files.txt (the one list) plus db/. Stops at the first failure:
#  1. copies them to a staging folder next to TARGET with carriage returns removed (a checkout made on
#     Windows can have CRLF line ends; migration checksums depend on the exact bytes);
#  2. checks the newest migration is SCHEMA_VERSION in accounts_pg.py;
#  3. db/migrate.py --dry-run, then for real, as dedoom_migrate (DEDOOM_PG_MIGRATE, PGPASSFILE);
#  4. checks the database's schema version is SCHEMA_VERSION;
#  5. moves the staged files into TARGET (each one replaced in one step), the systemd units into
#     /etc/systemd/system, and reloads systemd;
#  6. restarts dedoom-api (and dedoom-push if it is enabled) and checks /a/health says "ok": true.
# Nothing in TARGET changes before step 5. The first time, before this: provision.sh, the vendor
# wheels in TARGET/vendor, the owner's files in /etc/dedoom-accounts (README "Deploy").
set -eu
umask 022
SRC=$(cd "$(dirname "$0")" && pwd)
TARGET=${1:-${DEDOOM_TARGET:-/opt/dedoom-accounts}}
DRY=${DRY_RUN:-}
# Overridable for tests of this script only.
UNITS=${DEDOOM_SYSTEMD_DIR:-/etc/systemd/system}
ETC=${DEDOOM_ETC:-/etc/dedoom-accounts}
BACKUPS=${DEDOOM_BACKUP_DIR:-/var/backups/dedoom-accounts}
STATE=${DEDOOM_STATE_DIR:-/var/lib/dedoom-accounts}
PY=${DEDOOM_PYTHON:-python3}
SYSTEMCTL=${DEDOOM_SYSTEMCTL:-systemctl}
PSQL=${DEDOOM_PSQL:-psql}
CURL=${DEDOOM_CURL:-curl}
HEALTH=${DEDOOM_HEALTH_URL:-http://127.0.0.1:8771/a/health}
TRIES=${DEDOOM_HEALTH_TRIES:-20}
DEDOOM_PG_MIGRATE=${DEDOOM_PG_MIGRATE:-"host=127.0.0.1 port=5432 dbname=dedoom_accounts user=dedoom_migrate"}
PGPASSFILE=${PGPASSFILE:-$ETC/migrate.pgpass}
export DEDOOM_PG_MIGRATE PGPASSFILE

die() { echo "DEPLOY STOPPED: $*" >&2; exit 1; }
say() { echo "== $*"; }
run() { if [ -n "$DRY" ]; then echo "would: $*"; else "$@"; fi; }

case "$TARGET" in /*|[A-Za-z]:*) ;; *) die "TARGET must be an absolute path: $TARGET" ;; esac
[ -n "$DRY" ] || [ "$(id -u)" = 0 ] || [ -n "${DEDOOM_DEPLOY_TEST:-}" ] || die "run as root (or DRY_RUN=1)"
[ -f "$SRC/deploy-files.txt" ] || die "no $SRC/deploy-files.txt"

# The list: comments and blank lines dropped, carriage returns too.
FILES=$(tr -d '\r' < "$SRC/deploy-files.txt" | sed -e 's/#.*//' -e 's/[[:space:]]*$//' -e 's/^[[:space:]]*//' -e '/^$/d')
for f in $FILES; do
  case "$f" in /*|*..*) die "bad entry in deploy-files.txt: $f" ;; esac
  [ -f "$SRC/$f" ] || die "deploy-files.txt names $f, which isn't in $SRC"
done
DBFILES=$(cd "$SRC" && find db -type f \( -name '*.py' -o -name '*.sh' -o -name '*.sql' \) ! -name 'dev_*' ! -path '*__pycache__*' | sort)
[ -n "$DBFILES" ] || die "no db/ files in $SRC"

STAGE="$TARGET.staging"
say "staging into $STAGE (carriage returns removed)"
if [ -z "$DRY" ]; then
  rm -rf "$STAGE"
  mkdir -p "$STAGE/db/migrations"
  trap 'rm -rf "$STAGE"' EXIT
  trap 'exit 1' INT TERM HUP
fi
crlf=
for f in $FILES $DBFILES; do
  if tr -d '\n' < "$SRC/$f" | grep -q "$(printf '\r')"; then crlf="$crlf $f"; fi
  if [ -z "$DRY" ]; then
    mkdir -p "$(dirname "$STAGE/$f")"
    tr -d '\r' < "$SRC/$f" > "$STAGE/$f"
    case "$f" in *.sh) chmod 755 "$STAGE/$f" ;; *) chmod 644 "$STAGE/$f" ;; esac
  fi
done
[ -z "$crlf" ] || echo "   carriage returns removed from:$crlf"
if [ -z "$DRY" ] && [ -d "$TARGET/vendor" ]; then
  ln -s "$TARGET/vendor" "$STAGE/vendor"   # migrate.py finds psycopg in ../vendor
fi

# What the code expects: SCHEMA_VERSION, and the newest migration file must be that number.
WANT=$(tr -d '\r' < "$SRC/accounts_pg.py" | sed -n 's/^SCHEMA_VERSION = \([0-9][0-9]*\).*/\1/p')
[ -n "$WANT" ] || die "no SCHEMA_VERSION in accounts_pg.py"
NEWEST=$(ls "$SRC/db/migrations" | sed -n 's/^\([0-9][0-9][0-9]\)_.*\.sql$/\1/p' | sort -n | tail -n 1)
[ -n "$NEWEST" ] && [ "$(expr "$NEWEST" + 0)" -eq "$WANT" ] \
  || die "newest migration is ${NEWEST:-none} but accounts_pg.py has SCHEMA_VERSION = $WANT"

say "migrations ($DEDOOM_PG_MIGRATE)"
run "$PY" -I "$STAGE/db/migrate.py" --dry-run
run "$PY" -I "$STAGE/db/migrate.py"
if [ -z "$DRY" ]; then
  HAVE=$("$PSQL" "$DEDOOM_PG_MIGRATE" -XAtq -v ON_ERROR_STOP=1 -c "SELECT max(version) FROM dedoom.schema_migrations")
  [ "$HAVE" = "$WANT" ] || die "the database is at schema $HAVE, the code expects $WANT; nothing installed"
  echo "   schema $HAVE = SCHEMA_VERSION"
else
  echo "would: check the database's schema version is $WANT"
fi

say "installing into $TARGET and $UNITS"
run mkdir -p "$TARGET/db/migrations"
for f in $FILES $DBFILES; do
  case "$f" in
    *.service|*.timer) dst="$UNITS/$(basename "$f")" ;;
    *) dst="$TARGET/$f" ;;
  esac
  if [ -n "$DRY" ]; then
    echo "would: install $f as $dst"
    continue
  fi
  case "$f" in
    *.service|*.timer)
      cp "$STAGE/$f" "$dst.part"
      chmod 644 "$dst.part"
      mv -f "$dst.part" "$dst" ;;
    *)
      mv -f "$STAGE/$f" "$dst" ;;
  esac
done
# What the units expect to exist: the backup folder (ReadWritePaths), the status folder, the owner file
# (LoadCredential; empty = nobody sees the backup status until the owner writes a username into it).
run mkdir -p "$BACKUPS" "$STATE"
run chmod 700 "$BACKUPS"
run chmod 755 "$STATE"
if [ ! -e "$ETC/owner" ]; then
  run sh -c "umask 077 && : > '$ETC/owner'"
  echo "   $ETC/owner is new and empty: put the owner's username in it, then restart dedoom-api"
fi
run "$SYSTEMCTL" daemon-reload

say "restarting"
run "$SYSTEMCTL" restart dedoom-api
if "$SYSTEMCTL" is-enabled --quiet dedoom-push 2>/dev/null; then
  run "$SYSTEMCTL" restart dedoom-push
else
  echo "   dedoom-push isn't enabled: not restarted"
fi

say "health ($HEALTH)"
if [ -n "$DRY" ]; then
  echo "would: wait for $HEALTH to say \"ok\": true"
  echo "dry run: nothing changed"
  exit 0
fi
i=0
until out=$("$CURL" -fsS --max-time 5 "$HEALTH" 2>&1) && printf '%s' "$out" | grep -q '"ok": *true'; do
  i=$((i + 1))
  [ "$i" -lt "$TRIES" ] || die "dedoom-api isn't healthy: ${out:-no answer} (see journalctl -u dedoom-api)"
  sleep 1
done
echo "   $out"
if "$SYSTEMCTL" is-enabled --quiet dedoom-push 2>/dev/null; then
  sleep 2
  "$SYSTEMCTL" is-active --quiet dedoom-push || die "dedoom-push didn't stay up (journalctl -u dedoom-push)"
fi
echo "deployed to $TARGET"
