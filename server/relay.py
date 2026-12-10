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
MAX_WAITERS = 200  # long-polls held open at once; more get an immediate answer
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
        # Caddy sets X-Forwarded-For; the relay itself only listens on 127.0.0.1.
        return self.headers.get("X-Forwarded-For", self.client_address[0]).split(",")[0].strip()

    def send_json(self, code, obj):
        data = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        url = urlparse(self.path)
        if url.path == "/health":
            return self.send_json(200, {"ok": True, "now": now_ms()})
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


def make_server(host=HOST, port=PORT, data_dir=DATA):
    global db
    db = open_db(data_dir)
    server = ThreadingHTTPServer((host, port), Handler)
    server.daemon_threads = True
    return server


def main():
    server = make_server()
    print(f"dedoom relay on {HOST}:{PORT}, data in {DATA}/relay.db", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
