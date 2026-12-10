"""
PostgreSQL storage for accounts.py (the server's real store).

- Connects only to the local database, as the runtime role, through a small bounded pool.
- Every change is one transaction. Revision checks and "the secret didn't change meanwhile"
  checks happen inside it, with row locks, so two phones can't race each other.
- The schema is made by db/migrate.py (a different role). This role can only read and write
  rows, and refuses to serve if the schema version isn't the one this code expects.

Also the daily cleanup job:  python3 -I accounts_pg.py cleanup

Needs psycopg 3 (pure Python) and psycopg_pool. On the server they sit in ./vendor next to
this file (see README.md); they load libpq from the system.
"""
import datetime as dt
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
if os.path.isdir(os.path.join(HERE, "vendor")):
    sys.path.insert(0, os.path.join(HERE, "vendor"))

import psycopg  # noqa: E402
from psycopg.conninfo import make_conninfo  # noqa: E402
from psycopg_pool import ConnectionPool  # noqa: E402

from accounts import (EVENT_DAYS, KEEP_VERSIONS, MAX_SESSIONS, REVOKED_KEEP_DAYS,  # noqa: E402
                      SESSION_MAX_MS, SESSION_MS, TOUCH_MS, lock_until_ms)

SCHEMA_VERSION = 6  # the newest file in db/migrations this code was written for

EPOCH = dt.datetime(1970, 1, 1, tzinfo=dt.timezone.utc)


def ts(ms):
    return EPOCH + dt.timedelta(milliseconds=ms)


def ms(t):
    return 0 if t is None else (t - EPOCH) // dt.timedelta(milliseconds=1)


ACCOUNT_COLS = """a.id, a.username, a.fails, a.locked_until,
                  c.salt, c.hash, c.wrapped_key, r.salt, r.hash, r.wrapped_key"""
ACCOUNT_FROM = """dedoom.accounts a
                  JOIN dedoom.credentials c ON c.account_id = a.id
                  JOIN dedoom.recovery r ON r.account_id = a.id"""


def _account(row):
    return {
        "id": row[0], "user": row[1], "fails": row[2], "locked_until": ms(row[3]),
        "cred": {"salt": bytes(row[4]), "hash": bytes(row[5]), "wrapped": row[6]},
        "rec": {"salt": bytes(row[7]), "hash": bytes(row[8]), "wrapped": row[9]},
    }


def conninfo_from_env():
    """DEDOOM_PG holds the non-secret part (host, port, dbname, user). The password comes from
    a file only root can read, handed over by systemd (LoadCredential) or named by
    DEDOOM_PG_PASSWORD_FILE. It is never logged."""
    base = os.environ["DEDOOM_PG"]
    path = os.environ.get("DEDOOM_PG_PASSWORD_FILE")
    if not path and os.environ.get("CREDENTIALS_DIRECTORY"):
        path = os.path.join(os.environ["CREDENTIALS_DIRECTORY"], "db_password")
    extra = {"application_name": "dedoom-accounts", "connect_timeout": 5}
    if path:
        with open(path, encoding="utf-8") as f:
            extra["password"] = f.read().strip()
    return make_conninfo(base, **extra)


