"""
The account routes (/a/*) on a FastAPI app, and the HTTP plumbing api.py shares with them.

api.py (dedoom-api.service) serves them next to /v1/ on PostgreSQL; test_server.py serves them
alone on accounts.py's MemoryStore, for tests on a PC (no database). Needs FastAPI only.

JSON bodies; signed-in calls send "Authorization: Bearer <token>" and "X-User: <username>".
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
  GET  /a/backup-status             -> the server's backup status, for the owner's account only
                                       (everyone else: 404, as for any unknown route); see backup_status

Owner: the username on the first line of DEDOOM_OWNER_FILE, else the "owner" credential systemd hands
over (LoadCredential, from the root-only /etc/dedoom-accounts/owner), else /etc/dedoom-accounts/owner.
Backup status: DEDOOM_BACKUP_STATUS_FILE, else /var/lib/dedoom-accounts/backup-status.json (written by
db/backup_status.py).
"""
import asyncio
import json
import os
import sys
import time

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse

from accounts import MAX_BACKUP_CHARS, USER_RE, Accounts, Busy, net_key

MAX_ACCOUNT_BODY = 8 * 1024
IP_REQUESTS_PER_MIN = 120  # /a/ requests per address
BUSY = {"error": "busy, try again", "retry_after": 5}
PROBLEM = {"error": "server problem, try again", "retry_after": 10}
NOT_FOUND = {"error": "not found"}
BACKUP_STALE_MS = 36 * 3600 * 1000  # the backup runs daily; older than this means one was missed


class HttpError(Exception):
    def __init__(self, status, body):
        self.status, self.body = status, body


def account_body_limit(method, path):
    return MAX_BACKUP_CHARS + 1024 if (method, path) == ("PUT", "/a/backup") else MAX_ACCOUNT_BODY


class Guard:
    """ASGI middleware: bodies over the route's limit get 413 (also when streamed without a
    length), and more than [max_requests] requests at once get an immediate 503.
    The app must turn HttpError into a response (see add_handlers)."""

    def __init__(self, app, body_limit, max_requests):
        self.app = app
        self.body_limit = body_limit
        self.max_requests = max_requests
        self.running = 0

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)
        if self.running >= self.max_requests:
            return await JSONResponse(BUSY, 503, headers={"Retry-After": "5"})(scope, receive, send)
        most = self.body_limit(scope["method"], scope["path"])
        length = dict(scope["headers"]).get(b"content-length")
        if length is not None and (not length.isdigit() or int(length) > most):
            return await JSONResponse({"error": "too big"}, 413)(scope, receive, send)
        seen = 0

        async def counted():
            nonlocal seen
            msg = await receive()
            if msg["type"] == "http.request":
                seen += len(msg.get("body", b""))
                if seen > most:
                    raise HttpError(413, {"error": "too big"})
            return msg

        self.running += 1
        try:
            await self.app(scope, counted, send)
        except Exception:
            # Starlette re-raises after the 503 handler has answered; uvicorn would log the traceback,
            # and database messages carry row values. The handler already printed the type name.
            pass
        finally:
            self.running -= 1


class WriteLimit:
    """At most [most] calls per key in any 60 s (writes per account, /a/ requests per address)."""

    def __init__(self, most):
        self.most = most
        self.seen = {}

    def allow(self, key):
        now = time.monotonic()
        times = [t for t in self.seen.get(key, ()) if now - t < 60]
        if len(times) >= self.most:
            self.seen[key] = times
            return False, int(60 - (now - times[0])) + 1
        times.append(now)
        self.seen[key] = times
        if len(self.seen) > 10000:  # forget idle keys
            self.seen = {k: v for k, v in self.seen.items() if v and now - v[-1] < 60}
        return True, 0


def last_forwarded(xff, direct):
    """The client address from X-Forwarded-For: its LAST entry. The service listens only on 127.0.0.1
    behind Caddy, the one proxy in front of it. Caddy's reverse_proxy (no trusted_proxies set) appends
    the address it saw to whatever X-Forwarded-For the client sent, so earlier entries are made up by
    the client; only the last one is Caddy's. Another proxy in front of Caddy would break this."""
    return xff.split(",")[-1].strip() if xff else direct


def client_ip(request: Request):
    return last_forwarded(request.headers.get("X-Forwarded-For"), request.client.host if request.client else "")


def who(request: Request):
    auth = request.headers.get("Authorization", "")
    return request.headers.get("X-User", ""), auth[7:] if auth.startswith("Bearer ") else ""


def add_handlers(app: FastAPI, extra_busy=()):
    """HttpError -> its response; anything unexpected -> 503 without details (also in the log).
    [extra_busy]: exception types that mean "busy" (e.g. the database pool's timeout)."""

    @app.exception_handler(HttpError)
    async def http_error(request, e):
        return JSONResponse(e.body, e.status, headers={"Cache-Control": "no-store"})

    @app.exception_handler(Exception)
    async def problem(request, e):  # a database hiccup: no details to the phone or the log
        if isinstance(e, (Busy,) + tuple(extra_busy)):
            return JSONResponse(BUSY, 503, headers={"Retry-After": "5"})
        print(f"dedoom-api: {type(e).__name__}", file=sys.stderr, flush=True)
        return JSONResponse(PROBLEM, 503)

    @app.middleware("http")
    async def no_store(request, call_next):
        response = await call_next(request)
        response.headers["Cache-Control"] = "no-store"
        return response


