#!/usr/bin/env python3
"""
The account routes (/a/*, account_routes.py: the same handlers api.py serves) on accounts.py's
in-memory store, for tests on a PC: no PostgreSQL, nothing kept after it stops. Never deployed.

    python -I server/test_server.py [--port N]      (default: DEDOOM_PORT, else 0 = any free port)

The first line on stdout is "dedoom accounts (memory, tests only) on 127.0.0.1:<port>"; the
Android test AccountCoreTest starts it and reads the port from that line. Needs fastapi and uvicorn.
DEDOOM_TEST_SIGNUP_MAX raises the sign-up limits for tests that make many accounts, and
DEDOOM_TEST_TRIES_MAX the sign-in tries per address (all tests share one address).
"""
import argparse
import ipaddress
import os
import socket
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)  # python -I leaves the script's folder off the path

import uvicorn  # noqa: E402

import account_routes  # noqa: E402
import accounts  # noqa: E402
from accounts import Accounts, MemoryStore  # noqa: E402


def main():
    ap = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    ap.add_argument("--host", default=os.environ.get("DEDOOM_HOST", "127.0.0.1"))
    ap.add_argument("--port", type=int, default=int(os.environ.get("DEDOOM_PORT", "0")))
    args = ap.parse_args()
    if not ipaddress.ip_address(args.host).is_loopback:
        sys.exit("test_server.py only listens on this computer (127.0.0.1 or ::1)")
    sock = socket.socket(socket.AF_INET6 if ":" in args.host else socket.AF_INET)
    sock.bind((args.host, args.port))
    sock.listen(64)
    accounts.IP_MAX_TRIES = int(os.environ.get("DEDOOM_TEST_TRIES_MAX", str(accounts.IP_MAX_TRIES)))
    app = account_routes.create_app(Accounts(MemoryStore()))
    print(f"dedoom accounts (memory, tests only) on {args.host}:{sock.getsockname()[1]}", flush=True)
    server = uvicorn.Server(uvicorn.Config(app, log_level="warning", access_log=False, lifespan="off"))
    server.run(sockets=[sock])


if __name__ == "__main__":
    main()
