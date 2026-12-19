"""Tests for the app-data schema and the /v1 API (api.py). PostgreSQL only, synthetic accounts.

    sh server/db/dev_db.sh            # once: local database + the export lines below
    export DEDOOM_PG=... DEDOOM_PG_PASSWORD_FILE=... DEDOOM_PG_MIGRATE=... PGPASSFILE=... DEDOOM_DATA_KEY_FILE=...
    python3 server/test_api.py [Class] -v

Every username starts with a random test prefix; only those accounts are deleted afterwards.
Without DEDOOM_PG the whole module is skipped.
"""
import base64
import os
import queue
import secrets
import sys
import threading
import time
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
    import partner_controls
    from accounts_pg import PgStore, conninfo_from_env
    from crypto_box import Box

    APP = conninfo_from_env()
    ADMIN = os.environ["DEDOOM_PG_MIGRATE"]

client = None  # TestClient for the API, made in setUpModule
controls_client = None  # the same, with the dormant /v1/partner-controls* routes on
accounts = None
EVENTS_BEFORE = 0
TODAY = None  # the server's date in UTC (accounts without settings.tz use UTC), set in setUpModule


def setUpModule():
    global client, controls_client, accounts, EVENTS_BEFORE, TODAY
    if not PG:
        return
    TODAY = sql("SELECT (now() AT TIME ZONE 'UTC')::date::text")[0][0]
    accounts = A.Accounts(PgStore(APP, max_conns=4))
    client = TestClient(api.create_app(accounts, Box.from_env()), headers={"X-Forwarded-For": "10.1.2.3"},
                        raise_server_exceptions=False)
    controls_client = TestClient(api.create_app(accounts, Box.from_env(), partner_controls_routes=True),
                                 headers={"X-Forwarded-For": "10.1.2.5"}, raise_server_exceptions=False)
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


AUTH = {}  # username -> password proof, for calls that need it (delete)


def signup(name):
    """A new account through the API. Returns (username, headers for signed-in calls)."""
    user = PREFIX + name
    AUTH[user] = b64(secrets.token_bytes(32))
    r = client.post("/a/signup", json={"user": user, "auth": AUTH[user],
                                       "rec_auth": b64(secrets.token_bytes(32)),
                                       "wrapped_pw": b64(secrets.token_bytes(60)),
                                       "wrapped_rec": b64(secrets.token_bytes(60))},
                    headers={"X-Forwarded-For": f"10.9.{secrets.randbelow(250)}.{secrets.randbelow(250)}"})
    assert r.status_code == 200, r.text  # own IP: the suite makes more than 120 accounts a minute
    return user, {"Authorization": "Bearer " + r.json()["token"], "X-User": user}


def phone(name):
    """A new account whose session is the enforcing phone. Returns (username, headers)."""
    user, h = signup(name)
    assert client.post("/v1/enforcer", headers=h).status_code == 200
    return user, h


def put(h, what, key=None, base_rev=None, **fields):
    path = f"/v1/{what}" + (f"/{key}" if key is not None else "")
    return client.put(path, headers=h, json=dict(fields, base_rev=base_rev))


def linked(a_name, b_name):
    """Two enforcing phones, linked. Returns (a_user, a_headers, b_user, b_headers)."""
    ua, a = phone(a_name)
    ub, b = phone(b_name)
    code = client.post("/v1/link/invite", headers=a).json()["code"]
    r = client.post("/v1/link/accept", headers=b, json={"code": code})
    assert r.status_code == 200, r.text
    return ua, a, ub, b


def start_link_at(user, when):
    """Moves the user's active link start to [when] (SQL timestamptz text), for window tests."""
    sql_admin("UPDATE dedoom.links SET started_at = %s WHERE id = (SELECT link_id FROM dedoom.link_members "
              "WHERE account_id = %s AND active)", when, account_id(user))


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
    ("private_tasks", ", id, title, day", ("t1", b"sealed", "2026-12-01")),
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



@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class OwnRecords(unittest.TestCase):
    def test_put_then_get_since_rev(self):
        _, h = phone("own1")
        r1 = put(h, "breaks", "b1", day="2026-12-01", rule="wake", detail="late", client_at=1_800_000_000_000)
        self.assertEqual(200, r1.status_code, r1.text)
        row = r1.json()["row"]
        self.assertEqual(("b1", "2026-12-01", "wake", "late", "open", 1_800_000_000_000),
                         (row["id"], row["day"], row["rule"], row["detail"], row["status"], row["client_at"]))
        r2 = put(h, "days", "2026-12-01", study_min=30)
        self.assertEqual(200, r2.status_code, r2.text)
        rows = client.get("/v1/breaks", headers=h, params={"since_rev": 0}).json()["rows"]
        self.assertEqual(["b1"], [r["id"] for r in rows])
        self.assertEqual([], client.get("/v1/breaks", headers=h, params={"since_rev": row["rev"]}).json()["rows"])
        self.assertEqual(30, client.get("/v1/days", headers=h).json()["rows"][0]["study_min"])

    def test_update_needs_the_current_rev(self):
        _, h = phone("own2")
        rev = put(h, "settings", tz="Asia/Kolkata", wake_min=380).json()["row"]["rev"]
        r = put(h, "settings", base_rev=rev, wake_min=390)
        self.assertEqual(200, r.status_code, r.text)
        self.assertEqual(("Asia/Kolkata", 390), (r.json()["row"]["tz"], r.json()["row"]["wake_min"]))
        self.assertGreater(r.json()["row"]["rev"], rev)

    def test_stale_base_rev_is_409_with_current_row(self):
        _, h = phone("own3")
        rev = put(h, "settings", wake_min=380).json()["row"]["rev"]
        put(h, "settings", base_rev=rev, wake_min=390)
        r = put(h, "settings", base_rev=rev, wake_min=400)
        self.assertEqual(409, r.status_code)
        self.assertEqual(390, r.json()["current"]["wake_min"])
        r = put(h, "settings", wake_min=400)  # a "create" for a row that exists
        self.assertEqual(409, r.status_code)

    def test_two_accounts_never_see_each_other(self):
        _, a = phone("iso_a")
        _, b = phone("iso_b")
        put(a, "breaks", "same", day="2026-12-01", rule="wake", detail="A's")
        self.assertEqual([], client.get("/v1/breaks", headers=b).json()["rows"])
        r = put(b, "breaks", "same", day="2026-12-02", rule="study", detail="B's")
        self.assertEqual(200, r.status_code, r.text)
        self.assertEqual("A's", client.get("/v1/breaks", headers=a).json()["rows"][0]["detail"])

    def test_encrypted_columns_unreadable_in_table(self):
        user, h = phone("enc")
        put(h, "breaks", "b1", day="2026-12-01", rule="wake", detail="overslept after party")
        put(h, "profile", display_name="Sam Q", phone="+911234567890")
        raw = sql("SELECT detail FROM dedoom.breaks WHERE account_id = %s", account_id(user))[0][0]
        self.assertIsInstance(raw, bytes)
        self.assertNotIn(b"party", raw)
        prof = sql("SELECT display_name, phone FROM dedoom.profiles WHERE account_id = %s", account_id(user))[0]
        self.assertNotIn(b"Sam", prof[0])
        self.assertNotIn(b"1234567", prof[1])
        self.assertEqual("+911234567890", client.get("/v1/profile", headers=h).json()["rows"][0]["phone"])

    def test_ciphertext_moved_to_another_account_does_not_open(self):
        ua, a = phone("enc_a")
        ub, b = phone("enc_b")
        put(a, "breaks", "b1", day="2026-12-01", rule="wake", detail="secret")
        put(b, "breaks", "b1", day="2026-12-01", rule="wake", detail="other")
        sql_admin("UPDATE dedoom.breaks SET detail = (SELECT detail FROM dedoom.breaks WHERE account_id = %s) "
                  "WHERE account_id = %s", account_id(ua), account_id(ub))
        self.assertEqual(503, client.get("/v1/breaks", headers=b).status_code)

    def test_break_cannot_be_deleted(self):
        _, h = phone("del")
        rev = put(h, "breaks", "b1", day="2026-12-01", rule="wake").json()["row"]["rev"]
        self.assertEqual(403, client.delete("/v1/breaks/b1", headers=h, params={"base_rev": rev}).status_code)

    def test_deletable_kinds_delete_with_current_rev(self):
        _, h = phone("del2")
        rev = put(h, "app-rules", "com.example.game", mode="hard").json()["row"]["rev"]
        self.assertEqual(409, client.delete("/v1/app-rules/com.example.game", headers=h,
                                            params={"base_rev": rev - 1}).status_code)
        self.assertEqual(200, client.delete("/v1/app-rules/com.example.game", headers=h,
                                            params={"base_rev": rev}).status_code)
        self.assertEqual([], client.get("/v1/app-rules", headers=h).json()["rows"])

    def test_non_enforcer_cannot_write_days(self):
        _, h = signup("notenf")
        r = put(h, "days", "2026-12-01", study_min=30)
        self.assertEqual(403, r.status_code)
        self.assertEqual("not_enforcer", r.json()["error"])
        self.assertEqual(200, put(h, "settings", wake_min=380).status_code)

    def test_validation_error_names_the_field(self):
        _, h = phone("val")
        r = put(h, "breaks", "b1", day="2026-13-01", rule="wake")
        self.assertEqual((422, "day"), (r.status_code, r.json()["field"]))
        self.assertEqual(404, put(h, "nothing", "x").status_code)
        self.assertEqual(422, put(h, "breaks", "b1", day="2026-12-01").status_code)  # rule is required

    def test_fixed_fields_cannot_change(self):
        _, h = phone("fixed")
        rev = put(h, "breaks", "b1", day="2026-12-01", rule="wake").json()["row"]["rev"]
        r = put(h, "breaks", "b1", base_rev=rev, day="2026-12-02")
        self.assertEqual(409, r.status_code)
        self.assertEqual("2026-12-01", r.json()["current"]["day"])

    def test_events_are_append_only(self):
        _, h = signup("ev")
        r = client.post("/v1/events", headers=h, json={"type": "SICK", "detail": "fever", "client_at": 1_800_000_000_000})
        self.assertEqual(200, r.status_code, r.text)
        rows = client.get("/v1/events", headers=h).json()["rows"]
        self.assertEqual([("SICK", "fever")], [(e["type"], e["detail"]) for e in rows])
        self.assertEqual(405, put(h, "events", str(rows[0]["id"]), type="X").status_code)

    def test_each_write_adds_an_owner_change(self):
        user, h = phone("chg")
        put(h, "breaks", "b1", day="2026-12-01", rule="wake")
        rows = sql("SELECT tbl, record_key FROM dedoom.changes WHERE audience_id = %s", account_id(user))
        self.assertEqual([("breaks", "b1")], rows)



