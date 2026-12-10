#!/usr/bin/env python3
"""
de-doom relay: links two phones (and later a laptop).

Each device PUTs its whole state, already encrypted on the phone with the pair's
shared code, and long-polls for the other devices' latest state. The server never
sees anything readable: only a random channel id, a device id and ciphertext.

Standard library only. Listens on 127.0.0.1; Caddy forwards /dedoom/* to it.

  PUT /c/<channel>/<device>            body = ciphertext   -> {"ts": <server ms>}
  GET /c/<channel>?me=<device>&since=<ms>&wait=<s>         -> {"now": ms, "items": [{"from", "ts", "body"}]}
  GET /health                                              -> ok

Accounts (username + password, one encrypted backup each; see accounts.py). JSON bodies;
signed-in calls send "Authorization: Bearer <token>" and "X-User: <username>".
  POST /a/signup {user, auth, rec_auth, wrapped_pw, wrapped_rec}  -> {token}
  POST /a/login {user, auth} | /a/recover {user, rec_auth}       -> {token, wrapped, backup}
  POST /a/password {new_auth, new_wrapped_pw[, auth]}            -> {token}
  POST /a/recovery-code {new_rec_auth, new_wrapped_rec[, auth]}  -> {ok}
  POST /a/logout                                                 -> {ok}
  GET  /a/backup/meta -> {backup}   GET /a/backup -> {rev, ts, blob}
  PUT  /a/backup {if_rev, blob}     -> {rev, ts} or 409 {backup} when a newer one exists
  POST /a/delete {auth}             -> {ok}   (deletes the account and its backups)
  GET  /a/backup/versions -> {versions: [{rev, ts, size}]}  (latest first, then up to 3 older)
  GET  /a/backup?rev=N    -> {rev, ts, blob}                (an older version)
  GET  /a/sessions        -> {sessions: [{device, kind, created, last_used, current}]}
  POST /a/sessions/sign-out-others {} -> {signed_out}
  GET  /a/health                    -> {ok, store}

Environment: DEDOOM_RELAY=off serves only the account routes. DEDOOM_ACCOUNTS=postgres (the
server; see accounts_pg.py and ACCOUNTS.md) or off (default: /a/ answers 503). Tests may use
DEDOOM_ACCOUNTS=memory together with DEDOOM_TEST=1; nothing real is ever kept in memory.
"""
import json
import os
import re
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # accounts.py sits next to this file
from accounts import MAX_BACKUP_CHARS, Accounts, MemoryStore  # noqa: E402

HOST = os.environ.get("DEDOOM_HOST", "127.0.0.1")
PORT = int(os.environ.get("DEDOOM_PORT", "8770"))
DATA = os.environ.get("STATE_DIRECTORY", os.environ.get("DEDOOM_DATA", "./data"))

MAX_BODY = 64 * 1024
MAX_DEVICES_PER_CHANNEL = 6
MAX_CHANNELS = 5000
MAX_WAIT = 55
PUTS_PER_MINUTE = 120

CHANNEL_RE = re.compile(r"^[a-z0-9_]{16,64}$")
DEVICE_RE = re.compile(r"^[A-Za-z0-9]{4,32}$")

lock = threading.Lock()
changed = threading.Condition(lock)
channels = {}  # channel -> {device: {"ts": int, "body": str}}
rate = {}  # ip -> [window_start, count]
MAX_ACCOUNT_BODY = 8 * 1024
RELAY_ON = os.environ.get("DEDOOM_RELAY", "on") != "off"
# Requests handled at once; more get a quick 503 instead of piling up threads and memory.
MAX_REQUESTS = int(os.environ.get("DEDOOM_MAX_REQUESTS", "64"))


def make_accounts():
    kind = os.environ.get("DEDOOM_ACCOUNTS", "off")
    if kind == "postgres":
        from accounts_pg import store_from_env
        return Accounts(store_from_env())
    if kind == "memory":
        if os.environ.get("DEDOOM_TEST") != "1":
            raise SystemExit("DEDOOM_ACCOUNTS=memory is for tests only (set DEDOOM_TEST=1)")
        return Accounts(MemoryStore())
    if kind != "off":
        raise SystemExit(f"unknown DEDOOM_ACCOUNTS={kind!r}")
    return None


accounts = make_accounts()


def now_ms():
    return int(time.time() * 1000)


