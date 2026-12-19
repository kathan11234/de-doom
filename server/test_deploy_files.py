"""Tests for the deploy list (deploy-files.txt) and deploy.sh. No database, no server.

    python server/test_deploy_files.py

The deploy.sh tests need a POSIX sh (Git Bash on Windows); they run it against a temporary folder with
stand-ins for python3, psql, systemctl and curl.
"""
import ast
import os
import re
import shutil
import subprocess
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SH = shutil.which("sh")


def manifest():
    out = []
    with open(os.path.join(HERE, "deploy-files.txt"), encoding="utf-8") as f:
        for line in f:
            line = line.split("#", 1)[0].strip()
            if line:
                out.append(line)
    return out


def local_imports(path):
    """Top-level names of every module [path] imports (anywhere in it, also inside functions)."""
    with open(path, encoding="utf-8") as f:
        tree = ast.parse(f.read(), path)
    names = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            names.update(a.name.split(".")[0] for a in node.names)
        elif isinstance(node, ast.ImportFrom) and node.level == 0 and node.module:
            names.add(node.module.split(".")[0])
    return names


class DeployList(unittest.TestCase):
    def test_every_listed_file_exists(self):
        for f in manifest():
            self.assertTrue(os.path.isfile(os.path.join(HERE, f)), f)

    def test_every_local_module_a_listed_module_imports_is_listed(self):
        files = manifest()
        listed = {f[:-3] for f in files if f.endswith(".py")}
        local = {n[:-3] for n in os.listdir(HERE) if n.endswith(".py")}
        missing = {}
        for f in files:
            if f.endswith(".py"):
                for name in local_imports(os.path.join(HERE, f)) & local:
                    if name not in listed:
                        missing.setdefault(name, []).append(f)
        self.assertEqual({}, missing, "imported but not in deploy-files.txt (a fresh deploy would fail)")
        self.assertIn("partner_controls", listed)  # the one README's old list forgot

    def test_tests_and_the_relay_are_not_deployed_with_the_api(self):
        for f in manifest():
            self.assertFalse(os.path.basename(f).startswith("test_"), f)
        self.assertNotIn("relay.py", manifest())

    def test_what_the_units_run_is_deployed(self):
        files = set(manifest())
        db = {"db/" + n for n in os.listdir(os.path.join(HERE, "db"))}
        units = [f for f in files if f.endswith((".service", ".timer"))]
        self.assertIn("dedoom-backup-alert@.service", units)
        for u in units:
            with open(os.path.join(HERE, u), encoding="utf-8") as f:
                text = f.read()
            for path in re.findall(r"/opt/dedoom-accounts/(\S+)", text):
                self.assertIn(path, files | db, f"{u} runs {path}")
            for other in re.findall(r"^OnFailure=(\S+?)%n\.service$", text, re.M):
                self.assertIn(other + ".service", files, u)