@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class StatusRules(unittest.TestCase):
    def test_skip_uses_a_pass_atomically(self):
        _, h = phone("skip")
        put(h, "state", skip_passes=1)
        r1 = put(h, "breaks", "b1", day="2026-12-01", rule="wake").json()["row"]["rev"]
        r2 = put(h, "breaks", "b2", day="2026-12-02", rule="wake").json()["row"]["rev"]
        r = put(h, "breaks", "b1", base_rev=r1, status="skipped")
        self.assertEqual(200, r.status_code, r.text)
        self.assertEqual(0, client.get("/v1/state", headers=h).json()["rows"][0]["skip_passes"])
        r = put(h, "breaks", "b2", base_rev=r2, status="skipped")
        self.assertEqual(409, r.status_code)
        self.assertEqual("open", r.json()["current"]["status"])

    def test_skip_shows_up_in_the_feed_for_state(self):
        user, h = phone("skipfeed")
        put(h, "state", skip_passes=1)
        rev = put(h, "breaks", "b1", day="2026-12-01", rule="wake").json()["row"]["rev"]
        put(h, "breaks", "b1", base_rev=rev, status="skipped")
        tbls = [t for (t,) in sql("SELECT tbl FROM dedoom.changes WHERE audience_id = %s ORDER BY seq", account_id(user))]
        self.assertEqual(["account_state", "breaks", "account_state", "breaks"], tbls)  # side effects first

    def test_appeal_removes_unaccepted_penalties_softly(self):
        user, h = phone("appeal")
        rev = put(h, "breaks", "b1", day="2026-12-01", rule="wake").json()["row"]["rev"]
        sql("INSERT INTO dedoom.penalties (account_id, id, break_id, option, picked_at) "
            "VALUES (%s, 'p1', 'b1', '{}', now())", account_id(user))
        r = put(h, "breaks", "b1", base_rev=rev, status="appealed", appeal="alarm broke", appeal_at=1_800_000_000_000)
        self.assertEqual(200, r.status_code, r.text)
        pens = client.get("/v1/penalties", headers=h).json()["rows"]
        self.assertEqual(1, len(pens))
        self.assertIsNotNone(pens[0]["removed_at"])

    def test_second_device_can_appeal_but_not_add_breaks(self):
        user, h = phone("second")
        rev = put(h, "breaks", "b1", day="2026-12-01", rule="wake").json()["row"]["rev"]
        token = Basics.second_session(None, user)
        h2 = {"Authorization": "Bearer " + token, "X-User": user}
        self.assertEqual(403, put(h2, "breaks", "b2", day="2026-12-01", rule="wake").status_code)
        r = put(h2, "breaks", "b1", base_rev=rev, status="appealed", appeal="x", appeal_at=1_800_000_000_000)
        self.assertEqual(200, r.status_code, r.text)

    def test_forbidden_change_returns_409_with_current_row(self):
        _, h = phone("forbid")
        rev = put(h, "breaks", "b1", day="2026-12-01", rule="wake").json()["row"]["rev"]
        r = put(h, "breaks", "b1", base_rev=rev, status="cancelled")
        self.assertEqual(409, r.status_code)
        self.assertEqual(("status", "open"), (r.json()["error"], r.json()["current"]["status"]))

    def test_free_sick_day_cancels_todays_break(self):
        _, h = phone("sick")
        rev = put(h, "breaks", "b1", day=TODAY, rule="wake", detail="No wake check").json()["row"]["rev"]
        self.assertEqual(200, put(h, "requests", "s1", kind="sick", day=TODAY, status="auto").status_code)
        r = put(h, "breaks", "b1", base_rev=rev, status="cancelled", detail="No wake check · sick day")
        self.assertEqual(200, r.status_code, r.text)

    def test_fourth_free_sick_day_in_a_month_is_refused(self):
        _, h = phone("sick4")
        for i in range(3):
            self.assertEqual(200, put(h, "requests", f"s{i}", kind="sick", day=TODAY, status="auto").status_code)
        r = put(h, "requests", "s4", kind="sick", day=TODAY, status="auto")
        self.assertEqual(409, r.status_code)
        self.assertEqual(200, put(h, "requests", "s4", kind="sick", day=TODAY, status="pending").status_code)



@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class Links(unittest.TestCase):
    def test_invite_accept_links_both(self):
        ua, a, ub, b = linked("ln_a", "ln_b")
        ma, mb = client.get("/v1/me", headers=a).json(), client.get("/v1/me", headers=b).json()
        self.assertEqual(ub, ma["link"]["partner"]["username"])
        self.assertEqual(ua, mb["link"]["partner"]["username"])
        self.assertEqual(ma["link"]["id"], mb["link"]["id"])

    def test_invite_is_single_use_and_expires(self):
        _, a = phone("inv_a")
        _, b = phone("inv_b")
        _, c = phone("inv_c")
        code = client.post("/v1/link/invite", headers=a).json()["code"]
        self.assertRegex(code, "^[abcdefghijkmnpqrstuvwxyz23456789]{8}$")
        self.assertEqual(200, client.post("/v1/link/accept", headers=b, json={"code": code.upper()}).status_code)
        self.assertEqual(404, client.post("/v1/link/accept", headers=c, json={"code": code}).status_code)
        _, d = phone("inv_d")
        code = client.post("/v1/link/invite", headers=c).json()["code"]
        sql_admin("UPDATE dedoom.link_invites SET created_at = now() - interval '1 day', "
                  "expires_at = now() - interval '1 hour' WHERE from_account = %s", account_id(PREFIX + "inv_c"))
        self.assertEqual(404, client.post("/v1/link/accept", headers=d, json={"code": code}).status_code)

    def test_cannot_accept_own_code_or_link_twice(self):
        _, a = phone("tw_a")
        code = client.post("/v1/link/invite", headers=a).json()["code"]
        self.assertEqual(409, client.post("/v1/link/accept", headers=a, json={"code": code}).status_code)
        _, x, _, y = linked("tw_x", "tw_y")
        self.assertEqual(409, client.post("/v1/link/invite", headers=x).status_code)
        code = client.post("/v1/link/invite", headers=a).json()["code"]
        self.assertEqual(409, client.post("/v1/link/accept", headers=y, json={"code": code}).status_code)

    def test_partner_read_window_before_during_after(self):
        ua, a, ub, b = linked("win_a", "win_b")
        start_link_at(ua, "2026-12-01 12:00+00")
        put(a, "breaks", "before", day="2026-11-30", rule="wake", detail="old")
        put(a, "breaks", "after", day="2026-12-02", rule="wake", detail="new")
        rows = client.get("/v1/partner/breaks", headers=b).json()["rows"]
        self.assertEqual([("after", "new")], [(r["id"], r["detail"]) for r in rows])
        self.assertEqual(200, client.post("/v1/link/end", headers=a).status_code)
        r = client.get("/v1/partner/breaks", headers=b)
        self.assertEqual((403, "no_link"), (r.status_code, r.json()["error"]))

    def test_window_uses_owner_time_zone(self):
        ua, a, _, b = linked("tz_a", "tz_b")
        put(a, "settings", tz="Asia/Kolkata")
        start_link_at(ua, "2026-12-01 19:30+00")  # 2026-12-02 01:00 in India
        put(a, "breaks", "d1", day="2026-12-01", rule="wake")
        put(a, "breaks", "d2", day="2026-12-02", rule="wake")
        self.assertEqual(["d2"], [r["id"] for r in client.get("/v1/partner/breaks", headers=b).json()["rows"]])

    def test_partner_sees_option_list_made_before_link(self):
        ua, a = phone("opt_a")
        put(a, "penalty-options", "o1", type="app_lock", label="Lock games", number="+91999")
        _, b = phone("opt_b")
        code = client.post("/v1/link/invite", headers=a).json()["code"]
        client.post("/v1/link/accept", headers=b, json={"code": code})
        rows = client.get("/v1/partner/penalty-options", headers=b).json()["rows"]
        self.assertEqual(["o1"], [r["id"] for r in rows])

    def test_partner_cannot_see_events_or_phone(self):
        _, a, _, b = linked("priv_a", "priv_b")
        put(a, "profile", display_name="Sam", phone="+911234")
        client.post("/v1/events", headers=a, json={"type": "SICK", "detail": "fever"})
        self.assertEqual(403, client.get("/v1/partner/events", headers=b).status_code)
        prof = client.get("/v1/partner/profile", headers=b).json()["rows"]
        self.assertEqual("Sam", prof[0]["display_name"])
        self.assertNotIn("phone", prof[0])
        put(a, "settings", tz="Asia/Kolkata", wake_min=380, college_lat="12.97")
        row = client.get("/v1/partner/settings", headers=b).json()["rows"][0]
        self.assertEqual({"tz", "rev", "updated_at", "imported"}, set(row))

    def test_deleting_account_ends_link_and_frees_partner(self):
        ua, a, ub, b = linked("gone_a", "gone_b")
        self.assertEqual(200, client.post("/a/delete", headers=a, json={"auth": AUTH[ua]}).status_code)
        self.assertIsNone(client.get("/v1/me", headers=b).json()["link"])
        _, c = phone("gone_c")
        code = client.post("/v1/link/invite", headers=c).json()["code"]
        self.assertEqual(200, client.post("/v1/link/accept", headers=b, json={"code": code}).status_code)

    def test_me_shows_own_data_and_partner_summary(self):
        ua, a, ub, b = linked("me_a", "me_b")
        put(b, "profile", display_name="Bo")
        put(a, "settings", tz="Asia/Kolkata")
        me = client.get("/v1/me", headers=a).json()
        self.assertEqual((ua, True, "Asia/Kolkata", "Bo"),
                         (me["account"]["username"], me["enforcer"], me["settings"]["tz"],
                          me["link"]["partner"]["display_name"]))
        self.assertTrue(me["has_data"])
        self.assertGreater(me["seq"], 0)
        self.assertFalse(client.get("/v1/me", headers=b).json()["has_data"])