def path_for(channel):
    return os.path.join(DATA, channel + ".json")


def load(channel):
    """Caller holds the lock."""
    if channel not in channels:
        try:
            with open(path_for(channel), encoding="utf-8") as f:
                channels[channel] = json.load(f)
        except (OSError, ValueError):
            channels[channel] = {}
    return channels[channel]


def save(channel):
    """Caller holds the lock. Atomic write so a crash never leaves half a file."""
    os.makedirs(DATA, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=DATA, prefix=".tmp-")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(channels[channel], f)
    os.replace(tmp, path_for(channel))


def allowed(ip):
    t = time.time()
    with lock:
        w = rate.get(ip)
        if w is None or t - w[0] > 60:
            rate[ip] = [t, 1]
            return True
        w[1] += 1
        return w[1] <= PUTS_PER_MINUTE


class Handler(BaseHTTPRequestHandler):
    server_version = "dedoom-relay/1"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):  # keep logs quiet: no ids, no bodies
        pass

    def client_ip(self):
        return self.headers.get("X-Forwarded-For", self.client_address[0]).split(",")[0].strip()

    def send_json(self, code, obj):
        data = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    # ---------------- accounts ----------------

    def read_json(self, most):
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = -1
        if length <= 0 or length > most:
            return None
        try:
            body = json.loads(self.rfile.read(length).decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return None
        return body if isinstance(body, dict) else None

    def who(self):
        auth = self.headers.get("Authorization", "")
        token = auth[7:] if auth.startswith("Bearer ") else ""
        return self.headers.get("X-User", ""), token

    def account_call(self, method, path, query=""):
        """Returns True if this was an /a/ request (answered here)."""
        if not path.startswith("/a/"):
            return False
        route = (method, path)
        if accounts is None:
            self.send_json(503, {"error": "accounts are not available on this server"})
            return True
        if route == ("GET", "/a/health"):
            code, out = accounts.health()
            self.send_json(code, out)
            return True
        if not allowed(self.client_ip()):
            self.send_json(429, {"error": "slow down", "retry_after": 60})
            return True
        try:
            code, out = self.account_route(route, parse_qs(query))
        except Exception:  # a database hiccup: no details to the phone or the log
            code, out = 503, {"error": "server problem, try again", "retry_after": 10}
        self.send_json(code, out)
        return True

    def account_route(self, route, query):
        a = accounts
        if route == ("GET", "/a/backup/meta"):
            code, out = a.call(a.backup_meta, *self.who())
        elif route == ("GET", "/a/backup"):
            rev = query.get("rev", [None])[0]
            if rev is not None:
                if not rev.isdigit() or len(rev) > 18:
                    return 400, {"error": "bad request"}
                rev = int(rev)
            code, out = a.call(a.backup_get, *self.who(), rev)
        elif route == ("GET", "/a/backup/versions"):
            code, out = a.call(a.backup_versions, *self.who())
        elif route == ("GET", "/a/sessions"):
            code, out = a.call(a.sessions, *self.who())
        else:
            body = self.read_json(MAX_BACKUP_CHARS + 1024 if route == ("PUT", "/a/backup") else MAX_ACCOUNT_BODY)
            if body is None:
                return 400, {"error": "bad request"}
            ip = self.client_ip()
            if route == ("POST", "/a/signup"):
                code, out = a.call(a.signup, ip, body)
            elif route == ("POST", "/a/login"):
                code, out = a.call(a.login, ip, body)
            elif route == ("POST", "/a/recover"):
                code, out = a.call(a.login, ip, body, recovery=True)
            elif route == ("POST", "/a/password"):
                code, out = a.call(a.set_password, *self.who(), body, ip)
            elif route == ("POST", "/a/recovery-code"):
                code, out = a.call(a.set_recovery, *self.who(), body, ip)
            elif route == ("POST", "/a/logout"):
                code, out = a.call(a.logout, *self.who(), ip)
            elif route == ("POST", "/a/sessions/sign-out-others"):
                code, out = a.call(a.sign_out_others, *self.who(), ip)
            elif route == ("POST", "/a/delete"):
                code, out = a.call(a.delete_account, *self.who(), body, ip)
            elif route == ("PUT", "/a/backup"):
                code, out = a.call(a.backup_put, *self.who(), body)
            else:
                code, out = 404, {"error": "not found"}
        return code, out

    def do_POST(self):
        if not self.account_call("POST", urlparse(self.path).path):
            self.send_json(404, {"error": "not found"})

    def do_GET(self):
        url = urlparse(self.path)
        if url.path == "/health":
            return self.send_json(200, {"ok": True, "now": now_ms()})
        if self.account_call("GET", url.path, url.query):
            return
        if not RELAY_ON:
            return self.send_json(404, {"error": "not found"})
        parts = url.path.strip("/").split("/")
        if len(parts) != 2 or parts[0] != "c" or not CHANNEL_RE.match(parts[1]):
            return self.send_json(404, {"error": "not found"})
        channel = parts[1]
        q = parse_qs(url.query)
        me = (q.get("me") or [""])[0]
        try:
            since = int((q.get("since") or ["0"])[0])
            wait = min(max(int((q.get("wait") or ["0"])[0]), 0), MAX_WAIT)
        except ValueError:
            return self.send_json(400, {"error": "bad query"})

        deadline = time.time() + wait
        with changed:
            while True:
                devices = load(channel)
                items = [
                    {"from": d, "ts": v["ts"], "body": v["body"]}
                    for d, v in devices.items()
                    if d != me and v["ts"] > since
                ]
                left = deadline - time.time()
                if items or left <= 0:
                    break
                changed.wait(timeout=left)
        return self.send_json(200, {"now": now_ms(), "items": items})

    def do_PUT(self):
        if self.account_call("PUT", urlparse(self.path).path):
            return
        if not RELAY_ON:
            return self.send_json(404, {"error": "not found"})
        parts = urlparse(self.path).path.strip("/").split("/")
        if len(parts) != 3 or parts[0] != "c" or not CHANNEL_RE.match(parts[1]) or not DEVICE_RE.match(parts[2]):
            return self.send_json(404, {"error": "not found"})
        if not allowed(self.client_ip()):
            return self.send_json(429, {"error": "slow down"})
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = -1
        if length <= 0 or length > MAX_BODY:
            return self.send_json(413, {"error": "bad size"})
        body = self.rfile.read(length).decode("ascii", errors="replace")
        channel, device = parts[1], parts[2]
        with changed:
            if channel not in channels and not os.path.exists(path_for(channel)) and len(channels) >= MAX_CHANNELS:
                return self.send_json(507, {"error": "full"})
            devices = load(channel)
            if device not in devices and len(devices) >= MAX_DEVICES_PER_CHANNEL:
                return self.send_json(403, {"error": "channel full"})
            ts = max(now_ms(), devices.get(device, {}).get("ts", 0) + 1)
            devices[device] = {"ts": ts, "body": body}
            save(channel)
            changed.notify_all()
        return self.send_json(200, {"ts": ts})


class BoundedServer(ThreadingHTTPServer):
    """At most MAX_REQUESTS requests at once; the rest get an immediate 503."""

    daemon_threads = True

    def __init__(self, *args, **kw):
        self.slots = threading.BoundedSemaphore(MAX_REQUESTS)
        super().__init__(*args, **kw)

    def process_request(self, request, client_address):
        slots = self.slots  # release exactly the slot taken here
        if not slots.acquire(blocking=False):
            try:
                request.settimeout(0.2)  # read the request first, so closing doesn't reset the 503 away
                request.recv(65536)
                request.sendall(b"HTTP/1.1 503 Service Unavailable\r\nContent-Type: application/json\r\n"
                                b"Retry-After: 5\r\nContent-Length: 16\r\nConnection: close\r\n\r\n"
                                b'{"error":"busy"}')
            except OSError:
                pass
            self.shutdown_request(request)
            return

        def run():
            try:
                self.finish_request(request, client_address)
            except Exception:
                self.handle_error(request, client_address)
            finally:
                self.shutdown_request(request)
                slots.release()
        try:
            threading.Thread(target=run, daemon=True).start()
        except Exception:
            slots.release()
            self.shutdown_request(request)


def main():
    if RELAY_ON:
        os.makedirs(DATA, exist_ok=True)
    server = BoundedServer((HOST, PORT), Handler)
    parts = (["relay"] if RELAY_ON else []) + ([f"accounts ({os.environ.get('DEDOOM_ACCOUNTS')})"] if accounts else [])
    print(f"dedoom {' + '.join(parts) or 'nothing'} on {HOST}:{server.server_address[1]}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
