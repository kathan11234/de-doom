"""
Encrypts the free-text columns (reasons, notes, log text, phone numbers, location) before they
reach PostgreSQL, so a database dump or backup file holds no readable text (design doc section 9).

AES-256-GCM. Stored value: key_id (1 byte) || nonce (12) || ciphertext+tag. The key file has one
key per line, "<id 1..255> <base64url of 32 bytes>"; the last line is used for new values, every
line can still decrypt, so a key is rotated by adding a line. The additional data names the
table, column and account ("breaks.detail:42"): a value copied into another row does not open.

The key reaches the service through systemd LoadCredential (data_key); DEDOOM_DATA_KEY_FILE
names it in development. It is never in the repo, the database or the logs.
"""
import base64
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
for p in (os.path.join(HERE, "vendor"),):
    if os.path.isdir(p) and p not in sys.path:
        sys.path.insert(0, p)

from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # noqa: E402

NONCE = 12


class Box:
    def __init__(self, keys):
        """keys: list of (key_id, 32-byte key); the last one seals."""
        if not keys:
            raise ValueError("no keys")
        self.keys = {}
        for key_id, key in keys:
            if not 1 <= key_id <= 255 or len(key) != 32 or key_id in self.keys:
                raise ValueError("bad key")
            self.keys[key_id] = AESGCM(key)
        self.write_id = keys[-1][0]

    @classmethod
    def from_file(cls, path):
        keys = []
        with open(path, encoding="ascii") as f:
            for line in f:
                if not line.strip():
                    continue
                parts = line.split()
                if len(parts) != 2 or not parts[0].isdigit():
                    raise ValueError("bad key line")
                raw = parts[1]
                keys.append((int(parts[0]), base64.urlsafe_b64decode(raw + "=" * (-len(raw) % 4))))
        return cls(keys)

    @classmethod
    def from_env(cls, env=os.environ):
        if env.get("CREDENTIALS_DIRECTORY"):
            path = os.path.join(env["CREDENTIALS_DIRECTORY"], "data_key")
            if os.path.exists(path):
                return cls.from_file(path)
        if env.get("DEDOOM_DATA_KEY_FILE"):
            return cls.from_file(env["DEDOOM_DATA_KEY_FILE"])
        raise RuntimeError("no data key")

    def seal(self, text, aad):
        if not text:
            return None
        nonce = os.urandom(NONCE)
        ct = self.keys[self.write_id].encrypt(nonce, text.encode("utf-8"), aad.encode("utf-8"))
        return bytes([self.write_id]) + nonce + ct

    def open(self, blob, aad):
        if blob is None:
            return ""
        blob = bytes(blob)
        aes = self.keys.get(blob[0])
        if aes is None:
            raise ValueError("unknown key id")
        return aes.decrypt(blob[1:1 + NONCE], blob[1 + NONCE:], aad.encode("utf-8")).decode("utf-8")