def act(h, kind, **fields):
    """Posts one partner action with a fresh id. Returns the response."""
    body = dict(fields, kind=kind)
    body.setdefault("id", "a" + secrets.token_hex(5))
    return client.post("/v1/partner/actions", headers=h, json=body)


def rows(h, what, owner="me"):
    path = f"/v1/{what}" if owner == "me" else f"/v1/partner/{what}"
    return {r.get("id", r.get("day")): r for r in client.get(path, headers=h).json()["rows"]}


@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class PartnerActions(unittest.TestCase):
    def pair(self, name):
        """A (actor) and B (target), linked 8 days ago (past the practice week)."""
        ua, a, ub, b = linked(name + "_a", name + "_b")
        sql_admin("UPDATE dedoom.links SET started_at = now() - interval '8 days' WHERE id = (SELECT link_id FROM "
                  "dedoom.link_members WHERE account_id = %s AND active)", account_id(ua))
        return a, b, ub

    def appealed_break(self, b, bid="b1"):
        rev = put(b, "breaks", bid, day=TODAY, rule="wake").json()["row"]["rev"]
        r = put(b, "breaks", bid, base_rev=rev, status="appealed", appeal="alarm broke", appeal_at=1_800_000_000_000)
        assert r.status_code == 200, r.text

    def options(self, b):
        for i in (1, 2, 3):
            put(b, "penalty-options", f"o{i}", type="app_lock", label=f"Lock {i}", number=f"+9100{i}")

    def test_approve_appeal_cancels_break(self):
        a, b, _ = self.pair("pa1")
        self.appealed_break(b)
        r = act(a, "decision", target_record="b1", approve=True)
        self.assertEqual(200, r.status_code, r.text)
        self.assertEqual("cancelled", rows(b, "breaks")["b1"]["status"])

    def test_deny_appeal_sets_needed_3(self):
        a, b, _ = self.pair("pa2")
        self.appealed_break(b)
        act(a, "decision", target_record="b1", approve=False)
        brk = rows(b, "breaks")["b1"]
        self.assertEqual(("denied", 3), (brk["status"], brk["needed"]))

    def test_pick_only_from_targets_list_and_at_most_needed(self):
        a, b, ub = self.pair("pa3")
        self.options(b)
        put(b, "breaks", "b1", day=TODAY, rule="wake")  # needed 2
        r = act(a, "pick", target_record="b1", option_ids=["o1", "zz", "o2", "o3"])
        self.assertEqual(200, r.status_code, r.text)
        pens = sorted(rows(b, "penalties").values(), key=lambda p: p["option"]["id"])
        self.assertEqual(["o1", "o2"], [p["option"]["id"] for p in pens])
        self.assertEqual(("Lock 1", "+91001"), (pens[0]["option"]["label"], pens[0]["option_number"]))
        self.assertNotIn("number", pens[0]["option"])
        self.assertEqual("penalized", rows(b, "breaks")["b1"]["status"])
        raw = sql("SELECT option::text, option_number FROM dedoom.penalties WHERE account_id = %s", account_id(ub))
        self.assertFalse(any(b"91001" in bytes(n) or "91001" in o for o, n in raw))

    def test_pick_with_nothing_allowed_is_409(self):
        a, b, _ = self.pair("pa3b")
        put(b, "breaks", "b1", day=TODAY, rule="wake")
        self.assertEqual(409, act(a, "pick", target_record="b1", option_ids=["zz"]).status_code)
        self.assertEqual("open", rows(b, "breaks")["b1"]["status"])

    def test_unlock_denial_break_takes_one_penalty_even_if_repeated(self):
        a, b, _ = self.pair("pa4")
        self.options(b)
        put(b, "requests", "r1", kind="unlock", day=TODAY, minutes=15, instant=True, reason="call")
        self.assertEqual(200, act(a, "decision", target_record="r1", approve=False).status_code)
        brk = rows(b, "breaks")["UNLOCK_r1"]
        self.assertEqual(("denied", 1, "cutoff"), (brk["status"], brk["needed"], brk["rule"]))
        self.assertEqual("denied", rows(b, "requests")["r1"]["status"])
        self.assertEqual(200, act(a, "pick", target_record="UNLOCK_r1", option_ids=["o1", "o1", "o2"]).status_code)
        self.assertEqual(1, len(rows(b, "penalties")))

    def test_unlock_denial_in_practice_week_is_practice(self):
        _, a, _, b = linked("pa4p_a", "pa4p_b")
        put(b, "requests", "r1", kind="unlock", day=TODAY, minutes=15, instant=True)
        act(a, "decision", target_record="r1", approve=False)
        self.assertEqual("practice", rows(b, "breaks")["UNLOCK_r1"]["status"])

    def test_sick_approved_releases_held_breaks(self):
        a, b, _ = self.pair("pa5")
        put(b, "requests", "s1", kind="sick", day=TODAY, status="pending", reason="fever")
        rev = put(b, "breaks", "b1", day=TODAY, rule="wake").json()["row"]["rev"]
        self.assertEqual(200, put(b, "breaks", "b1", base_rev=rev, status="on_hold", hold_for="s1").status_code)
        act(a, "decision", target_record="s1", approve=True)
        brk = rows(b, "breaks")["b1"]
        self.assertEqual(("cancelled", None), (brk["status"], brk["hold_for"]))
        self.assertEqual("approved", rows(b, "requests")["s1"]["status"])

    def test_sick_denied_reopens_held_breaks(self):
        a, b, _ = self.pair("pa5d")
        put(b, "requests", "s1", kind="sick", day=TODAY, status="pending")
        put(b, "breaks", "b1", day=TODAY, rule="wake", status="on_hold", hold_for="s1")
        act(a, "decision", target_record="s1", approve=False)
        self.assertEqual("open", rows(b, "breaks")["b1"]["status"])

    def test_exam_approved_sets_cutoff(self):
        a, b, _ = self.pair("pa6")
        put(b, "requests", "e1", kind="exam", day="2026-12-10")
        act(a, "decision", target_record="e1", approve=True, cutoff_min=60)
        req = rows(b, "requests")["e1"]
        self.assertEqual(("approved", 60), (req["status"], req["cutoff_min"]))
        self.assertIsNotNone(req["decided_at"])

    def test_more_time_for_the_night_extends_unlock_and_extra(self):
        a, b, _ = self.pair("pa7")
        put(b, "requests", "m1", kind="unlock", day=TODAY, minutes=20, more="*night", label="Night")
        act(a, "decision", target_record="m1", approve=True)
        st = client.get("/v1/state", headers=b).json()["rows"][0]
        now = sql("SELECT (extract(epoch from now()) * 1000)::bigint")[0][0]
        self.assertAlmostEqual(now + 20 * 60_000, st["unlock_until"], delta=10_000)
        self.assertAlmostEqual(now + 20 * 60_000, st["extra_until"], delta=10_000)

    def test_grant_extends_from_now_when_expired(self):
        a, b, _ = self.pair("pa8")
        put(b, "state", unlock_until=1_000, extra_until=1_000)
        self.assertEqual(200, act(a, "grant", minutes=30).status_code)
        st = client.get("/v1/state", headers=b).json()["rows"][0]
        now = sql("SELECT (extract(epoch from now()) * 1000)::bigint")[0][0]
        self.assertAlmostEqual(now + 30 * 60_000, st["unlock_until"], delta=10_000)
        self.assertAlmostEqual(now + 30 * 60_000, st["extra_until"], delta=10_000)

    def test_end_early_ends_a_penalty_once(self):
        a, b, _ = self.pair("pa9")
        self.options(b)
        put(b, "breaks", "b1", day=TODAY, rule="wake")
        act(a, "pick", target_record="b1", option_ids=["o1"])
        pid = next(iter(rows(b, "penalties")))
        self.assertEqual(200, act(a, "end_early", target_record=pid).status_code)
        first = rows(b, "penalties")[pid]["ended_early_at"]
        self.assertIsNotNone(first)
        self.assertEqual(409, act(a, "end_early", target_record=pid).status_code)

    def test_flag_creates_open_break_on_partner(self):
        a, b, _ = self.pair("pa10")
        r = act(a, "flag", day=TODAY, rule="study", note="was on games all evening")
        self.assertEqual(200, r.status_code, r.text)
        brk = rows(b, "breaks")["F_" + r.json()["action"]["id"]]
        self.assertEqual(("open", "study", 2), (brk["status"], brk["rule"], brk["needed"]))
        self.assertIn("was on games all evening", brk["detail"])

    def test_actions_need_active_link(self):
        _, a = phone("pa11_a")
        r = act(a, "grant", minutes=10)
        self.assertEqual((403, "no_link"), (r.status_code, r.json()["error"]))

    def test_cannot_act_on_own_records(self):
        a, b, _ = self.pair("pa12")
        self.appealed_break(a, "mine")
        self.assertEqual(404, act(a, "decision", target_record="mine", approve=True).status_code)
        self.assertEqual("appealed", rows(a, "breaks")["mine"]["status"])

    def test_decision_on_non_appealed_break_is_409(self):
        a, b, _ = self.pair("pa13")
        put(b, "breaks", "b1", day=TODAY, rule="wake")
        self.assertEqual(409, act(a, "decision", target_record="b1", approve=True).status_code)
        self.assertEqual("open", rows(b, "breaks")["b1"]["status"])

    def test_repeated_action_id_applies_once(self):
        a, b, _ = self.pair("pa14")
        self.options(b)
        put(b, "breaks", "b1", day=TODAY, rule="wake")
        r1 = act(a, "pick", id="same1", target_record="b1", option_ids=["o1"])
        r2 = act(a, "pick", id="same1", target_record="b1", option_ids=["o1"])
        self.assertEqual((200, 200), (r1.status_code, r2.status_code))
        self.assertEqual(r1.json()["action"], r2.json()["action"])
        self.assertEqual(1, len(rows(b, "penalties")))

    def test_action_id_of_another_actor_is_refused(self):
        a, b, _ = self.pair("pa15")
        _, c, _, d = linked("pa15_c", "pa15_d")
        act(a, "grant", id="taken1", minutes=5)
        self.assertEqual(409, act(c, "grant", id="taken1", minutes=5).status_code)

    def test_actions_are_listed_for_actor_and_target(self):
        a, b, _ = self.pair("pa16")
        act(a, "flag", day=TODAY, rule="study", note="games")
        for h in (a, b):
            acts = client.get("/v1/partner-actions", headers=h).json()["rows"]
            self.assertEqual([("flag", "games")], [(x["kind"], x["note"]) for x in acts])



