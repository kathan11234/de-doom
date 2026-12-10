"""Tests for accounts.py and the /a/ routes in relay.py. Synthetic accounts only; temp data dirs.

    python server/test_accounts.py
"""
import base64
import hashlib
import http.client
import json
import os
import secrets
import shutil
import sys
import tempfile
import threading
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
TMP = tempfile.mkdtemp(prefix="dedoom-acct-test-")
os.environ["DEDOOM_DATA"] = TMP  # relay reads it at import
import accounts as A  # noqa: E402
import relay  # noqa: E402


def b64(b):
    return base64.urlsafe_b64encode(b).decode().rstrip("=")


def proof():
    return b64(secrets.token_bytes(32))


def wrapped():
    return b64(secrets.token_bytes(60))


class Clock:
    def __init__(self):
        self.t = 1_800_000_000.0

    def __call__(self):
        return self.t


class AccountsUnit(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="dedoom-acct-")
        self.clock = Clock()
        self.a = A.Accounts(self.dir, clock=self.clock)
        self.auth, self.rec = proof(), proof()
        code, out = self.a.signup("1.1.1.1", {"user": "sam_test", "auth": self.auth, "rec_auth": self.rec,
                                              "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
        self.assertEqual(200, code)
        self.token = out["token"]

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def test_signup_rules(self):
        ok = {"auth": proof(), "rec_auth": proof(), "wrapped_pw": wrapped(), "wrapped_rec": wrapped()}
        self.assertEqual(409, self.a.signup("2.2.2.2", dict(ok, user="sam_test"))[0])
        for bad in ["", "ab", "Sam", "a" * 33, "-sam", "sam test", "säm", None, 5]:
            self.assertEqual(400, self.a.signup("2.2.2.2", dict(ok, user=bad))[0], bad)
        self.assertEqual(400, self.a.signup("2.2.2.2", dict(ok, user="ok_name", auth="short"))[0])
        self.assertEqual(400, self.a.signup("2.2.2.2", dict(ok, user="ok_name", auth=b64(b"x" * 31)))[0])

    def test_signup_is_rate_limited_per_address(self):
        ok = {"auth": proof(), "rec_auth": proof(), "wrapped_pw": wrapped(), "wrapped_rec": wrapped()}
        codes = [self.a.signup("3.3.3.3", dict(ok, user=f"user_{i}"))[0] for i in range(7)]
        self.assertEqual([200] * 5 + [429, 429], codes)
        self.clock.t += A.SIGNUP_WINDOW_S + 1
        self.assertEqual(200, self.a.signup("3.3.3.3", dict(ok, user="user_late"))[0])

    def test_login_right_and_wrong_look_the_same_for_unknown_names(self):
        code, out = self.a.login("1.1.1.1", {"user": "sam_test", "auth": self.auth})
        self.assertEqual(200, code)
        self.assertIn("wrapped", out)
        self.assertIsNone(out["backup"])
        self.assertEqual(A.Accounts.WRONG, self.a.login("1.1.1.1", {"user": "sam_test", "auth": proof()}))
        self.assertEqual(A.Accounts.WRONG, self.a.login("1.1.1.1", {"user": "nobody_here", "auth": proof()}))

    def test_wrong_tries_lock_the_account_with_growing_waits(self):
        for _ in range(A.FREE_FAILS):
            self.assertEqual(401, self.a.login("4.4.4.4", {"user": "sam_test", "auth": proof()})[0])
        self.assertEqual(401, self.a.login("4.4.4.4", {"user": "sam_test", "auth": proof()})[0])  # 5th: locks 60 s
        code, out = self.a.login("4.4.4.4", {"user": "sam_test", "auth": self.auth})
        self.assertEqual(429, code)  # even the right password waits
        self.assertTrue(55 <= out["retry_after"] <= 60)
        self.clock.t += 61
        self.assertEqual(401, self.a.login("4.4.4.4", {"user": "sam_test", "auth": proof()})[0])  # 6th: 120 s
        self.clock.t += 61
        self.assertEqual(429, self.a.login("4.4.4.4", {"user": "sam_test", "auth": self.auth})[0])
        self.clock.t += 60
        self.assertEqual(200, self.a.login("4.4.4.4", {"user": "sam_test", "auth": self.auth})[0])
        # A right answer resets the count.
        self.assertEqual(401, self.a.login("4.4.4.4", {"user": "sam_test", "auth": proof()})[0])
        self.assertEqual(200, self.a.login("4.4.4.4", {"user": "sam_test", "auth": self.auth})[0])

    def test_lock_wait_is_capped_at_an_hour(self):
        for _ in range(30):
            self.a.login("5.5.5.5", {"user": "sam_test", "auth": proof()})
            self.clock.t += A.LOCK_MAX_S + 1
            self.a.tries.clear()
        self.a.login("5.5.5.5", {"user": "sam_test", "auth": proof()})
        _, out = self.a.login("5.5.5.5", {"user": "sam_test", "auth": self.auth})
        self.assertLessEqual(out["retry_after"], A.LOCK_MAX_S)

    def test_tries_per_address_are_limited(self):
        codes = [self.a.login("6.6.6.6", {"user": f"x_{i}xx", "auth": proof()})[0] for i in range(A.IP_MAX_TRIES + 2)]
        self.assertEqual(401, codes[0])
        self.assertEqual([429, 429], codes[-2:])

    def test_backup_needs_a_session_and_the_latest_revision(self):
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_put("sam_test", "nope", {"if_rev": 0, "blob": "abc"}))
        code, out = self.a.backup_put("sam_test", self.token, {"if_rev": 0, "blob": "AAAA"})
        self.assertEqual((200, 1), (code, out["rev"]))
        code, out = self.a.backup_put("sam_test", self.token, {"if_rev": 0, "blob": "BBBB"})
        self.assertEqual(409, code)  # an old phone can't overwrite the newer backup
        self.assertEqual(1, out["backup"]["rev"])
        self.assertEqual(200, self.a.backup_put("sam_test", self.token, {"if_rev": 1, "blob": "CCCC"})[0])
        self.assertEqual("CCCC", self.a.backup_get("sam_test", self.token)[1]["blob"])
        self.assertEqual(413, self.a.backup_put("sam_test", self.token, {"if_rev": 2, "blob": "A" * (A.MAX_BACKUP_CHARS + 1)})[0])
        for bad in [{"if_rev": "2", "blob": "AA"}, {"if_rev": True, "blob": "AA"}, {"if_rev": 2, "blob": "a b"}]:
            self.assertEqual(400, self.a.backup_put("sam_test", self.token, bad)[0])

    def test_accounts_do_not_share_backups(self):
        self.a.backup_put("sam_test", self.token, {"if_rev": 0, "blob": "SAMSAM"})
        _, out = self.a.signup("7.7.7.7", {"user": "alex_test", "auth": proof(), "rec_auth": proof(),
                                           "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
        alex = out["token"]
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_get("sam_test", alex))  # alex's token, sam's name
        self.assertEqual(404, self.a.backup_get("alex_test", alex)[0])

    def test_recovery_then_new_password_signs_out_other_phones(self):
        _, out = self.a.login("1.1.1.1", {"user": "sam_test", "rec_auth": self.rec}, recovery=True)
        rec_token = out["token"]
        new_auth = proof()
        code, out = self.a.set_password("sam_test", rec_token, {"new_auth": new_auth, "new_wrapped_pw": wrapped()})
        self.assertEqual(200, code)
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta("sam_test", self.token))  # old phone signed out
        self.assertEqual(200, self.a.backup_meta("sam_test", out["token"])[0])
        self.assertEqual(401, self.a.login("1.1.1.1", {"user": "sam_test", "auth": self.auth})[0])
        self.assertEqual(200, self.a.login("1.1.1.1", {"user": "sam_test", "auth": new_auth})[0])

    def test_normal_session_needs_the_current_password_to_change_secrets(self):
        body = {"new_auth": proof(), "new_wrapped_pw": wrapped()}
        self.assertEqual(401, self.a.set_password("sam_test", self.token, body)[0])
        self.assertEqual(401, self.a.set_recovery("sam_test", self.token, {"new_rec_auth": proof(), "new_wrapped_rec": wrapped()})[0])
        self.assertEqual(200, self.a.set_recovery("sam_test", self.token, {"new_rec_auth": proof(), "new_wrapped_rec": wrapped(), "auth": self.auth})[0])
        self.assertEqual(401, self.a.login("1.1.1.1", {"user": "sam_test", "rec_auth": self.rec}, recovery=True)[0])

    def test_sessions_expire_and_log_out(self):
        self.clock.t += A.SESSION_MS / 1000 + 1
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta("sam_test", self.token))
        _, out = self.a.login("1.1.1.1", {"user": "sam_test", "auth": self.auth})
        self.a.logout("sam_test", out["token"])
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta("sam_test", out["token"]))

    def test_at_most_five_sessions(self):
        tokens = [self.a.login("1.1.1.1", {"user": "sam_test", "auth": self.auth})[1]["token"] for _ in range(6)]
        self.assertEqual(A.Accounts.NO_SESSION, self.a.backup_meta("sam_test", self.token))  # oldest dropped
        self.assertEqual(200, self.a.backup_meta("sam_test", tokens[-1])[0])

    def test_nothing_secret_is_stored_in_the_clear(self):
        self.a.backup_put("sam_test", self.token, {"if_rev": 0, "blob": "ENCRYPTEDBLOB"})
        files = os.listdir(os.path.join(self.dir, "accounts"))
        self.assertEqual(1, len(files))
        self.assertNotIn("sam_test", files[0])  # file name is a hash
        with open(os.path.join(self.dir, "accounts", files[0]), encoding="utf-8") as f:
            raw = f.read()
        for secret in (self.auth, self.rec, self.token):
            self.assertNotIn(secret, raw)
        self.assertNotIn(hashlib.sha256(self.token.encode()).hexdigest()[:8] + "x", raw)


