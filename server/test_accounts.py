"""Tests for accounts.py, accounts_pg.py and the /a/ routes (account_routes.py, as api.py and
test_server.py serve them). Synthetic accounts only.

    python server/test_accounts.py                         # in-memory store
    DEDOOM_TEST_STORE=postgres DEDOOM_PG=... \
      DEDOOM_PG_PASSWORD_FILE=... python3 test_accounts.py # the real database, as the runtime role

Against PostgreSQL every username starts with a random test prefix, and only accounts with that
prefix are deleted afterwards. The HTTP tests need fastapi (and httpx for its test client).
"""
import base64
import http.client
import json
import os
import secrets
import subprocess
import sys
import threading
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
STORE = os.environ.get("DEDOOM_TEST_STORE", "memory")
PREFIX = "zt" + secrets.token_hex(3) + "_"  # e.g. zt1a2b3c_ (9 chars; names stay <= 32)
import accounts as A  # noqa: E402

try:
    from fastapi.testclient import TestClient

    import account_routes
except ImportError:  # the HTTP tests are skipped
    TestClient = account_routes = None

PG = STORE == "postgres"
if STORE not in ("memory", "postgres"):
    raise SystemExit(f"unknown DEDOOM_TEST_STORE={STORE!r}")
PG_STORE = None
# Events the tests make that end up linked to no account (unknown names, deleted accounts) are
# removed by id range at the end; nothing else uses the database while tests run.
EVENTS_BEFORE = 0
if PG:
    from accounts_pg import store_from_env

    PG_STORE = store_from_env()
    with PG_STORE.pool.connection() as _c:
        EVENTS_BEFORE = _c.execute("SELECT coalesce(max(id), 0) FROM dedoom.auth_events").fetchone()[0]


def U(name):
    return PREFIX + name


def b64(b):
    return base64.urlsafe_b64encode(b).decode().rstrip("=")


def proof():
    return b64(secrets.token_bytes(32))


def wrapped():
    return b64(secrets.token_bytes(60))


def new_store():
    return PG_STORE if PG else A.MemoryStore()


def tearDownModule():
    if PG:
        PG_STORE.purge_prefix(PREFIX)
        with PG_STORE.pool.connection() as conn:
            unlinked = conn.execute("DELETE FROM dedoom.auth_events WHERE id > %s AND account_id IS NULL",
                                    (EVENTS_BEFORE,)).rowcount
            n = conn.execute("SELECT count(*) FROM dedoom.accounts WHERE left(username, %s) = %s",
                             (len(PREFIX), PREFIX)).fetchone()[0]
        print(f"\ncleanup: test prefix {PREFIX} -> {n} accounts left; {unlinked} unlinked test events removed",
              file=sys.stderr)


class Clock:
    def __init__(self):
        self.t = 1_800_000_000.0

    def __call__(self):
        return self.t