def changes(h, since=0):
    r = client.get("/v1/changes", headers=h, params={"since": since})
    assert r.status_code == 200, r.text
    return r.json()


def recv(ws, timeout=5):
    """The next WebSocket frame, or AssertionError after [timeout] s (TestClient blocks forever)."""
    q = queue.Queue()

    def run():
        try:
            q.put((True, ws.receive_json()))
        except BaseException as e:  # e.g. WebSocketDisconnect: raise it in the test's thread
            q.put((False, e))

    threading.Thread(target=run, daemon=True).start()
    try:
        ok, value = q.get(timeout=timeout)
    except queue.Empty:
        raise AssertionError("no frame") from None
    if not ok:
        raise value
    return value


def ws_auth(ws, user, h):
    ws.send_json({"type": "auth", "user": user, "token": h["Authorization"][7:]})
    first = recv(ws)
    assert first["type"] == "changes", first
    return first


@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class Feed(unittest.TestCase):
    def test_feed_returns_own_changes_in_order(self):
        _, h = phone("fd1")
        put(h, "settings", tz="UTC")
        put(h, "breaks", "b1", day="2026-12-01", rule="wake", detail="late")
        out = changes(h)
        self.assertEqual([("settings", "me"), ("breaks", "me")], [(i["type"], i["owner"]) for i in out["items"]])
        self.assertEqual("late", out["items"][1]["row"]["detail"])
        self.assertEqual([], changes(h, out["seq"])["items"])
        self.assertFalse(out["more"])

    def test_feed_collapses_repeated_writes_to_one_item(self):
        _, h = phone("fd2")
        rev = put(h, "settings", wake_min=300).json()["row"]["rev"]
        put(h, "settings", base_rev=rev, wake_min=310)
        items = changes(h)["items"]
        self.assertEqual(1, len(items))
        self.assertEqual(310, items[0]["row"]["wake_min"])

    def test_deleted_record_has_no_row(self):
        _, h = phone("fd3")
        rev = put(h, "app-rules", "com.x", mode="hard").json()["row"]["rev"]
        client.delete("/v1/app-rules/com.x", headers=h, params={"base_rev": rev})
        items = changes(h)["items"]
        self.assertEqual([("app-rules", "com.x", None)], [(i["type"], i["key"], i["row"]) for i in items])

    def test_partner_gets_feed_rows_for_visible_types_only(self):
        _, a, _, b = linked("fd4_a", "fd4_b")
        put(a, "breaks", "b1", day="2099-01-01", rule="wake")
        put(a, "app-rules", "com.x", mode="hard")
        client.post("/v1/events", headers=a, json={"type": "SICK"})
        theirs = [(i["type"], i["owner"]) for i in changes(b)["items"] if i["owner"] == "partner"]
        self.assertEqual([("breaks", "partner")], theirs)

    def test_feed_hides_partner_rows_after_link_end(self):
        _, a, _, b = linked("fd5_a", "fd5_b")
        put(a, "breaks", "b1", day="2099-01-01", rule="wake")
        client.post("/v1/link/end", headers=a)
        self.assertEqual([], [i for i in changes(b)["items"] if i["owner"] == "partner"])

    def test_link_start_and_end_reach_both(self):
        _, a, _, b = linked("fd6_a", "fd6_b")
        for h in (a, b):
            self.assertIn("link", [i["type"] for i in changes(h)["items"]])

    def test_partner_action_results_reach_the_target(self):
        _, a, _, b = linked("fd7_a", "fd7_b")
        put(b, "penalty-options", "o1", type="app_lock", label="Lock")
        put(b, "breaks", "b1", day="2099-01-01", rule="wake")
        seq = changes(b)["seq"]
        act(a, "pick", target_record="b1", option_ids=["o1"])
        types = sorted(i["type"] for i in changes(b, seq)["items"])
        self.assertEqual(["breaks", "partner-actions", "penalties"], types)
        self.assertIn("partner-actions", [i["type"] for i in changes(a)["items"]])

    def test_sync_bulk_mixed_results(self):
        _, h = phone("fd8")
        rev = put(h, "settings", wake_min=300).json()["row"]["rev"]
        r = client.post("/v1/sync", headers=h, json={"items": [
            {"op": "put", "type": "breaks", "key": "b1", "row": {"day": "2026-12-01", "rule": "wake"}},
            {"op": "put", "type": "settings", "base_rev": rev - 1, "row": {"wake_min": 310}},
            {"op": "put", "type": "breaks", "key": "b2", "row": {"day": "2026-12-01", "rule": "wake", "status": "cancelled"}},
            {"op": "event", "type": "events", "row": {"type": "SICK", "detail": "fever"}},
            {"op": "put", "type": "breaks", "key": "b3", "row": {"day": "nope", "rule": "wake"}},
        ]})
        self.assertEqual(200, r.status_code, r.text)
        res = r.json()["results"]
        self.assertEqual([True, False, False, True, False], [x["ok"] for x in res])
        self.assertEqual([409, 409, 422], [res[1]["status"], res[2]["status"], res[4]["status"]])
        self.assertEqual(300, res[1]["current"]["wake_min"])
        self.assertEqual({"b1"}, set(rows(h, "breaks")))
        self.assertEqual(1, len(client.get("/v1/events", headers=h).json()["rows"]))

    def test_sync_limits_items(self):
        _, h = phone("fd9")
        r = client.post("/v1/sync", headers=h, json={"items": [{"op": "event", "type": "events", "row": {"type": "X"}}] * 201})
        self.assertEqual(422, r.status_code)

    def test_ws_rejects_without_auth_frame(self):
        from starlette.websockets import WebSocketDisconnect
        with client.websocket_connect("/v1/ws") as ws:
            ws.send_json({"type": "auth", "user": PREFIX + "nobody", "token": "x"})
            with self.assertRaises(WebSocketDisconnect) as e:
                recv(ws)
                recv(ws)
        self.assertEqual(4401, e.exception.code)

    def test_ws_nudge_after_partner_write(self):
        ua, a, _, b = linked("ws1_a", "ws1_b")
        with client.websocket_connect("/v1/ws") as ws:
            first = ws_auth(ws, ua, a)
            put(b, "breaks", "b1", day="2099-01-01", rule="wake")
            nudge = recv(ws)
            self.assertEqual("changes", nudge["type"])
            self.assertGreater(nudge["seq"], first["seq"])
            self.assertEqual({"type": "alert", "kind": "break"}, recv(ws))

    def test_ws_alert_for_a_request(self):
        ua, a, _, b = linked("ws2_a", "ws2_b")
        with client.websocket_connect("/v1/ws") as ws:
            ws_auth(ws, ua, a)
            put(b, "requests", "r1", kind="unlock", day="2099-01-01", minutes=15, instant=True)
            self.assertEqual("changes", recv(ws)["type"])
            self.assertEqual({"type": "alert", "kind": "unlock_asked"}, recv(ws))

    def test_live_frame_updates_state_and_nudges_partner(self):
        ua, a, ub, b = linked("ws3_a", "ws3_b")
        with client.websocket_connect("/v1/ws") as wb, client.websocket_connect("/v1/ws") as wa:
            ws_auth(wb, ub, b)
            ws_auth(wa, ua, a)
            wa.send_json({"type": "live", "live": {"night": True, "studyMin": 25}})
            self.assertEqual("changes", recv(wb)["type"])
        live = client.get("/v1/partner/state", headers=b).json()["rows"][0]["live"]
        self.assertEqual({"night": True, "studyMin": 25}, live)



