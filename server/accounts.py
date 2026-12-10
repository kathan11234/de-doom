"""
de-doom accounts: username + password sign-in and one encrypted backup per account.

The phone never sends the password. It derives two keys from it (PBKDF2-HMAC-SHA256, 600 000
rounds, salted with the username): a "proof" that is sent to this server, and a wrapping key that
never leaves the phone. The server keeps only a scrypt hash of the proof, the backup key wrapped
by the phone, and the encrypted backup. It can't read a backup or work out a password.

There is no email. A printable recovery code (20 characters, 100 bits) works like a second
password: its own proof and its own wrapped copy of the backup key. Lose both and the backup is
gone; that is the price of nobody else (including this server) being able to open it.

Standard library only (hashlib.scrypt, hmac.compare_digest, secrets).
"""
import base64
import hashlib
import hmac
import json
import os
import re
import secrets
import tempfile
import threading
import time

USER_RE = re.compile(r"^[a-z0-9][a-z0-9_.-]{2,31}$")
B64_RE = re.compile(r"^[A-Za-z0-9_-]{16,2048}$")  # unpadded base64url
BLOB_RE = re.compile(r"^[A-Za-z0-9_-]+$")

PROOF_BYTES = 32
MAX_BACKUP_CHARS = 700 * 1024  # base64url of the encrypted backup
SESSION_MS = 30 * 24 * 3600 * 1000
MAX_SESSIONS = 5
SCRYPT = {"n": 2 ** 14, "r": 8, "p": 1, "dklen": 32, "maxmem": 64 * 1024 * 1024}

# Wrong sign-ins (password or recovery code) per account: 4 are free, then the account waits
# 1 minute, doubling with each further wrong try, at most 1 hour. A right answer resets it.
FREE_FAILS = 4
LOCK_BASE_S = 60
LOCK_MAX_S = 3600
# Per address: at most 30 sign-in tries per 10 minutes and 5 new accounts per hour.
IP_WINDOW_S = 600
IP_MAX_TRIES = 30
SIGNUP_WINDOW_S = 3600
# Local tests make more than 5 throwaway accounts from 127.0.0.1; a real server leaves this unset.
SIGNUP_MAX = int(os.environ.get("DEDOOM_TEST_SIGNUP_MAX", "5"))


def b64(b):
    return base64.urlsafe_b64encode(b).decode().rstrip("=")


def unb64(s):
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def proof_ok(s):
    """A proof from the phone: exactly 32 bytes, base64url."""
    if not isinstance(s, str) or not B64_RE.match(s):
        return False
    try:
        return len(unb64(s)) == PROOF_BYTES
    except ValueError:
        return False


def wrapped_ok(s):
    return isinstance(s, str) and B64_RE.match(s) is not None and len(s) <= 256