@unittest.skipUnless(SH, "needs a POSIX sh")
class DeployScript(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="dedoom-deploy-")
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.target = os.path.join(self.dir, "opt", "dedoom-accounts")
        self.units = os.path.join(self.dir, "units")
        self.etc = os.path.join(self.dir, "etc")
        for d in (self.units, self.etc):
            os.makedirs(d)
        self.log = os.path.join(self.dir, "log")
        self.bin = os.path.join(self.dir, "bin")
        os.makedirs(self.bin)
        self.stub("python3", 'echo "python $*" >> "$LOG"')
        self.stub("psql", 'echo "psql $*" >> "$LOG"; echo "${SCHEMA:-8}"')
        self.stub("systemctl", 'echo "systemctl $*" >> "$LOG"; [ "$1" != is-enabled ] || exit "${PUSH_OFF:-0}"')
        self.stub("curl", 'echo "curl $*" >> "$LOG"; echo "{\\"ok\\": ${HEALTHY:-true}, \\"store\\": \\"postgres\\"}"')

    def stub(self, name, body):
        path = os.path.join(self.bin, name)
        with open(path, "w", newline="\n") as f:
            f.write("#!/bin/sh\n" + body + "\n")
        os.chmod(path, 0o755)

    def deploy(self, *args, **env):
        e = dict(os.environ, LOG=self.log, DEDOOM_DEPLOY_TEST="1", DEDOOM_SYSTEMD_DIR=self.units,
                 DEDOOM_ETC=self.etc, DEDOOM_BACKUP_DIR=os.path.join(self.dir, "backups"),
                 DEDOOM_STATE_DIR=os.path.join(self.dir, "state"), DEDOOM_HEALTH_TRIES="2",
                 DEDOOM_PYTHON=os.path.join(self.bin, "python3"), DEDOOM_PSQL=os.path.join(self.bin, "psql"),
                 DEDOOM_SYSTEMCTL=os.path.join(self.bin, "systemctl"), DEDOOM_CURL=os.path.join(self.bin, "curl"), **env)
        r = subprocess.run([SH, os.path.join(HERE, "deploy.sh"), *args], env=e, capture_output=True, text=True)
        log = []
        if os.path.exists(self.log):
            with open(self.log, encoding="utf-8") as f:
                log = f.read().splitlines()
        return r, log

    def test_dry_run_changes_nothing(self):
        r, log = self.deploy(self.target, DRY_RUN="1")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn("would: install partner_controls.py as", r.stdout)
        self.assertIn("db/migrate.py --dry-run", r.stdout)
        self.assertFalse(os.path.exists(self.target))
        self.assertFalse(os.path.exists(self.target + ".staging"))
        self.assertEqual([], os.listdir(self.units))
        self.assertEqual([], [x for x in log if not x.startswith("systemctl is-enabled")])

    def test_deploy_installs_migrates_and_restarts_in_order(self):
        r, log = self.deploy(self.target)
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        for f in manifest():
            if not f.endswith((".service", ".timer")):
                self.assertTrue(os.path.isfile(os.path.join(self.target, f)), f)
        for f in ("db/migrate.py", "db/backup.sh", "db/dump_sums.py", "db/migrations/001_accounts.sql"):
            with open(os.path.join(self.target, f), "rb") as fh:
                self.assertNotIn(b"\r", fh.read(), f)  # whatever line ends the checkout has
        self.assertFalse(os.path.exists(os.path.join(self.target, "db", "dev_db.sh")))
        self.assertIn("dedoom-backup-alert@.service", os.listdir(self.units))
        self.assertFalse(os.path.exists(self.target + ".staging"))
        self.assertTrue(os.path.exists(os.path.join(self.etc, "owner")))
        steps = [x for x in log if not x.startswith("systemctl is-")]
        self.assertTrue(steps[0].startswith("python -I ") and steps[0].endswith("migrate.py --dry-run"), steps)
        self.assertTrue(steps[1].endswith("migrate.py"), steps)
        self.assertTrue(steps[2].startswith("psql "), steps)
        self.assertEqual(["systemctl daemon-reload", "systemctl restart dedoom-api", "systemctl restart dedoom-push"],
                         steps[3:6])
        self.assertTrue(steps[6].startswith("curl "), steps)
        self.assertIn("deployed to", r.stdout)

    def test_schema_mismatch_stops_before_anything_is_installed(self):
        r, log = self.deploy(self.target, SCHEMA="7")
        self.assertEqual(1, r.returncode)
        self.assertIn("schema 7, the code expects 8", r.stderr)
        self.assertFalse(os.path.exists(os.path.join(self.target, "api.py")))
        self.assertFalse(any(x.startswith("systemctl restart") for x in log))

    def test_unhealthy_api_fails_the_deploy(self):
        r, _ = self.deploy(self.target, HEALTHY="false", PUSH_OFF="1")
        self.assertEqual(1, r.returncode)
        self.assertIn("dedoom-api isn't healthy", r.stderr)
        self.assertIn("dedoom-push isn't enabled", r.stdout)


if __name__ == "__main__":
    unittest.main()