DAY_MS = 86_400_000


def old_install(paired_at, pair_hash=None, extra_breaks=()):
    """An import body like an existing install would send."""
    return {
        "pair_hash": pair_hash, "paired_at": paired_at,
        "records": {
            "settings": [{"tz": "UTC", "wake_min": 380}],
            "breaks": [{"id": "WAKE_2026-11-01", "day": "2026-11-01", "rule": "wake", "status": "penalized",
                        "detail": "slept through alarm", "client_at": paired_at}] + list(extra_breaks),
            "penalties": [{"id": "p1", "break_id": "WAKE_2026-11-01", "option": {"type": "app_lock", "label": "x"},
                           "picked_at": paired_at, "accepted": True}],
            "days": [{"day": "2026-11-01", "study_min": 40}],
            "call-overrides": [{"at": paired_at}],
        },
        "events": [{"type": "BREAK", "detail": "Wake check: slept through", "client_at": paired_at}],
        "actions": [{"id": "d_b9_1700000000000", "kind": "decision", "target_record": "b9", "approve": True,
                     "client_at": paired_at}],
    }


@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class Import(unittest.TestCase):
    def counts(self, user):
        a = account_id(user)
        return [sql(f"SELECT count(*) FROM dedoom.{t} WHERE {c} = %s", a)[0][0] for t, c in (
            ("breaks", "account_id"), ("penalties", "account_id"), ("days", "account_id"), ("settings", "account_id"),
            ("call_overrides", "account_id"), ("events", "account_id"), ("partner_actions", "actor_id"))]

    def test_import_then_rerun_is_idempotent(self):
        user, h = signup("im1")
        body = old_install(1_790_000_000_000)
        r = client.post("/v1/import", headers=h, json=body)
        self.assertEqual(200, r.status_code, r.text)
        self.assertEqual([1, 1, 1, 1, 1, 1, 1], self.counts(user))
        self.assertEqual(200, client.post("/v1/import", headers=h, json=body).status_code)
        self.assertEqual([1, 1, 1, 1, 1, 1, 1], self.counts(user))
        self.assertTrue(rows(h, "breaks")["WAKE_2026-11-01"]["imported"])

    def test_import_makes_this_session_the_enforcer(self):
        _, h = signup("im2")
        client.post("/v1/import", headers=h, json=old_install(1_790_000_000_000))
        self.assertTrue(client.get("/v1/me", headers=h).json()["enforcer"])

    def test_import_refused_when_server_has_data(self):
        _, h = signup("im3")
        put(h, "settings", tz="UTC")
        r = client.post("/v1/import", headers=h, json=old_install(1_790_000_000_000))
        self.assertEqual((409, "has_data"), (r.status_code, r.json()["error"]))

    def test_imported_rows_skip_status_rules(self):
        _, h = signup("im4")
        client.post("/v1/import", headers=h, json=old_install(1_790_000_000_000))
        self.assertEqual("penalized", rows(h, "breaks")["WAKE_2026-11-01"]["status"])
        self.assertTrue(rows(h, "penalties")["p1"]["accepted"])

    def test_imported_rows_are_still_validated(self):
        _, h = signup("im5")
        body = old_install(1_790_000_000_000, extra_breaks=[{"id": "x", "day": "2026-13-01", "rule": "wake"}])
        r = client.post("/v1/import", headers=h, json=body)
        self.assertEqual((422, "day"), (r.status_code, r.json()["field"]))
        self.assertFalse(client.get("/v1/me", headers=h).json()["has_data"])

    def test_imported_free_text_is_encrypted(self):
        user, h = signup("im6")
        client.post("/v1/import", headers=h, json=old_install(1_790_000_000_000))
        raw = sql("SELECT detail FROM dedoom.breaks WHERE account_id = %s", account_id(user))[0][0]
        self.assertNotIn(b"alarm", raw)
        ev = sql("SELECT detail FROM dedoom.events WHERE account_id = %s", account_id(user))[0][0]
        self.assertNotIn(b"slept", ev)

    def test_two_partners_import_same_hash_get_backdated_link(self):
        pair = secrets.token_hex(32)
        paired_at = 1_793_000_000_000  # 2026-10-26
        ua, a = signup("im7_a")
        ub, b = signup("im7_b")
        before = {"id": "WAKE_2026-10-20", "day": "2026-10-20", "rule": "wake"}
        r = client.post("/v1/import", headers=a, json=old_install(paired_at, pair, extra_breaks=[before]))
        self.assertEqual(False, r.json()["linked"])
        r = client.post("/v1/import", headers=b, json=old_install(paired_at + 5_000, pair))
        self.assertEqual(True, r.json()["linked"])
        link = client.get("/v1/me", headers=b).json()["link"]
        self.assertEqual((ua, paired_at + 5_000), (link["partner"]["username"], link["started_at"]))  # the later
        self.assertEqual({"WAKE_2026-11-01"}, set(rows(b, "breaks", owner="partner")))
        acts = sql("SELECT actor_id, target_id, link_id IS NOT NULL FROM dedoom.partner_actions WHERE actor_id IN (%s, %s)",
                   account_id(ua), account_id(ub))
        self.assertEqual({(account_id(ua), account_id(ub), True), (account_id(ub), account_id(ua), True)},
                         set(acts))

    def test_no_link_when_one_side_is_linked_already(self):
        pair = secrets.token_hex(32)
        _, a = signup("im8_a")
        client.post("/v1/import", headers=a, json=old_install(1_793_000_000_000, pair))
        _, b, _, _ = linked("im8_b", "im8_c")
        r = client.post("/v1/import", headers=b, json=old_install(1_793_000_000_000, pair))
        self.assertEqual((200, False), (r.status_code, r.json()["linked"]))  # data kept, no second link

    def test_import_over_2mb_is_413(self):
        _, h = signup("im9")
        r = client.post("/v1/import", headers=h, content=b"{" + b" " * (2 * 1024 * 1024) + b"}")
        self.assertEqual(413, r.status_code)



