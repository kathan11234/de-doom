#!/usr/bin/env python3
"""
de-doom relay: links two phones (and later a laptop).

Each device PUTs its whole state, already encrypted on the phone with the pair's
shared code, and long-polls for the other devices' latest state. The server never
sees anything readable: only a random channel id, a device id and ciphertext.

Standard library only. Storage is one SQLite file (relay.db) in the data folder.
Listens on 127.0.0.1; Caddy forwards /dedoom/* to it. Setup steps: README.md.

  PUT /c/<channel>/<device>            body = ciphertext   -> {"ts": <server ms>}
  GET /c/<channel>?me=<device>&since=<ms>&wait=<s>         -> {"now": ms, "items": [{"from", "ts", "body"}]}
  GET /health                                              -> ok

The account routes (/a/*) are served by api.py (dedoom-api.service), not here.
"""
import glob
import json
import os
import re
import sqlite3
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

HOST = os.environ.get("DEDOOM_HOST", "127.0.0.1")
PORT = int(os.environ.get("DEDOOM_PORT", "8770"))
DATA = os.environ.get("STATE_DIRECTORY", os.environ.get("DEDOOM_DATA", "./data"))

MAX_BODY = 64 * 1024
MAX_DEVICES_PER_CHANNEL = 6
MAX_CHANNELS = 5000
MAX_WAIT = 55
# Requests handled at once; more get a quick 503 instead of piling up threads and memory.
MAX_REQUESTS = int(os.environ.get("DEDOOM_MAX_REQUESTS", "64"))
# Long-polls held open at once; fewer than MAX_REQUESTS so PUTs always get a slot.
MAX_WAITERS = max(1, MAX_REQUESTS - 16)
PUTS_PER_MINUTE = 120
# Phones send at least every 30 min, so only dead installs and unlinked pairs get this old.
EXPIRE_MS = 60 * 24 * 3600 * 1000
CLEANUP_EVERY_S = 3600

CHANNEL_RE = re.compile(r"^[a-z0-9_]{16,64}$")
DEVICE_RE = re.compile(r"^[A-Za-z0-9]{4,32}$")

lock = threading.Lock()
changed = threading.Condition(lock)
waiters = threading.BoundedSemaphore(MAX_WAITERS)
rate = {}  # ip -> [window_start, count]
db = None
last_cleanup = 0.0
RELAY_ON = os.environ.get("DEDOOM_RELAY", "on") != "off"


def now_ms():
    return int(time.time() * 1000)


def open_db(data_dir):
    """Opens (and creates) relay.db. Imports the old one-JSON-file-per-channel store once."""
    os.makedirs(data_dir, exist_ok=True)
    con = sqlite3.connect(os.path.join(data_dir, "relay.db"), check_same_thread=False, isolation_level=None)
    con.execute("PRAGMA journal_mode=WAL")
    con.execute(
        "CREATE TABLE IF NOT EXISTS items ("
        " channel TEXT NOT NULL, device TEXT NOT NULL, ts INTEGER NOT NULL, body TEXT NOT NULL,"
        " PRIMARY KEY (channel, device))"
    )
    con.execute("CREATE INDEX IF NOT EXISTS items_ts ON items (ts)")
    if con.execute("SELECT COUNT(*) FROM items").fetchone()[0] == 0:
        for path in glob.glob(os.path.join(data_dir, "*.json")):
            channel = os.path.basename(path)[:-5]
            if not CHANNEL_RE.match(channel):
                continue
            try:
                with open(path, encoding="utf-8") as f:
                    devices = json.load(f)
                for device, v in devices.items():
                    con.execute("INSERT OR IGNORE INTO items VALUES (?, ?, ?, ?)", (channel, device, int(v["ts"]), v["body"]))
                os.replace(path, path + ".imported")  # never imported twice
            except (OSError, ValueError, KeyError, TypeError):
                pass
    return con


