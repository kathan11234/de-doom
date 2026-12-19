#!/usr/bin/env python3
# Copied read-only on 2026-12-19 from /opt/dedoom/relay.py on the server (sha256 ea0ca84d...dae7):
# the relay that actually runs (JSON files in /var/lib/private/dedoom/). server/relay.py in Git is a
# newer SQLite version that was never deployed. Kept for the record; retired with the server plan.
"""
de-doom relay: links two phones (and later a laptop).

Each device PUTs its whole state, already encrypted on the phone with the pair's
shared code, and long-polls for the other devices' latest state. The server never
sees anything readable: only a random channel id, a device id and ciphertext.

Standard library only. Listens on 127.0.0.1; Caddy forwards /dedoom/* to it.

  PUT /c/<channel>/<device>            body = ciphertext   -> {"ts": <server ms>}
  GET /c/<channel>?me=<device>&since=<ms>&wait=<s>         -> {"now": ms, "items": [{"from", "ts", "body"}]}
  GET /health                                              -> ok
"""
import json
import os
import re
import tempfile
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
PUTS_PER_MINUTE = 120

CHANNEL_RE = re.compile(r"^[a-z0-9_]{16,64}$")
DEVICE_RE = re.compile(r"^[A-Za-z0-9]{4,32}$")

lock = threading.Lock()
changed = threading.Condition(lock)
channels = {}  # channel -> {device: {"ts": int, "body": str}}
rate = {}  # ip -> [window_start, count]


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

    def do_GET(self):
        url = urlparse(self.path)
        if url.path == "/health":
            return self.send_json(200, {"ok": True, "now": now_ms()})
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


def main():
    os.makedirs(DATA, exist_ok=True)
    server = ThreadingHTTPServer((HOST, PORT), Handler)
    server.daemon_threads = True
    print(f"dedoom relay on {HOST}:{PORT}, data in {DATA}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