@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class ReviewFixes(unittest.TestCase):
    """Findings of the final whole-branch review (2026-12-10), one test each."""

    def pair(self, name):
        return PartnerActions.pair(self, name)

    # C1: a partner action may only touch records inside the link window
    def test_partner_cannot_pick_on_a_break_from_before_the_link(self):
        a, b, _ = self.pair("rf1")
        PartnerActions.options(self, b)
        put(b, "breaks", "WAKE_2026-10-03", day="2026-10-03", rule="wake")
        r = act(a, "pick", target_record="WAKE_2026-10-03", option_ids=["o1"])
        self.assertEqual((404, "unknown_record"), (r.status_code, r.json()["error"]))
        self.assertEqual("open", rows(b, "breaks")["WAKE_2026-10-03"]["status"])
        self.assertEqual({}, rows(b, "penalties"))

    def test_partner_cannot_flag_a_day_outside_the_link(self):
        a, b, _ = self.pair("rf2")
        for day in ("2026-10-03", "2099-01-01"):
            r = act(a, "flag", day=day, rule="study", note="x")
            self.assertEqual((409, "day"), (r.status_code, r.json()["error"]), day)
        self.assertEqual({}, rows(b, "breaks"))

    # I1: an auto re-link starts at the later of the two pairing times, never before either side's
    def test_relink_starts_at_the_later_pairing_time(self):
        pair = secrets.token_hex(32)
        _, a = signup("rf3_a")
        _, b = signup("rf3_b")
        client.post("/v1/import", headers=a, json=old_install(0, pair))  # forged: "paired in 1970"
        r = client.post("/v1/import", headers=b, json=old_install(1_793_000_000_000, pair))
        self.assertTrue(r.json()["linked"])
        self.assertEqual(1_793_000_000_000, client.get("/v1/me", headers=a).json()["link"]["started_at"])

    def test_relink_without_pairing_times_starts_now(self):
        pair = secrets.token_hex(32)
        _, a = signup("rf4_a")
        _, b = signup("rf4_b")
        body = old_install(1_790_000_000_000, pair)
        body["paired_at"] = None
        client.post("/v1/import", headers=a, json=body)
        r = client.post("/v1/import", headers=b, json=body)
        self.assertEqual((200, True), (r.status_code, r.json().get("linked")), r.text)
        now = sql("SELECT (extract(epoch from now()) * 1000)::bigint")[0][0]
        self.assertAlmostEqual(now, client.get("/v1/me", headers=a).json()["link"]["started_at"], delta=60_000)

    # I3: a call override can be sent again, and one bad item never sinks a sync batch
    def test_call_override_can_be_sent_again(self):
        _, h = phone("rf5")
        rev = put(h, "call-overrides", "1790000000000").json()["row"]["rev"]
        r = put(h, "call-overrides", "1790000000000", base_rev=rev)
        self.assertEqual(200, r.status_code, r.text)

    def test_unstorable_text_fails_only_its_own_sync_item(self):
        _, h = phone("rf6")
        import json
        body = json.dumps({"items": [  # ensure_ascii: the lone surrogate travels as the escape \\ud800
            {"op": "put", "type": "breaks", "key": "b1", "row": {"day": "2026-12-01", "rule": "wake", "detail": "a\x00b"}},
            {"op": "put", "type": "breaks", "key": "b2", "row": {"day": "2026-12-01", "rule": "wake", "detail": "\ud800"}},
            {"op": "put", "type": "breaks", "key": "b3", "row": {"day": "2026-12-01", "rule": "wake"}},
        ]})
        r = client.post("/v1/sync", headers=dict(h, **{"Content-Type": "application/json"}), content=body)
        self.assertEqual(200, r.status_code, r.text)
        self.assertEqual([(False, 422), (False, 422), (True, None)],
                         [(x["ok"], x.get("status")) for x in r.json()["results"]])

    # I4: a finished import is not a way back in
    def test_second_import_changes_nothing(self):
        _, h = signup("rf7")
        client.post("/v1/import", headers=h, json=old_install(1_790_000_000_000))
        body = old_install(1_790_000_000_000)
        body["records"]["requests"] = [{"id": "sneak", "kind": "sick", "day": "2026-12-01", "status": "approved"}]
        r = client.post("/v1/import", headers=h, json=body)
        self.assertEqual((200, True), (r.status_code, r.json().get("already_imported")), r.text)
        self.assertNotIn("sneak", rows(h, "requests"))

    # Spec 11: of state, the partner sees streak, guard on and live only
    def test_partner_sees_only_streak_guard_and_live(self):
        _, a, _, b = linked("rf8_a", "rf8_b")
        put(a, "state", streak=4, guard_on=True, skip_passes=2, sos_until=5)
        row = client.get("/v1/partner/state", headers=b).json()["rows"][0]
        self.assertEqual({"streak", "guard_on", "live"}, set(row) - {"rev", "updated_at", "imported"})

    # Spec 9: unexpected errors leave no detail in the log (no traceback escapes the app)
    def test_unexpected_error_is_503_and_does_not_escape(self):
        strict = TestClient(client.app, headers={"X-Forwarded-For": "10.1.2.4"}, raise_server_exceptions=True)
        _, h = phone("rf9")
        real = api.records.read
        api.records.read = lambda *a, **k: (_ for _ in ()).throw(RuntimeError("Failing row contains (secret)"))
        try:
            r = strict.get("/v1/breaks", headers=h)
        finally:
            api.records.read = real
        self.assertEqual(503, r.status_code)

    # I2: per-person feed numbers are handed out in commit order
    def test_feed_rows_for_one_person_commit_in_order(self):
        import feed
        uid = account_id(signup("rf10")[0])
        kind = api.KINDS["days"]
        first = psycopg.connect(APP)
        b1 = feed.Batch(first)
        b1.record(uid, kind, ("2026-12-01",))
        b1.flush()  # transaction stays open
        done = threading.Event()

        def second():
            with psycopg.connect(APP) as c:
                b2 = feed.Batch(c)
                b2.record(uid, kind, ("2026-12-02",))
                b2.flush()
            done.set()

        t = threading.Thread(target=second)
        t.start()
        self.assertFalse(done.wait(0.7), "second writer got a number while the first was still open")
        first.commit()
        first.close()
        t.join(5)
        self.assertTrue(done.is_set())
        keys = [k for (k,) in sql("SELECT record_key FROM dedoom.changes WHERE audience_id = %s ORDER BY seq", uid)]
        self.assertEqual(["2026-12-01", "2026-12-02"], keys)


FCM_TOKEN = "cAbC1:APA91b" + "Q" * 60


def session_of(h):
    """The session id behind signed-in headers [h]."""
    import hashlib
    token = h["Authorization"][7:]
    rows = sql("SELECT id FROM dedoom.sessions WHERE token_hash = %s", hashlib.sha256(token.encode()).digest())
    if rows:
        return rows[0][0]
    # Fall back to the newest session of the account (token hashing is accounts.py's business).
    return sql("SELECT id FROM dedoom.sessions WHERE account_id = %s ORDER BY id DESC LIMIT 1",
               account_id(h["X-User"]))[0][0]


