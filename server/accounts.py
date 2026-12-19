"""
de-doom accounts: username + password sign-in and one encrypted backup per account.

The phone never sends the password. It derives two keys from it (PBKDF2-HMAC-SHA256, 600 000
rounds, salted with the username): a "proof" that is sent to this server, and a wrapping key that
never leaves the phone. The server keeps only a scrypt hash of the proof, the backup key wrapped
by the phone, and the encrypted backup. It can't read a backup or work out a password.

There is no email. A printable recovery code (20 characters, 100 bits) works like a second
password: its own proof and its own wrapped copy of the backup key. Lose both and the backup is
gone; that is the price of nobody else (including this server) being able to open it.

The server keeps the latest backup plus the KEEP_VERSIONS before it, a log of security events
(no secrets; addresses cut to /24 or /48) and, per session, the phone's model name and when it
was last used.

Storage: PostgreSQL on the server (accounts_pg.py). MemoryStore below exists only so the rules
can be tested on a PC without a database; the service refuses to run on it unless told it's a test.
"""
import base64
import copy
import hashlib
import hmac
import ipaddress
import os
import re
import secrets
import threading
import time

USER_RE = re.compile(r"^[a-z0-9][a-z0-9_.-]{2,31}$")
B64_RE = re.compile(r"^[A-Za-z0-9_-]{16,2048}$")  # unpadded base64url
BLOB_RE = re.compile(r"^[A-Za-z0-9_-]+$")
DEVICE_RE = re.compile(r"^[A-Za-z0-9 ._()+-]{1,40}$")

PROOF_BYTES = 32
MAX_BACKUP_CHARS = 700 * 1024  # base64url of the encrypted backup
MAX_WRAPPED_CHARS = 256
SESSION_MS = 30 * 24 * 3600 * 1000  # a session ends after this long unused
SESSION_MAX_MS = 365 * 24 * 3600 * 1000  # and this long after sign-in, however much it is used
# A recovery sign-in (the recovery code) is only for setting a new password: it ends this long after
# sign-in and never slides. Once it has set a new recovery code it may only set the password (which
# signs out every session, this one too).
RECOVERY_SESSION_MS = 15 * 60 * 1000
MAX_SESSIONS = 5
KEEP_VERSIONS = 3  # older backups kept besides the latest
TOUCH_MS = 3600 * 1000  # "last used" is updated at most once an hour per session
EVENT_DAYS = 90  # security events are kept this long
REVOKED_KEEP_DAYS = 7  # signed-out sessions are deleted after this
SCRYPT = {"n": 2 ** 14, "r": 8, "p": 1, "dklen": 32, "maxmem": 64 * 1024 * 1024}  # about 16 MB each

# Wrong answers (password, recovery code, or the current password when changing secrets) are counted
# per username AND client network (net_key: the address, IPv6 by /64): 4 are free, then that network
# waits 1 minute, doubling with each further wrong try, at most 1 hour. Wrong tries from somewhere else
# never lock the owner out. A right answer from that network resets its count; a count idle for a day
# starts over.
FREE_FAILS = 4
LOCK_BASE_S = 60
LOCK_MAX_S = 3600
FAILS_FORGET_MS = 24 * 3600 * 1000
# All networks together: every ACCOUNT_FAILS wrong tries (since the last right answer) lock the name
# for ACCOUNT_LOCK_S, so many addresses can't guess fast either. Short, so it can't keep the owner out
# for long; a single address hits its own lock long before this.
ACCOUNT_FAILS = 50
ACCOUNT_LOCK_S = 900
# Unknown usernames are counted and locked exactly like real ones, so the "wait" reply doesn't tell
# which names exist. The counts live in memory (one API process); a restart forgets them.
#
# Per network: at most 30 sign-in tries per 10 minutes. New accounts: at most SIGNUP_MAX per network
# and SIGNUP_GLOBAL_MAX on the whole server, per hour. Many Indian mobile users share one IPv4 address
# (carrier-grade NAT), so the per-address cap is 30, not 5: friends or a class signing up together on
# one network stay well under it, while one address can still make at most 720 accounts a day. The
# global cap stops floods from many addresses: 300 an hour is far above this app's real sign-ups and
# bounds the cost of a flood (2 scrypt checks, about 0.1 s of CPU, and ~1 KB of rows per account).
IP_WINDOW_S = 600
IP_MAX_TRIES = 30
SIGNUP_WINDOW_S = 3600
# Local tests make many throwaway accounts from one address; a real server leaves this unset.
SIGNUP_MAX = int(os.environ.get("DEDOOM_TEST_SIGNUP_MAX", "30"))
SIGNUP_GLOBAL_MAX = int(os.environ.get("DEDOOM_SIGNUP_GLOBAL_MAX", str(max(300, SIGNUP_MAX))))
# At most this many scrypt checks at once (each takes about 16 MB and ~50 ms of one core).
KDF_CONCURRENCY = int(os.environ.get("DEDOOM_KDF_CONCURRENCY", "2"))
KDF_WAIT_S = 8

