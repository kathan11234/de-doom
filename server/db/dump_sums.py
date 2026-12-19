"""
Row counts and content checksums of the de-doom database's tables, for backup.sh and restore_check.sh.

    python3 -I dump_sums.py dump OUT.dump OUT.sums   # pg_dump (custom format) plus the sums of that
                                                     # same snapshot, so a dump and its sums always match
    python3 -I dump_sums.py sums [CONNINFO]          # prints the sums of a database (a restored copy)

Connection: CONNINFO, else DEDOOM_PG_MIGRATE (host/port/dbname/user of the migration role, which owns
every table); the password comes from the file in PGPASSFILE (libpq reads it). pg_dump gets the same.

The sums file has one line per table in schema dedoom, sorted: "<table> <rows> <md5 of the rows>",
after "#" comment lines. Counts and hashes only, no row content. Rows are compared as text with
fixed session settings and byte order, so the same rows give the same hash on any database.
"""
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
for p in (os.path.join(HERE, "..", "vendor"), os.path.join(HERE, "vendor")):
    if os.path.isdir(p):
        sys.path.insert(0, os.path.abspath(p))

import psycopg  # noqa: E402
from psycopg import sql  # noqa: E402

SETTINGS = ("SET TIME ZONE INTERVAL '+00:00' HOUR TO MINUTE",  # UTC, without needing the zone files
            "SET DateStyle = 'ISO, YMD'", "SET IntervalStyle = 'postgres'",
            "SET extra_float_digits = 1", "SET bytea_output = 'hex'")
HEADER = "# de-doom backup sums v1: table, rows, md5 of the rows (no row content)"


def table_sums(conn):
    """[(table, rows, md5)] for every table in schema dedoom, in name order."""
    for s in SETTINGS:
        conn.execute(s)
    names = [r[0] for r in conn.execute(
        """SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
           WHERE n.nspname = 'dedoom' AND c.relkind = 'r' ORDER BY c.relname COLLATE "C" """)]
    out = []
    for name in names:
        q = sql.SQL("""SELECT count(*), md5(coalesce(string_agg(x::text, ',' ORDER BY x::text COLLATE "C"), ''))
                       FROM dedoom.{} x""").format(sql.Identifier(name))
        n, h = conn.execute(q).fetchone()
        out.append((name, n, h))
    return out


def format_sums(rows):
    return HEADER + "\n" + "".join(f"{t} {n} {h}\n" for t, n, h in rows)


def parse_sums(text):
    """{table: (rows, md5)} from a sums file; ValueError if it isn't one."""
    out = {}
    for line in text.splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        t, n, h = line.split()
        out[t] = (int(n), h)
    if not text.startswith(HEADER) or not out:
        raise ValueError("not a de-doom sums file")
    return out


def conninfo(arg=None):
    return arg or os.environ["DEDOOM_PG_MIGRATE"]


def dump(out_dump, out_sums):
    info = conninfo()
    with psycopg.connect(info, application_name="dedoom-backup", connect_timeout=10) as conn:
        conn.isolation_level = psycopg.IsolationLevel.REPEATABLE_READ
        conn.read_only = True
        snapshot = conn.execute("SELECT pg_export_snapshot()").fetchone()[0]
        # pg_dump reads the snapshot this transaction holds open, so the sums below describe the dump.
        subprocess.run(["pg_dump", "--snapshot=" + snapshot, "--format=custom", "--file=" + out_dump,
                        "--dbname=" + info], check=True)
        rows = table_sums(conn)
        conn.rollback()
    with open(out_sums, "w", encoding="utf-8", newline="\n") as f:
        f.write(format_sums(rows))
    print(f"{len(rows)} tables, {sum(n for _, n, _ in rows)} rows")


def main():
    args = sys.argv[1:]
    if len(args) == 3 and args[0] == "dump":
        dump(args[1], args[2])
    elif args[:1] == ["sums"] and len(args) <= 2:
        with psycopg.connect(conninfo(args[1] if len(args) == 2 else None), connect_timeout=10) as conn:
            sys.stdout.write(format_sums(table_sums(conn)))
            conn.rollback()
    else:
        sys.exit("usage: dump_sums.py dump OUT.dump OUT.sums | dump_sums.py sums [CONNINFO]")


if __name__ == "__main__":
    main()
