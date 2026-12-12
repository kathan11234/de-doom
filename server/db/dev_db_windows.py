#!/usr/bin/env python3
"""
Local test database on Windows (no PostgreSQL install needed): the same shape as dev_db.sh
(database dedoom_dev, roles dedoom_migrate and dedoom_app, migrations applied), on an embedded
PostgreSQL from the pgserver package. For a developer machine only: never run on the server.

    uv venv --python 3.12 .venv
    uv pip install --python .venv/Scripts/python.exe -r server/requirements-dev-windows.txt
    .venv/Scripts/python.exe server/db/dev_db_windows.py            # starts it, prints the env lines
    .venv/Scripts/python.exe server/db/dev_db_windows.py --env-only  # just the env lines (bash export form)
    .venv/Scripts/python.exe server/db/dev_db_windows.py --reset     # drop the test database and build it again

The data folder is %USERPROFILE%/.dedoom-dev/pg and stays between runs (the server keeps running
in the background; it is started again when needed). Safe to run again; applies pending migrations.
"""
import os
import secrets
import subprocess
import sys
from pathlib import Path

import pgserver

HERE = Path(__file__).resolve().parent
DIR = Path.home() / ".dedoom-dev"
DB = "dedoom_dev"


def main():
    DIR.mkdir(exist_ok=True)
    srv = pgserver.get_server(DIR / "pg", cleanup_mode=None)
    uri = srv.get_uri()
    host = _host(uri)
    quiet = "--env-only" in sys.argv

    def psql(sql, db="postgres"):
        """Runs [sql] as the superuser (autocommit); returns the first column of the last result as text."""
        import psycopg
        base, _, query = uri.partition("?")
        target = base.rsplit("/", 1)[0] + "/" + db + ("?" + query if query else "")
        with psycopg.connect(target, autocommit=True) as c:
            cur = c.execute(sql)
            return " ".join(str(r[0]) for r in cur.fetchall()) if cur.description else ""

    def password(name):
        f = DIR / f"{name}.password"
        if not f.exists() or not f.read_text().strip():
            f.write_text(secrets.token_hex(24))
        return f.read_text().strip()

    for role, limit in (("dedoom_migrate", 2), ("dedoom_app", 8)):
        if "1" not in psql(f"SELECT 1 FROM pg_roles WHERE rolname = '{role}';"):
            psql(f"CREATE ROLE {role} LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS;")
        psql(f"ALTER ROLE {role} CONNECTION LIMIT {limit};")
        psql(f"ALTER ROLE {role} PASSWORD '{password(role.split('_')[1])}';")
    mig, app = password("migrate"), password("app")
    port = _port(uri)
    (DIR / "pgpass").write_text(f"*:*:{DB}:dedoom_migrate:{mig}\n*:*:{DB}:dedoom_app:{app}\n")
    key = DIR / "data.key"
    if not key.exists():
        import base64
        key.write_text("1 " + base64.urlsafe_b64encode(os.urandom(32)).decode().rstrip("=") + "\n")

    if "--reset" in sys.argv:  # start over: drops the test database (never the server's)
        psql(f"DROP DATABASE IF EXISTS {DB} WITH (FORCE);")
    if "1" not in psql(f"SELECT 1 FROM pg_database WHERE datname = '{DB}';"):
        psql(f"CREATE DATABASE {DB} ENCODING 'UTF8' TEMPLATE template0;")
    psql(f"""REVOKE ALL ON DATABASE {DB} FROM PUBLIC;
GRANT CONNECT ON DATABASE {DB} TO dedoom_migrate, dedoom_app;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA IF NOT EXISTS dedoom AUTHORIZATION dedoom_migrate;
REVOKE ALL ON SCHEMA dedoom FROM PUBLIC;
ALTER ROLE dedoom_app IN DATABASE {DB} SET search_path = dedoom;
ALTER ROLE dedoom_app IN DATABASE {DB} SET statement_timeout = '5s';
ALTER ROLE dedoom_app IN DATABASE {DB} SET lock_timeout = '3s';
ALTER ROLE dedoom_app IN DATABASE {DB} SET idle_in_transaction_session_timeout = '15s';
ALTER ROLE dedoom_migrate IN DATABASE {DB} SET search_path = dedoom;""", db=DB)

    env = {
        "DEDOOM_PG": f"host={host} port={port} dbname={DB} user=dedoom_app",
        "DEDOOM_PG_PASSWORD_FILE": str(DIR / "app.password"),
        "DEDOOM_PG_MIGRATE": f"host={host} port={port} dbname={DB} user=dedoom_migrate",
        "PGPASSFILE": str(DIR / "pgpass"),
        "DEDOOM_DATA_KEY_FILE": str(key),
    }
    out = subprocess.run([sys.executable, str(HERE / "migrate.py")], env=dict(os.environ, **env),
                         capture_output=True, text=True)
    if out.returncode != 0:
        sys.exit("migrate.py failed:\n" + out.stdout + out.stderr)
    if not quiet:
        print(out.stdout.strip(), file=sys.stderr)
    for k, v in env.items():
        print(f"export {k}='{v}'")


def _host(uri):
    from urllib.parse import parse_qs, urlparse
    u = urlparse(uri)
    return parse_qs(u.query).get("host", [u.hostname or "127.0.0.1"])[0]


def _port(uri):
    from urllib.parse import urlparse
    return urlparse(uri).port or 5432


if __name__ == "__main__":
    main()
