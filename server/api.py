#!/usr/bin/env python3
"""
de-doom API (dedoom-api.service): the account routes (/a/*, unchanged from relay.py) and the app's
data (/v1/*) on the accounts PostgreSQL database. Design: docs/2026-12-10-server-database-design.md.

One uvicorn worker on 127.0.0.1:8771; Caddy forwards /dedoom/a/* and /dedoom/v1/* to it. Signed-in
calls send "Authorization: Bearer <token>" and "X-User: <username>". Bodies are JSON. Logs carry
no bodies, tokens, usernames or decrypted text.

Environment: DEDOOM_PG (+ the db_password credential or DEDOOM_PG_PASSWORD_FILE), the data key
(data_key credential or DEDOOM_DATA_KEY_FILE), DEDOOM_PG_POOL, DEDOOM_MAX_REQUESTS,
DEDOOM_HOST, DEDOOM_PORT.
"""
import asyncio
import os
import sys
import time
from contextlib import contextmanager
from dataclasses import dataclass
from typing import Optional

HERE = os.path.dirname(os.path.abspath(__file__))
for p in (os.path.join(HERE, "vendor"), HERE):
    if os.path.isdir(p) and p not in sys.path:
        sys.path.insert(0, p)

from fastapi import Body, Depends, FastAPI, Request  # noqa: E402
from fastapi.exceptions import RequestValidationError  # noqa: E402
from fastapi.responses import JSONResponse  # noqa: E402
from psycopg_pool import PoolTimeout  # noqa: E402

import feed  # noqa: E402
import links  # noqa: E402
import partner  # noqa: E402
import records  # noqa: E402
import rules  # noqa: E402
from accounts import MAX_BACKUP_CHARS, Accounts, Busy  # noqa: E402
from records import KINDS, Conflict, Forbidden, Invalid  # noqa: E402

MAX_BODY = 64 * 1024
MAX_IMPORT_BODY = 2 * 1024 * 1024
MAX_ACCOUNT_BODY = 8 * 1024
WRITES_PER_MIN = 120
IP_REQUESTS_PER_MIN = 120  # /a/ routes per address, as relay.py
MAX_REQUESTS = int(os.environ.get("DEDOOM_MAX_REQUESTS", "24"))

BUSY = {"error": "busy, try again", "retry_after": 5}
PROBLEM = {"error": "server problem, try again", "retry_after": 10}


class HttpError(Exception):
    def __init__(self, status, body):
        self.status, self.body = status, body


@dataclass
class Me:
    account_id: int
    username: str
    session_id: Optional[int]
    enforcer: bool


def body_limit(method, path):
    if path == "/v1/import":
        return MAX_IMPORT_BODY
    if path.startswith("/a/"):
        return MAX_BACKUP_CHARS + 1024 if (method, path) == ("PUT", "/a/backup") else MAX_ACCOUNT_BODY
    return MAX_BODY


class Guard:
    """ASGI middleware: bodies over the route's limit get 413 (also when streamed without a
    length), and more than MAX_REQUESTS requests at once get an immediate 503."""

    def __init__(self, app):
        self.app = app
        self.running = 0

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)
        if self.running >= MAX_REQUESTS:
            return await JSONResponse(BUSY, 503, headers={"Retry-After": "5"})(scope, receive, send)
        most = body_limit(scope["method"], scope["path"])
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
        finally:
            self.running -= 1


class WriteLimit:
    """At most WRITES_PER_MIN writes per account in any 60 s; also used per address for /a/."""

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


def client_ip(request: Request):
    # Caddy sets X-Forwarded-For; the service itself only listens on 127.0.0.1.
    return request.headers.get("X-Forwarded-For", request.client.host if request.client else "").split(",")[0].strip()


def who(request: Request):
    auth = request.headers.get("Authorization", "")
    return request.headers.get("X-User", ""), auth[7:] if auth.startswith("Bearer ") else ""


