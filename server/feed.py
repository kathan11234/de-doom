"""
The change feed and real-time nudges (design doc section 10).

Every write adds one dedoom.changes row per audience: the owner, and the active partner when the
record is partner-visible. Phones read "everything after seq N" (GET /v1/changes), which returns
the current state of each changed record, re-checked against today's link and window. Over the
WebSocket the server only sends small frames ({"type": "changes", "seq": N} and alerts) after a
commit; frames never carry record data, so the feed stays the single source.

shortcut: one process only (sockets live in this process's memory); move to PostgreSQL
LISTEN/NOTIFY if a second worker is ever added.
"""
import asyncio
import json
import threading

import links
import partner
import records
from records import BY_TABLE, KINDS, Kind, key_text

ACTIONS = "partner_actions"
LINKS = "links"


PUSH_CHANNEL = "dedoom_push"


class Batch:
    """The feed rows and frames of one transaction; Hub.publish sends the frames after commit.
    flush() also tells the push service (push.py) about it, with NOTIFY, which PostgreSQL delivers
    only if the transaction commits. [origin] is the session that made the change: its own phone
    needs no push for it."""

    def __init__(self, conn, origin=None):
        self.conn = conn
        self.origin = origin
        self.pending = []  # (audience, owner, table, key), written by flush()
        self.seqs = {}  # audience account id -> newest seq, after flush()
        self.alerts = []  # (account id, frame)
        self._partner = {}

    def _add(self, audience, owner, tbl, key):
        self.pending.append((audience, owner, tbl, key))

    def flush(self):
        """Writes the feed rows, last thing in the transaction. Each audience's lock is held until commit,
        so that person's seq numbers are handed out in commit order: a phone that has read up to N can
        never later miss a row below N. Locks are taken in id order, so two writers cannot deadlock."""
        for audience in sorted({p[0] for p in self.pending}):
            self.conn.execute("SELECT pg_advisory_xact_lock(%s)", (audience,))
        for audience, owner, tbl, key in self.pending:
            (seq,) = self.conn.execute(
                "INSERT INTO dedoom.changes (audience_id, owner_id, tbl, record_key) VALUES (%s, %s, %s, %s) "
                "RETURNING seq", (audience, owner, tbl, key)).fetchone()
            self.seqs[audience] = seq
        self.pending = []
        self.notify_push()

    def notify_push(self):
        """One NOTIFY per account to wake: its newest seq and the alert kinds. No record data."""
        kinds = {}
        for account, frame in self.alerts:
            kinds.setdefault(account, []).append(frame["kind"])
        for account in sorted(set(self.seqs) | set(kinds)):
            payload = json.dumps({"a": account, "s": self.seqs.get(account), "x": sorted(set(kinds.get(account, ()))),
                                  "o": self.origin}, separators=(",", ":"))
            self.conn.execute("SELECT pg_notify(%s, %s)", (PUSH_CHANNEL, payload))

    def partner_of(self, account_id):
        if account_id not in self._partner:
            link = links.active(self.conn, account_id)
            self._partner[account_id] = link.partner_id if link else None
        return self._partner[account_id]

    def record(self, owner_id: int, kind: Kind, key: tuple):
        self._add(owner_id, owner_id, kind.table, key_text(kind, key))
        p = self.partner_of(owner_id)
        if kind.partner != "no" and p is not None:
            self._add(p, owner_id, kind.table, key_text(kind, key))

    def action(self, action: dict):
        for audience in {action["actor_id"], action["target_id"]} - {None}:
            self._add(audience, action["actor_id"], ACTIONS, action["id"])

    def link(self, account_ids, link_id):
        for a in account_ids:
            self._add(a, a, LINKS, str(link_id))
            self.alert(a, "link")

    def alert(self, account_id, kind, **fields):
        if account_id is not None:
            self.alerts.append((account_id, dict({"type": "alert", "kind": kind}, **fields)))


def read(conn, box, account_id: int, since: int, limit: int = 500) -> dict:
    rows = conn.execute(
        """SELECT seq, owner_id, tbl, record_key FROM dedoom.changes WHERE audience_id = %s AND seq > %s
           ORDER BY seq LIMIT %s""", (account_id, since, limit + 1)).fetchall()
    more = len(rows) > limit
    rows = rows[:limit]
    latest = {}
    for seq, owner, tbl, key in rows:  # one item per record, at its newest change
        latest.pop((owner, tbl, key), None)
        latest[(owner, tbl, key)] = seq
    link = links.active(conn, account_id)
    items = []
    for (owner, tbl, key) in latest:
        mine = owner == account_id
        if tbl == LINKS:
            items.append({"type": "link", "owner": "me", "key": key, "row": None})
            continue
        if tbl == ACTIONS:
            found = partner.read_actions(conn, box, None, action_id=key)
            if found and account_id in (found[0]["actor_id"], found[0]["target_id"]):
                items.append({"type": "partner-actions", "owner": "me" if mine else "partner", "key": key,
                              "row": found[0]})
            continue
        kind = BY_TABLE[tbl]
        k = (records.parse_key(kind, key),) if kind.key else ()
        if mine:
            row = records.read_one(conn, box, kind, owner, k)
        else:
            if link is None or link.partner_id != owner or kind.partner == "no":
                continue
            row = records.read_one(conn, box, kind, owner, k, fields=kind.partner_fields,
                                   window_from=links.window_from(conn, kind, link, owner))
            if row is None:  # outside the window, or deleted: nothing to show
                continue
        items.append({"type": kind.name, "owner": "me" if mine else "partner",
                      "key": k[0] if k else None, "row": row})
    return {"seq": rows[-1][0] if rows else since, "more": more, "items": items}


class Hub:
    """Open WebSockets per account, in this process, each with the event loop it runs on.
    publish() may be called from any thread."""

    def __init__(self):
        self.sockets = {}  # account id -> {websocket: loop}
        self.lock = threading.Lock()

    def add(self, account_id, ws):
        with self.lock:
            self.sockets.setdefault(account_id, {})[ws] = asyncio.get_running_loop()

    def remove(self, account_id, ws):
        with self.lock:
            s = self.sockets.get(account_id)
            if s:
                s.pop(ws, None)
                if not s:
                    del self.sockets[account_id]

    def publish(self, batch: Batch):
        frames = [(a, {"type": "changes", "seq": seq}) for a, seq in batch.seqs.items()] + batch.alerts
        with self.lock:
            sends = [(ws, loop, a, f) for a, f in frames for ws, loop in self.sockets.get(a, {}).items()]
        for ws, loop, a, frame in sends:
            try:
                loop.call_soon_threadsafe(lambda w=ws, a=a, f=frame: asyncio.ensure_future(self._send(w, a, f)))
            except RuntimeError:  # that loop is closed
                self.remove(a, ws)

    async def _send(self, ws, account_id, frame):
        try:
            await ws.send_json(frame)
        except Exception:
            self.remove(account_id, ws)