@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class PartnerControls(unittest.TestCase):
    """partner_controls.py: linking is enough, per-area levels, epochs, approvals, unlinking. The routes are
    off by default (DEDOOM_PARTNER_CONTROLS); these tests use an app with them on. Unlinking goes through
    the default app: ending a link still clears partner controls there."""

    def test_routes_are_off_by_default(self):
        _, a, _, b = linked("pc0_a", "pc0_b")
        self.assertEqual(404, client.get("/v1/partner-controls", headers=a).status_code)
        self.assertNotEqual(200, client.get("/v1/partner-controls/permissions", headers=a).status_code)
        self.assertNotEqual(200, client.post("/v1/partner-controls", headers=a, json={}).status_code)
        self.assertNotIn("/v1/partner-controls", client.get("/v1/openapi.json").text)
        self.assertIn("/v1/partner-controls", controls_client.get("/v1/openapi.json").text)

    def perms(self, h):
        r = controls_client.get("/v1/partner-controls/permissions", headers=h)
        self.assertEqual(200, r.status_code, r.text)
        return r.json()

    def level(self, h, area, level):
        r = controls_client.put(f"/v1/partner-controls/permissions/{area}", headers=h, json={"level": level})
        self.assertEqual(200, r.status_code, r.text)
        return r.json()

    def send(self, h, cid, op, epoch, reason="because", **data):
        return controls_client.post("/v1/partner-controls", headers=h,
                           json={"id": cid, "op": op, "epoch": epoch, "reason": reason, "data": data})

    def test_linking_is_enough_either_way(self):
        _, a, _, b = linked("pc1_a", "pc1_b")
        every = {x: {"level": "direct", "epoch": "link"} for x in partner_controls.AREAS}
        self.assertEqual({"mine": every, "theirs": every}, self.perms(a))
        self.assertEqual({"mine": every, "theirs": every}, self.perms(b))
        r = self.send(a, "pc1edit01", "night.plan", "link", ramp=[1380])
        self.assertEqual((200, "sent"), (r.status_code, r.json()["control"]["status"]), r.text)
        r = self.send(b, "pc1edit02", "study.goal", "link", minutes=60)
        self.assertEqual((200, "sent"), (r.status_code, r.json()["control"]["status"]), r.text)
        # Still with a reason, under the access it was made under, and refused once turned off.
        self.assertEqual(422, self.send(a, "pc1edit03", "night.plan", "link", reason="").status_code)
        r = self.send(a, "pc1edit04", "night.plan", "abcd1234", ramp=[1380])
        self.assertEqual((409, "revoked"), (r.status_code, r.json()["error"]))
        self.level(a, "study", "off")
        self.assertNotIn("study", self.perms(b)["theirs"])
        r = self.send(b, "pc1edit05", "study.goal", "link", minutes=60)
        self.assertEqual((403, "no_access"), (r.status_code, r.json()["error"]))

    def test_both_directions_ask_and_direct(self):
        _, a, _, b = linked("pc2_a", "pc2_b")
        # b lets a change Night Lock directly; a lets b ask about study.
        ep_b = self.level(b, "night", "direct")["mine"]["night"]["epoch"]
        ep_a = self.level(a, "study", "ask")["mine"]["study"]["epoch"]
        self.assertEqual(ep_b, self.perms(a)["theirs"]["night"]["epoch"])
        r = self.send(a, "pc2edit01", "night.plan", ep_b, ramp=[1380, 1350])
        self.assertEqual((200, "sent"), (r.status_code, r.json()["control"]["status"]), r.text)
        r = self.send(b, "pc2edit02", "study.goal", ep_a, minutes=90)
        self.assertEqual((200, "wait"), (r.status_code, r.json()["control"]["status"]), r.text)
        # Each area is separate: Night Lock access doesn't allow alarms once b turned alarms off.
        self.level(b, "alarms", "off")
        r = self.send(a, "pc2edit03", "alarm.put", "link")
        self.assertEqual(403, r.status_code)
        # Only the owner answers; the reason and data come back decrypted.
        self.assertEqual(404, controls_client.post("/v1/partner-controls/pc2edit02/answer", headers=b, json={"status": "ok"}).status_code)
        r = controls_client.post("/v1/partner-controls/pc2edit02/answer", headers=a, json={"status": "ok", "applies": "From tomorrow"})
        self.assertEqual((200, "ok"), (r.status_code, r.json()["control"]["status"]), r.text)
        rows = {x["id"]: x for x in controls_client.get("/v1/partner-controls", headers=b).json()["rows"]}
        self.assertEqual(("because", {"minutes": 90}, "From tomorrow"),
                         (rows["pc2edit02"]["reason"], rows["pc2edit02"]["data"], rows["pc2edit02"]["applies"]))
        # A retried send returns the stored change.
        r = self.send(a, "pc2edit01", "night.plan", ep_b, ramp=[1380, 1350])
        self.assertEqual((200, "sent"), (r.status_code, r.json()["control"]["status"]))

    def test_reason_required(self):
        _, a, _, b = linked("pc3_a", "pc3_b")
        ep = self.level(b, "unlock", "ask")["mine"]["unlock"]["epoch"]
        self.assertEqual(422, self.send(a, "pc3edit01", "unlock.grant", ep, reason="  ", minutes=30).status_code)
        self.assertEqual(422, self.send(a, "pc3edit02", "nope.op", ep).status_code)

    def test_revoke_refuses_waiting_and_queued_changes(self):
        _, a, _, b = linked("pc4_a", "pc4_b")
        ep = self.level(b, "workout", "ask")["mine"]["workout"]["epoch"]
        self.assertEqual(200, self.send(a, "pc4edit01", "workout.days", ep).status_code)
        # Ask -> Direct keeps the epoch.
        self.assertEqual(ep, self.level(b, "workout", "direct")["mine"]["workout"]["epoch"])
        self.level(b, "workout", "off")
        rows = {x["id"]: x for x in controls_client.get("/v1/partner-controls", headers=a).json()["rows"]}
        self.assertEqual(("rej", "revoked"), (rows["pc4edit01"]["status"], rows["pc4edit01"]["why"]))
        # Turned on again: a new epoch, so a change queued under the old access is refused.
        ep2 = self.level(b, "workout", "ask")["mine"]["workout"]["epoch"]
        self.assertNotEqual(ep, ep2)
        r = self.send(a, "pc4edit02", "workout.days", ep)
        self.assertEqual((409, "revoked"), (r.status_code, r.json()["error"]))
        self.assertEqual(200, self.send(a, "pc4edit03", "workout.days", ep2).status_code)

    def test_approval_rechecks_access(self):
        _, a, _, b = linked("pc5_a", "pc5_b")
        ep = self.level(b, "exceptions", "ask")["mine"]["exceptions"]["epoch"]
        self.assertEqual(200, self.send(a, "pc5edit01", "exc.out", ep, kind="sick").status_code)
        # Turned off and on again before approving: the old change can't be applied.
        self.level(b, "exceptions", "off")
        self.level(b, "exceptions", "ask")
        r = controls_client.post("/v1/partner-controls/pc5edit01/answer", headers=b, json={"status": "ok"})
        self.assertEqual(409, r.status_code)
        # Declining an open one is always possible.
        ep2 = self.perms(b)["mine"]["exceptions"]["epoch"]
        self.assertEqual(200, self.send(a, "pc5edit02", "exc.out", ep2, kind="out").status_code)
        r = controls_client.post("/v1/partner-controls/pc5edit02/answer", headers=b, json={"status": "no"})
        self.assertEqual((200, "no"), (r.status_code, r.json()["control"]["status"]))
        r = controls_client.post("/v1/partner-controls/pc5edit02/answer", headers=b, json={"status": "ok"})
        self.assertEqual(409, r.status_code)

    def test_unlink_forgets_permissions_and_refuses_open_changes(self):
        _, a, _, b = linked("pc6_a", "pc6_b")
        ep = self.level(b, "alarms", "ask")["mine"]["alarms"]["epoch"]
        self.assertEqual(200, self.send(a, "pc6edit01", "alarm.put", ep).status_code)
        self.assertEqual(200, client.post("/v1/link/end", headers=a).status_code)
        rows = {x["id"]: x for x in controls_client.get("/v1/partner-controls", headers=a).json()["rows"]}
        self.assertEqual(("rej", "unlinked"), (rows["pc6edit01"]["status"], rows["pc6edit01"]["why"]))
        self.assertEqual(0, sql("SELECT count(*) FROM dedoom.partner_permissions WHERE owner_id = %s",
                                account_id(PREFIX + "pc6_b"))[0][0])
        r = self.send(a, "pc6edit02", "alarm.put", ep)
        self.assertEqual((403, "no_link"), (r.status_code, r.json()["error"]))


@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class PushTokens(unittest.TestCase):
    def tokens(self, user):
        return sql("SELECT session_id, token FROM dedoom.push_tokens WHERE account_id = %s", account_id(user))

    def test_register_replace_and_remove(self):
        user, h = signup("pt1")
        tok = FCM_TOKEN + "a"
        self.assertEqual(client.put("/v1/push-token", headers=h, json={"token": tok}).status_code, 200)
        self.assertEqual(self.tokens(user), [(session_of(h), tok)])
        self.assertEqual(client.put("/v1/push-token", headers=h, json={"token": tok + "b"}).status_code, 200)
        self.assertEqual(self.tokens(user), [(session_of(h), tok + "b")])
        self.assertEqual(client.delete("/v1/push-token", headers=h).status_code, 200)
        self.assertEqual(self.tokens(user), [])

    def test_token_moves_to_the_newest_session_never_two_owners(self):
        ua, a = signup("pt2a")
        ub, b = signup("pt2b")
        tok = FCM_TOKEN + "c"
        client.put("/v1/push-token", headers=a, json={"token": tok})
        client.put("/v1/push-token", headers=b, json={"token": tok})  # the same phone, now signed in as b
        self.assertEqual(self.tokens(ua), [])
        self.assertEqual([t for _, t in self.tokens(ub)], [tok])

    def test_bad_tokens_and_no_session(self):
        _, h = signup("pt3")
        for bad in (None, 5, "", "short", "has space" + "x" * 30, "x" * 4097, "<script>" + "x" * 30, FCM_TOKEN + "\n"):
            r = client.put("/v1/push-token", headers=h, json={"token": bad})
            self.assertEqual(r.status_code, 422, repr(bad))
        self.assertEqual(client.put("/v1/push-token", json={"token": FCM_TOKEN}).status_code, 401)

    def test_not_a_record_kind(self):
        _, h = signup("pt4")
        self.assertEqual(client.get("/v1/push-token", headers=h).status_code, 404)

    def test_tokens_go_with_the_account(self):
        user, h = signup("pt5")
        client.put("/v1/push-token", headers=h, json={"token": FCM_TOKEN + "d"})
        uid = account_id(user)
        sql_admin("DELETE FROM dedoom.accounts WHERE id = %s", uid)
        self.assertEqual(sql("SELECT count(*) FROM dedoom.push_tokens WHERE account_id = %s", uid)[0][0], 0)


