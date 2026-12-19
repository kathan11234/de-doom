"""Tests for the backup scripts (db/backup.sh, db/backup_status.py, db/dump_sums.py) and the owner's
GET /a/backup-status. Synthetic data only.

    python server/test_backups.py

Needs no database. With DEDOOM_PG_MIGRATE + PGPASSFILE (server/db/dev_db.sh) and pg_dump/pg_restore on
PATH, it also runs a whole backup.sh against the test database (age replaced by a stand-in). The
backup.sh tests need a POSIX sh (Git Bash on Windows).
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
DB_DIR = os.path.join(HERE, "db")
sys.path.insert(0, HERE)
sys.path.insert(0, DB_DIR)
import accounts as A  # noqa: E402
import backup_status  # noqa: E402

try:
    from fastapi.testclient import TestClient

    import account_routes
except ImportError:
    TestClient = account_routes = None

SH = shutil.which("sh")
PG = bool(os.environ.get("DEDOOM_PG_MIGRATE")) and shutil.which("pg_dump") and shutil.which("pg_restore")


def b64(n):
    return A.b64(os.urandom(n))


class Clock:
    def __init__(self):
        self.t = time.time()

    def __call__(self):
        return self.t


class StatusFile(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="dedoom-status-")
        self.path = os.path.join(self.dir, "sub", "backup-status.json")
        self.addCleanup(shutil.rmtree, self.dir, True)

    def run_status(self, *args):
        env = dict(os.environ, DEDOOM_BACKUP_STATUS_FILE=self.path)
        subprocess.run([sys.executable, "-I", os.path.join(DB_DIR, "backup_status.py"), *args], env=env,
                       check=True, capture_output=True)
        return backup_status.read(self.path)

    def test_success_then_failure_keeps_both(self):
        s = self.run_status("success", "--file", "dedoom_accounts-x.dump.age")
        self.assertIsInstance(s["last_success_at"], int)
        self.assertEqual(("dedoom_accounts-x.dump.age", None, None), (s["last_file"], s["last_failure_at"], s["last_warning"]))
        f = self.run_status("failure", "pg_dump failed\nwith\x07 noise " + "x" * 500)
        self.assertEqual(s["last_success_at"], f["last_success_at"])
        self.assertGreaterEqual(f["last_failure_at"], s["last_success_at"])
        self.assertTrue(f["last_error"].startswith("pg_dump failed with  noise"))
        self.assertEqual(backup_status.MAX_TEXT, len(f["last_error"]))
        w = self.run_status("success", "--file", "y", "--warning", "no off-server copy")
        self.assertEqual(("no off-server copy", f["last_error"]), (w["last_warning"], w["last_error"]))
        if os.name == "posix":
            self.assertEqual(0o644, os.stat(self.path).st_mode & 0o777)

    def test_the_alert_does_not_replace_a_fresh_specific_reason(self):
        self.run_status("failure", "age 1.1.1 is too old")
        s = self.run_status("failure", "dedoom-accounts-backup.service failed", "--unless-recent", "300")
        self.assertEqual("age 1.1.1 is too old", s["last_error"])
        s = self.run_status("failure", "dedoom-accounts-cleanup.service failed")
        self.assertEqual("dedoom-accounts-cleanup.service failed", s["last_error"])

    def test_a_broken_file_reads_as_empty(self):
        os.makedirs(os.path.dirname(self.path))
        with open(self.path, "w") as f:
            f.write("[not an object")
        self.assertEqual({k: None for k in backup_status.FIELDS}, backup_status.read(self.path))


@unittest.skipIf(TestClient is None, "needs fastapi and httpx")
class OwnerBackupStatus(unittest.TestCase):
    """GET /a/backup-status: the owner's account only; everyone else can't tell the route exists."""

    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="dedoom-owner-")
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.owner_file = os.path.join(self.dir, "owner")
        self.status_file = os.path.join(self.dir, "backup-status.json")
        for k, v in (("DEDOOM_OWNER_FILE", self.owner_file), ("DEDOOM_BACKUP_STATUS_FILE", self.status_file)):
            self.addCleanup(os.environ.pop, k, None)
            os.environ[k] = v
        self.clock = Clock()
        self.client = TestClient(account_routes.create_app(A.Accounts(A.MemoryStore(), clock=self.clock)),
                                 headers={"X-Forwarded-For": "10.8.0.1"})
        self.owner = self.signup("boss_owner")
        self.other = self.signup("someone_else")
        with open(self.owner_file, "w") as f:
            f.write("boss_owner\n")

    def signup(self, user):
        r = self.client.post("/a/signup", json={"user": user, "auth": b64(32), "rec_auth": b64(32),
                                                "wrapped_pw": b64(60), "wrapped_rec": b64(60)})
        self.assertEqual(200, r.status_code, r.text)
        return {"X-User": user, "Authorization": "Bearer " + r.json()["token"]}

    def status(self, headers=None):
        r = self.client.get("/a/backup-status", headers=headers or {})
        return r.status_code, r.json()

    def write_status(self, **fields):
        with open(self.status_file, "w") as f:
            json.dump(fields, f)

    def now_ms(self):
        return int(self.clock.t * 1000)

    def test_owner_sees_a_recent_good_backup(self):
        self.write_status(last_success_at=self.now_ms() - 3600_000, last_failure_at=self.now_ms() - 86400_000 * 3,
                          last_error="old trouble", last_file="dedoom_accounts-1.dump.age", last_warning=None)
        code, out = self.status(self.owner)
        self.assertEqual(200, code)
        self.assertEqual({"ok": True, "problem": None, "last_success_at": self.now_ms() - 3600_000,
                          "last_failure_at": self.now_ms() - 86400_000 * 3, "last_error": "old trouble",
                          "last_file": "dedoom_accounts-1.dump.age", "last_warning": None, "now": self.now_ms()}, out)

    def test_owner_is_warned_of_a_failure_a_missed_day_or_no_backup(self):
        self.write_status(last_success_at=self.now_ms() - 7200_000, last_failure_at=self.now_ms() - 60_000,
                          last_error="age 1.1.1 is too old")
        self.assertEqual((False, "the last backup failed", "age 1.1.1 is too old"),
                         (lambda o: (o["ok"], o["problem"], o["last_error"]))(self.status(self.owner)[1]))
        self.write_status(last_success_at=self.now_ms() - 40 * 3600_000)
        self.assertEqual((False, "no backup for 40 hours"), (lambda o: (o["ok"], o["problem"]))(self.status(self.owner)[1]))
        os.remove(self.status_file)
        code, out = self.status(self.owner)
        self.assertEqual((200, False, "no backup recorded", None), (code, out["ok"], out["problem"], out["last_success_at"]))

    def test_everyone_else_gets_not_found(self):
        self.write_status(last_success_at=self.now_ms())
        unknown = self.client.get("/a/no-such-route", headers=self.other)
        self.assertEqual((404, unknown.json()), self.status(self.other))
        self.assertEqual((404, unknown.json()), self.status())  # not signed in
        self.assertEqual((404, unknown.json()), self.status({"X-User": "boss_owner", "Authorization": "Bearer nope"}))

    def test_no_owner_file_means_nobody(self):
        self.write_status(last_success_at=self.now_ms())
        os.remove(self.owner_file)
        self.assertEqual(404, self.status(self.owner)[0])
        for bad in ("", "Boss Owner\n", "\n\nboss_owner\n"):
            with open(self.owner_file, "w") as f:
                f.write(bad)
            self.assertEqual(404, self.status(self.owner)[0], repr(bad))

    def test_read_only(self):
        for method in ("POST", "PUT"):
            self.assertEqual(404, self.client.request(method, "/a/backup-status", headers=self.owner, json={}).status_code)


class Sums(unittest.TestCase):
    def test_format_and_parse(self):
        try:
            import dump_sums
        except ImportError:
            self.skipTest("needs psycopg")
        text = dump_sums.format_sums([("accounts", 2, "a" * 32), ("backups", 0, "d41d8cd98f00b204e9800998ecf8427e")])
        self.assertEqual({"accounts": (2, "a" * 32), "backups": (0, "d41d8cd98f00b204e9800998ecf8427e")},
                         dump_sums.parse_sums(text))
        with self.assertRaises(ValueError):
            dump_sums.parse_sums("accounts 2 x\n")


AGE_STUB = """#!/bin/sh
# Stand-in for age in tests: prints a version, "encrypts" by copying.
case "$1" in
  --version) echo "{version}"; exit 0 ;;