def create_app(accounts: Accounts, box) -> FastAPI:
    app = FastAPI(title="de-doom", docs_url=None, redoc_url=None, openapi_url="/v1/openapi.json")
    app.state.accounts, app.state.box = accounts, box
    writes = WriteLimit(WRITES_PER_MIN)
    per_ip = WriteLimit(IP_REQUESTS_PER_MIN)
    pool = accounts.store.pool

    @contextmanager
    def conn():
        """One pooled connection, one transaction."""
        with pool.connection() as c:
            yield c

    app.state.conn = conn

    @app.exception_handler(HttpError)
    async def http_error(request, e):
        return JSONResponse(e.body, e.status, headers={"Cache-Control": "no-store"})

    @app.exception_handler(Invalid)
    async def invalid(request, e):
        return JSONResponse({"error": "invalid", "field": e.field}, 422)

    @app.exception_handler(RequestValidationError)
    async def invalid_request(request, e):
        loc = e.errors()[0].get("loc", ()) if e.errors() else ()
        return JSONResponse({"error": "invalid", "field": str(loc[-1]) if loc else ""}, 422)

    @app.exception_handler(Conflict)
    async def conflict(request, e):
        return JSONResponse({"error": "conflict", "current": e.current}, 409)

    @app.exception_handler(Exception)
    async def problem(request, e):  # a database hiccup: no details to the phone or the log
        if isinstance(e, (Busy, PoolTimeout)):
            return JSONResponse(BUSY, 503, headers={"Retry-After": "5"})
        print(f"dedoom-api: {type(e).__name__}", file=sys.stderr, flush=True)
        return JSONResponse(PROBLEM, 503)

    @app.middleware("http")
    async def no_store(request, call_next):
        response = await call_next(request)
        response.headers["Cache-Control"] = "no-store"
        return response

    def me(request: Request) -> Me:
        user, token = who(request)
        acc, _ = accounts.call(accounts._session, user, token)
        if not isinstance(acc, dict):
            raise HttpError(*Accounts.NO_SESSION)
        with conn() as c:
            enforcer = c.execute("SELECT enforcer_session FROM dedoom.accounts WHERE id = %s", (acc["id"],)).fetchone()[0]
        return Me(acc["id"], acc["user"], acc["session_id"], enforcer is not None and enforcer == acc["session_id"])

    def write_slot(m: Me = Depends(me)) -> Me:
        ok, wait = writes.allow(m.account_id)
        if not ok:
            raise HttpError(429, {"error": "slow down", "retry_after": wait})
        return m

    app.state.me, app.state.write_slot = me, write_slot

    # ---------------- /a/: the account routes, as relay.py serves them ----------------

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
        ok, wait = per_ip.allow(client_ip(request))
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
            else:
                return JSONResponse({"error": "not found"}, 404)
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
                return JSONResponse({"error": "not found"}, 404)
            body = await json_body(request)
            if body is None:
                return JSONResponse({"error": "bad request"}, 400)
            ip = client_ip(request)
            fn = lambda: handler(body, ip)  # noqa: E731
        loop = asyncio.get_running_loop()
        code, out = await loop.run_in_executor(None, fn)  # scrypt and the database block
        return JSONResponse(out, code)

    # ---------------- /v1/ ----------------

    @app.post("/v1/enforcer")
    def claim_enforcer(m: Me = Depends(write_slot)):
        """This session's phone becomes the one that judges the day and writes judged data."""
        with conn() as c:
            c.execute("UPDATE dedoom.accounts SET enforcer_session = %s WHERE id = %s", (m.session_id, m.account_id))
        return {"enforcer": True}

    # ---------------- links, partner reads, first load ----------------

    @app.exception_handler(links.LinkError)
    async def link_error(request, e):
        return JSONResponse({"error": e.error}, e.status)

    @app.post("/v1/link/invite")
    def link_invite(m: Me = Depends(write_slot)):
        with conn() as c:
            return {"code": links.invite(c, m.account_id)}

    @app.post("/v1/link/accept")
    def link_accept(body: dict = Body(...), m: Me = Depends(write_slot)):
        with conn() as c:
            return {"link_id": links.accept(c, m.account_id, body.get("code"))}

    @app.post("/v1/link/end")
    def link_end(m: Me = Depends(write_slot)):
        with conn() as c:
            if links.end(c, m.account_id, ended_by=m.account_id) is None:
                raise HttpError(404, {"error": "no_link"})
        return {"ok": True}

    @app.get("/v1/partner/{kind_name}")
    def partner_records(kind_name: str, since_rev: int = 0, m: Me = Depends(me)):
        kind = kind_of(kind_name)
        if kind.partner == "no":
            raise HttpError(403, {"error": "not_visible"})
        with conn() as c:
            link = links.active(c, m.account_id)
            if link is None:
                raise HttpError(403, {"error": "no_link"})
            return {"rows": records.read(c, box, kind, link.partner_id, since_rev, fields=kind.partner_fields,
                                         window_from=links.window_from(c, kind, link, link.partner_id))}

    @app.exception_handler(partner.ActionError)
    async def action_error(request, e):
        return JSONResponse({"error": e.error}, e.status)

    @app.post("/v1/partner/actions")
    def partner_action(body: dict = Body(...), m: Me = Depends(write_slot)):
        """Decide, pick, end early, grant or flag: stored and applied to the partner's records at once."""
        with conn() as c:
            out = partner.apply(c, box, m, body)
            for owner, name, key in out["touched"]:
                feed.record_change(c, owner, KINDS[name], key)
        return {"action": out["action"], "applied": out["applied"]}

    @app.get("/v1/partner-actions")
    def partner_actions(since_rev: int = 0, m: Me = Depends(me)):
        with conn() as c:
            return {"rows": partner.read_actions(c, box, m.account_id, since_rev)}

    @app.get("/v1/me")
    def get_me(m: Me = Depends(me)):
        def one(c, name, owner, fields=None):
            rows = records.read(c, box, KINDS[name], owner, fields=fields)
            return rows[0] if rows else None

        with conn() as c:
            link = links.active(c, m.account_id)
            out = {
                "account": {"id": m.account_id, "username": m.username},
                "enforcer": m.enforcer,
                "has_data": c.execute(
                    """SELECT EXISTS (SELECT 1 FROM dedoom.breaks WHERE account_id = %(a)s)
                       OR EXISTS (SELECT 1 FROM dedoom.days WHERE account_id = %(a)s)
                       OR EXISTS (SELECT 1 FROM dedoom.settings WHERE account_id = %(a)s)""",
                    {"a": m.account_id}).fetchone()[0],
                "profile": one(c, "profile", m.account_id),
                "settings": one(c, "settings", m.account_id),
                "app_rules": records.read(c, box, KINDS["app-rules"], m.account_id),
                "site_rules": records.read(c, box, KINDS["site-rules"], m.account_id),
                "state": one(c, "state", m.account_id),
                "link": None,
                "seq": c.execute("SELECT coalesce(max(seq), 0) FROM dedoom.changes WHERE audience_id = %s",
                                 (m.account_id,)).fetchone()[0],
            }
            if link is not None:
                (username,) = c.execute("SELECT username FROM dedoom.accounts WHERE id = %s",
                                        (link.partner_id,)).fetchone()
                prof = one(c, "profile", link.partner_id, KINDS["profile"].partner_fields)
                out["link"] = {"id": link.id, "started_at": records.to_wire("ms", link.started_at),
                               "partner": {"username": username, "display_name": (prof or {}).get("display_name")}}
        return out

    register_records(app, box, conn, me, write_slot)  # last: its /v1/{kind} paths would shadow the routes above
    return Guard(app)


