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
import re
import sys
import time
from contextlib import contextmanager
from dataclasses import dataclass
from typing import Optional

HERE = os.path.dirname(os.path.abspath(__file__))
for p in (os.path.join(HERE, "vendor"), HERE):
    if os.path.isdir(p) and p not in sys.path:
        sys.path.insert(0, p)

from fastapi import Body, Depends, FastAPI, Request, WebSocket, WebSocketDisconnect  # noqa: E402
from fastapi.exceptions import RequestValidationError  # noqa: E402
from fastapi.responses import JSONResponse  # noqa: E402
import psycopg  # noqa: E402
from psycopg.types.json import Jsonb  # noqa: E402
from psycopg_pool import PoolTimeout  # noqa: E402

import feed  # noqa: E402
import links  # noqa: E402
import importer  # noqa: E402
import partner  # noqa: E402
import partner_controls  # noqa: E402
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
PUSH_TOKEN_RE = re.compile(r"^[A-Za-z0-9_:.-]{20,4096}\Z")  # as the push_tokens CHECK (migration 007)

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
        except Exception:
            # Starlette re-raises after the 503 handler has answered; uvicorn would log the traceback,
            # and database messages carry row values. The handler already printed the type name.
            pass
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

    hub = feed.Hub()
    app.state.hub = hub

    @contextmanager
    def tx(origin=None):
        """One transaction and its change-feed batch; the batch's frames go out after commit, and the
        push service hears of it then too (NOTIFY). [origin]: the session making the change."""
        with pool.connection() as c:
            f = feed.Batch(c, origin)
            yield c, f
            f.flush()
        hub.publish(f)

    @app.post("/v1/enforcer")
    def claim_enforcer(m: Me = Depends(write_slot)):
        """This session's phone becomes the one that judges the day and writes judged data."""
        with conn() as c:
            c.execute("UPDATE dedoom.accounts SET enforcer_session = %s WHERE id = %s", (m.session_id, m.account_id))
        return {"enforcer": True}

    # ---------------- Firebase push token of this session's phone ----------------

    @app.put("/v1/push-token")
    def put_push_token(body: dict = Body(...), m: Me = Depends(write_slot)):
        """{"token": "<FCM registration token>"}: pushes for this account go to this phone while the
        session lives. The same token on another session (signed in again, or another account on this
        phone) is dropped there first, so a phone never gets pushes for an account it left."""
        token = body.get("token")
        if not isinstance(token, str) or not PUSH_TOKEN_RE.match(token):
            raise Invalid("token")
        if m.session_id is None:
            raise HttpError(*Accounts.NO_SESSION)
        with conn() as c:
            c.execute("DELETE FROM dedoom.push_tokens WHERE token = %s AND session_id <> %s", (token, m.session_id))
            c.execute("""INSERT INTO dedoom.push_tokens (session_id, account_id, token) VALUES (%s, %s, %s)
                         ON CONFLICT (session_id) DO UPDATE SET token = EXCLUDED.token, updated_at = now()""",
                      (m.session_id, m.account_id, token))
        return {"ok": True}

    @app.delete("/v1/push-token")
    def delete_push_token(m: Me = Depends(write_slot)):
        with conn() as c:
            c.execute("DELETE FROM dedoom.push_tokens WHERE session_id = %s", (m.session_id,))
        return {"ok": True}

    # ---------------- links, partner reads and actions, first load, feed ----------------

    @app.exception_handler(links.LinkError)
    async def link_error(request, e):
        return JSONResponse({"error": e.error}, e.status)

    @app.exception_handler(partner.ActionError)
    async def action_error(request, e):
        return JSONResponse({"error": e.error}, e.status)

    @app.post("/v1/link/invite")
    def link_invite(m: Me = Depends(write_slot)):
        with conn() as c:
            return {"code": links.invite(c, m.account_id)}

    @app.post("/v1/link/accept")
    def link_accept(body: dict = Body(...), m: Me = Depends(write_slot)):
        with tx(m.session_id) as (c, f):
            link_id = links.accept(c, m.account_id, body.get("code"))
            f.link([m.account_id, f.partner_of(m.account_id)], link_id)
        return {"link_id": link_id}

    @app.post("/v1/link/end")
    def link_end(m: Me = Depends(write_slot)):
        with tx(m.session_id) as (c, f):
            link = links.end(c, m.account_id, ended_by=m.account_id)
            if link is None:
                raise HttpError(404, {"error": "no_link"})
            f.link([m.account_id, link.partner_id], link.id)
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

    @app.post("/v1/partner/actions")
    def partner_action(body: dict = Body(...), m: Me = Depends(write_slot)):
        """Decide, pick, end early, grant or flag: stored and applied to the partner's records at once."""
        with tx(m.session_id) as (c, f):
            out = partner.apply(c, box, m, body)
            if out["applied"]:
                for owner, name, key in out["touched"]:
                    f.record(owner, KINDS[name], key)
                f.action(out["action"])
                f.alert(out["target_id"], out["action"]["kind"], record=out["action"]["target_record"])
        return {"action": out["action"], "applied": out["applied"]}

    # Partner controls (partner_controls.py): what each person allows the other to manage.
    @app.exception_handler(partner_controls.ControlError)
    async def control_error(request, e):
        return JSONResponse({"error": e.error}, e.status)

    @app.get("/v1/partner-controls/permissions")
    def control_permissions(m: Me = Depends(me)):
        with conn() as c:
            return partner_controls.permissions(c, m.account_id)

    @app.put("/v1/partner-controls/permissions/{area}")
    def control_set_level(area: str, body: dict = Body(...), m: Me = Depends(write_slot)):
        with tx(m.session_id) as (c, f):
            return partner_controls.set_level(c, m.account_id, area, body.get("level"))

    @app.post("/v1/partner-controls")
    def control_submit(body: dict = Body(...), m: Me = Depends(write_slot)):
        with tx(m.session_id) as (c, f):
            return {"control": partner_controls.submit(c, box, m.account_id, body)}

    @app.post("/v1/partner-controls/{cid}/answer")
    def control_answer(cid: str, body: dict = Body(...), m: Me = Depends(write_slot)):
        with tx(m.session_id) as (c, f):
            return {"control": partner_controls.answer(c, box, m.account_id, cid, body)}

    @app.get("/v1/partner-controls")
    def control_read(since_rev: int = 0, m: Me = Depends(me)):
        with conn() as c:
            return {"rows": partner_controls.read(c, box, m.account_id, since_rev)}

    @app.get("/v1/partner-actions")
    def partner_actions(since_rev: int = 0, m: Me = Depends(me)):
        with conn() as c:
            return {"rows": partner.read_actions(c, box, m.account_id, since_rev)}

    @app.exception_handler(importer.ImportError_)
    async def import_error(request, e):
        return JSONResponse({"error": e.error}, e.status)

    @app.post("/v1/import")
    def import_old(body: dict = Body(...), m: Me = Depends(write_slot)):
        """The one-time move of an existing install's data (see importer.py)."""
        with tx(m.session_id) as (c, f):
            return importer.run(c, box, m, body, f)

    @app.get("/v1/changes")
    def get_changes(since: int = 0, m: Me = Depends(me)):
        with conn() as c:
            return feed.read(c, box, m.account_id, since)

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

    # ---------------- WebSocket ----------------

    def ws_session(user, token):
        acc, _ = accounts.call(accounts._session, user, token)
        if not isinstance(acc, dict):
            return None
        with conn() as c:
            enforcer = c.execute("SELECT enforcer_session FROM dedoom.accounts WHERE id = %s", (acc["id"],)).fetchone()[0]
            seq = c.execute("SELECT coalesce(max(seq), 0) FROM dedoom.changes WHERE audience_id = %s",
                            (acc["id"],)).fetchone()[0]
        return Me(acc["id"], acc["user"], acc["session_id"], enforcer == acc["session_id"]), seq

    def save_live(m, live):
        """A live frame from the enforcing phone: what is happening right now, shown to the partner."""
        if not m.enforcer:
            return
        with tx(m.session_id) as (c, f):
            c.execute("""INSERT INTO dedoom.account_state (account_id, live, last_seen_at) VALUES (%s, %s, now())
                         ON CONFLICT (account_id) DO UPDATE SET live = EXCLUDED.live, last_seen_at = now(),
                         rev = nextval('dedoom.rev_seq'), updated_at = now()""", (m.account_id, Jsonb(live)))
            f.record(m.account_id, KINDS["state"], ())

    @app.websocket("/v1/ws")
    async def ws(socket: WebSocket):
        """Nudges ({"type": "changes", "seq": N}) and alerts after each commit. The first frame must be
        {"type": "auth", "user", "token"} (never the URL). The phone may send {"type": "live", "live": {...}}."""
        await socket.accept()
        loop = asyncio.get_running_loop()
        try:
            first = await asyncio.wait_for(socket.receive_json(), timeout=10)
            got = None
            if isinstance(first, dict) and first.get("type") == "auth":
                got = await loop.run_in_executor(None, ws_session, first.get("user"), first.get("token"))
        except Exception:
            got = None
        if got is None:
            await socket.close(code=4401)
            return
        m, seq = got
        hub.add(m.account_id, socket)
        try:
            await socket.send_json({"type": "changes", "seq": seq})
            while True:
                msg = await socket.receive_json()
                if not isinstance(msg, dict):
                    continue
                if msg.get("type") == "live":
                    try:
                        live = records.check_value(KINDS["state"].fields["live"], msg.get("live"), "live")
                    except Invalid:
                        continue
                    if live is not None and writes.allow(m.account_id)[0]:
                        await loop.run_in_executor(None, save_live, m, live)
                elif msg.get("type") == "ping":
                    await socket.send_json({"type": "pong"})
        except (WebSocketDisconnect, RuntimeError, ValueError):
            pass
        finally:
            hub.remove(m.account_id, socket)

    register_records(app, box, conn, tx, me, write_slot, writes)  # last: /v1/{kind} would shadow the routes above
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


