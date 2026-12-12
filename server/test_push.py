"""Tests for fcm.py and push.py logic, without network or database (fake transport, fixed clock).
The database side (NOTIFY payloads, live tokens, deleting stale ones) is in test_api.py (PushService).

    python3 server/test_push.py -v
"""
import base64
import json
import os
import sys
import unittest
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from cryptography.hazmat.primitives import hashes, serialization  # noqa: E402
from cryptography.hazmat.primitives.asymmetric import padding, rsa  # noqa: E402

import fcm  # noqa: E402
import push  # noqa: E402

PRIVATE = rsa.generate_private_key(public_exponent=65537, key_size=2048)
PEM = PRIVATE.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                            serialization.NoEncryption()).decode()
INFO = {"type": "service_account", "project_id": "demo-proj", "private_key_id": "kid1", "private_key": PEM,
        "client_email": "push@demo-proj.iam.gserviceaccount.com", "token_uri": fcm.TOKEN_URI}
TOKEN = "fGh1:APA91b" + "x" * 40


def unb64(s):
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


class FakeGoogle:
    """Answers the token and send endpoints; records every call."""

    def __init__(self, send=(200, "{}"), token=(200, None)):
        self.calls, self.send_answers, self.token_answer, self.issued = [], list(send) if isinstance(send, list) \
            else [send], token, 0

    def __call__(self, method, url, headers, body):
        self.calls.append((method, url, headers, body))
        if url == fcm.TOKEN_URI:
            if self.token_answer[0] != 200:
                return self.token_answer
            self.issued += 1
            return 200, json.dumps({"access_token": f"at{self.issued}", "expires_in": 3599})
        answer = self.send_answers.pop(0) if len(self.send_answers) > 1 else self.send_answers[0]
        return answer

    def sends(self):
        return [c for c in self.calls if c[1] != fcm.TOKEN_URI]


class Key(unittest.TestCase):
    def test_assertion_is_a_valid_rs256_jwt_for_fcm(self):
        jwt = fcm.Key(INFO).assertion(1_800_000_000)
        head, claims, sig = jwt.split(".")
        self.assertEqual(json.loads(unb64(head)), {"alg": "RS256", "typ": "JWT", "kid": "kid1"})
        c = json.loads(unb64(claims))
        self.assertEqual(c, {"iss": INFO["client_email"], "scope": fcm.SCOPE, "aud": fcm.TOKEN_URI,
                             "iat": 1_800_000_000, "exp": 1_800_003_600})
        PRIVATE.public_key().verify(unb64(sig), f"{head}.{claims}".encode(), padding.PKCS1v15(), hashes.SHA256())

    def test_bad_keys_are_refused(self):
        for broken in ({**INFO, "type": "user"}, {**INFO, "private_key": ""}, {**INFO, "token_uri": "https://evil/x"},
                       {k: v for k, v in INFO.items() if k != "project_id"}):
            with self.assertRaises(ValueError):
                fcm.Key(broken)


class Sender(unittest.TestCase):
    def setUp(self):
        self.now = 1_800_000_000.0

    def sender(self, google):
        return fcm.Sender(fcm.Key(INFO), transport=google, clock=lambda: self.now)

    def test_data_only_message_to_the_project(self):
        g = FakeGoogle()
        self.assertEqual(self.sender(g).send(TOKEN, {"t": "changes", "seq": 42}, high=True), fcm.OK)
        method, url, headers, body = g.sends()[0]
        self.assertEqual(url, "https://fcm.googleapis.com/v1/projects/demo-proj/messages:send")
        self.assertEqual(headers["Authorization"], "Bearer at1")
        msg = json.loads(body)["message"]
        self.assertEqual(msg["token"], TOKEN)
        self.assertEqual(msg["data"], {"t": "changes", "seq": "42"})  # FCM data values are strings
        self.assertEqual(msg["android"], {"priority": "HIGH", "collapse_key": "changes", "ttl": "86400s"})
        self.assertNotIn("notification", msg)  # data only: the phone decides what to show
        grant = urllib.parse.parse_qs(g.calls[0][3].decode())
        self.assertEqual(grant["grant_type"], ["urn:ietf:params:oauth:grant-type:jwt-bearer"])

    def test_normal_priority_without_alerts(self):
        g = FakeGoogle()
        self.sender(g).send(TOKEN, {"t": "changes"}, high=False)
        self.assertEqual(json.loads(g.sends()[0][3])["message"]["android"]["priority"], "NORMAL")

    def test_access_token_is_reused_then_renewed(self):
        g = FakeGoogle()
        s = self.sender(g)
        s.send(TOKEN, {}, False)
        s.send(TOKEN, {}, False)
        self.assertEqual(g.issued, 1)
        self.now += 3599 - 300 + 1  # five minutes before it runs out
        s.send(TOKEN, {}, False)
        self.assertEqual(g.issued, 2)

    def test_refused_access_token_is_renewed_once(self):
        g = FakeGoogle(send=[(401, "{}"), (200, "{}")])
        self.assertEqual(self.sender(g).send(TOKEN, {}, False), fcm.OK)
        self.assertEqual(g.issued, 2)
        g = FakeGoogle(send=(401, "{}"))
        self.assertEqual(self.sender(g).send(TOKEN, {}, False), fcm.FAILED)
        self.assertEqual(len(g.sends()), 2)

    def test_no_access_token_means_retry(self):
        self.assertEqual(self.sender(FakeGoogle(token=(500, ""))).send(TOKEN, {}, False), fcm.RETRY)
        self.assertEqual(self.sender(FakeGoogle(token=(0, ""))).send(TOKEN, {}, False), fcm.RETRY)

    def test_errors(self):
        unregistered = json.dumps({"error": {"status": "NOT_FOUND", "details": [{"errorCode": "UNREGISTERED"}]}})
        bad_token = json.dumps({"error": {"status": "INVALID_ARGUMENT",
                                          "message": "The registration token is not a valid FCM registration token"}})
        bad_payload = json.dumps({"error": {"status": "INVALID_ARGUMENT", "message": "Invalid JSON payload"}})
        self.assertEqual(fcm.classify(404, unregistered), fcm.GONE)
        self.assertEqual(fcm.classify(400, bad_token), fcm.GONE)
        self.assertEqual(fcm.classify(400, bad_payload), fcm.FAILED)  # our fault: never delete tokens for it
        self.assertEqual(fcm.classify(403, "{}"), fcm.FAILED)
        for s in (0, 429, 500, 503):
            self.assertEqual(fcm.classify(s, ""), fcm.RETRY)