EVENT_KINDS = ("signup", "login", "login_failed", "recover", "recover_failed", "locked", "verify_failed",
               "password_changed", "recovery_changed", "logout", "signed_out_others", "deleted")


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
    return isinstance(s, str) and B64_RE.match(s) is not None and len(s) <= MAX_WRAPPED_CHARS


def device_of(body):
    """The phone's model name, if it sent a sensible one (shown in "signed in on")."""
    d = body.get("device") if isinstance(body, dict) else None
    return d if isinstance(d, str) and DEVICE_RE.match(d) else None


def ip_prefix(ip):
    """The address cut to its network (/24 for IPv4, /48 for IPv6): enough to spot abuse,
    not enough to point at one home."""
    try:
        a = ipaddress.ip_address(ip)
    except (ValueError, TypeError):
        return None
    if a.version == 6 and a.ipv4_mapped:
        a = a.ipv4_mapped
    return str(ipaddress.ip_network(f"{a}/{24 if a.version == 4 else 48}", strict=False))


def net_key(ip):
    """The client's network for limits: an IPv4 address as is, IPv6 by its /64 (one phone or one home
    gets a whole /64, so the address alone would be free to change)."""
    try:
        a = ipaddress.ip_address(ip)
    except (ValueError, TypeError):
        return str(ip)
    if a.version == 6 and a.ipv4_mapped:
        return str(a.ipv4_mapped)
    return str(ipaddress.ip_network(f"{a}/64", strict=False)) if a.version == 6 else str(a)


def token_hash(token):
    return hashlib.sha256(token.encode()).digest()


def lock_until_ms(fails, now_ms):
    """When a username + network with this many wrong tries may try again (0 = now)."""
    extra = fails - FREE_FAILS
    return now_ms + min(LOCK_BASE_S * 2 ** (extra - 1), LOCK_MAX_S) * 1000 if extra > 0 else 0


class Busy(Exception):
    """Too many password checks at once; the phone should try again shortly."""


# ---------------------------------------------------------------- storage
#
# An account, as a store returns it:
#   {"id", "user", "fails", "locked_until" (ms; old columns, no longer used for locking),
#    "cred": {"salt", "hash", "wrapped"}, "rec": {"salt", "hash", "wrapped"}}
# and from session() also "session_id", "session_created" (ms) and "rec_changed" (ms, when the
# recovery code last changed). salt/hash are bytes; wrapped is the phone's base64url text. Times are
# ms since 1970.
# Backup meta: {"rev", "ts", "size"} or None. Session: {"device", "kind", "created", "last_used", "current"}.


