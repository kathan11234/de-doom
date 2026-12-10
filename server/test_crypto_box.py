"""Tests for crypto_box.py (column encryption). No database.  python3 server/test_crypto_box.py"""
import base64
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from cryptography.exceptions import InvalidTag  # noqa: E402

from crypto_box import Box  # noqa: E402


def key_line(key_id):
    return f"{key_id} {base64.urlsafe_b64encode(os.urandom(32)).decode().rstrip('=')}\n"


def key_file(*lines):
    f = tempfile.NamedTemporaryFile("w", delete=False, suffix=".key")
    f.write("".join(lines))
    f.close()
    return f.name


AAD = "breaks.detail:42"


class BoxTest(unittest.TestCase):
    def setUp(self):
        self.k1 = key_line(1)
        self.box = Box.from_file(key_file(self.k1))

    def test_round_trip(self):
        blob = self.box.seal("woke up late · sick day", AAD)
        self.assertIsInstance(blob, bytes)
        self.assertNotIn(b"sick", blob)
        self.assertEqual(self.box.open(blob, AAD), "woke up late · sick day")

    def test_same_text_gives_different_blobs(self):
        self.assertNotEqual(self.box.seal("x", AAD), self.box.seal("x", AAD))

    def test_empty_is_null(self):
        self.assertIsNone(self.box.seal("", AAD))
        self.assertIsNone(self.box.seal(None, AAD))
        self.assertEqual(self.box.open(None, AAD), "")

    def test_blob_layout_is_key_id_nonce_ciphertext(self):
        blob = self.box.seal("abc", AAD)
        self.assertEqual(blob[0], 1)
        self.assertEqual(len(blob), 1 + 12 + 3 + 16)

    def test_old_key_still_opens_after_rotation(self):
        old = self.box.seal("before", AAD)
        rotated = Box.from_file(key_file(self.k1, key_line(2)))
        self.assertEqual(rotated.open(old, AAD), "before")
        self.assertEqual(rotated.seal("after", AAD)[0], 2)

    def test_other_row_aad_fails(self):
        blob = self.box.seal("secret", AAD)
        with self.assertRaises(InvalidTag):
            self.box.open(blob, "breaks.detail:43")

    def test_tampered_blob_fails(self):
        blob = bytearray(self.box.seal("secret", AAD))
        blob[-1] ^= 1
        with self.assertRaises(InvalidTag):
            self.box.open(bytes(blob), AAD)

    def test_unknown_key_id_fails(self):
        other = Box.from_file(key_file(key_line(7)))
        with self.assertRaises(ValueError):
            self.box.open(other.seal("x", AAD), AAD)

    def test_bad_key_file_refused(self):
        short = base64.urlsafe_b64encode(os.urandom(16)).decode()
        for bad in (f"1 {short}\n", "", "0 " + key_line(1)[2:], "x " + key_line(1)[2:]):
            with self.assertRaises(ValueError, msg=repr(bad[:4])):
                Box.from_file(key_file(bad))

    def test_from_env_prefers_systemd_credential(self):
        d = tempfile.mkdtemp()
        with open(os.path.join(d, "data_key"), "w") as f:
            f.write(self.k1)
        env = {"CREDENTIALS_DIRECTORY": d, "DEDOOM_DATA_KEY_FILE": "/nonexistent"}
        box = Box.from_env(env)
        self.assertEqual(box.open(self.box.seal("x", AAD), AAD), "x")

    def test_from_env_without_key_refuses(self):
        with self.assertRaises(RuntimeError):
            Box.from_env({})


if __name__ == "__main__":
    unittest.main()
