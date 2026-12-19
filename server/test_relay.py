"""Run: python3 server/test_relay.py  (standard library only)"""
import json
import os
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import relay  # noqa: E402

CH = "dd_" + "a" * 40
CH2 = "dd_" + "b" * 40


class RelayTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        # An old-format channel file, to check it is imported into the database.
        with open(os.path.join(self.dir, CH2 + ".json"), "w") as f:
            json.dump({"OldPhone": {"ts": relay.now_ms(), "body": "old"}}, f)
        relay.rate.clear()
        relay.last_cleanup = 0.0
        self.server = relay.make_server("127.0.0.1", 0, self.dir)
        self.base = "http://127.0.0.1:%d" % self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        relay.db.close()

    def put(self, channel, device, body="x"):
        req = urllib.request.Request(f"{self.base}/c/{channel}/{device}", data=body.encode(), method="PUT")
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                return r.status, json.load(r)
        except urllib.error.HTTPError as e:
            return e.code, json.load(e)

    def get(self, channel, me, since=0, wait=0):
        with urllib.request.urlopen(f"{self.base}/c/{channel}?me={me}&since={since}&wait={wait}", timeout=10) as r:
            return json.load(r)["items"]

    def test_partner_sees_only_the_other_device(self):
        self.assertEqual(self.put(CH, "PhoneA", "a1")[0], 200)
        self.assertEqual(self.put(CH, "PhoneB", "b1")[0], 200)
        items = self.get(CH, "PhoneA")
        self.assertEqual([(i["from"], i["body"]) for i in items], [("PhoneB", "b1")])
        # Nothing newer than what A already has.
        self.assertEqual(self.get(CH, "PhoneA", since=items[0]["ts"]), [])

    def test_ts_always_grows_per_device(self):
        t1 = self.put(CH, "PhoneA", "1")[1]["ts"]
        t2 = self.put(CH, "PhoneA", "2")[1]["ts"]
        self.assertGreater(t2, t1)
        self.assertEqual(self.get(CH, "PhoneB")[0]["body"], "2")

    def test_long_poll_wakes_on_put(self):
        threading.Timer(0.3, lambda: self.put(CH, "PhoneB", "late")).start()
        start = time.time()
        items = self.get(CH, "PhoneA", wait=5)
        self.assertEqual(items[0]["body"], "late")
        self.assertLess(time.time() - start, 3)

    def test_device_cap(self):
        for i in range(relay.MAX_DEVICES_PER_CHANNEL):
            self.assertEqual(self.put(CH, f"Dev{i:04d}")[0], 200)
        self.assertEqual(self.put(CH, "OneTooMany")[0], 403)
        self.assertEqual(self.put(CH, "Dev0000")[0], 200)  # an existing device can still send

    def test_channel_cap_counts_stored_channels(self):
        old = relay.MAX_CHANNELS
        relay.MAX_CHANNELS = 2  # CH2 was imported, so one more fits
        try:
            self.assertEqual(self.put(CH, "PhoneA")[0], 200)
            self.assertEqual(self.put("dd_" + "c" * 40, "PhoneA")[0], 507)
            self.assertEqual(self.put(CH, "PhoneB")[0], 200)
        finally:
            relay.MAX_CHANNELS = old

    def test_old_json_store_is_imported_once(self):
        self.assertEqual(self.get(CH2, "Me")[0]["body"], "old")
        self.assertFalse(os.path.exists(os.path.join(self.dir, CH2 + ".json")))

    def test_busy_when_too_many_polls_wait(self):
        old = relay.waiters
        relay.waiters = relay.threading.BoundedSemaphore(1)
        relay.waiters.acquire()
        try:
            with self.assertRaises(urllib.error.HTTPError) as e:
                self.get(CH, "PhoneA", wait=5)
            self.assertEqual(e.exception.code, 503)
        finally:
            relay.waiters = old

    def test_expired_items_are_removed(self):
        with relay.lock:
            relay.db.execute("INSERT INTO items VALUES (?, ?, ?, ?)", (CH, "Dead", 1, "gone"))
        relay.last_cleanup = 0.0
        self.put(CH, "PhoneA")
        self.assertEqual([i["from"] for i in self.get(CH, "Me")], ["PhoneA"])

    def test_rate_limit_uses_the_last_forwarded_address(self):
        """Caddy appends the address it saw; a made-up first entry doesn't get a fresh allowance."""
        old = relay.PUTS_PER_MINUTE
        relay.PUTS_PER_MINUTE = 3
        try:
            codes = []
            for i in range(5):
                req = urllib.request.Request(f"{self.base}/c/{CH}/PhoneA", data=b"x", method="PUT",
                                             headers={"X-Forwarded-For": f"1.2.3.{i}, 10.0.0.7"})
                try:
                    with urllib.request.urlopen(req, timeout=5) as r:
                        codes.append(r.status)
                except urllib.error.HTTPError as e:
                    codes.append(e.code)
            self.assertEqual([200, 200, 200, 429, 429], codes)
            self.assertEqual(["10.0.0.7"], list(relay.rate))
        finally:
            relay.PUTS_PER_MINUTE = old

    def test_bad_input(self):
        self.assertEqual(self.put("short", "PhoneA")[0], 404)
        self.assertEqual(self.put(CH, "bad-id!")[0], 404)
        self.assertEqual(self.put(CH, "PhoneA", "x" * (relay.MAX_BODY + 1))[0], 413)


if __name__ == "__main__":
    unittest.main()