class AccountsUnit(unittest.TestCase):
    def setUp(self):
        self.clock = Clock()
        self.store = new_store()
        self.a = A.Accounts(self.store, clock=self.clock)
        self.auth, self.rec = proof(), proof()
        code, out = self.a.signup("1.1.1.1", {"user": U("sam_test"), "auth": self.auth, "rec_auth": self.rec,
                                              "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
        self.assertEqual(200, code)
        self.token = out["token"]

    def tearDown(self):
        self.store.purge_prefix(PREFIX)

    def test_signup_rules(self):
        ok = {"auth": proof(), "rec_auth": proof(), "wrapped_pw": wrapped(), "wrapped_rec": wrapped()}
        self.assertEqual(409, self.a.signup("2.2.2.2", dict(ok, user=U("sam_test")))[0])
        for bad in ["", "ab", "Sam", "a" * 33, "-sam", "sam test", "säm", None, 5]:
            self.assertEqual(400, self.a.signup("2.2.2.2", dict(ok, user=bad))[0], bad)
        self.assertEqual(400, self.a.signup("2.2.2.2", dict(ok, user=U("ok_name"), auth="short"))[0])
        self.assertEqual(400, self.a.signup("2.2.2.2", dict(ok, user=U("ok_name"), auth=b64(b"x" * 31)))[0])

    def patch(self, **values):
        """Sets module constants of accounts.py for this test only."""
        for k, v in values.items():
            self.addCleanup(setattr, A, k, getattr(A, k))
            setattr(A, k, v)

    def new_user(self, name, ip):
        return self.a.signup(ip, {"user": U(name), "auth": proof(), "rec_auth": proof(),
                                  "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})[0]

    @unittest.skipIf("DEDOOM_TEST_SIGNUP_MAX" in os.environ, "the limits are raised for tests")
    def test_signup_limits_suit_shared_mobile_addresses(self):
        self.assertEqual((30, 300), (A.SIGNUP_MAX, A.SIGNUP_GLOBAL_MAX))

    def test_signup_is_rate_limited_per_address(self):
        self.patch(SIGNUP_MAX=5)
        codes = [self.new_user(f"user_{i}", "3.3.3.3") for i in range(7)]
        self.assertEqual([200] * 5 + [429, 429], codes)
        self.assertEqual(200, self.new_user("user_other", "3.3.3.4"))  # another address
        self.clock.t += A.SIGNUP_WINDOW_S + 1
        self.assertEqual(200, self.new_user("user_late", "3.3.3.3"))

    def test_signup_ipv6_counts_per_64(self):
        self.patch(SIGNUP_MAX=2)
        codes = [self.new_user(f"six_{i}", f"2001:db8:5:6::{i + 1}") for i in range(3)]
        self.assertEqual([200, 200, 429], codes)  # a new address in the same /64 doesn't help
        self.assertEqual(200, self.new_user("six_other", "2001:db8:5:7::1"))

    def test_signup_has_a_global_cap(self):
        self.patch(SIGNUP_GLOBAL_MAX=4)  # setUp made one
        codes = [self.new_user(f"glob_{i}", f"11.0.{i}.1") for i in range(4)]
        self.assertEqual([200, 200, 200, 429], codes)  # many addresses, one flood
        self.clock.t += A.SIGNUP_WINDOW_S + 1
        self.assertEqual(200, self.new_user("glob_late", "11.0.9.1"))

    def test_login_right_and_wrong_look_the_same_for_unknown_names(self):
        code, out = self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": self.auth})
        self.assertEqual(200, code)
        self.assertIn("wrapped", out)
        self.assertIsNone(out["backup"])
        self.assertEqual(A.Accounts.WRONG, self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": proof()}))
        self.assertEqual(A.Accounts.WRONG, self.a.login("1.1.1.1", {"user": U("nobody_here"), "auth": proof()}))

    def test_wrong_tries_lock_the_account_with_growing_waits(self):
        for _ in range(A.FREE_FAILS):
            self.assertEqual(401, self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": proof()})[0])
        self.assertEqual(401, self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": proof()})[0])  # 5th: locks 60 s
        code, out = self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": self.auth})
        self.assertEqual(429, code)  # even the right password waits
        self.assertTrue(55 <= out["retry_after"] <= 60)
        self.clock.t += 61
        self.assertEqual(401, self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": proof()})[0])  # 6th: 120 s
        self.clock.t += 61
        self.assertEqual(429, self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": self.auth})[0])
        self.clock.t += 60
        self.assertEqual(200, self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": self.auth})[0])
        # A right answer resets the count.
        self.assertEqual(401, self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": proof()})[0])
        self.assertEqual(200, self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": self.auth})[0])

    def test_lock_wait_is_capped_at_an_hour(self):
        for _ in range(30):
            self.a.login("5.5.5.5", {"user": U("sam_test"), "auth": proof()})
            self.clock.t += A.LOCK_MAX_S + 1
            self.a.tries.clear()
        self.a.login("5.5.5.5", {"user": U("sam_test"), "auth": proof()})
        _, out = self.a.login("5.5.5.5", {"user": U("sam_test"), "auth": self.auth})
        self.assertLessEqual(out["retry_after"], A.LOCK_MAX_S)

    def test_a_lock_holds_only_for_the_network_that_guessed(self):
        for _ in range(A.FREE_FAILS + 1):
            self.assertEqual(401, self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": proof()})[0])
        self.assertEqual(429, self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": self.auth})[0])
        self.assertEqual(200, self.a.login("8.8.4.4", {"user": U("sam_test"), "auth": self.auth})[0])  # the owner, elsewhere
        self.assertEqual(429, self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": self.auth})[0])  # still locked there

    def test_one_guess_an_hour_cannot_keep_the_owner_out(self):
        for _ in range(30):
            self.a.login("6.6.6.6", {"user": U("sam_test"), "auth": proof()})
            self.assertEqual(200, self.a.login("7.7.7.7", {"user": U("sam_test"), "auth": self.auth})[0])
            self.clock.t += 3600
            self.a.tries.clear()

    def test_locked_reply_is_the_same_for_unknown_names(self):
        def tries(user):
            return [self.a.login("4.4.4.5", {"user": user, "auth": proof()}) for _ in range(A.FREE_FAILS + 2)]
        real, unknown = tries(U("sam_test")), tries(U("nobody_here"))
        self.assertEqual(real, unknown)
        self.assertEqual(A.Accounts.WRONG, real[0])
        self.assertEqual((429, {"error": "too many wrong tries", "retry_after": 60}), real[-1])

    def test_many_networks_together_lock_the_name_briefly(self):
        n = 0
        for i in range(A.ACCOUNT_FAILS):
            code = self.a.login(f"20.0.{i}.1", {"user": U("sam_test"), "auth": proof()})[0]
            n += code == 401
        self.assertEqual(A.ACCOUNT_FAILS, n)  # no single address was locked
        code, out = self.a.login("20.1.0.1", {"user": U("sam_test"), "auth": self.auth})
        self.assertEqual(429, code)  # the whole name waits, even with the right password
        self.assertLessEqual(out["retry_after"], A.ACCOUNT_LOCK_S)
        self.clock.t += A.ACCOUNT_LOCK_S + 1
        self.assertEqual(200, self.a.login("20.1.0.1", {"user": U("sam_test"), "auth": self.auth})[0])

    def test_wrong_current_password_when_changing_secrets_is_limited_too(self):
        body = {"new_auth": proof(), "new_wrapped_pw": wrapped(), "auth": proof()}
        for _ in range(A.FREE_FAILS + 1):
            self.assertEqual(401, self.a.set_password(U("sam_test"), self.token, body, "4.4.4.6")[0])
        code, _ = self.a.set_password(U("sam_test"), self.token, dict(body, auth=self.auth), "4.4.4.6")
        self.assertEqual(429, code)
        self.assertEqual(200, self.a.set_password(U("sam_test"), self.token, dict(body, auth=self.auth), "4.4.4.7")[0])

    def test_tries_per_address_are_limited(self):
        codes = [self.a.login("6.6.6.6", {"user": U(f"x_{i}xx"), "auth": proof()})[0] for i in range(A.IP_MAX_TRIES + 2)]
        self.assertEqual(401, codes[0])
        self.assertEqual([429, 429], codes[-2:])

    def test_backup_needs_a_session_and_the_latest_revision(self):
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_put(U("sam_test"), "nope", {"if_rev": 0, "blob": "abc"}))
        code, out = self.a.backup_put(U("sam_test"), self.token, {"if_rev": 0, "blob": "AAAA"})
        self.assertEqual((200, 1), (code, out["rev"]))
        code, out = self.a.backup_put(U("sam_test"), self.token, {"if_rev": 0, "blob": "BBBB"})
        self.assertEqual(409, code)  # an old phone can't overwrite the newer backup
        self.assertEqual(1, out["backup"]["rev"])
        self.assertEqual(200, self.a.backup_put(U("sam_test"), self.token, {"if_rev": 1, "blob": "CCCC"})[0])
        self.assertEqual("CCCC", self.a.backup_get(U("sam_test"), self.token)[1]["blob"])
        self.assertEqual(413, self.a.backup_put(U("sam_test"), self.token, {"if_rev": 2, "blob": "A" * (A.MAX_BACKUP_CHARS + 1)})[0])
        for bad in [{"if_rev": "2", "blob": "AA"}, {"if_rev": True, "blob": "AA"}, {"if_rev": 2, "blob": "a b"}]:
            self.assertEqual(400, self.a.backup_put(U("sam_test"), self.token, bad)[0])

    def test_accounts_do_not_share_backups(self):
        self.a.backup_put(U("sam_test"), self.token, {"if_rev": 0, "blob": "SAMSAM"})
        _, out = self.a.signup("7.7.7.7", {"user": U("alex_test"), "auth": proof(), "rec_auth": proof(),
                                           "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
        alex = out["token"]
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_get(U("sam_test"), alex))  # alex's token, sam's name
        self.assertEqual(404, self.a.backup_get(U("alex_test"), alex)[0])

    def test_recovery_then_new_password_signs_out_other_phones(self):
        _, out = self.a.login("1.1.1.1", {"user": U("sam_test"), "rec_auth": self.rec}, recovery=True)
        rec_token = out["token"]
        new_auth = proof()
        code, out = self.a.set_password(U("sam_test"), rec_token, {"new_auth": new_auth, "new_wrapped_pw": wrapped()})
        self.assertEqual(200, code)
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta(U("sam_test"), self.token))  # old phone signed out
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta(U("sam_test"), rec_token))  # the recovery sign-in too
        self.assertEqual(200, self.a.backup_meta(U("sam_test"), out["token"])[0])
        self.assertEqual(401, self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": self.auth})[0])
        self.assertEqual(200, self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": new_auth})[0])

    def test_normal_session_needs_the_current_password_to_change_secrets(self):
        body = {"new_auth": proof(), "new_wrapped_pw": wrapped()}
        self.assertEqual(401, self.a.set_password(U("sam_test"), self.token, body)[0])
        self.assertEqual(401, self.a.set_recovery(U("sam_test"), self.token, {"new_rec_auth": proof(), "new_wrapped_rec": wrapped()})[0])
        self.assertEqual(200, self.a.set_recovery(U("sam_test"), self.token, {"new_rec_auth": proof(), "new_wrapped_rec": wrapped(), "auth": self.auth})[0])
        self.assertEqual(401, self.a.login("1.1.1.1", {"user": U("sam_test"), "rec_auth": self.rec}, recovery=True)[0])

    def test_sessions_expire_and_log_out(self):
        self.clock.t += A.SESSION_MS / 1000 + 1
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta(U("sam_test"), self.token))
        _, out = self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": self.auth})
        self.a.logout(U("sam_test"), out["token"])
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta(U("sam_test"), out["token"]))

    def use_after_days(self, days):
        self.clock.t += days * 86400
        return self.a.backup_meta(U("sam_test"), self.token)[0]

    def test_session_used_every_20_days_outlives_30_days(self):
        self.assertEqual(200, self.use_after_days(20))
        self.assertEqual(200, self.use_after_days(20))  # day 40

    def test_unused_session_ends_after_30_days(self):
        self.assertEqual(200, self.use_after_days(20))
        self.assertEqual(401, self.use_after_days(31))

    def test_session_ends_after_a_year_even_if_used(self):
        for _ in range(18):  # day 360
            self.assertEqual(200, self.use_after_days(20))
        self.assertEqual(200, self.use_after_days(4.9))  # just before day 365
        self.assertEqual(401, self.use_after_days(0.2))  # just after

    def test_session_carries_its_id(self):
        acc, _ = self.a._session(U("sam_test"), self.token)
        self.assertIn("session_id", acc)
        if PG:
            self.assertIsInstance(acc["session_id"], int)

    def test_at_most_five_sessions(self):
        tokens = [self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": self.auth})[1]["token"] for _ in range(6)]
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta(U("sam_test"), self.token))  # oldest dropped
        self.assertEqual(200, self.a.backup_meta(U("sam_test"), tokens[-1])[0])

    def test_nothing_secret_is_stored_in_the_clear(self):
        self.a.backup_put(U("sam_test"), self.token, {"if_rev": 0, "blob": "ENCRYPTEDBLOB"})
        raw = self.store.dump_text(U("sam_test"))
        self.assertIn("ENCRYPTEDBLOB", raw)  # the dump really is this account
        for secret in (self.auth, self.rec):
            self.assertNotIn(secret, raw)  # the proof as sent
            self.assertNotIn(A.unb64(secret).hex(), raw)  # its bytes (bytea prints as hex)
        self.assertNotIn(self.token, raw)
        self.assertNotIn(self.token.encode().hex(), raw)

    def test_delete_account_needs_the_password_and_removes_everything(self):
        self.a.backup_put(U("sam_test"), self.token, {"if_rev": 0, "blob": "SAMBACKUP"})
        self.assertEqual(401, self.a.delete_account(U("sam_test"), self.token, {"auth": proof()})[0])
        self.assertEqual(A.Accounts.NO_SESSION, self.a.delete_account(U("sam_test"), "x" * 43, {"auth": self.auth}))
        aid = self.store.load(U("sam_test"))["id"]
        self.assertEqual(200, self.a.delete_account(U("sam_test"), self.token, {"auth": self.auth})[0])
        self.assertEqual([], self.store.events_for(account_id=aid))  # events no longer point at it
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_get(U("sam_test"), self.token))
        self.assertEqual(A.Accounts.WRONG, self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": self.auth}))
        self.assertEqual("", self.store.dump_text(U("sam_test")) or "")
        code, out = self.a.signup("8.8.8.8", {"user": U("sam_test"), "auth": proof(), "rec_auth": proof(),
                                              "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
        self.assertEqual(200, code)  # the name is free again
        self.assertEqual(404, self.a.backup_get(U("sam_test"), out["token"])[0])  # no old backup comes back

    def test_older_backups_are_kept_and_can_be_fetched(self):
        for rev in range(5):
            self.assertEqual(200, self.a.backup_put(U("sam_test"), self.token, {"if_rev": rev, "blob": f"BLOB{rev + 1}"})[0])
        self.assertEqual(409, self.a.backup_put(U("sam_test"), self.token, {"if_rev": 3, "blob": "STALE"})[0])
        code, out = self.a.backup_versions(U("sam_test"), self.token)
        self.assertEqual([5, 4, 3, 2], [v["rev"] for v in out["versions"]])  # latest + 3 older
        self.assertEqual("BLOB3", self.a.backup_get(U("sam_test"), self.token, 3)[1]["blob"])
        self.assertEqual("BLOB5", self.a.backup_get(U("sam_test"), self.token, 5)[1]["blob"])
        self.assertEqual("BLOB5", self.a.backup_get(U("sam_test"), self.token)[1]["blob"])
        self.assertEqual(404, self.a.backup_get(U("sam_test"), self.token, 1)[0])  # beyond the 3 kept
        self.assertEqual(400, self.a.backup_get(U("sam_test"), self.token, 0)[0])

    def test_security_events_are_logged_without_secrets(self):
        self.assertEqual(401, self.a.login("1.1.1.9", {"user": U("sam_test"), "auth": proof()})[0])
        self.assertEqual(200, self.a.login("1.1.1.9", {"user": U("sam_test"), "auth": self.auth})[0])
        _, out = self.a.login("1.1.1.9", {"user": U("sam_test"), "rec_auth": self.rec}, recovery=True)
        self.a.set_password(U("sam_test"), out["token"], {"new_auth": proof(), "new_wrapped_pw": wrapped()}, "1.1.1.9")
        events = self.store.events_for(U("sam_test"))
        self.assertEqual(["signup", "login_failed", "login", "recover", "password_changed"], [k for k, _ in events])
        self.assertEqual("1.1.1.0/24", events[1][1])
        text = repr(events)
        for secret in (self.auth, self.rec, self.token, U("sam_test")):
            self.assertNotIn(secret, text)

    def test_a_lockout_is_logged(self):
        for _ in range(A.FREE_FAILS + 1):
            self.a.login("4.4.4.4", {"user": U("sam_test"), "auth": proof()})
        kinds = [k for k, _ in self.store.events_for(U("sam_test"))]
        self.assertEqual(A.FREE_FAILS + 1, kinds.count("login_failed"))
        self.assertEqual(1, kinds.count("locked"))

    def test_addresses_are_cut_to_their_network(self):
        self.assertEqual("203.0.113.0/24", A.ip_prefix("203.0.113.77"))
        self.assertEqual("2001:db8:1::/48", A.ip_prefix("2001:db8:1:2:3::5"))
        self.assertEqual("198.51.100.0/24", A.ip_prefix("::ffff:198.51.100.9"))
        self.assertIsNone(A.ip_prefix("not an address"))

    def test_sessions_show_the_phone_and_others_can_be_signed_out(self):
        _, b = self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": self.auth, "device": "SM-T505"})
        _, c = self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": self.auth, "device": "x'; DROP TABLE x"})
        code, out = self.a.sessions(U("sam_test"), b["token"])
        self.assertEqual(200, code)
        self.assertEqual(3, len(out["sessions"]))
        mine = [s for s in out["sessions"] if s["current"]]
        self.assertEqual([("SM-T505", "password")], [(s["device"], s["kind"]) for s in mine])
        self.assertIn(None, [s["device"] for s in out["sessions"]])  # the odd name was not stored
        self.assertEqual((200, {"signed_out": 2}), self.a.sign_out_others(U("sam_test"), b["token"]))
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta(U("sam_test"), self.token))
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta(U("sam_test"), c["token"]))
        self.assertEqual(1, len(self.a.sessions(U("sam_test"), b["token"])[1]["sessions"]))

    def test_last_use_is_recorded_at_most_hourly(self):
        first = self.a.sessions(U("sam_test"), self.token)[1]["sessions"][0]["last_used"]
        self.clock.t += 600
        self.a.backup_meta(U("sam_test"), self.token)
        self.assertEqual(first, self.a.sessions(U("sam_test"), self.token)[1]["sessions"][0]["last_used"])
        self.clock.t += 3600
        self.a.backup_meta(U("sam_test"), self.token)
        self.assertEqual(first + 4200_000, self.a.sessions(U("sam_test"), self.token)[1]["sessions"][0]["last_used"])

    @unittest.skipIf(PG, "uses a far-future clock; on the real database cleanup only runs with real time")
    def test_cleanup_drops_stale_sessions_and_old_events(self):
        self.a.logout(U("sam_test"), self.token)
        self.clock.t += (A.EVENT_DAYS + 1) * 86400
        n = self.a.cleanup()
        self.assertEqual(1, n["sessions"])
        self.assertGreaterEqual(n["events"], 2)
        self.assertEqual([], self.store.events_for(U("sam_test")))

    def recover(self):
        code, out = self.a.login("1.1.1.1", {"user": U("sam_test"), "rec_auth": self.rec}, recovery=True)
        self.assertEqual(200, code)
        return out["token"]

    def test_recovery_session_lasts_15_minutes_and_does_not_slide(self):
        rec_token = self.recover()
        self.clock.t += 10 * 60
        self.assertEqual(200, self.a.backup_meta(U("sam_test"), rec_token)[0])
        self.clock.t += 4 * 60 + 59
        self.assertEqual(200, self.a.backup_meta(U("sam_test"), rec_token)[0])
        self.clock.t += 2
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta(U("sam_test"), rec_token))
        self.assertEqual(A.Accounts.NO_SESSION, self.a.set_password(U("sam_test"), rec_token,
                                                                    {"new_auth": proof(), "new_wrapped_pw": wrapped()}))
        self.assertEqual(200, self.a.backup_meta(U("sam_test"), self.token)[0])  # a password session lives on

    def test_recovery_session_listed_only_while_it_lasts(self):
        self.recover()
        self.assertEqual(["password", "recovery"], sorted(s["kind"] for s in self.a.sessions(U("sam_test"), self.token)[1]["sessions"]))
        self.clock.t += A.RECOVERY_SESSION_MS / 1000 + 1
        self.assertEqual(["password"], [s["kind"] for s in self.a.sessions(U("sam_test"), self.token)[1]["sessions"]])

    def test_recovery_session_after_a_new_code_may_only_set_the_password(self):
        """The app's order (AccountCore.recoverFinish): new recovery code, then new password."""
        rec_token = self.recover()
        self.clock.t += 5
        new_rec = {"new_rec_auth": proof(), "new_wrapped_rec": wrapped()}
        self.assertEqual(200, self.a.set_recovery(U("sam_test"), rec_token, new_rec)[0])
        self.clock.t += 5
        self.assertEqual((200, {"ok": True}), self.a.set_recovery(U("sam_test"), rec_token, new_rec))  # a retry
        self.assertEqual(A.Accounts.NO_SESSION, self.a.set_recovery(U("sam_test"), rec_token,
                                                                    {"new_rec_auth": proof(), "new_wrapped_rec": wrapped()}))
        self.assertEqual(A.Accounts.NO_SESSION, self.a.delete_account(U("sam_test"), rec_token, {}))
        self.assertEqual(401, self.a.login("1.1.1.1", {"user": U("sam_test"), "rec_auth": self.rec}, recovery=True)[0])
        self.assertEqual(200, self.a.login("1.1.1.1", {"user": U("sam_test"), "rec_auth": new_rec["new_rec_auth"]}, recovery=True)[0])
        new_auth = proof()
        code, out = self.a.set_password(U("sam_test"), rec_token, {"new_auth": new_auth, "new_wrapped_pw": wrapped()})
        self.assertEqual(200, code)
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta(U("sam_test"), rec_token))  # ended
        self.assertEqual(200, self.a.backup_meta(U("sam_test"), out["token"])[0])
        self.assertEqual(200, self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": new_auth})[0])

    def test_recovery_sign_in_can_delete(self):
        _, out = self.a.login("1.1.1.1", {"user": U("sam_test"), "rec_auth": self.rec}, recovery=True)
        self.assertEqual(200, self.a.delete_account(U("sam_test"), out["token"], {})[0])

    def test_two_phones_racing_on_one_revision_only_one_wins(self):
        self.assertEqual(200, self.a.backup_put(U("sam_test"), self.token, {"if_rev": 0, "blob": "BASE"})[0])
        codes = []
        start = threading.Barrier(4)

        def put(i):
            start.wait()
            codes.append(self.a.backup_put(U("sam_test"), self.token, {"if_rev": 1, "blob": f"PHONE{i}"})[0])
        threads = [threading.Thread(target=put, args=(i,)) for i in range(4)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual([200, 409, 409, 409], sorted(codes))
        self.assertEqual(2, self.a.backup_meta(U("sam_test"), self.token)[1]["backup"]["rev"])

    def test_same_name_signup_race_makes_one_account(self):
        codes = []
        start = threading.Barrier(3)

        def go(i):
            start.wait()
            codes.append(self.a.signup(f"9.9.9.{i}", {"user": U("race_name"), "auth": proof(), "rec_auth": proof(),
                                                     "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})[0])
        threads = [threading.Thread(target=go, args=(i,)) for i in range(3)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual([200, 409, 409], sorted(codes))

    def test_password_checks_are_limited_and_say_busy(self):
        old = A.KDF_WAIT_S
        A.KDF_WAIT_S = 0.05
        held = [self.a.kdf_slots.acquire() for _ in range(A.KDF_CONCURRENCY)]
        try:
            self.assertEqual(A.Accounts.BUSY, self.a.call(self.a.login, "1.1.1.1", {"user": U("sam_test"), "auth": self.auth}))
        finally:
            for _ in held:
                self.a.kdf_slots.release()
            A.KDF_WAIT_S = old
        self.assertEqual(200, self.a.login("1.1.1.1", {"user": U("sam_test"), "auth": self.auth})[0])


@unittest.skipIf(TestClient is None, "needs fastapi and httpx")
class AccountsHttp(unittest.TestCase):
    """The /a/ routes over HTTP, through the same handlers api.py serves (account_routes.py)."""

    @classmethod
    def setUpClass(cls):
        cls.accounts = A.Accounts(new_store())
        cls.app = account_routes.create_app(cls.accounts)
        cls.client = TestClient(cls.app, headers={"X-Forwarded-For": "10.7.0.1"})

    @classmethod
    def tearDownClass(cls):
        if PG:
            PG_STORE.purge_prefix(PREFIX)

    def call(self, method, path, body=None, user=None, token=None, raw=None):
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = "Bearer " + token
            headers["X-User"] = user
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        r = self.client.request(method, path, content=data, headers=headers)
        return r.status_code, (r.json() if r.content else {})

    def test_end_to_end_over_http(self):
        auth = proof()
        code, out = self.call("POST", "/a/signup", {"user": U("http_user"), "auth": auth, "rec_auth": proof(),
                                                    "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
        self.assertEqual(200, code)
        code, out = self.call("POST", "/a/login", {"user": U("http_user"), "auth": auth})
        self.assertEqual(200, code)
        tok = out["token"]
        self.assertEqual((200, {"backup": None}), self.call("GET", "/a/backup/meta", user=U("http_user"), token=tok))
        self.assertEqual(200, self.call("PUT", "/a/backup", {"if_rev": 0, "blob": "QUJD"}, U("http_user"), tok)[0])
        code, out = self.call("GET", "/a/backup", user=U("http_user"), token=tok)
        self.assertEqual((200, "QUJD", 1), (code, out["blob"], out["rev"]))
        self.assertEqual(401, self.call("GET", "/a/backup", user=U("http_user"), token="x" * 40)[0])
        self.assertEqual(400, self.call("POST", "/a/login", raw=b"not json")[0])
        self.assertEqual(404, self.call("POST", "/a/nope", {})[0])
        self.assertEqual(400, self.call("GET", "/a/backup?rev=x", user=U("http_user"), token=tok)[0])

    def test_too_many_requests_at_once_get_a_quick_503(self):
        self.app.running = self.app.max_requests
        try:
            self.assertEqual(503, self.call("GET", "/a/health")[0])
        finally:
            self.app.running = 0
        self.assertEqual(200, self.call("GET", "/a/health")[0])

    def test_body_over_the_limit_is_413(self):
        self.assertEqual(413, self.call("POST", "/a/login", raw=b"{" + b" " * (account_routes.MAX_ACCOUNT_BODY + 1) + b"}")[0])

    def test_the_address_is_the_last_forwarded_entry(self):
        """Caddy appends the address it saw; anything before it came from the client."""
        user = U("http_xff")
        r = self.client.post("/a/signup", json={"user": user, "auth": proof(), "rec_auth": proof(),
                                                "wrapped_pw": wrapped(), "wrapped_rec": wrapped()},
                             headers={"X-Forwarded-For": "1.2.3.4, 10.7.5.9"})
        self.assertEqual(200, r.status_code)
        self.assertEqual([("signup", "10.7.5.0/24")], self.accounts.store.events_for(user))
        self.assertEqual("10.7.5.9", account_routes.last_forwarded("1.2.3.4, 10.7.5.9", "127.0.0.1"))
        self.assertEqual("10.7.5.9", account_routes.last_forwarded("10.7.5.9", "127.0.0.1"))
        self.assertEqual("127.0.0.1", account_routes.last_forwarded(None, "127.0.0.1"))

    def test_spoofed_first_entries_do_not_escape_the_lock(self):
        user = U("http_lock")
        self.call("POST", "/a/signup", {"user": user, "auth": proof(), "rec_auth": proof(),
                                        "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
        codes = [self.client.post("/a/login", json={"user": user, "auth": proof()},
                                  headers={"X-Forwarded-For": f"9.9.9.{i}, 10.7.6.1"}).status_code
                 for i in range(A.FREE_FAILS + 2)]
        self.assertEqual([401] * (A.FREE_FAILS + 1) + [429], codes)

    def test_delete_over_http(self):
        auth = proof()
        _, out = self.call("POST", "/a/signup", {"user": U("http_del"), "auth": auth, "rec_auth": proof(),
                                                "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
        tok = out["token"]
        self.assertEqual(401, self.call("POST", "/a/delete", {"auth": proof()}, U("http_del"), tok)[0])
        self.assertEqual(200, self.call("POST", "/a/delete", {"auth": auth}, U("http_del"), tok)[0])
        self.assertEqual(401, self.call("GET", "/a/backup/meta", user=U("http_del"), token=tok)[0])


@unittest.skipIf(TestClient is None, "needs fastapi and uvicorn")
class TestServerScript(unittest.TestCase):
    """server/test_server.py, as the Android test AccountCoreTest starts it."""

    def test_starts_on_a_free_port_and_serves_the_account_routes(self):
        p = subprocess.Popen([sys.executable, "-I", os.path.join(HERE, "test_server.py"), "--port", "0"],
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        try:
            first = p.stdout.readline()
            self.assertRegex(first, r"on 127\.0\.0\.1:\d+$")
            port = int(first.rsplit(":", 1)[1])
            con = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
            con.request("GET", "/a/health")
            r = con.getresponse()
            self.assertEqual((200, {"ok": True, "store": "memory"}), (r.status, json.loads(r.read())))
            body = json.dumps({"user": "e2e_" + secrets.token_hex(3), "auth": proof(), "rec_auth": proof(),
                               "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
            con.request("POST", "/a/signup", body=body, headers={"Content-Type": "application/json"})
            r = con.getresponse()
            self.assertEqual(200, r.status)
            self.assertIn("token", json.loads(r.read()))
            con.close()
        finally:
            p.terminate()
            p.wait(10)
            p.stdout.close()


@unittest.skipUnless(PG, "needs the PostgreSQL store")
class PgRuntimeRoleLimits(unittest.TestCase):
    """The service's database role can use rows, nothing more; the schema enforces the rules too."""

    def sql(self, q, args=()):
        with PG_STORE.pool.connection() as conn:
            return conn.execute(q, args).fetchall()

    def denied(self, q, args=()):
        import psycopg
        with self.assertRaises(psycopg.errors.InsufficientPrivilege):
            self.sql(q, args)

    def test_role_is_plain_and_schema_is_current(self):
        row = self.sql("SELECT current_user, rolsuper, rolcreatedb, rolcreaterole, rolbypassrls, rolconnlimit "
                       "FROM pg_roles WHERE rolname = current_user")[0]
        self.assertEqual(("dedoom_app", False, False, False, False), row[:5])
        self.assertGreater(row[5], 0)
        import accounts_pg
        self.assertEqual(accounts_pg.SCHEMA_VERSION, self.sql("SELECT max(version) FROM dedoom.schema_migrations")[0][0])
        self.assertEqual((200, {"ok": True, "store": "postgres"}), A.Accounts(PG_STORE).health())

    def test_role_cannot_change_schema_or_history(self):
        self.denied("CREATE TABLE dedoom.x (i int)")
        self.denied("CREATE TABLE public.x (i int)")
        self.denied("ALTER TABLE dedoom.accounts ADD COLUMN x int")
        self.denied("DROP TABLE dedoom.backups")
        self.denied("INSERT INTO dedoom.schema_migrations (version, name, sha256) VALUES (99, 'x', %s)", ("0" * 64,))
        self.denied("DELETE FROM dedoom.schema_migrations")
        self.denied("UPDATE dedoom.accounts SET username = 'x' WHERE false")  # names never change
        self.denied("UPDATE dedoom.sessions SET token_hash = '\\x00' WHERE false")
        self.denied("DELETE FROM dedoom.backups WHERE false")  # only via deleting the account
        self.denied("UPDATE dedoom.auth_events SET kind = 'login' WHERE false")  # the log can't be rewritten
        self.denied("UPDATE dedoom.backup_versions SET blob = 'AAAA' WHERE false")
        self.denied("UPDATE dedoom.sessions SET device = 'x' WHERE false")

    def test_constraints_hold_even_for_direct_writes(self):
        import psycopg
        bad = [
            ("INSERT INTO dedoom.accounts (username, created_at) VALUES ('Bad Name', now())", psycopg.errors.CheckViolation),
            ("INSERT INTO dedoom.accounts (username, created_at) VALUES (NULL, now())", psycopg.errors.NotNullViolation),
        ]
        for q, err in bad:
            with self.assertRaises(err):
                self.sql(q)
        a = A.Accounts(PG_STORE)
        code, out = a.signup("10.0.0.1", {"user": U("cons"), "auth": proof(), "rec_auth": proof(),
                                          "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
        self.assertEqual(200, code)
        aid = self.sql("SELECT id FROM dedoom.accounts WHERE username = %s", (U("cons"),))[0][0]
        for q, args, err in [
            ("INSERT INTO dedoom.backups (account_id, rev, blob, updated_at) VALUES (%s, 0, 'AAAA', now())", (aid,), psycopg.errors.CheckViolation),
            ("INSERT INTO dedoom.backups (account_id, rev, blob, updated_at) VALUES (%s, 1, 'not base64!', now())", (aid,), psycopg.errors.CheckViolation),
            ("INSERT INTO dedoom.backups (account_id, rev, blob, updated_at) VALUES (-1, 1, 'AAAA', now())", (), psycopg.errors.ForeignKeyViolation),
            ("UPDATE dedoom.credentials SET hash = '\\x00' WHERE account_id = %s", (aid,), psycopg.errors.CheckViolation),
            ("UPDATE dedoom.credentials SET wrapped_key = repeat('A', 257) WHERE account_id = %s", (aid,), psycopg.errors.CheckViolation),
            ("UPDATE dedoom.recovery SET wrapped_key = repeat('A', 15) WHERE account_id = %s", (aid,), psycopg.errors.CheckViolation),
            ("UPDATE dedoom.recovery SET wrapped_key = repeat('A', 20) || '+' WHERE account_id = %s", (aid,), psycopg.errors.CheckViolation),
            ("INSERT INTO dedoom.sessions (account_id, token_hash, kind, created_at, expires_at, last_used_at) "
             "VALUES (%s, sha256('x'), 'admin', now(), now() + interval '1 day', now())", (aid,), psycopg.errors.CheckViolation),
            ("INSERT INTO dedoom.sessions (account_id, token_hash, kind, created_at, expires_at, last_used_at) "
             "VALUES (%s, sha256('x'), 'password', now(), now() - interval '1 day', now())", (aid,), psycopg.errors.CheckViolation),
            ("INSERT INTO dedoom.sessions (account_id, token_hash, kind, created_at, expires_at, last_used_at, device) "
             "VALUES (%s, sha256('y'), 'password', now(), now() + interval '1 day', now(), 'bad;device')", (aid,), psycopg.errors.CheckViolation),
        ]:
            with self.assertRaises(err, msg=q):
                self.sql(q, args)
        self.sql("UPDATE dedoom.credentials SET wrapped_key = repeat('A', 256) WHERE account_id = %s RETURNING 1", (aid,))  # the limit itself is fine
        for q, args, err in [
            ("INSERT INTO dedoom.auth_events (account_id, at, kind) VALUES (%s, now(), 'hacked')", (aid,), psycopg.errors.CheckViolation),
            ("INSERT INTO dedoom.auth_events (account_id, at, kind, ip_prefix) VALUES (%s, now(), 'login', '1.2.3.4/32')", (aid,), psycopg.errors.CheckViolation),
            ("UPDATE dedoom.sessions SET last_used_at = created_at - interval '1 s' WHERE account_id = %s", (aid,), psycopg.errors.CheckViolation),
            ("INSERT INTO dedoom.backup_versions (account_id, rev, blob, saved_at, replaced_at) VALUES (%s, 1, 'AAAA', now(), now() - interval '1 day')", (aid,), psycopg.errors.CheckViolation),
        ]:
            with self.assertRaises(err, msg=q):
                self.sql(q, args)
        PG_STORE.purge_prefix(PREFIX)
        self.assertEqual([], self.sql("SELECT 1 FROM dedoom.credentials WHERE account_id = %s", (aid,)))  # cascade

    def test_cleanup_with_real_time_runs(self):
        out = PG_STORE.cleanup(int(__import__("time").time() * 1000))
        self.assertEqual({"sessions", "events", "versions"}, set(out))


if __name__ == "__main__":
    unittest.main()
