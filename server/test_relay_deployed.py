"""Run: python3 server/test_relay_deployed.py  (standard library only)

The relay that runs on the server (relay_deployed.py). test_relay.py covers relay.py, which was never deployed."""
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
import relay_deployed as relay  # noqa: E402

CH = "dd_" + "a" * 40


class DeployedRelayTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        relay.DATA = self.dir.name
        relay.channels.clear()
        relay.rate.clear()
        self.server = relay.ThreadingHTTPServer(("127.0.0.1", 0), relay.Handler)
        self.server.daemon_threads = True
        self.base = "http://127.0.0.1:%d" % self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.dir.cleanup()

    def put(self, device, body="x", channel=CH):
        req = urllib.request.Request(f"{self.base}/c/{channel}/{device}", data=body.encode(), method="PUT")
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                return r.status, json.load(r)
        except urllib.error.HTTPError as e:
            with e:
                return e.code, json.load(e)

    def get(self, me, since=0, wait=0):
        with urllib.request.urlopen(f"{self.base}/c/{CH}?me={me}&since={since}&wait={wait}", timeout=10) as r:
            return json.load(r)["items"]

    def test_each_phone_gets_only_the_other_ones_newest_state(self):
        t1 = self.put("PhoneA", "a1")[1]["ts"]
        t2 = self.put("PhoneA", "a2")[1]["ts"]
        self.assertGreater(t2, t1)
        self.assertEqual([("PhoneA", "a2")], [(i["from"], i["body"]) for i in self.get("PhoneB")])
        self.assertEqual([], self.get("PhoneA"))
        self.assertEqual([], self.get("PhoneB", since=t2))

    def test_a_waiting_phone_is_woken_by_a_new_state(self):
        threading.Timer(0.3, lambda: self.put("PhoneB", "late")).start()
        start = time.time()
        self.assertEqual("late", self.get("PhoneA", wait=5)[0]["body"])
        self.assertLess(time.time() - start, 3)

    def test_states_survive_a_restart(self):
        self.put("PhoneA", "kept")
        relay.channels.clear()  # as after a restart: only the files are left
        self.assertEqual("kept", self.get("PhoneB")[0]["body"])

    def test_the_seventh_phone_on_a_code_gets_403(self):
        """The app turns this answer into "This code was used on too many phones" (SyncFail)."""
        for i in range(relay.MAX_DEVICES_PER_CHANNEL):
            self.assertEqual(200, self.put(f"Dev{i:04d}")[0])
        self.assertEqual(403, self.put("OneTooMany")[0])
        self.assertEqual(200, self.put("Dev0000")[0])

    def test_bad_input_is_refused(self):
        self.assertEqual(404, self.put("PhoneA", channel="short")[0])
        self.assertEqual(404, self.put("bad-id!")[0])
        self.assertEqual(413, self.put("PhoneA", "x" * (relay.MAX_BODY + 1))[0])


if __name__ == "__main__":
    unittest.main()