class MemoryStore:
    """Same behaviour as the PostgreSQL store, kept in memory. For tests only."""

    def __init__(self):
        self.lock = threading.Lock()
        self.accounts = {}  # user -> account dict (+ "sessions", "backup", "versions")
        self.events = []  # (account_id, kind, ip_prefix, at)
        self.next_id = 1

    def _by_id(self, account_id):
        for a in self.accounts.values():
            if a["id"] == account_id:
                return a
        return None

    @staticmethod
    def _public(a):
        return {k: copy.deepcopy(v) for k, v in a.items() if k not in ("sessions", "backup", "versions")}

    @staticmethod
    def _meta(b):
        return None if not b else {"rev": b["rev"], "ts": b["ts"], "size": len(b["blob"])}

    def _add_session(self, a, th, kind, now, exp, device):
        live = {k: v for k, v in a["sessions"].items()
                if v["exp"] > now and (v["revoked"] is None or v["revoked"] > now - REVOKED_KEEP_DAYS * 86400_000)}
        active = [k for k, v in live.items() if v["revoked"] is None]
        for k in sorted(active, key=lambda k: (live[k]["created"], live[k]["n"]))[: max(0, len(active) - MAX_SESSIONS + 1)]:
            live[k]["revoked"] = now
        self.next_id += 1
        live[th] = {"kind": kind, "created": now, "exp": exp, "revoked": None, "device": device, "used": now, "n": self.next_id}
        a["sessions"] = live

    def create(self, user, cred, rec, th, now, exp, device=None):
        with self.lock:
            if user in self.accounts:
                return None
            a = {"id": self.next_id, "user": user, "fails": 0, "locked_until": 0, "rec_changed": now,
                 "cred": dict(cred), "rec": dict(rec), "sessions": {}, "backup": None, "versions": []}
            self.next_id += 1
            self._add_session(a, th, "password", now, exp, device)
            self.accounts[user] = a
            return a["id"]

    def load(self, user):
        with self.lock:
            a = self.accounts.get(user)
            return self._public(a) if a else None

    def succeed(self, account_id, which, checked_hash, th, kind, now, exp, device=None):
        with self.lock:
            a = self._by_id(account_id)
            if a is None or a[which]["hash"] != checked_hash:
                return False, None
            a["fails"], a["locked_until"] = 0, 0
            self._add_session(a, th, kind, now, exp, device)
            return True, self._meta(a["backup"])

    @staticmethod
    def _live(s, now):
        return (s["revoked"] is None and s["exp"] > now
                and (s["kind"] != "recovery" or now < s["created"] + RECOVERY_SESSION_MS))

    def session(self, user, th, now):
        with self.lock:
            a = self.accounts.get(user)
            s = a and a["sessions"].get(th)
            if not s or not self._live(s, now):
                return None, None
            if now - s["used"] >= TOUCH_MS:
                s["used"] = now
                if s["kind"] != "recovery":  # a recovery sign-in never slides
                    s["exp"] = min(now + SESSION_MS, s["created"] + SESSION_MAX_MS)
            return dict(self._public(a), session_id=None, session_created=s["created"]), s["kind"]

    def sessions(self, account_id, current_th, now):
        with self.lock:
            a = self._by_id(account_id)
            out = [{"device": s["device"], "kind": s["kind"], "created": s["created"], "last_used": s["used"],
                    "current": th == current_th}
                   for th, s in a["sessions"].items() if self._live(s, now)]
            return sorted(out, key=lambda s: -s["last_used"])

    def revoke_others(self, account_id, current_th, now):
        with self.lock:
            n = 0
            for th, s in self._by_id(account_id)["sessions"].items():
                if th != current_th and s["revoked"] is None:
                    s["revoked"] = now
                    n += 1
            return n

    def set_password(self, account_id, cred, expect_hash, th, now, exp, device=None):
        with self.lock:
            a = self._by_id(account_id)
            if a is None or (expect_hash is not None and a["cred"]["hash"] != expect_hash):
                return False
            a["cred"] = dict(cred)
            for s in a["sessions"].values():  # every other phone is signed out
                if s["revoked"] is None:
                    s["revoked"] = now
            self._add_session(a, th, "password", now, exp, device)
            return True

    def set_recovery(self, account_id, rec, expect_hash, now=None):
        with self.lock:
            a = self._by_id(account_id)
            if a is None or (expect_hash is not None and a["cred"]["hash"] != expect_hash):
                return False
            a["rec"] = dict(rec)
            a["rec_changed"] = int(time.time() * 1000) if now is None else now
            return True

    def revoke(self, account_id, th, now):
        with self.lock:
            s = self._by_id(account_id)["sessions"].get(th)
            if s and s["revoked"] is None:
                s["revoked"] = now

    def backup_meta(self, account_id):
        with self.lock:
            return self._meta(self._by_id(account_id)["backup"])

    def backup_versions(self, account_id):
        with self.lock:
            a = self._by_id(account_id)
            return [self._meta(b) for b in ([a["backup"]] if a["backup"] else []) + a["versions"]]

    def backup_get(self, account_id, rev=None):
        with self.lock:
            a = self._by_id(account_id)
            for b in ([a["backup"]] if a["backup"] else []) + a["versions"]:
                if rev is None or b["rev"] == rev:
                    return dict(b)
            return None

    def backup_put(self, account_id, if_rev, blob, now):
        with self.lock:
            a = self._by_id(account_id)
            cur = a["backup"]
            if (cur["rev"] if cur else 0) != if_rev:
                return False, self._meta(cur)
            if cur:
                a["versions"] = ([dict(cur)] + a["versions"])[:KEEP_VERSIONS]
            a["backup"] = {"rev": if_rev + 1, "ts": now, "blob": blob}
            return True, self._meta(a["backup"])

    def delete(self, account_id, expect_hash):
        with self.lock:
            a = self._by_id(account_id)
            if a is None or (expect_hash is not None and a["cred"]["hash"] != expect_hash):
                return False
            del self.accounts[a["user"]]
            self.events = [(None if e[0] == account_id else e[0],) + e[1:] for e in self.events]
            return True

    def event(self, account_id, kind, prefix, now):
        with self.lock:
            self.events.append((account_id, kind, prefix, now))

    def cleanup(self, now):
        with self.lock:
            n_s = 0
            for a in self.accounts.values():
                keep = {k: s for k, s in a["sessions"].items()
                        if s["exp"] > now and (s["revoked"] is None or s["revoked"] > now - REVOKED_KEEP_DAYS * 86400_000)}
                n_s += len(a["sessions"]) - len(keep)
                a["sessions"] = keep
            before = len(self.events)
            self.events = [e for e in self.events if e[3] >= now - EVENT_DAYS * 86400_000]
            return {"sessions": n_s, "events": before - len(self.events), "versions": 0}

    def health(self):
        return True, "memory"

    # Tests only.
    def dump_text(self, user):
        a = self.accounts.get(user)
        return repr(a) if a else ""

    def events_for(self, user=None, account_id=None):
        a = self.accounts.get(user) if user else None
        aid = a["id"] if a else account_id
        return [(k, p) for (i, k, p, _) in self.events if i == aid]

    def purge_prefix(self, prefix):
        with self.lock:
            ids = {a["id"] for u, a in self.accounts.items() if u.startswith(prefix)}
            for u in [u for u in self.accounts if u.startswith(prefix)]:
                del self.accounts[u]
            self.events = [e for e in self.events if e[0] not in ids]


