#!/bin/sh
# Local development and test database, shaped like the server's (provision.sh): database
# dedoom_dev, roles dedoom_migrate (owns schema "dedoom") and dedoom_app (row access only).
# For a developer machine only: never run on the server. Safe to run again; applies pending
# migrations each time.
#
#   sh server/db/dev_db.sh            # then paste the export lines it prints
#
# Uses the local PostgreSQL as the current user (a superuser on a Homebrew install).
# PGHOST overrides the socket directory (default /tmp).
set -eu
umask 077

DB=dedoom_dev
DIR="$HOME/.dedoom-dev"
HOST="${PGHOST:-/tmp}"
HERE=$(cd "$(dirname "$0")" && pwd)
PSQL="psql -X -q -v ON_ERROR_STOP=1 -h $HOST -d postgres"

mkdir -p "$DIR"
new_pw() { openssl rand -hex 24; }

role() { # name, connection limit (as provision.sh), password file (made if missing)
  if [ -z "$($PSQL -Atc "SELECT 1 FROM pg_roles WHERE rolname = '$1'")" ]; then
    $PSQL -c "CREATE ROLE $1 LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS"
  fi
  $PSQL -c "ALTER ROLE $1 CONNECTION LIMIT $2"
  if [ ! -s "$3" ]; then
    new_pw > "$3"
    printf "ALTER ROLE %s PASSWORD '%s';\n" "$1" "$(cat "$3")" | $PSQL
  fi
}
role dedoom_migrate 2 "$DIR/migrate.password"
role dedoom_app 6 "$DIR/app.password"

printf '*:*:%s:dedoom_migrate:%s\n*:*:%s:dedoom_app:%s\n' \
  "$DB" "$(cat "$DIR/migrate.password")" "$DB" "$(cat "$DIR/app.password")" > "$DIR/pgpass"

if [ ! -s "$DIR/data.key" ]; then
  printf '1 %s\n' "$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=')" > "$DIR/data.key"
fi

if [ -z "$($PSQL -Atc "SELECT 1 FROM pg_database WHERE datname = '$DB'")" ]; then
  $PSQL -c "CREATE DATABASE $DB ENCODING 'UTF8' TEMPLATE template0"
fi

PGOPTIONS="-c client_min_messages=warning" psql -X -q -v ON_ERROR_STOP=1 -h "$HOST" -d "$DB" <<SQL
REVOKE ALL ON DATABASE $DB FROM PUBLIC;
GRANT CONNECT ON DATABASE $DB TO dedoom_migrate, dedoom_app;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA IF NOT EXISTS dedoom AUTHORIZATION dedoom_migrate;
REVOKE ALL ON SCHEMA dedoom FROM PUBLIC;
ALTER ROLE dedoom_app IN DATABASE $DB SET search_path = dedoom;
ALTER ROLE dedoom_app IN DATABASE $DB SET statement_timeout = '5s';
ALTER ROLE dedoom_app IN DATABASE $DB SET lock_timeout = '3s';
ALTER ROLE dedoom_app IN DATABASE $DB SET idle_in_transaction_session_timeout = '15s';
ALTER ROLE dedoom_migrate IN DATABASE $DB SET search_path = dedoom;
SQL

export PGPASSFILE="$DIR/pgpass"
export DEDOOM_PG_MIGRATE="host=$HOST dbname=$DB user=dedoom_migrate"
python3 "$HERE/migrate.py"  # not -I: dev libraries may live in user site-packages

cat <<EOF
export DEDOOM_PG="host=$HOST dbname=$DB user=dedoom_app"
export DEDOOM_PG_PASSWORD_FILE="$DIR/app.password"
export DEDOOM_PG_MIGRATE="host=$HOST dbname=$DB user=dedoom_migrate"
export PGPASSFILE="$DIR/pgpass"
export DEDOOM_DATA_KEY_FILE="$DIR/data.key"
EOF
