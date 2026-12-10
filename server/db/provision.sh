#!/bin/sh
# Creates the accounts database and its two roles on the local PostgreSQL. Run as root on the
# server. Safe to run again: it never changes an existing password or any other database.
#
#   dedoom_migrate  owns schema "dedoom" (runs db/migrate.py, pg_dump). Not superuser.
#   dedoom_app      the service: row access only (granted by the migrations), short timeouts.
#
# Passwords are random, made here, written only to files root can read in /etc/dedoom-accounts,
# and sent to PostgreSQL on stdin (never on a command line). Nothing secret is printed.
set -eu
umask 077

DB=dedoom_accounts
ETC=/etc/dedoom-accounts
PSQL="sudo -u postgres psql -X -q -v ON_ERROR_STOP=1 -d postgres"

[ "$(id -u)" = 0 ] || { echo "run as root"; exit 1; }

# A password sent in SQL must not end up in the server log.
for s in log_statement log_min_duration_statement; do
  v=$($PSQL -Atc "SHOW $s")
  case "$s=$v" in log_statement=none|log_min_duration_statement=-1) ;; *) echo "STOP: $s=$v would log SQL"; exit 1 ;; esac
done

install -d -m 700 -o root -g root "$ETC"
new_pw() { openssl rand -hex 24; }

role() { # name, connection limit, password file (made if missing)
  exists=$($PSQL -Atc "SELECT 1 FROM pg_roles WHERE rolname = '$1'")
  if [ -z "$exists" ]; then
    $PSQL -c "CREATE ROLE $1 LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS CONNECTION LIMIT $2"
  fi
  if [ ! -s "$3" ]; then
    pw=$(new_pw)
    printf '%s' "$pw" > "$3"
    printf "ALTER ROLE %s PASSWORD '%s';\n" "$1" "$pw" | $PSQL
    pw=
  fi
}
role dedoom_migrate 2 "$ETC/db-migrate.password"
role dedoom_app 6 "$ETC/db-app.password"
chmod 600 "$ETC"/*.password

# libpq password file for the migration role (migrate.py, pg_dump); root only.
printf '127.0.0.1:5432:%s:dedoom_migrate:%s\n' "$DB" "$(cat "$ETC/db-migrate.password")" > "$ETC/migrate.pgpass"
chmod 600 "$ETC/migrate.pgpass"

if [ -z "$($PSQL -Atc "SELECT 1 FROM pg_database WHERE datname = '$DB'")" ]; then
  $PSQL -c "CREATE DATABASE $DB OWNER postgres ENCODING 'UTF8' TEMPLATE template0"
fi

sudo -u postgres psql -X -q -v ON_ERROR_STOP=1 -d "$DB" <<SQL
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
ALTER ROLE dedoom_migrate IN DATABASE $DB SET statement_timeout = '120s';
SQL

# The key that seals free text in the database (crypto_box.py): "<key id> <base64url of 32 bytes>".
# Never replaced here: rows sealed with it are unreadable without it.
if [ ! -s "$ETC/data.key" ]; then
  printf '1 %s\n' "$(openssl rand 32 | openssl base64 -A | tr '+/' '-_' | tr -d '=')" > "$ETC/data.key"
  chmod 600 "$ETC/data.key"
  echo "Back up data.key off this server now; dumps are unreadable without it."
fi

echo "provisioned: database $DB, roles dedoom_migrate and dedoom_app; secrets in $ETC (root only)"