def cleanup():
    """Caller holds the lock. Drops expired items and stale rate-limit entries, at most once an hour."""
    global last_cleanup
    t = time.time()
    if t - last_cleanup < CLEANUP_EVERY_S:
        return
    last_cleanup = t
    db.execute("DELETE FROM items WHERE ts < ?", (now_ms() - EXPIRE_MS,))
    for ip in [ip for ip, w in rate.items() if t - w[0] > 60]:
        del rate[ip]


def allowed(ip):
    t = time.time()
    with lock:
        w = rate.get(ip)
        if w is None or t - w[0] > 60:
            rate[ip] = [t, 1]
            return True
        w[1] += 1
        return w[1] <= PUTS_PER_MINUTE


def store(channel, device, body):
    """Saves one device's state. Returns (http status, json reply)."""
    with changed:
        cleanup()
        rows = dict(db.execute("SELECT device, ts FROM items WHERE channel = ?", (channel,)).fetchall())
        if not rows and db.execute("SELECT COUNT(DISTINCT channel) FROM items").fetchone()[0] >= MAX_CHANNELS:
            return 507, {"error": "full"}
        if device not in rows and len(rows) >= MAX_DEVICES_PER_CHANNEL:
            return 403, {"error": "channel full"}
        ts = max(now_ms(), rows.get(device, 0) + 1)
        db.execute("INSERT OR REPLACE INTO items VALUES (?, ?, ?, ?)", (channel, device, ts, body))
        changed.notify_all()
    return 200, {"ts": ts}


def fetch(channel, me, since, wait):
    """The other devices' states newer than [since], waiting up to [wait] s for one to arrive."""
    deadline = time.time() + wait
    with changed:
        while True:
            items = [
                {"from": d, "ts": ts, "body": body}
                for d, ts, body in db.execute(
                    "SELECT device, ts, body FROM items WHERE channel = ? AND device != ? AND ts > ?",
                    (channel, me, since),
                )
            ]
            left = deadline - time.time()
            if items or left <= 0:
                return items
            changed.wait(timeout=left)


class Handler(BaseHTTPRequestHandler):
    server_version = "dedoom-relay/2"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):  # keep logs quiet: no ids, no bodies
        pass

    def client_ip(self):
        # The relay listens only on 127.0.0.1 behind Caddy, the one proxy in front of it. Caddy appends
        # the address it saw to any X-Forwarded-For the client sent, so only the LAST entry is real.
        xff = self.headers.get("X-Forwarded-For")
        return xff.split(",")[-1].strip() if xff else self.client_address[0]

    def send_json(self, code, obj):
        data = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        self.send_json(404, {"error": "not found"})

    def do_GET(self):
        url = urlparse(self.path)
        if url.path == "/health":
            return self.send_json(200, {"ok": True, "now": now_ms()})
        if not RELAY_ON:
            return self.send_json(404, {"error": "not found"})
        parts = url.path.strip("/").split("/")
        if len(parts) != 2 or parts[0] != "c" or not CHANNEL_RE.match(parts[1]):
            return self.send_json(404, {"error": "not found"})
        q = parse_qs(url.query)
        me = (q.get("me") or [""])[0]
        try:
            since = int((q.get("since") or ["0"])[0])
            wait = min(max(int((q.get("wait") or ["0"])[0]), 0), MAX_WAIT)
        except ValueError:
            return self.send_json(400, {"error": "bad query"})
        # Each waiting poll holds a thread. Past the cap say "busy": phones back off on any non-200.
        if not waiters.acquire(blocking=False):
            return self.send_json(503, {"error": "busy"})
        try:
            items = fetch(parts[1], me, since, wait)
        finally:
            waiters.release()
        return self.send_json(200, {"now": now_ms(), "items": items})

    def do_PUT(self):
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
        return self.send_json(*store(parts[1], parts[2], body))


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


def make_server(host=HOST, port=PORT, data_dir=DATA):
    global db
    if RELAY_ON:
        db = open_db(data_dir)
    return BoundedServer((host, port), Handler)


def main():
    server = make_server()
    print(f"dedoom {f'relay ({DATA}/relay.db)' if RELAY_ON else 'nothing'} on {HOST}:{server.server_address[1]}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
