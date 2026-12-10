"""Tests for the app-data schema and the /v1 API (api.py). PostgreSQL only, synthetic accounts.

    sh server/db/dev_db.sh            # once: local database + the export lines below
    export DEDOOM_PG=... DEDOOM_PG_PASSWORD_FILE=... DEDOOM_PG_MIGRATE=... PGPASSFILE=... DEDOOM_DATA_KEY_FILE=...
    python3 server/test_api.py [Class] -v

Every username starts with a random test prefix; only those accounts are deleted afterwards.
Without DEDOOM_PG the whole module is skipped.
"""
import os
import secrets
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
PG = bool(os.environ.get("DEDOOM_PG"))
PREFIX = "zv" + secrets.token_hex(3) + "_"

if PG:
    import psycopg
    from accounts_pg import conninfo_from_env

    APP = conninfo_from_env()
    ADMIN = os.environ["DEDOOM_PG_MIGRATE"]


def sql(query, *args):
    """Runs one statement as the runtime role (dedoom_app); returns all rows (or [] for no result)."""
    with psycopg.connect(APP) as conn:
        cur = conn.execute(query, args or None)
        return cur.fetchall() if cur.description else []


def sql_admin(query, *args):
    """Runs one statement as the migration role, for test setup the runtime role may not do."""
    with psycopg.connect(ADMIN) as conn:
        cur = conn.execute(query, args or None)
        return cur.fetchall() if cur.description else []


def new_account(name):
    return sql("INSERT INTO dedoom.accounts (username, created_at) VALUES (%s, now()) RETURNING id",
               PREFIX + name)[0][0]


def tearDownModule():
    if PG:
        sql_admin("DELETE FROM dedoom.accounts WHERE left(username, %s) = %s", len(PREFIX), PREFIX)


# One minimal row per owned table: (table, extra columns, values). account_id is added.
OWNED_ROWS = [
    ("profiles", "", ()),
    ("settings", ", tz", ("Asia/Kolkata",)),
    ("app_rules", ", package, mode", ("com.example.game", "hard")),
    ("site_rules", ", domain, mode", ("example.com", "soft")),
    ("days", ", day", ("2026-12-01",)),
    ("breaks", ", id, day, rule", ("b1", "2026-12-01", "wake")),
    ("requests", ", id, kind, status", ("r1", "sick", "pending")),
    ("penalty_options", ", id, type, label", ("o1", "app_lock", "Lock a game")),
    ("penalties", ", id, break_id, option, picked_at", ("p1", "b1", '{"type": "app_lock"}', "2026-12-01T10:00Z")),
    ("fitness_months", ", month", ("2026-12",)),
    ("call_overrides", ", at", ("2026-12-01T10:00Z",)),
    ("account_state", "", ()),
    ("events", ", type", ("SICK",)),
]


@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class Schema(unittest.TestCase):
    def insert(self, account_id, table, cols, vals):
        marks = "".join(", %s" for _ in vals)
        sql(f"INSERT INTO dedoom.{table} (account_id{cols}) VALUES (%s{marks})", account_id, *vals)

    def test_app_role_cannot_delete_breaks(self):
        with self.assertRaises(psycopg.errors.InsufficientPrivilege):
            sql("DELETE FROM dedoom.breaks WHERE false")

    def test_unknown_break_status_is_rejected(self):
        a = new_account("status")
        with self.assertRaises(psycopg.errors.CheckViolation):
            sql("INSERT INTO dedoom.breaks (account_id, id, day, rule, status) VALUES (%s, 'b1', '2026-12-01', 'wake', 'gone')", a)

    def test_rev_comes_from_one_sequence(self):
        a = new_account("rev")
        self.insert(a, "breaks", ", id, day, rule", ("b1", "2026-12-01", "wake"))
        self.insert(a, "days", ", day", ("2026-12-01",))
        r1 = sql("SELECT rev FROM dedoom.breaks WHERE account_id = %s", a)[0][0]
        r2 = sql("SELECT rev FROM dedoom.days WHERE account_id = %s", a)[0][0]
        self.assertGreater(r2, r1)

    def test_every_owned_table_cascades_on_account_delete(self):
        a = new_account("cascade")
        for table, cols, vals in OWNED_ROWS:
            self.insert(a, table, cols, vals)
        sql("DELETE FROM dedoom.accounts WHERE id = %s", a)
        for table, _, _ in OWNED_ROWS:
            self.assertEqual(sql(f"SELECT count(*) FROM dedoom.{table} WHERE account_id = %s", a)[0][0], 0, table)

    def test_app_role_cannot_change_who_owns_a_row(self):
        a = new_account("owner")
        self.insert(a, "breaks", ", id, day, rule", ("b1", "2026-12-01", "wake"))
        with self.assertRaises(psycopg.errors.InsufficientPrivilege):
            sql("UPDATE dedoom.breaks SET account_id = account_id WHERE account_id = %s", a)
        with self.assertRaises(psycopg.errors.InsufficientPrivilege):
            sql("UPDATE dedoom.breaks SET day = day WHERE account_id = %s", a)

    def link(self, a, b):
        link = sql("INSERT INTO dedoom.links (started_at) VALUES (now()) RETURNING id")[0][0]
        for x in (a, b):
            sql("INSERT INTO dedoom.link_members (link_id, account_id, active) VALUES (%s, %s, true)", link, x)
        return link

    def test_one_active_link_per_person(self):
        a, b, c = new_account("l1a"), new_account("l1b"), new_account("l1c")
        self.link(a, b)
        with self.assertRaises(psycopg.errors.UniqueViolation):
            self.link(a, c)

    def test_partner_actions_go_with_deleted_account(self):
        a, b = new_account("pa_a"), new_account("pa_b")
        link = self.link(a, b)
        sql("INSERT INTO dedoom.partner_actions (id, link_id, actor_id, target_id, kind, target_record) "
            "VALUES ('x1', %s, %s, %s, 'decision', 'b1')", link, a, b)
        sql("DELETE FROM dedoom.accounts WHERE id = %s", b)
        self.assertEqual(sql("SELECT count(*) FROM dedoom.partner_actions WHERE id = 'x1'")[0][0], 0)

    def test_schema_version_matches(self):
        import accounts_pg
        self.assertEqual(accounts_pg.SCHEMA_VERSION, sql("SELECT max(version) FROM dedoom.schema_migrations")[0][0])

    def test_unknown_action_kind_is_rejected(self):
        a = new_account("pa_kind")
        with self.assertRaises(psycopg.errors.CheckViolation):
            sql("INSERT INTO dedoom.partner_actions (id, actor_id, kind) VALUES ('x2', %s, 'erase')", a)


if __name__ == "__main__":
    unittest.main()