def kind_of(name):
    kind = KINDS.get(name)
    if kind is None:
        raise HttpError(404, {"error": "not found"})
    return kind


def key_of(kind, raw):
    if bool(kind.key) != (raw is not None):
        raise HttpError(404, {"error": "not found"})
    return (records.parse_key(kind, raw),) if kind.key else ()


def base_rev_of(v):
    if v is not None and (isinstance(v, bool) or not isinstance(v, int) or v < 0):
        raise Invalid("base_rev")
    return v


def register_records(app, box, conn, me, write_slot):
    """Own records: GET /v1/<kind>?since_rev=, PUT /v1/<kind>[/<key>], DELETE /v1/<kind>/<key>, POST /v1/events."""

    def gate(m, kind):
        if kind.enforcer_only and not m.enforcer:
            raise HttpError(403, {"error": "not_enforcer"})

    def put_record(kind_name, raw_key, body, m):
        kind = kind_of(kind_name)
        if kind.append_only:
            raise HttpError(405, {"error": "append only"})
        key = key_of(kind, raw_key)
        body = dict(body)
        base_rev = base_rev_of(body.pop("base_rev", None))
        values = records.clean(kind, body)
        touched = []
        with conn() as c:
            try:
                row = records.write(c, box, kind, m.account_id, key, values, base_rev,
                                    lambda old, new: touched.extend(rules.check(c, m, kind, old, new)))
            except Forbidden as e:
                if e.reason == "not_enforcer":
                    raise HttpError(403, {"error": "not_enforcer"}) from None
                raise HttpError(409, {"error": e.reason,
                                      "current": records.read_one(c, box, kind, m.account_id, key)}) from None
            for name, k in touched:
                feed.record_change(c, m.account_id, KINDS[name], k)
            feed.record_change(c, m.account_id, kind, key)
        return {"row": row}

    @app.get("/v1/{kind_name}")
    def get_records(kind_name: str, since_rev: int = 0, m: Me = Depends(me)):
        kind = kind_of(kind_name)
        with conn() as c:
            return {"rows": records.read(c, box, kind, m.account_id, since_rev)}

    @app.post("/v1/events")
    def add_event(body: dict = Body(...), m: Me = Depends(write_slot)):
        kind = KINDS["events"]
        values = records.clean(kind, body)
        with conn() as c:
            row = records.append(c, box, kind, m.account_id, values)
            feed.record_change(c, m.account_id, kind, (row["id"],))
        return {"row": row}

    @app.put("/v1/{kind_name}")
    def put_single(kind_name: str, body: dict = Body(...), m: Me = Depends(write_slot)):
        return put_record(kind_name, None, body, m)

    @app.put("/v1/{kind_name}/{key}")
    def put_keyed(kind_name: str, key: str, body: dict = Body(...), m: Me = Depends(write_slot)):
        return put_record(kind_name, key, body, m)

    @app.delete("/v1/{kind_name}/{key}")
    def delete_keyed(kind_name: str, key: str, base_rev: Optional[int] = None, m: Me = Depends(write_slot)):
        kind = kind_of(kind_name)
        k = key_of(kind, key)
        gate(m, kind)
        with conn() as c:
            try:
                records.delete(c, box, kind, m.account_id, k, base_rev)
            except Forbidden as e:
                raise HttpError(403, {"error": e.reason}) from None
            feed.record_change(c, m.account_id, kind, k)
        return {"ok": True}


def main():
    import uvicorn

    from accounts_pg import store_from_env
    from crypto_box import Box

    app = create_app(Accounts(store_from_env()), Box.from_env())
    uvicorn.run(app, host=os.environ.get("DEDOOM_HOST", "127.0.0.1"), port=int(os.environ.get("DEDOOM_PORT", "8771")),
                workers=1, log_level="warning", access_log=False, ws_ping_interval=30, ws_ping_timeout=30)


if __name__ == "__main__":
    main()