class PgStore:
    def __init__(self, conninfo, max_conns=4):
        self.pool = ConnectionPool(
            conninfo, min_size=1, max_size=max_conns, timeout=5, max_idle=300, max_lifetime=3600,
            check=ConnectionPool.check_connection, name="dedoom-accounts", open=True,
        )

    def close(self):
        self.pool.close()

    # ---------------- helpers (inside a transaction) ----------------

    @staticmethod
    def _add_session(cur, account_id, th, kind, now, exp, device):
        cur.execute("SELECT 1 FROM dedoom.accounts WHERE id = %s FOR UPDATE", (account_id,))
        cur.execute(
            "DELETE FROM dedoom.sessions WHERE account_id = %s AND (expires_at <= %s OR revoked_at < %s)",
            (account_id, ts(now), ts(now) - dt.timedelta(days=REVOKED_KEEP_DAYS)),
        )
        # Keep at most MAX_SESSIONS live sessions: revoke the oldest to make room for this one.
        cur.execute(
            """UPDATE dedoom.sessions SET revoked_at = %s WHERE id IN (
                   SELECT id FROM dedoom.sessions
                   WHERE account_id = %s AND revoked_at IS NULL AND expires_at > %s
                   ORDER BY created_at DESC, id DESC OFFSET %s)""",
            (ts(now), account_id, ts(now), MAX_SESSIONS - 1),
        )
        cur.execute(
            """INSERT INTO dedoom.sessions (account_id, token_hash, kind, created_at, expires_at, last_used_at, device)
               VALUES (%s, %s, %s, %s, %s, %s, %s)""",
            (account_id, th, kind, ts(now), ts(exp), ts(now), device),
        )

    @staticmethod
    def _meta(cur, account_id):
        row = cur.execute(
            "SELECT rev, updated_at, octet_length(blob) FROM dedoom.backups WHERE account_id = %s",
            (account_id,),
        ).fetchone()
        return None if row is None else {"rev": row[0], "ts": ms(row[1]), "size": row[2]}

    @staticmethod
    def _cred_matches(cur, account_id, expect_hash):
        """Locks the password row. True if it still holds the hash the caller checked
        (or the caller didn't need one, after a recovery sign-in)."""
        row = cur.execute(
            "SELECT hash FROM dedoom.credentials WHERE account_id = %s FOR UPDATE", (account_id,)
        ).fetchone()
        return row is not None and (expect_hash is None or bytes(row[0]) == expect_hash)

    # ---------------- the store ----------------

    def create(self, user, cred, rec, th, now, exp, device=None):
        with self.pool.connection() as conn, conn.cursor() as cur:
            row = cur.execute(
                """INSERT INTO dedoom.accounts (username, created_at) VALUES (%s, %s)
                   ON CONFLICT (username) DO NOTHING RETURNING id""",
                (user, ts(now)),
            ).fetchone()
            if row is None:
                return None
            aid = row[0]
            for table, s in (("credentials", cred), ("recovery", rec)):
                cur.execute(
                    f"""INSERT INTO dedoom.{table} (account_id, salt, hash, wrapped_key, changed_at)
                        VALUES (%s, %s, %s, %s, %s)""",
                    (aid, s["salt"], s["hash"], s["wrapped"], ts(now)),
                )
            self._add_session(cur, aid, th, "password", now, exp, device)
            return aid

    def load(self, user):
        with self.pool.connection() as conn:
            row = conn.execute(f"SELECT {ACCOUNT_COLS} FROM {ACCOUNT_FROM} WHERE a.username = %s", (user,)).fetchone()
            return _account(row) if row else None

    def fail(self, account_id, now):
        """Counts a wrong answer; returns when the account may try again (ms, 0 = now)."""
        with self.pool.connection() as conn, conn.cursor() as cur:
            row = cur.execute(
                "UPDATE dedoom.accounts SET fails = LEAST(fails + 1, 1000000) WHERE id = %s RETURNING fails",
                (account_id,),
            ).fetchone()
            if row is None:
                return 0
            until = lock_until_ms(row[0], now)
            cur.execute(
                "UPDATE dedoom.accounts SET locked_until = %s WHERE id = %s",
                (ts(until) if until else None, account_id),
            )
            return until

    def succeed(self, account_id, which, checked_hash, th, kind, now, exp, device=None):
        table = "credentials" if which == "cred" else "recovery"
        with self.pool.connection() as conn, conn.cursor() as cur:
            row = cur.execute(
                f"SELECT hash FROM dedoom.{table} WHERE account_id = %s FOR UPDATE", (account_id,)
            ).fetchone()
            if row is None or bytes(row[0]) != checked_hash:
                return False, None
            cur.execute("UPDATE dedoom.accounts SET fails = 0, locked_until = NULL WHERE id = %s", (account_id,))
            self._add_session(cur, account_id, th, kind, now, exp, device)
            return True, self._meta(cur, account_id)

    def session(self, user, th, now):
        with self.pool.connection() as conn:
            row = conn.execute(
                f"""SELECT {ACCOUNT_COLS}, s.kind, s.id, s.last_used_at, s.created_at
                    FROM dedoom.sessions s JOIN {ACCOUNT_FROM} ON a.id = s.account_id
                    WHERE s.token_hash = %s AND a.username = %s AND s.revoked_at IS NULL AND s.expires_at > %s""",
                (th, user, ts(now)),
            ).fetchone()
            if not row:
                return None, None
            if now - ms(row[12]) >= TOUCH_MS:  # at most one write per hour per session; it slides on use
                exp = min(now + SESSION_MS, ms(row[13]) + SESSION_MAX_MS)
                conn.execute("UPDATE dedoom.sessions SET last_used_at = %s, expires_at = %s WHERE id = %s AND last_used_at < %s",
                             (ts(now), ts(exp), row[11], ts(now)))
            return dict(_account(row), session_id=row[11]), row[10]

    def sessions(self, account_id, current_th, now):
        with self.pool.connection() as conn:
            rows = conn.execute(
                """SELECT device, kind, created_at, last_used_at, token_hash = %s
                   FROM dedoom.sessions WHERE account_id = %s AND revoked_at IS NULL AND expires_at > %s
                   ORDER BY last_used_at DESC, id DESC""",
                (current_th, account_id, ts(now)),
            ).fetchall()
            return [{"device": r[0], "kind": r[1], "created": ms(r[2]), "last_used": ms(r[3]), "current": r[4]}
                    for r in rows]

    def revoke_others(self, account_id, current_th, now):
        with self.pool.connection() as conn:
            cur = conn.execute(
                """UPDATE dedoom.sessions SET revoked_at = %s
                   WHERE account_id = %s AND token_hash <> %s AND revoked_at IS NULL""",
                (ts(now), account_id, current_th),
            )
            return cur.rowcount

    def set_password(self, account_id, cred, expect_hash, th, now, exp, device=None):
        with self.pool.connection() as conn, conn.cursor() as cur:
            if not self._cred_matches(cur, account_id, expect_hash):
                return False
            cur.execute(
                """UPDATE dedoom.credentials SET salt = %s, hash = %s, wrapped_key = %s, changed_at = %s
                   WHERE account_id = %s""",
                (cred["salt"], cred["hash"], cred["wrapped"], ts(now), account_id),
            )
            # Every other phone is signed out; this one gets a fresh session.
            cur.execute(
                "UPDATE dedoom.sessions SET revoked_at = %s WHERE account_id = %s AND revoked_at IS NULL",
                (ts(now), account_id),
            )
            self._add_session(cur, account_id, th, "password", now, exp, device)
            return True

    def set_recovery(self, account_id, rec, expect_hash):
        now = dt.datetime.now(dt.timezone.utc)
        with self.pool.connection() as conn, conn.cursor() as cur:
            if not self._cred_matches(cur, account_id, expect_hash):
                return False
            cur.execute(
                """UPDATE dedoom.recovery SET salt = %s, hash = %s, wrapped_key = %s, changed_at = %s
                   WHERE account_id = %s""",
                (rec["salt"], rec["hash"], rec["wrapped"], now, account_id),
            )
            return True

    def revoke(self, account_id, th, now):
        with self.pool.connection() as conn:
            conn.execute(
                """UPDATE dedoom.sessions SET revoked_at = %s
                   WHERE account_id = %s AND token_hash = %s AND revoked_at IS NULL""",
                (ts(now), account_id, th),
            )

    def backup_meta(self, account_id):
        with self.pool.connection() as conn, conn.cursor() as cur:
            return self._meta(cur, account_id)

    def backup_versions(self, account_id):
        """The latest backup first, then the older ones kept, newest first."""
        with self.pool.connection() as conn:
            rows = conn.execute(
                """SELECT rev, updated_at, octet_length(blob) FROM dedoom.backups WHERE account_id = %s
                   UNION ALL
                   SELECT rev, saved_at, octet_length(blob) FROM dedoom.backup_versions WHERE account_id = %s
                   ORDER BY 1 DESC""",
                (account_id, account_id),
            ).fetchall()
            return [{"rev": r[0], "ts": ms(r[1]), "size": r[2]} for r in rows]

    def backup_get(self, account_id, rev=None):
        with self.pool.connection() as conn:
            row = conn.execute(
                "SELECT rev, updated_at, blob FROM dedoom.backups WHERE account_id = %s AND (%s::bigint IS NULL OR rev = %s)",
                (account_id, rev, rev),
            ).fetchone()
            if row is None and rev is not None:
                row = conn.execute(
                    "SELECT rev, saved_at, blob FROM dedoom.backup_versions WHERE account_id = %s AND rev = %s",
                    (account_id, rev),
                ).fetchone()
            return None if row is None else {"rev": row[0], "ts": ms(row[1]), "blob": row[2]}

    def backup_put(self, account_id, if_rev, blob, now):
        """Atomic compare-and-set on the revision: an old phone can't overwrite a newer backup.
        The backup it replaces is kept as an older version (the newest KEEP_VERSIONS of them)."""
        with self.pool.connection() as conn, conn.cursor() as cur:
            if if_rev == 0:
                row = cur.execute(
                    """INSERT INTO dedoom.backups (account_id, rev, blob, updated_at) VALUES (%s, 1, %s, %s)
                       ON CONFLICT (account_id) DO NOTHING RETURNING rev, updated_at""",
                    (account_id, blob, ts(now)),
                ).fetchone()
            else:
                old = cur.execute(
                    "SELECT rev, blob, updated_at FROM dedoom.backups WHERE account_id = %s AND rev = %s FOR UPDATE",
                    (account_id, if_rev),
                ).fetchone()
                row = None
                if old is not None:
                    cur.execute(
                        """INSERT INTO dedoom.backup_versions (account_id, rev, blob, saved_at, replaced_at)
                           VALUES (%s, %s, %s, %s, %s)""",
                        (account_id, old[0], old[1], old[2], ts(now)),
                    )
                    row = cur.execute(
                        """UPDATE dedoom.backups SET rev = rev + 1, blob = %s, updated_at = %s
                           WHERE account_id = %s AND rev = %s RETURNING rev, updated_at""",
                        (blob, ts(now), account_id, if_rev),
                    ).fetchone()
                    cur.execute(
                        """DELETE FROM dedoom.backup_versions WHERE account_id = %s AND rev NOT IN (
                               SELECT rev FROM dedoom.backup_versions WHERE account_id = %s ORDER BY rev DESC LIMIT %s)""",
                        (account_id, account_id, KEEP_VERSIONS),
                    )
            if row is None:
                return False, self._meta(cur, account_id)
            return True, {"rev": row[0], "ts": ms(row[1]), "size": len(blob)}

    def delete(self, account_id, expect_hash):
        """Removes the account; its password, recovery code, sessions and backups go with it
        (ON DELETE CASCADE). Its security events stay, unlinked (ON DELETE SET NULL)."""
        with self.pool.connection() as conn, conn.cursor() as cur:
            if not self._cred_matches(cur, account_id, expect_hash):
                return False
            # End the partner link first, so the partner is free to link again.
            cur.execute("""UPDATE dedoom.links SET ended_at = greatest(now(), started_at) WHERE id IN (
                               SELECT link_id FROM dedoom.link_members WHERE account_id = %s AND active)""", (account_id,))
            cur.execute("""UPDATE dedoom.link_members SET active = false WHERE link_id IN (
                               SELECT link_id FROM dedoom.link_members WHERE account_id = %s AND active)""", (account_id,))
            cur.execute("DELETE FROM dedoom.accounts WHERE id = %s", (account_id,))
            return cur.rowcount == 1

    def event(self, account_id, kind, prefix, now):
        with self.pool.connection() as conn:
            conn.execute(
                "INSERT INTO dedoom.auth_events (account_id, at, kind, ip_prefix) VALUES (%s, %s, %s, %s::cidr)",
                (account_id, ts(now), kind, prefix),
            )

    def cleanup(self, now):
        """Daily: drop expired and long-revoked sessions, old security events, extra versions."""
        with self.pool.connection() as conn:
            s = conn.execute(
                "DELETE FROM dedoom.sessions WHERE expires_at <= %s OR revoked_at < %s",
                (ts(now), ts(now) - dt.timedelta(days=REVOKED_KEEP_DAYS)),
            ).rowcount
            e = conn.execute(
                "DELETE FROM dedoom.auth_events WHERE at < %s", (ts(now) - dt.timedelta(days=EVENT_DAYS),)
            ).rowcount
            v = conn.execute(
                """DELETE FROM dedoom.backup_versions v WHERE rev NOT IN (
                       SELECT rev FROM dedoom.backup_versions w WHERE w.account_id = v.account_id
                       ORDER BY rev DESC LIMIT %s)""",
                (KEEP_VERSIONS,),
            ).rowcount
            return {"sessions": s, "events": e, "versions": v}

    def health(self):
        try:
            with self.pool.connection(timeout=3) as conn:
                v = conn.execute("SELECT max(version) FROM dedoom.schema_migrations").fetchone()[0]
            if v != SCHEMA_VERSION:
                return False, f"schema {v}, code expects {SCHEMA_VERSION}"
            return True, "postgres"
        except Exception:  # never leak connection details
            return False, "database unavailable"

    # ---------------- tests only ----------------

    def dump_text(self, user):
        with self.pool.connection() as conn:
            row = conn.execute(
                """SELECT concat_ws('|', a::text, c::text, r::text, b::text,
                          (SELECT string_agg(s::text, '|') FROM dedoom.sessions s WHERE s.account_id = a.id),
                          (SELECT string_agg(v::text, '|') FROM dedoom.backup_versions v WHERE v.account_id = a.id),
                          (SELECT string_agg(e::text, '|') FROM dedoom.auth_events e WHERE e.account_id = a.id))
                   FROM dedoom.accounts a
                   JOIN dedoom.credentials c ON c.account_id = a.id
                   JOIN dedoom.recovery r ON r.account_id = a.id
                   LEFT JOIN dedoom.backups b ON b.account_id = a.id
                   WHERE a.username = %s""",
                (user,),
            ).fetchone()
            return row[0] if row else ""

    def events_for(self, user=None, account_id=None):
        with self.pool.connection() as conn:
            if user is not None:
                r = conn.execute("SELECT id FROM dedoom.accounts WHERE username = %s", (user,)).fetchone()
                account_id = r[0] if r else -1
            return [(k, None if p is None else str(p)) for k, p in conn.execute(
                "SELECT kind, ip_prefix FROM dedoom.auth_events WHERE account_id = %s ORDER BY id", (account_id,))]

    def purge_prefix(self, prefix):
        """Deletes only test accounts whose name starts with this prefix, and their events."""
        if len(prefix) < 6:
            raise ValueError("prefix too short to be a test namespace")
        with self.pool.connection() as conn:
            conn.execute(
                """DELETE FROM dedoom.auth_events WHERE account_id IN (
                       SELECT id FROM dedoom.accounts WHERE left(username, %s) = %s)""",
                (len(prefix), prefix),
            )
            conn.execute("DELETE FROM dedoom.accounts WHERE left(username, %s) = %s", (len(prefix), prefix))


def store_from_env():
    return PgStore(conninfo_from_env(), max_conns=int(os.environ.get("DEDOOM_PG_POOL", "4")))


def main():
    if sys.argv[1:] != ["cleanup"]:
        sys.exit("usage: accounts_pg.py cleanup")
    import time
    store = PgStore(conninfo_from_env(), max_conns=1)
    try:
        ok, detail = store.health()
        if not ok:
            sys.exit(f"cleanup skipped: {detail}")
        n = store.cleanup(int(time.time() * 1000))
        print(f"cleanup: removed {n['sessions']} sessions, {n['events']} events, {n['versions']} extra versions")
    finally:
        store.close()


if __name__ == "__main__":
    main()