class Accounts:
    def __init__(self, data_dir, clock=time.time):
        self.dir = os.path.join(data_dir, "accounts")
        self.lock = threading.Lock()
        self.clock = clock
        self.tries = {}  # (kind, ip) -> [times]
        self.dummy = self._hash(b"\0" * PROOF_BYTES)  # equal work for unknown names

    # ---------------- storage ----------------

    def _path(self, user):
        return os.path.join(self.dir, hashlib.sha256(user.encode()).hexdigest() + ".json")

    def _load(self, user):
        try:
            with open(self._path(user), encoding="utf-8") as f:
                rec = json.load(f)
            return rec if rec.get("user") == user else None
        except (OSError, ValueError):
            return None

    def _save(self, rec):
        """Atomic: a crash never leaves half an account."""
        os.makedirs(self.dir, exist_ok=True)
        fd, tmp = tempfile.mkstemp(dir=self.dir, prefix=".tmp-")
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(rec, f)
        os.replace(tmp, self._path(rec["user"]))

    def _now_ms(self):
        return int(self.clock() * 1000)

    # ---------------- secrets ----------------

    def _hash(self, proof, salt=None):
        salt = salt or secrets.token_bytes(16)
        h = hashlib.scrypt(proof, salt=salt, **SCRYPT)
        return {"salt": b64(salt), "hash": b64(h)}

    def _check(self, stored, proof_b64):
        h = hashlib.scrypt(unb64(proof_b64), salt=unb64(stored["salt"]), **SCRYPT)
        return hmac.compare_digest(h, unb64(stored["hash"]))

    def _new_session(self, rec, kind):
        token = secrets.token_urlsafe(32)
        now = self._now_ms()
        sessions = {k: v for k, v in rec.get("sessions", {}).items() if v["exp"] > now}
        if len(sessions) >= MAX_SESSIONS:  # drop the oldest
            for k in sorted(sessions, key=lambda k: sessions[k]["exp"])[: len(sessions) - MAX_SESSIONS + 1]:
                del sessions[k]
        sessions[hashlib.sha256(token.encode()).hexdigest()] = {"exp": now + SESSION_MS, "kind": kind}
        rec["sessions"] = sessions
        return token

    # ---------------- limits ----------------

    def _ip_allowed(self, kind, ip, window, most):
        t = self.clock()
        with self.lock:
            hits = [x for x in self.tries.get((kind, ip), []) if t - x < window]
            if len(hits) >= most:
                self.tries[(kind, ip)] = hits
                return False, int(window - (t - hits[0])) + 1
            hits.append(t)
            self.tries[(kind, ip)] = hits
            return True, 0

    def _locked_for(self, rec):
        left = rec.get("locked_until", 0) - self._now_ms()
        return (left + 999) // 1000 if left > 0 else 0

    def _failed(self, rec):
        rec["fails"] = rec.get("fails", 0) + 1
        extra = rec["fails"] - FREE_FAILS
        if extra > 0:
            rec["locked_until"] = self._now_ms() + min(LOCK_BASE_S * 2 ** (extra - 1), LOCK_MAX_S) * 1000
        self._save(rec)

    # ---------------- requests ----------------
    # Each returns (http status, json object). Wrong name and wrong password look the same.

    WRONG = (401, {"error": "wrong username or password"})

    def signup(self, ip, body):
        user = body.get("user")
        if not isinstance(user, str) or not USER_RE.match(user):
            return 400, {"error": "bad username"}
        if not (proof_ok(body.get("auth")) and proof_ok(body.get("rec_auth"))
                and wrapped_ok(body.get("wrapped_pw")) and wrapped_ok(body.get("wrapped_rec"))):
            return 400, {"error": "bad request"}
        ok, wait = self._ip_allowed("signup", ip, SIGNUP_WINDOW_S, SIGNUP_MAX)
        if not ok:
            return 429, {"error": "too many new accounts", "retry_after": wait}
        auth = self._hash(unb64(body["auth"]))
        rec_auth = self._hash(unb64(body["rec_auth"]))
        with self.lock:
            if self._load(user) is not None:
                return 409, {"error": "username taken"}
            rec = {
                "v": 1, "user": user, "created": self._now_ms(),
                "auth": auth, "rec": rec_auth,
                "wrapped_pw": body["wrapped_pw"], "wrapped_rec": body["wrapped_rec"],
                "fails": 0, "locked_until": 0, "sessions": {}, "backup": None,
            }
            token = self._new_session(rec, "password")
            self._save(rec)
        return 200, {"token": token}

    def login(self, ip, body, recovery=False):
        user = body.get("user")
        proof = body.get("rec_auth" if recovery else "auth")
        if not isinstance(user, str) or not USER_RE.match(user) or not proof_ok(proof):
            return 400, {"error": "bad request"}
        ok, wait = self._ip_allowed("login", ip, IP_WINDOW_S, IP_MAX_TRIES)
        if not ok:
            return 429, {"error": "too many tries", "retry_after": wait}
        with self.lock:
            rec = self._load(user)
            if rec is None:
                self._check(self.dummy, proof)  # same work as a real check
                return self.WRONG
            wait = self._locked_for(rec)
            if wait:
                return 429, {"error": "too many wrong tries", "retry_after": wait}
            if not self._check(rec["rec" if recovery else "auth"], proof):
                self._failed(rec)
                return self.WRONG
            rec["fails"] = 0
            rec["locked_until"] = 0
            token = self._new_session(rec, "recovery" if recovery else "password")
            self._save(rec)
            out = {"token": token, "backup": self._meta(rec)}
            out["wrapped"] = rec["wrapped_rec" if recovery else "wrapped_pw"]
            return 200, out

    def _session(self, user, token):
        """Caller holds the lock. Returns (record, session kind) or (None, None)."""
        if not isinstance(user, str) or not USER_RE.match(user) or not isinstance(token, str):
            return None, None
        rec = self._load(user)
        if rec is None:
            return None, None
        s = rec.get("sessions", {}).get(hashlib.sha256(token.encode()).hexdigest())
        if s is None or s["exp"] <= self._now_ms():
            return None, None
        return rec, s["kind"]

    NO_SESSION = (401, {"error": "signed out"})

    def _authorized_change(self, rec, kind, body):
        """Changing the password or recovery code needs a recovery sign-in or the current password."""
        if kind == "recovery":
            return True
        proof = body.get("auth")
        return proof_ok(proof) and self._check(rec["auth"], proof)

    def set_password(self, user, token, body):
        if not (proof_ok(body.get("new_auth")) and wrapped_ok(body.get("new_wrapped_pw"))):
            return 400, {"error": "bad request"}
        with self.lock:
            rec, kind = self._session(user, token)
            if rec is None:
                return self.NO_SESSION
            if not self._authorized_change(rec, kind, body):
                self._failed(rec)
                return self.WRONG
            rec["auth"] = self._hash(unb64(body["new_auth"]))
            rec["wrapped_pw"] = body["new_wrapped_pw"]
            # Every other phone is signed out; this one keeps a normal session.
            rec["sessions"] = {}
            new_token = self._new_session(rec, "password")
            self._save(rec)
        return 200, {"token": new_token}

    def set_recovery(self, user, token, body):
        if not (proof_ok(body.get("new_rec_auth")) and wrapped_ok(body.get("new_wrapped_rec"))):
            return 400, {"error": "bad request"}
        with self.lock:
            rec, kind = self._session(user, token)
            if rec is None:
                return self.NO_SESSION
            if not self._authorized_change(rec, kind, body):
                self._failed(rec)
                return self.WRONG
            rec["rec"] = self._hash(unb64(body["new_rec_auth"]))
            rec["wrapped_rec"] = body["new_wrapped_rec"]
            self._save(rec)
        return 200, {"ok": True}

    def logout(self, user, token):
        with self.lock:
            rec, _ = self._session(user, token)
            if rec is not None:
                rec["sessions"].pop(hashlib.sha256(token.encode()).hexdigest(), None)
                self._save(rec)
        return 200, {"ok": True}

    @staticmethod
    def _meta(rec):
        b = rec.get("backup")
        return None if not b else {"rev": b["rev"], "ts": b["ts"], "size": len(b["blob"])}

    def backup_meta(self, user, token):
        with self.lock:
            rec, _ = self._session(user, token)
            if rec is None:
                return self.NO_SESSION
            return 200, {"backup": self._meta(rec)}

    def backup_get(self, user, token):
        with self.lock:
            rec, _ = self._session(user, token)
            if rec is None:
                return self.NO_SESSION
            b = rec.get("backup")
            if not b:
                return 404, {"error": "no backup yet"}
            return 200, {"rev": b["rev"], "ts": b["ts"], "blob": b["blob"]}

    def backup_put(self, user, token, body):
        """Replaces the backup only if the phone saw the latest one (if_rev), so an old phone
        can't overwrite what a newer phone saved."""
        blob, if_rev = body.get("blob"), body.get("if_rev")
        if not isinstance(blob, str) or not BLOB_RE.match(blob) or len(blob) > MAX_BACKUP_CHARS:
            return 413 if isinstance(blob, str) and len(blob) > MAX_BACKUP_CHARS else 400, {"error": "bad backup"}
        if not isinstance(if_rev, int) or isinstance(if_rev, bool) or if_rev < 0:
            return 400, {"error": "bad request"}
        with self.lock:
            rec, _ = self._session(user, token)
            if rec is None:
                return self.NO_SESSION
            cur = rec.get("backup") or {"rev": 0, "ts": 0}
            if cur["rev"] != if_rev:
                return 409, {"error": "newer backup exists", "backup": self._meta(rec)}
            rec["backup"] = {"rev": cur["rev"] + 1, "ts": self._now_ms(), "blob": blob}
            self._save(rec)
            return 200, {"rev": rec["backup"]["rev"], "ts": rec["backup"]["ts"]}