MAX_SYNC_ITEMS = 200


def register_records(app, box, conn, tx, me, write_slot, writes):
    """Own records: GET /v1/<kind>?since_rev=, PUT /v1/<kind>[/<key>], DELETE /v1/<kind>/<key>,
    POST /v1/events, and POST /v1/sync with many of those at once."""

    def put_in(c, f, m, kind_name, raw_key, body):
        kind = kind_of(kind_name)
        if kind.append_only:
            raise HttpError(405, {"error": "append only"})
        key = key_of(kind, raw_key)
        body = dict(body)
        base_rev = base_rev_of(body.pop("base_rev", None))
        values = records.clean(kind, body)
        touched, created = [], []

        def check(old, new):
            created.append(old is None)
            touched.extend(rules.check(c, m, kind, old, new))

        try:
            row = records.write(c, box, kind, m.account_id, key, values, base_rev, check)
        except Forbidden as e:
            if e.reason == "not_enforcer":
                raise HttpError(403, {"error": "not_enforcer"}) from None
            raise HttpError(409, {"error": e.reason,
                                  "current": records.read_one(c, box, kind, m.account_id, key)}) from None
        for name, k in touched:
            f.record(m.account_id, KINDS[name], k)
        f.record(m.account_id, kind, key)
        if created and created[0]:
            if kind.name == "requests":
                f.alert(f.partner_of(m.account_id), row["kind"] + "_asked")
            elif kind.name == "breaks" and row["status"] != "practice":
                f.alert(f.partner_of(m.account_id), "break")
        return {"row": row}

    def delete_in(c, f, m, kind_name, raw_key, base_rev):
        kind = kind_of(kind_name)
        k = key_of(kind, raw_key)
        if kind.enforcer_only and not m.enforcer:
            raise HttpError(403, {"error": "not_enforcer"})
        try:
            records.delete(c, box, kind, m.account_id, k, base_rev)
        except Forbidden as e:
            raise HttpError(403, {"error": e.reason}) from None
        f.record(m.account_id, kind, k)
        return {"ok": True}

    def event_in(c, f, m, body):
        kind = KINDS["events"]
        row = records.append(c, box, kind, m.account_id, records.clean(kind, body))
        f.record(m.account_id, kind, (row["id"],))
        return {"row": row}

    @app.get("/v1/{kind_name}")
    def get_records(kind_name: str, since_rev: int = 0, m: Me = Depends(me)):
        kind = kind_of(kind_name)
        with conn() as c:
            return {"rows": records.read(c, box, kind, m.account_id, since_rev)}

    @app.post("/v1/events")
    def add_event(body: dict = Body(...), m: Me = Depends(write_slot)):
        with tx(m.session_id) as (c, f):
            return event_in(c, f, m, body)

    @app.post("/v1/sync")
    def sync(body: dict = Body(...), m: Me = Depends(write_slot)):
        """Many outbox items at once: {"items": [{"op": "put"|"delete"|"event", "type", "key", "base_rev", "row"}]}.
        Each item stands alone: one failing does not undo the others."""
        items = body.get("items")
        if not isinstance(items, list) or len(items) > MAX_SYNC_ITEMS or not all(isinstance(i, dict) for i in items):
            raise Invalid("items")
        results = []
        with tx(m.session_id) as (c, f):
            for item in items:
                alerts, pending = len(f.alerts), len(f.pending)
                try:
                    if not writes.allow(m.account_id)[0]:
                        raise HttpError(429, {"error": "slow down", "retry_after": 60})
                    op, what, key, row = item.get("op"), item.get("type"), item.get("key"), item.get("row") or {}
                    if not isinstance(row, dict) or (key is not None and not isinstance(key, (str, int))):
                        raise Invalid("row")
                    key = None if key is None else str(key)
                    with c.transaction():
                        if op == "put":
                            out = put_in(c, f, m, what, key, dict(row, base_rev=item.get("base_rev")))
                        elif op == "delete":
                            out = delete_in(c, f, m, what, key, base_rev_of(item.get("base_rev")))
                        elif op == "event" and what == "events":
                            out = event_in(c, f, m, row)
                        else:
                            raise Invalid("op")
                    results.append(dict(out, ok=True))
                except HttpError as e:
                    del f.alerts[alerts:], f.pending[pending:]
                    results.append(dict(e.body, ok=False, status=e.status))
                except Invalid as e:
                    del f.alerts[alerts:], f.pending[pending:]
                    results.append({"ok": False, "status": 422, "error": "invalid", "field": e.field})
                except Conflict as e:
                    del f.alerts[alerts:], f.pending[pending:]
                    results.append({"ok": False, "status": 409, "error": "conflict", "current": e.current})
                except (psycopg.errors.DataError, psycopg.errors.IntegrityError, UnicodeError) as e:
                    # the item's savepoint is rolled back; the rest of the batch goes on
                    del f.alerts[alerts:], f.pending[pending:]
                    print(f"dedoom-api: sync item {type(e).__name__}", file=sys.stderr, flush=True)
                    results.append({"ok": False, "status": 422, "error": "invalid", "field": ""})
        return {"results": results}

    @app.put("/v1/{kind_name}")
    def put_single(kind_name: str, body: dict = Body(...), m: Me = Depends(write_slot)):
        with tx(m.session_id) as (c, f):
            return put_in(c, f, m, kind_name, None, body)

    @app.put("/v1/{kind_name}/{key}")
    def put_keyed(kind_name: str, key: str, body: dict = Body(...), m: Me = Depends(write_slot)):
        with tx(m.session_id) as (c, f):
            return put_in(c, f, m, kind_name, key, body)

    @app.delete("/v1/{kind_name}/{key}")
    def delete_keyed(kind_name: str, key: str, base_rev: Optional[int] = None, m: Me = Depends(write_slot)):
        with tx(m.session_id) as (c, f):
            return delete_in(c, f, m, kind_name, key, base_rev)


def main():
    import uvicorn

    from accounts_pg import store_from_env
    from crypto_box import Box

    app = create_app(Accounts(store_from_env()), Box.from_env())
    uvicorn.run(app, host=os.environ.get("DEDOOM_HOST", "127.0.0.1"), port=int(os.environ.get("DEDOOM_PORT", "8771")),
                workers=1, log_level="warning", access_log=False, ws_ping_interval=30, ws_ping_timeout=30,
                ws_max_size=16384)


if __name__ == "__main__":
    main()
