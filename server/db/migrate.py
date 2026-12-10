"""
Applies server/db/migrations/NNN_name.sql to the accounts database, in order, once each.

    python3 -I migrate.py --status     # what is applied, what is pending
    python3 -I migrate.py --dry-run    # runs each pending file inside a transaction, then rolls back
    python3 -I migrate.py              # applies pending files, one transaction each

Connects as the migration role (it owns schema "dedoom"), never as the runtime role.
Connection: DEDOOM_PG_MIGRATE holds host/port/dbname/user; the password comes from the file in
PGPASSFILE (libpq reads it), which only root can read. Nothing secret is printed.

Safety: one runner at a time (advisory lock); a file already applied must not change (its
SHA-256 is recorded), and the runner stops if it did.
"""
import argparse
import hashlib
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
for p in (os.path.join(HERE, "..", "vendor"), os.path.join(HERE, "vendor")):
    if os.path.isdir(p):
        sys.path.insert(0, os.path.abspath(p))

import psycopg  # noqa: E402

MIGRATIONS = os.path.join(HERE, "migrations")
NAME_RE = re.compile(r"^(\d{3})_[a-z0-9_]+\.sql$")
LOCK_KEY = 0x6465646F6F6D  # "dedoom"


def files():
    out = []
    for name in sorted(os.listdir(MIGRATIONS)):
        m = NAME_RE.match(name)
        if m:
            with open(os.path.join(MIGRATIONS, name), "rb") as f:
                body = f.read()
            out.append((int(m.group(1)), name, hashlib.sha256(body).hexdigest(), body.decode("utf-8")))
    versions = [v for v, *_ in out]
    if versions != list(range(1, len(out) + 1)):
        sys.exit(f"migration numbers must be 001, 002, ... without gaps: {versions}")
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--status", action="store_true")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    with psycopg.connect(os.environ["DEDOOM_PG_MIGRATE"], application_name="dedoom-migrate", connect_timeout=5) as conn:
        conn.execute("SELECT pg_advisory_lock(%s)", (LOCK_KEY,))
        conn.execute("SET lock_timeout = '5s'")
        conn.execute(
            """CREATE TABLE IF NOT EXISTS dedoom.schema_migrations (
                   version    integer     PRIMARY KEY CHECK (version > 0),
                   name       text        NOT NULL UNIQUE,
                   sha256     text        NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
                   applied_at timestamptz NOT NULL DEFAULT now())"""
        )
        conn.commit()
        applied = {v: (n, s) for v, n, s in conn.execute("SELECT version, name, sha256 FROM dedoom.schema_migrations")}
        pending = []
        for v, name, sha, sql in files():
            if v in applied:
                if applied[v] != (name, sha):
                    sys.exit(f"STOP: {name} changed after it was applied (recorded {applied[v][0]} {applied[v][1][:12]}…)")
                print(f"applied  {name}  {sha[:12]}")
            else:
                pending.append((v, name, sha, sql))
                print(f"pending  {name}  {sha[:12]}")
        unknown = sorted(set(applied) - {v for v, *_ in files()})
        if unknown:
            sys.exit(f"STOP: database has migrations this code doesn't know: {unknown}")
        if args.status:
            return
        for v, name, sha, sql in pending:
            with conn.transaction(force_rollback=args.dry_run):
                conn.execute(sql)
                conn.execute(
                    "INSERT INTO dedoom.schema_migrations (version, name, sha256) VALUES (%s, %s, %s)", (v, name, sha)
                )
            print(f"{'checked (rolled back)' if args.dry_run else 'APPLIED'}  {name}")
        if not pending:
            print("up to date")
        conn.execute("SELECT pg_advisory_unlock(%s)", (LOCK_KEY,))


if __name__ == "__main__":
    main()
