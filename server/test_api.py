"""Tests for the app-data schema and the /v1 API (api.py). PostgreSQL only, synthetic accounts.

    sh server/db/dev_db.sh            # once: local database + the export lines below
    export DEDOOM_PG=... DEDOOM_PG_PASSWORD_FILE=... DEDOOM_PG_MIGRATE=... PGPASSFILE=... DEDOOM_DATA_KEY_FILE=...
    python3 server/test_api.py [Class] -v

Every username starts with a random test prefix; only those accounts are deleted afterwards.
Without DEDOOM_PG the whole module is skipped.
"""
import base64
import os
import secrets
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
PG = bool(os.environ.get("DEDOOM_PG"))
PREFIX = "zv" + secrets.token_hex(3) + "_"

if PG:
    os.environ.setdefault("DEDOOM_TEST_SIGNUP_MAX", "100000")  # tests sign up many accounts from one address
    import psycopg
    from fastapi.testclient import TestClient

    import accounts as A
    import api
    from accounts_pg import PgStore, conninfo_from_env
    from crypto_box import Box

    APP = conninfo_from_env()
    ADMIN = os.environ["DEDOOM_PG_MIGRATE"]

client = None  # TestClient for the API, made in setUpModule
accounts = None
EVENTS_BEFORE = 0


def setUpModule():
    global client, accounts, EVENTS_BEFORE
    if not PG:
        return
    accounts = A.Accounts(PgStore(APP, max_conns=4))
    client = TestClient(api.create_app(accounts, Box.from_env()), headers={"X-Forwarded-For": "10.1.2.3"},
                        raise_server_exceptions=False)
    EVENTS_BEFORE = sql("SELECT coalesce(max(id), 0) FROM dedoom.auth_events")[0][0]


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
        sql_admin("DELETE FROM dedoom.auth_events WHERE id > %s AND account_id IS NULL", EVENTS_BEFORE)
        accounts.store.close()


def b64(b):
    return base64.urlsafe_b64encode(b).decode().rstrip("=")


def signup(name):
    """A new account through the API. Returns (username, headers for signed-in calls)."""
    user = PREFIX + name
    r = client.post("/a/signup", json={"user": user, "auth": b64(secrets.token_bytes(32)),
                                       "rec_auth": b64(secrets.token_bytes(32)),
                                       "wrapped_pw": b64(secrets.token_bytes(60)),
                                       "wrapped_rec": b64(secrets.token_bytes(60))})
    assert r.status_code == 200, r.text
    return user, {"Authorization": "Bearer " + r.json()["token"], "X-User": user}


def account_id(user):
    return sql("SELECT id FROM dedoom.accounts WHERE username = %s", user)[0][0]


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



@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class Basics(unittest.TestCase):
    def test_signup_login_over_a_routes(self):
        user = PREFIX + "basic"
        auth = b64(secrets.token_bytes(32))
        r = client.post("/a/signup", json={"user": user, "auth": auth, "rec_auth": b64(secrets.token_bytes(32)),
                                           "wrapped_pw": b64(secrets.token_bytes(60)),
                                           "wrapped_rec": b64(secrets.token_bytes(60))})
        self.assertEqual(200, r.status_code, r.text)
        r = client.post("/a/login", json={"user": user, "auth": auth})
        self.assertEqual(200, r.status_code)
        token = r.json()["token"]
        h = {"Authorization": "Bearer " + token, "X-User": user}
        self.assertEqual(200, client.get("/a/sessions", headers=h).status_code)
        self.assertEqual(401, client.post("/a/login", json={"user": user, "auth": b64(secrets.token_bytes(32))}).status_code)
        self.assertEqual("no-store", client.get("/a/sessions", headers=h).headers["cache-control"])

    def test_health(self):
        r = client.get("/a/health")
        self.assertEqual((200, {"ok": True, "store": "postgres"}), (r.status_code, r.json()))

    def test_unknown_route_is_404(self):
        self.assertEqual(404, client.post("/a/nothing", json={}).status_code)

    def test_v1_without_session_is_401(self):
        self.assertEqual(401, client.post("/v1/enforcer").status_code)
        _, h = signup("nosess")
        self.assertEqual(401, client.post("/v1/enforcer", headers=dict(h, Authorization="Bearer nope")).status_code)

    def test_body_over_64k_is_413(self):
        _, h = signup("big")
        r = client.post("/v1/enforcer", headers=h, content=b"{" + b" " * (64 * 1024) + b"}")
        self.assertEqual(413, r.status_code)

    def test_121st_write_in_a_minute_is_429(self):
        _, h = signup("rate")
        codes = [client.post("/v1/enforcer", headers=h).status_code for _ in range(121)]
        self.assertEqual([200] * 120, codes[:120])
        self.assertEqual(429, codes[120])

    def test_enforcer_moves_to_newest_claim(self):
        user, h1 = signup("enf")
        self.assertEqual(200, client.post("/v1/enforcer", headers=h1).status_code)
        s1 = sql("SELECT enforcer_session FROM dedoom.accounts WHERE username = %s", user)[0][0]
        self.assertIsNotNone(s1)
        # A second session of the same account takes the role over.
        accounts_id = account_id(user)
        token2 = self.second_session(user)
        h1b = {"Authorization": "Bearer " + token2, "X-User": user}
        self.assertEqual(200, client.post("/v1/enforcer", headers=h1b).status_code)
        s2 = sql("SELECT enforcer_session FROM dedoom.accounts WHERE id = %s", accounts_id)[0][0]
        self.assertNotEqual(s1, s2)
        newest = sql("SELECT max(id) FROM dedoom.sessions WHERE account_id = %s", accounts_id)[0][0]
        self.assertEqual(newest, s2)

    def second_session(self, user):
        """Another signed-in device for [user] (the test knows no password, so a session is added directly)."""
        token = secrets.token_urlsafe(32)
        sql("INSERT INTO dedoom.sessions (account_id, token_hash, kind, created_at, expires_at, last_used_at) "
            "VALUES (%s, %s, 'password', now(), now() + interval '1 day', now())",
            account_id(user), A.token_hash(token))
        return token


if __name__ == "__main__":
    unittest.main()