class Coalescing(unittest.TestCase):
    def test_plain_changes_merge_and_wait_for_the_gap(self):
        co = push.Coalescer()
        co.add(7, 10, [], 101, now=0.0)
        co.add(7, 12, [], 101, now=0.5)
        self.assertEqual(co.pop_due(0.9), [])
        (p,) = co.pop_due(1.0)
        self.assertEqual((p.account, p.seq, p.alerts, p.exclude), (7, 12, [], 101))
        co.add(7, 13, [], 102, now=2.0)
        self.assertEqual(co.next_due(), 21.0)  # 20 s after the last plain push
        self.assertEqual(co.pop_due(20.9), [])
        (p,) = co.pop_due(21.0)
        self.assertEqual(p.seq, 13)

    def test_alerts_go_at_once_and_carry_waiting_changes(self):
        co = push.Coalescer()
        co.add(7, 10, [], 101, now=0.0)
        co.pop_due(1.0)
        co.add(7, 11, [], 101, now=2.0)  # would wait until 21
        co.add(7, 12, ["decision"], 202, now=3.0)
        (p,) = co.pop_due(3.0)
        self.assertEqual((p.seq, p.alerts), (12, ["decision"]))
        self.assertIsNone(p.exclude)  # two sessions made changes: nobody is left out
        self.assertEqual(co.pending, {})

    def test_accounts_are_separate(self):
        co = push.Coalescer()
        co.add(1, 5, [], None, now=0.0)
        co.add(2, 6, ["break"], None, now=0.0)
        self.assertEqual([p.account for p in co.pop_due(0.0)], [2])
        self.assertEqual([p.account for p in co.pop_due(1.0)], [1])

    def test_retries_back_off_then_stop(self):
        co = push.Coalescer()
        p = push.Push(7, 3, ["break"], None)
        for i, wait in enumerate(push.RETRY_S):
            self.assertTrue(co.retry(p, now=100.0))
            self.assertEqual(co.next_due(), 100.0 + wait)
            (p,) = co.pop_due(100.0 + wait)
            self.assertEqual(p.attempt, i + 1)
        self.assertFalse(co.retry(p, now=1000.0))

    def test_payloads(self):
        self.assertEqual(push.parse('{"a":7,"s":12,"x":["sick_asked"],"o":3}'), (7, 12, ["sick_asked"], 3))
        self.assertEqual(push.parse('{"a":7,"s":null,"x":[],"o":null}'), (7, None, [], None))
        for bad in ("", "x", "[]", '{"a":"7"}', '{"a":0}', '{"a":true}', '{"a":7,"s":-1}', '{"a":7,"x":"break"}',
                    '{"a":7,"x":["a b"]}', '{"a":7,"o":"me"}'):
            self.assertIsNone(push.parse(bad), bad)

    def test_message_data(self):
        self.assertEqual(push.Push(7, 12, ["break", "decision"], None).data(),
                         {"t": "changes", "seq": 12, "alerts": "break,decision"})
        self.assertEqual(push.Push(7, None, [], None).data(), {"t": "changes"})


if __name__ == "__main__":
    unittest.main()