esac
{encrypt}
if [ "$1" = "-a" ]; then cat > /dev/null; echo "-----BEGIN AGE ENCRYPTED FILE-----"; echo x; exit 0; fi
# age -R PUB -o OUT IN
cp "$5" "$4"
"""


@unittest.skipUnless(SH, "needs a POSIX sh")
class BackupScript(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="dedoom-backup-")
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.etc = os.path.join(self.dir, "etc")
        os.makedirs(self.etc)
        with open(os.path.join(self.etc, "backup.age.pub"), "w") as f:
            f.write("age1pq1example\n")
        self.status_file = os.path.join(self.dir, "status.json")
        self.out = os.path.join(self.dir, "backups")

    def age(self, version, encrypt_ok=True):
        path = os.path.join(self.dir, "age")
        with open(path, "w", newline="\n") as f:
            f.write(AGE_STUB.replace("{version}", version).replace(
                "{encrypt}", "" if encrypt_ok else 'echo "age: error: unknown recipient type: age1pq1" >&2; exit 1'))
        os.chmod(path, 0o755)
        return path

    def backup(self, age, **env):
        e = dict(os.environ, DEDOOM_ETC=self.etc, DEDOOM_BACKUP_DIR=self.out, DEDOOM_AGE=age,
                 DEDOOM_PYTHON=sys.executable, DEDOOM_BACKUP_STATUS_FILE=self.status_file, **env)
        return subprocess.run([SH, os.path.join(DB_DIR, "backup.sh")], env=e, capture_output=True, text=True)

    def test_old_age_stops_before_dumping(self):
        r = self.backup(self.age("v1.1.1"))
        self.assertEqual(1, r.returncode, r.stderr)
        self.assertIn("too old", r.stderr)
        self.assertFalse(os.path.exists(self.out))  # nothing dumped
        s = backup_status.read(self.status_file)
        self.assertIn("age 1.1.1 is too old for the post-quantum backup key", s["last_error"])
        self.assertIsNone(s["last_success_at"])

    def test_unreadable_age_version_stops(self):
        r = self.backup(self.age("(devel)"))
        self.assertEqual(1, r.returncode)
        self.assertIn("can't read the age version", backup_status.read(self.status_file)["last_error"])

    def test_age_that_cannot_use_the_key_stops(self):
        r = self.backup(self.age("v1.3.1", encrypt_ok=False))
        self.assertEqual(1, r.returncode, r.stderr)
        err = backup_status.read(self.status_file)["last_error"]
        self.assertIn("can't encrypt", err)
        self.assertIn("unknown recipient type", err)

    def test_missing_key_refuses(self):
        os.remove(os.path.join(self.etc, "backup.age.pub"))
        r = self.backup(self.age("v1.3.1"))
        self.assertEqual(1, r.returncode)
        self.assertIn("refusing to write a plain dump", backup_status.read(self.status_file)["last_error"])

    def test_a_failure_after_the_preflight_is_recorded_with_its_step(self):
        r = self.backup(self.age("1.3.0"), DEDOOM_PG_MIGRATE="host=127.0.0.1 port=1 dbname=x user=x connect_timeout=2")
        self.assertNotEqual(0, r.returncode)
        self.assertIn("backup failed while dumping the database", backup_status.read(self.status_file)["last_error"])
        self.assertEqual([], [n for n in os.listdir(self.out) if n.endswith(".part")])  # no plain dump left

    @unittest.skipUnless(PG, "needs the test database (DEDOOM_PG_MIGRATE, PGPASSFILE) and pg_dump/pg_restore")
    def test_whole_backup_with_sums_of_the_same_snapshot(self):
        r = self.backup(self.age("v1.3.1"))
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn("WARNING: no off-server copy", r.stdout)
        names = sorted(os.listdir(self.out))
        self.assertEqual(2, len(names), names)
        dump, sums = [os.path.join(self.out, n) for n in names]
        self.assertTrue(sums.endswith(".dump.age.sums") and dump == sums[:-5])
        import dump_sums
        with open(sums, encoding="utf-8") as f:
            recorded = dump_sums.parse_sums(f.read())
        self.assertIn("accounts", recorded)
        live = subprocess.run([sys.executable, "-I", os.path.join(DB_DIR, "dump_sums.py"), "sums"],
                              capture_output=True, text=True, check=True).stdout
        self.assertEqual(recorded, dump_sums.parse_sums(live))  # nothing else wrote meanwhile
        subprocess.run(["pg_restore", "--list", dump], check=True, capture_output=True)  # the stand-in age copied it
        s = backup_status.read(self.status_file)
        self.assertEqual((os.path.basename(dump), None), (s["last_file"], s["last_error"]))
        self.assertIn("no off-server copy", s["last_warning"])


if __name__ == "__main__":
    unittest.main()