@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class PrivateTasks(unittest.TestCase):
    def test_owner_round_trip_encrypted_and_deletable(self):
        user, h = signup("tk1")
        r = put(h, "private-tasks", "t1", title="Pack college bag", note="charger too", day="2026-12-12")
        self.assertEqual(r.status_code, 200, r.text)
        row = r.json()["row"]
        self.assertEqual((row["title"], row["note"], row["done"]), ("Pack college bag", "charger too", False))
        raw = sql("SELECT title, note FROM dedoom.private_tasks WHERE account_id = %s", account_id(user))[0]
        self.assertNotIn(b"college", bytes(raw[0]))
        self.assertNotIn(b"charger", bytes(raw[1]))
        r = put(h, "private-tasks", "t1", base_rev=row["rev"], done=True, done_at=1_800_000_000_000)
        self.assertEqual(r.json()["row"]["done"], True)
        rev = r.json()["row"]["rev"]
        self.assertEqual(client.delete(f"/v1/private-tasks/t1?base_rev={rev}", headers=h).status_code, 200)
        self.assertEqual(client.get("/v1/private-tasks", headers=h).json()["rows"], [])

    def test_title_and_day_are_required_and_limited(self):
        _, h = signup("tk2")
        self.assertEqual(put(h, "private-tasks", "t1", day="2026-12-12").status_code, 422)
        self.assertEqual(put(h, "private-tasks", "t1", title="", day="2026-12-12").json()["field"], "title")
        self.assertEqual(put(h, "private-tasks", "t1", title="x").status_code, 422)
        self.assertEqual(put(h, "private-tasks", "t1", title="x" * 101, day="2026-12-12").json()["field"], "title")
        self.assertEqual(put(h, "private-tasks", "t1", title="x", note="n" * 501, day="2026-12-12").json()["field"],
                         "note")
        r = put(h, "private-tasks", "t1", title="ok", day="2026-12-12")
        bad = put(h, "private-tasks", "t1", base_rev=r.json()["row"]["rev"], title="")
        self.assertEqual(bad.status_code, 422)
        # Through /v1/sync too: a bad item fails alone.
        r = client.post("/v1/sync", headers=h, json={"items": [
            {"op": "put", "type": "private-tasks", "key": "t2", "row": {"title": "", "day": "2026-12-12"}},
            {"op": "put", "type": "private-tasks", "key": "t3", "row": {"title": "fine", "day": "2026-12-12"}}]})
        self.assertEqual([x["ok"] for x in r.json()["results"]], [False, True])

    def test_partner_never_sees_tasks(self):
        ua, a, ub, b = linked("tk3a", "tk3b")
        put(a, "private-tasks", "t1", title="secret", day="2026-12-12")
        self.assertEqual(client.get("/v1/partner/private-tasks", headers=b).status_code, 403)
        seq = 0
        items = client.get(f"/v1/changes?since={seq}", headers=b).json()["items"]
        self.assertFalse([i for i in items if i["type"] == "private-tasks"])
        own = client.get("/v1/changes?since=0", headers=a).json()["items"]
        self.assertTrue([i for i in own if i["type"] == "private-tasks" and i["owner"] == "me"])

    def test_a_second_phone_of_the_account_may_edit_tasks(self):
        user, h = phone("tk4")
        r = client.post("/a/login", json={"user": user, "auth": AUTH[user]})
        self.assertEqual(r.status_code, 200, r.text)
        second = {"Authorization": "Bearer " + r.json()["token"], "X-User": user}
        self.assertEqual(put(second, "private-tasks", "t1", title="from tablet", day="2026-12-12").status_code, 200)


@unittest.skipUnless(PG, "needs DEDOOM_PG (see server/db/dev_db.sh)")
class PushService(unittest.TestCase):
    """The API's NOTIFY payloads and push.deliver against the database, with a fake Firebase."""

    def listen(self):
        conn = psycopg.connect(APP, autocommit=True)
        conn.execute("LISTEN dedoom_push")
        return conn

    def payloads(self, conn, wait=0.5):
        import push
        out = []
        for n in conn.notifies(timeout=wait):
            p = push.parse(n.payload)
            if p is not None:
                out.append(p)
        return out

    def test_own_write_notifies_own_account_with_origin(self):
        user, h = phone("ps1")
        conn = self.listen()
        try:
            put(h, "settings", tz="Asia/Kolkata")
            got = [p for p in self.payloads(conn) if p[0] == account_id(user)]
            self.assertEqual(len(got), 1)
            account, seq, alerts, origin = got[0]
            self.assertEqual((alerts, origin), ([], session_of(h)))
            self.assertEqual(seq, client.get("/v1/changes?since=0", headers=h).json()["seq"])
        finally:
            conn.close()

    def test_serve_loop_end_to_end(self):
        """push.serve as the service runs it: a partner's request reaches the other phone at once."""
        import fcm
        import push
        ua, a, ub, b = linked("ps5a", "ps5b")
        client.put("/v1/push-token", headers=b, json={"token": FCM_TOKEN + "e2e"})
        got, stop = queue.Queue(), threading.Event()

        class FakeSender:
            def send(self, token, data, high):
                got.put((token, data, high))
                return fcm.OK

        t = threading.Thread(target=push.serve, args=(APP, FakeSender()), kwargs={"stop": stop.is_set, "idle": 0.5}, daemon=True)
        t.start()
        try:
            time.sleep(1.0)  # LISTEN is in place
            put(a, "requests", "r1", kind="sick", reason="fever", day=TODAY)
            token, data, high = got.get(timeout=10)
            self.assertEqual((token, data["t"], data["alerts"], high), (FCM_TOKEN + "e2e", "changes", "sick_asked", True))
        finally:
            stop.set()
            t.join(40)

    def test_request_alerts_the_partner(self):
        ua, a, ub, b = linked("ps2a", "ps2b")
        conn = self.listen()
        try:
            r = put(a, "requests", "r1", kind="unlock", reason="family emergency", instant=True)
            self.assertEqual(r.status_code, 200, r.text)
            got = {p[0]: p for p in self.payloads(conn)}
            self.assertEqual(got[account_id(ub)][2], ["unlock_asked"])
            self.assertEqual(got[account_id(ua)][2], [])
        finally:
            conn.close()

    def test_failed_write_notifies_nobody(self):
        user, h = phone("ps3")
        conn = self.listen()
        try:
            self.assertEqual(put(h, "breaks", "b1", day="not a day", rule="wake").status_code, 422)
            self.assertEqual([p for p in self.payloads(conn) if p[0] == account_id(user)], [])
        finally:
            conn.close()

    def test_deliver_reaches_live_sessions_skips_origin_and_forgets_gone(self):
        import fcm
        import push
        user, h1 = signup("ps4")
        logins = [client.post("/a/login", json={"user": user, "auth": AUTH[user]}).json()["token"] for _ in range(3)]
        h2, h3, h4 = ({"Authorization": "Bearer " + t, "X-User": user} for t in logins)
        for i, h in enumerate((h1, h2, h3, h4)):
            client.put("/v1/push-token", headers=h, json={"token": FCM_TOKEN + f"s{i}"})
        sql_admin("UPDATE dedoom.sessions SET revoked_at = now() WHERE id = %s", session_of(h3))  # signed out
        answers = {FCM_TOKEN + "s1": fcm.OK, FCM_TOKEN + "s3": fcm.GONE}
        sent = []

        class FakeSender:
            def send(self, token, data, high):
                sent.append((token, data, high))
                return answers[token]

        with psycopg.connect(APP, autocommit=True) as db:
            out = push.deliver(db, FakeSender(), push.Push(account_id(user), 9, ["break"], session_of(h1)))
        self.assertEqual(out, (1, 1, False))
        self.assertEqual(sorted(t for t, _, _ in sent), [FCM_TOKEN + "s1", FCM_TOKEN + "s3"])  # not origin, not revoked
        self.assertTrue(all(high and d == {"t": "changes", "seq": 9, "alerts": "break"} for _, d, high in sent))
        left = sorted(t for (t,) in sql("SELECT token FROM dedoom.push_tokens WHERE account_id = %s", account_id(user)))
        self.assertEqual(left, [FCM_TOKEN + "s0", FCM_TOKEN + "s1", FCM_TOKEN + "s2"])


try:
    import api as api_nodb  # fastapi and psycopg must be installed; no database is used
    from accounts import Accounts as _Accounts, MemoryStore as _MemoryStore
except ImportError:
    api_nodb = None


@unittest.skipIf(api_nodb is None, "needs fastapi and psycopg installed")
class PartnerControlsFlag(unittest.TestCase):
    """The dormant partner-controls routes exist only with DEDOOM_PARTNER_CONTROLS=1. No database needed."""

    def paths(self, **kw):
        guard = api_nodb.create_app(_Accounts(_MemoryStore()), None, **kw)
        return [p for p in guard.app.openapi()["paths"] if "partner-controls" in p]

    def test_off_unless_the_flag_is_set(self):
        old = os.environ.pop("DEDOOM_PARTNER_CONTROLS", None)
        try:
            self.assertEqual([], self.paths())
            os.environ["DEDOOM_PARTNER_CONTROLS"] = "0"
            self.assertEqual([], self.paths())
            os.environ["DEDOOM_PARTNER_CONTROLS"] = "1"
            self.assertEqual(4, len(self.paths()))
            self.assertEqual([], self.paths(partner_controls_routes=False))
        finally:
            os.environ.pop("DEDOOM_PARTNER_CONTROLS", None)
            if old is not None:
                os.environ["DEDOOM_PARTNER_CONTROLS"] = old


if __name__ == "__main__":
    unittest.main()