# ---------------------------------------------------------------- rules


class Accounts:
    def __init__(self, store, clock=time.time):
        self.store = store
        self.clock = clock
        self.lock = threading.Lock()  # guards self.tries and the wrong-answer counts
        self.tries = {}  # (kind, network) -> [times]
        self.fails = {}  # (username, network) -> [wrong tries, locked until ms, last wrong try ms]
        self.name_fails = {}  # username -> the same, all networks together
        self.kdf_slots = threading.BoundedSemaphore(KDF_CONCURRENCY)
        self.dummy = self._hash(b"\0" * PROOF_BYTES)  # equal work for unknown names

    def _now_ms(self):
        return int(self.clock() * 1000)

    def _event(self, account_id, kind, ip):
        """Security log. Never blocks or breaks the request it describes."""
        try:
            self.store.event(account_id, kind, ip_prefix(ip), self._now_ms())
        except Exception:
            pass

    # ---------------- secrets ----------------

    def _scrypt(self, secret, salt):
        if not self.kdf_slots.acquire(timeout=KDF_WAIT_S):
            raise Busy()
        try:
            return hashlib.scrypt(secret, salt=salt, **SCRYPT)
        finally:
            self.kdf_slots.release()

    def _hash(self, proof, wrapped=None):
        salt = secrets.token_bytes(16)
        return {"salt": salt, "hash": self._scrypt(proof, salt), "wrapped": wrapped}

    def _check(self, stored, proof_b64):
        return hmac.compare_digest(self._scrypt(unb64(proof_b64), stored["salt"]), stored["hash"])

    def _new_token(self):
        token = secrets.token_urlsafe(32)
        now = self._now_ms()
        return token, token_hash(token), now, now + SESSION_MS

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
            if len(self.tries) > 50_000:  # forget quiet addresses so memory stays bounded
                self.tries = {k: v for k, v in self.tries.items() if v and t - v[-1] < SIGNUP_WINDOW_S}
            return True, 0

    def _lock_wait(self, user, ip):
        """Seconds this username must wait before another try from this network (0 = may try now).
        The same for names that don't exist."""
        now = self._now_ms()
        with self.lock:
            left = max([v[1] - now for v in (self.fails.get((user, net_key(ip))), self.name_fails.get(user)) if v],
                       default=0)
        return (left + 999) // 1000 if left > 0 else 0

    def _count_wrong(self, user, ip):
        """Counts a wrong answer for this username from this network. True if it started a lock."""
        now = self._now_ms()
        with self.lock:
            if len(self.fails) + len(self.name_fails) > 100_000:  # forget idle counts so memory stays bounded
                self.fails = {k: v for k, v in self.fails.items() if v[1] > now or now - v[2] < FAILS_FORGET_MS}
                self.name_fails = {k: v for k, v in self.name_fails.items() if v[1] > now or now - v[2] < FAILS_FORGET_MS}
            locked = False
            for table, key in ((self.fails, (user, net_key(ip))), (self.name_fails, user)):
                c = table.get(key)
                if c is None or (c[1] <= now and now - c[2] >= FAILS_FORGET_MS):
                    c = table[key] = [0, 0, now]
                c[0] += 1
                c[2] = now
                if table is self.fails:
                    c[1] = lock_until_ms(c[0], now)
                    locked = locked or c[1] > 0
                elif c[0] >= ACCOUNT_FAILS:
                    c[0], c[1] = 0, now + ACCOUNT_LOCK_S * 1000
                    locked = True
            return locked

    def _count_right(self, user, ip):
        with self.lock:
            self.fails.pop((user, net_key(ip)), None)
            self.name_fails.pop(user, None)

    def _wrong(self, acc, kind, ip):
        locked = self._count_wrong(acc["user"], ip)
        self._event(acc["id"], kind, ip)
        if locked:
            self._event(acc["id"], "locked", ip)
        return self.WRONG

    @staticmethod
    def _locked(wait):
        return 429, {"error": "too many wrong tries", "retry_after": wait}

    # ---------------- requests ----------------
    # Each returns (http status, json object). Wrong name and wrong password look the same.

    WRONG = (401, {"error": "wrong username or password"})
    NO_SESSION = (401, {"error": "signed out"})
    BUSY = (503, {"error": "busy, try again", "retry_after": 5})

    def call(self, fn, *args, **kw):
        try:
            return fn(*args, **kw)
        except Busy:
            return self.BUSY

    def signup(self, ip, body):
        user = body.get("user")
        if not isinstance(user, str) or not USER_RE.match(user):
            return 400, {"error": "bad username"}
        if not (proof_ok(body.get("auth")) and proof_ok(body.get("rec_auth"))
                and wrapped_ok(body.get("wrapped_pw")) and wrapped_ok(body.get("wrapped_rec"))):
            return 400, {"error": "bad request"}
        ok, wait = self._ip_allowed("signup", net_key(ip), SIGNUP_WINDOW_S, SIGNUP_MAX)
        if ok:
            ok, wait = self._ip_allowed("signup-all", "", SIGNUP_WINDOW_S, SIGNUP_GLOBAL_MAX)
        if not ok:
            return 429, {"error": "too many new accounts", "retry_after": wait}
        cred = self._hash(unb64(body["auth"]), body["wrapped_pw"])
        rec = self._hash(unb64(body["rec_auth"]), body["wrapped_rec"])
        token, th, now, exp = self._new_token()
        account_id = self.store.create(user, cred, rec, th, now, exp, device_of(body))
        if account_id is None:
            return 409, {"error": "username taken"}
        self._event(account_id, "signup", ip)
        return 200, {"token": token}

    def login(self, ip, body, recovery=False):
        user = body.get("user")
        proof = body.get("rec_auth" if recovery else "auth")
        if not isinstance(user, str) or not USER_RE.match(user) or not proof_ok(proof):
            return 400, {"error": "bad request"}
        ok, wait = self._ip_allowed("login", net_key(ip), IP_WINDOW_S, IP_MAX_TRIES)
        if not ok:
            return 429, {"error": "too many tries", "retry_after": wait}
        wait = self._lock_wait(user, ip)  # before looking the name up: the same for unknown names
        if wait:
            return self._locked(wait)
        failed = "recover_failed" if recovery else "login_failed"
        acc = self.store.load(user)
        if acc is None:
            self._check(self.dummy, proof)  # same work as a real check
            self._count_wrong(user, ip)
            self._event(None, failed, ip)
            return self.WRONG
        which = "rec" if recovery else "cred"
        if not self._check(acc[which], proof):
            return self._wrong(acc, failed, ip)
        token, th, now, exp = self._new_token()
        kind = "recovery" if recovery else "password"
        if recovery:
            exp = now + RECOVERY_SESSION_MS
        ok, meta = self.store.succeed(acc["id"], which, acc[which]["hash"], th, kind, now, exp, device_of(body))
        if not ok:  # the secret changed while we were checking it
            return self.WRONG
        self._count_right(user, ip)
        self._event(acc["id"], "recover" if recovery else "login", ip)
        return 200, {"token": token, "backup": meta, "wrapped": acc[which]["wrapped"]}

    def _session(self, user, token):
        """Returns (account, session kind) or (None, None)."""
        if not isinstance(user, str) or not USER_RE.match(user) or not isinstance(token, str) or len(token) > 200:
            return None, None
        return self.store.session(user, token_hash(token), self._now_ms())

    @staticmethod
    def _recovery_spent(acc):
        """True if the recovery code changed since this (recovery) session signed in."""
        return acc.get("rec_changed", 0) > acc.get("session_created", 0)

    def _authorize(self, acc, kind, body, ip):
        """Changing secrets or deleting needs the current password or a recovery sign-in.
        Returns (None, the password hash that was proven, or None after a recovery sign-in),
        or (the reply to send, None) when not allowed."""
        if kind == "recovery":
            return None, None
        wait = self._lock_wait(acc["user"], ip)
        if wait:
            return self._locked(wait), None
        proof = body.get("auth")
        if proof_ok(proof) and self._check(acc["cred"], proof):
            return None, acc["cred"]["hash"]
        return self._wrong(acc, "verify_failed", ip), None

    def set_password(self, user, token, body, ip=None):
        if not (proof_ok(body.get("new_auth")) and wrapped_ok(body.get("new_wrapped_pw"))):
            return 400, {"error": "bad request"}
        acc, kind = self._session(user, token)
        if acc is None:
            return self.NO_SESSION
        refused, expect = self._authorize(acc, kind, body, ip)
        if refused:
            return refused
        cred = self._hash(unb64(body["new_auth"]), body["new_wrapped_pw"])
        new_token, th, now, exp = self._new_token()
        if not self.store.set_password(acc["id"], cred, expect, th, now, exp, device_of(body)):
            return self.WRONG
        self._event(acc["id"], "password_changed", ip)
        return 200, {"token": new_token}

    def set_recovery(self, user, token, body, ip=None):
        if not (proof_ok(body.get("new_rec_auth")) and wrapped_ok(body.get("new_wrapped_rec"))):
            return 400, {"error": "bad request"}
        acc, kind = self._session(user, token)
        if acc is None:
            return self.NO_SESSION
        if kind == "recovery" and self._recovery_spent(acc):
            # This recovery sign-in already set a new code; it may only set the password now. A retry
            # of that same change (the phone lost the reply) is answered as done.
            return (200, {"ok": True}) if self._check(acc["rec"], body["new_rec_auth"]) else self.NO_SESSION
        refused, expect = self._authorize(acc, kind, body, ip)
        if refused:
            return refused
        if not self.store.set_recovery(acc["id"], self._hash(unb64(body["new_rec_auth"]), body["new_wrapped_rec"]),
                                       expect, self._now_ms()):
            return self.WRONG
        self._event(acc["id"], "recovery_changed", ip)
        return 200, {"ok": True}

    def delete_account(self, user, token, body, ip=None):
        """Deletes the account, its sessions, recovery code and backups. Needs the password
        (or a recovery sign-in that hasn't set a new code yet), like changing it. Its security events
        stay, without the link."""
        acc, kind = self._session(user, token)
        if acc is None or (kind == "recovery" and self._recovery_spent(acc)):
            return self.NO_SESSION
        refused, expect = self._authorize(acc, kind, body, ip)
        if refused:
            return refused
        if not self.store.delete(acc["id"], expect):
            return self.WRONG
        self._event(None, "deleted", ip)
        return 200, {"ok": True}

    def logout(self, user, token, ip=None):
        acc, _ = self._session(user, token)
        if acc is not None:
            self.store.revoke(acc["id"], token_hash(token), self._now_ms())
            self._event(acc["id"], "logout", ip)
        return 200, {"ok": True}

    def sessions(self, user, token):
        acc, _ = self._session(user, token)
        if acc is None:
            return self.NO_SESSION
        return 200, {"sessions": self.store.sessions(acc["id"], token_hash(token), self._now_ms())}

    def sign_out_others(self, user, token, ip=None):
        acc, _ = self._session(user, token)
        if acc is None:
            return self.NO_SESSION
        n = self.store.revoke_others(acc["id"], token_hash(token), self._now_ms())
        self._event(acc["id"], "signed_out_others", ip)
        return 200, {"signed_out": n}

    def backup_meta(self, user, token):
        acc, _ = self._session(user, token)
        if acc is None:
            return self.NO_SESSION
        return 200, {"backup": self.store.backup_meta(acc["id"])}

    def backup_versions(self, user, token):
        acc, _ = self._session(user, token)
        if acc is None:
            return self.NO_SESSION
        return 200, {"versions": self.store.backup_versions(acc["id"])}

    def backup_get(self, user, token, rev=None):
        if rev is not None and (not isinstance(rev, int) or isinstance(rev, bool) or not 1 <= rev <= 2 ** 62):
            return 400, {"error": "bad request"}
        acc, _ = self._session(user, token)
        if acc is None:
            return self.NO_SESSION
        b = self.store.backup_get(acc["id"], rev)
        if not b:
            return 404, {"error": "no backup yet" if rev is None else "no such backup"}
        return 200, {"rev": b["rev"], "ts": b["ts"], "blob": b["blob"]}

    def backup_put(self, user, token, body):
        """Replaces the backup only if the phone saw the latest one (if_rev), so an old phone
        can't overwrite what a newer phone saved. The replaced one is kept as an older version."""
        blob, if_rev = body.get("blob"), body.get("if_rev")
        if not isinstance(blob, str) or not BLOB_RE.match(blob) or len(blob) > MAX_BACKUP_CHARS:
            return 413 if isinstance(blob, str) and len(blob) > MAX_BACKUP_CHARS else 400, {"error": "bad backup"}
        if not isinstance(if_rev, int) or isinstance(if_rev, bool) or if_rev < 0 or if_rev > 2 ** 62:
            return 400, {"error": "bad request"}
        acc, _ = self._session(user, token)
        if acc is None:
            return self.NO_SESSION
        ok, meta = self.store.backup_put(acc["id"], if_rev, blob, self._now_ms())
        if not ok:
            return 409, {"error": "newer backup exists", "backup": meta}
        return 200, {"rev": meta["rev"], "ts": meta["ts"]}

    def cleanup(self):
        return self.store.cleanup(self._now_ms())

    def health(self):
        ok, detail = self.store.health()
        return (200 if ok else 503), {"ok": ok, "store": detail}
