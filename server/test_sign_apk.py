"""Tests for the APK check in apk-signing/dedoom-sign-apk (package, versionCode, not debuggable), on
synthetic APKs. Runs the check exactly as the script holds it; no Java, no keys.

    python server/test_sign_apk.py
"""
import io
import os
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "apk-signing", "dedoom-sign-apk")
ANDROID = "http://schemas.android.com/apk/res/android"
NONE = 0xFFFFFFFF


def check_code():
    with open(SCRIPT, encoding="utf-8") as f:
        text = f.read()
    start = text.index("<<'APKCHECK'")
    body = text[text.index("\n", start) + 1:text.index("\nAPKCHECK\n")]
    return text, body


def pool(strings, utf8):
    data, offsets = b"", []
    for s in strings:
        offsets.append(len(data))
        if utf8:
            b = s.encode()
            data += bytes([len(s), len(b)]) + b + b"\0"
        else:
            data += struct.pack("<H", len(s)) + s.encode("utf-16-le") + b"\0\0"
    data += b"\0" * (-len(data) % 4)
    head = 28
    start = head + 4 * len(strings)
    body = b"".join(struct.pack("<I", o) for o in offsets) + data
    return struct.pack("<HHIIIIII", 0x0001, head, head + len(body), len(strings), 0, 0x100 if utf8 else 0, start, 0) + body


def element(name, attrs):
    a = b"".join(struct.pack("<IIIHBBI", ns, n, raw, 8, 0, t, v) for ns, n, raw, t, v in attrs)
    ext = struct.pack("<IIHHHHHH", NONE, name, 20, 20, len(attrs), 0, 0, 0)
    return struct.pack("<HHIII", 0x0102, 16, 16 + len(ext) + len(a), 1, NONE) + ext + a


def end(name):
    return struct.pack("<HHIIIII", 0x0103, 16, 24, 1, NONE, NONE, name)


def manifest(pkg="com.dedoom.app.spaceqa", vc=63, debuggable=None, utf8=False):
    """debuggable: None (absent), True/False, or "ref" (a resource reference)."""
    s = ["versionCode", "debuggable", "package", "manifest", "application", ANDROID, pkg]
    ids = struct.pack("<II", 0x0101021B, 0x0101000F)
    resmap = struct.pack("<HHI", 0x0180, 8, 8 + len(ids)) + ids
    m = element(3, [(NONE, 2, 6, 0x03, 6), (5, 0, NONE, 0x10, vc)])
    app_attrs = []
    if debuggable is not None:
        app_attrs.append((5, 1, NONE, 0x01, 0x7F050001) if debuggable == "ref"
                         else (5, 1, NONE, 0x12, NONE if debuggable else 0))
    body = pool(s, utf8) + resmap + m + element(4, app_attrs) + end(4) + end(3)
    return struct.pack("<HHI", 0x0003, 8, 8 + len(body)) + body


def apk(xml):
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w") as z:
        z.writestr("AndroidManifest.xml", xml)
        z.writestr("classes.dex", b"dex\n")
    return b.getvalue()


class ApkCheck(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="dedoom-apk-")
        _, self.code = check_code()

    def tearDown(self):
        import shutil
        shutil.rmtree(self.dir, True)

    def check(self, data, pkg="com.dedoom.app.spaceqa", vc="63"):
        path = os.path.join(self.dir, "in.apk")
        with open(path, "wb") as f:
            f.write(data)
        r = subprocess.run([sys.executable, "-I", "-", path, pkg, vc], input=self.code, capture_output=True, text=True)
        return r.returncode, r.stderr.strip()

    def test_a_release_build_passes(self):
        for utf8 in (False, True):
            self.assertEqual(0, self.check(apk(manifest(utf8=utf8)))[0])
            self.assertEqual(0, self.check(apk(manifest(debuggable=False, utf8=utf8)))[0])

    def test_wrong_package_is_refused(self):
        code, err = self.check(apk(manifest(pkg="com.dedoom.app")))
        self.assertEqual(1, code)
        self.assertIn("package is 'com.dedoom.app', expected 'com.dedoom.app.spaceqa'", err)

    def test_debuggable_is_refused(self):
        for utf8 in (False, True):
            code, err = self.check(apk(manifest(debuggable=True, utf8=utf8)))
            self.assertEqual(1, code)
            self.assertIn("debuggable", err)
        code, err = self.check(apk(manifest(debuggable="ref")))
        self.assertEqual((1, True), (code, "can't tell" in err))

    def test_other_version_code_is_refused(self):
        self.assertEqual(1, self.check(apk(manifest(vc=62)))[0])

    def test_not_an_apk_is_refused(self):
        self.assertEqual(1, self.check(b"not a zip")[0])
        self.assertEqual(1, self.check(apk(b"<manifest/>"))[0])  # text XML: not what aapt2 makes
        self.assertEqual(1, self.check(apk(manifest()[:40]))[0])  # cut short

    def test_the_check_runs_before_signing_and_stops_the_script(self):
        text, _ = check_code()
        self.assertLess(text.index("<<'APKCHECK'"), text.index("as sign "))
        self.assertIn("<<'APKCHECK' || { echo", text)


if __name__ == "__main__":
    unittest.main()