class RelayHttp(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = relay.ThreadingHTTPServer(("127.0.0.1", 0), relay.Handler)
        cls.port = cls.server.server_address[1]
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        shutil.rmtree(TMP, ignore_errors=True)

    def call(self, method, path, body=None, user=None, token=None, raw=None):
        con = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = "Bearer " + token
            headers["X-User"] = user
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        con.request(method, path, body=data, headers=headers)
        r = con.getresponse()
        out = json.loads(r.read() or b"{}")
        con.close()
        return r.status, out

    def test_end_to_end_over_http(self):
        auth = proof()
        code, out = self.call("POST", "/a/signup", {"user": "http_user", "auth": auth, "rec_auth": proof(),
                                                    "wrapped_pw": wrapped(), "wrapped_rec": wrapped()})
        self.assertEqual(200, code)
        code, out = self.call("POST", "/a/login", {"user": "http_user", "auth": auth})
        self.assertEqual(200, code)
        tok = out["token"]
        self.assertEqual((200, {"backup": None}), self.call("GET", "/a/backup/meta", user="http_user", token=tok))
        self.assertEqual(200, self.call("PUT", "/a/backup", {"if_rev": 0, "blob": "QUJD"}, "http_user", tok)[0])
        code, out = self.call("GET", "/a/backup", user="http_user", token=tok)
        self.assertEqual((200, "QUJD", 1), (code, out["blob"], out["rev"]))
        self.assertEqual(401, self.call("GET", "/a/backup", user="http_user", token="x" * 40)[0])
        self.assertEqual(400, self.call("POST", "/a/login", raw=b"not json")[0])
        self.assertEqual(404, self.call("POST", "/a/nope", {})[0])

    def test_partner_relay_still_works(self):
        ch = "dd_" + "a" * 20
        con = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        con.request("PUT", f"/c/{ch}/devA1", body=b"cipher", headers={"Content-Type": "text/plain"})
        r = con.getresponse()
        self.assertEqual(200, r.status)
        r.read()
        con.request("GET", f"/c/{ch}?me=devB2&since=0&wait=0")
        r = con.getresponse()
        items = json.loads(r.read())["items"]
        con.close()
        self.assertEqual(["cipher"], [i["body"] for i in items])


if __name__ == "__main__":
    unittest.main()