def owner_name():
    """The owner's username, or None (no owner file, or not a valid username)."""
    path = os.environ.get("DEDOOM_OWNER_FILE")
    if not path and os.environ.get("CREDENTIALS_DIRECTORY"):
        path = os.path.join(os.environ["CREDENTIALS_DIRECTORY"], "owner")
    try:
        with open(path or "/etc/dedoom-accounts/owner", encoding="utf-8") as f:
            name = f.readline().strip()
    except (OSError, UnicodeDecodeError):
        return None
    return name if USER_RE.match(name) else None


def read_backup_status(now_ms):
    """{"ok", "problem", "last_success_at", "last_failure_at", "last_error", "last_file", "last_warning",
    "now"}: times in ms since 1970 (null = never). ok is true only if the last backup succeeded within
    BACKUP_STALE_MS and nothing failed after it; problem is a short reason when it isn't."""
    path = os.environ.get("DEDOOM_BACKUP_STATUS_FILE", "/var/lib/dedoom-accounts/backup-status.json")
    try:
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
    except (OSError, ValueError):
        data = {}
    if not isinstance(data, dict):
        data = {}

    def ms(k):
        v = data.get(k)
        return v if isinstance(v, int) and not isinstance(v, bool) else None

    def text(k):
        v = data.get(k)
        return v[:200] if isinstance(v, str) else None

    ok_at, bad_at = ms("last_success_at"), ms("last_failure_at")
    if bad_at is not None and (ok_at is None or bad_at > ok_at):
        problem = "the last backup failed"
    elif ok_at is None:
        problem = "no backup recorded"
    elif now_ms - ok_at > BACKUP_STALE_MS:
        problem = "no backup for %d hours" % ((now_ms - ok_at) // 3600_000)
    else:
        problem = None
    return {"ok": problem is None, "problem": problem, "last_success_at": ok_at, "last_failure_at": bad_at,
            "last_error": text("last_error"), "last_file": text("last_file"), "last_warning": text("last_warning"),
            "now": now_ms}


def backup_status(accounts: Accounts, user, token):
    """The owner's backup warning. Anyone else, signed in or not, gets the same 404 as an unknown route."""
    acc, _ = accounts._session(user, token)
    owner = owner_name()
    if acc is None or owner is None or acc["user"] != owner:
        return 404, NOT_FOUND
    return 200, read_backup_status(accounts._now_ms())


def register(app: FastAPI, accounts: Accounts):
    """Adds /a/health and the other /a/ routes to [app]."""
    per_ip = WriteLimit(IP_REQUESTS_PER_MIN)

    async def json_body(request):
        try:
            body = await request.json()
        except ValueError:
            return None
        return body if isinstance(body, dict) else None

    @app.get("/a/health")
    def health():
        code, out = accounts.health()
        return JSONResponse(out, code)

    @app.api_route("/a/{route:path}", methods=["GET", "POST", "PUT"])
    async def account_route(route: str, request: Request):
        ok, wait = per_ip.allow(net_key(client_ip(request)))
        if not ok:
            return JSONResponse({"error": "slow down", "retry_after": 60}, 429)
        method, path, a = request.method, "/a/" + route, accounts
        user, token = who(request)
        if method == "GET":
            if path == "/a/backup/meta":
                fn = lambda: a.call(a.backup_meta, user, token)  # noqa: E731
            elif path == "/a/backup":
                rev = request.query_params.get("rev")
                if rev is not None:
                    if not rev.isdigit() or len(rev) > 18:
                        return JSONResponse({"error": "bad request"}, 400)
                    rev = int(rev)
                fn = lambda: a.call(a.backup_get, user, token, rev)  # noqa: E731
            elif path == "/a/backup/versions":
                fn = lambda: a.call(a.backup_versions, user, token)  # noqa: E731
            elif path == "/a/sessions":
                fn = lambda: a.call(a.sessions, user, token)  # noqa: E731
            elif path == "/a/backup-status":
                fn = lambda: a.call(backup_status, a, user, token)  # noqa: E731
            else:
                return JSONResponse(NOT_FOUND, 404)
        else:
            routes = {
                ("POST", "/a/signup"): lambda b, ip: a.call(a.signup, ip, b),
                ("POST", "/a/login"): lambda b, ip: a.call(a.login, ip, b),
                ("POST", "/a/recover"): lambda b, ip: a.call(a.login, ip, b, recovery=True),
                ("POST", "/a/password"): lambda b, ip: a.call(a.set_password, user, token, b, ip),
                ("POST", "/a/recovery-code"): lambda b, ip: a.call(a.set_recovery, user, token, b, ip),
                ("POST", "/a/logout"): lambda b, ip: a.call(a.logout, user, token, ip),
                ("POST", "/a/sessions/sign-out-others"): lambda b, ip: a.call(a.sign_out_others, user, token, ip),
                ("POST", "/a/delete"): lambda b, ip: a.call(a.delete_account, user, token, b, ip),
                ("PUT", "/a/backup"): lambda b, ip: a.call(a.backup_put, user, token, b),
            }
            handler = routes.get((method, path))
            if handler is None:
                return JSONResponse(NOT_FOUND, 404)
            body = await json_body(request)
            if body is None:
                return JSONResponse({"error": "bad request"}, 400)
            ip = client_ip(request)
            fn = lambda: handler(body, ip)  # noqa: E731
        loop = asyncio.get_running_loop()
        code, out = await loop.run_in_executor(None, fn)  # scrypt and the database block
        return JSONResponse(out, code)


def create_app(accounts: Accounts, max_requests=24):
    """The account routes alone (test_server.py): no /v1/, no database pool needed."""
    app = FastAPI(title="de-doom accounts", docs_url=None, redoc_url=None, openapi_url=None)
    add_handlers(app)
    register(app, accounts)
    return Guard(app, account_body_limit, max_requests)
