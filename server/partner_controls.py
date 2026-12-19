"""
Partner controls on the server (app: ControlsCore.kt, Controls.kt). The same rules as the phones:

- Linking is enough: an area without a row is Change directly under DEFAULT_EPOCH, and every change
  needs a reason. Each person may set, per area, Off, Ask me first or Change directly for their linked
  partner (set_level; Off is a row of its own). Turning an area on again from Off gives a new epoch;
  Ask <-> Direct keeps it. Turning it off refuses that area's open changes (why "revoked").
- A partner's change (submit) is refused unless the link is active and the owner allows its area
  now, under the same epoch it was made under. Ask me first stores it as "wait"; Change directly as
  "sent" (the owner's phone applies it and answers).
- Only the owner answers (answer). An approval is checked again: access turned off or changed
  meanwhile refuses it. Ending the link (links.end -> end_link) deletes the permissions and refuses
  every open change ("unlinked").

Ids come from the actor's phone: sending the same id again returns the stored change.
"""
import json
import re

import links
import records
from records import Invalid

AREAS = ("night", "bedtime", "alarms", "workout", "study", "limits", "exceptions", "unlock")
LEVELS = ("off", "ask", "direct")
# ControlsCore.kt Op.AREA
OPS = {
    "night.tonight": "night", "night.on": "night", "night.off": "night", "night.plan": "night", "night.apps": "night",
    "bed.groups": "bedtime",
    "alarm.put": "alarms", "alarm.del": "alarms", "alarm.on": "alarms",
    "workout.plan": "workout", "workout.days": "workout", "workout.once": "workout",
    "study.goal": "study", "study.days": "study", "school.days": "study", "study.pause": "study",
    "limit.put": "limits", "limit.del": "limits", "window.put": "limits", "window.del": "limits",
    "exc.exam": "exceptions", "exc.out": "exceptions", "exc.once": "exceptions", "exc.extra": "exceptions",
    "unlock.grant": "unlock",
}
OPEN = ("wait", "sent")
ID_RE = re.compile(r"^[A-Za-z0-9]{6,40}$")
EPOCH_RE = re.compile(r"^[A-Za-z0-9]{4,24}$")
WHY_RE = re.compile(r"^[a-z_]{1,32}$")
EPOCH_ALPHA = "abcdefghijkmnpqrstuvwxyz23456789"
# ControlsCore.kt DEFAULT_EPOCH: the access of an area the owner never changed.
DEFAULT_EPOCH = "link"
MAX_REASON = 300
MAX_DATA = 16_000


class ControlError(Exception):
    def __init__(self, status, error):
        super().__init__(error)
        self.status, self.error = status, error


def _epoch():
    import secrets
    return "".join(secrets.choice(EPOCH_ALPHA) for _ in range(8))


def _link(conn, account_id):
    link = links.active(conn, account_id)
    if link is None:
        raise ControlError(403, "no_link")
    return link


def _rows(conn, link_id, owner_id) -> dict:
    rows = conn.execute("SELECT area, level, epoch FROM dedoom.partner_permissions WHERE link_id = %s AND owner_id = %s",
                        (link_id, owner_id)).fetchall()
    return {a: {"level": l, "epoch": e} for a, l, e in rows}


def levels(conn, link_id, owner_id) -> dict:
    """The areas the partner may change now: the owner's row, or Change directly without one. Off is absent."""
    rows = _rows(conn, link_id, owner_id)
    out = {}
    for a in AREAS:
        p = rows.get(a, {"level": "direct", "epoch": DEFAULT_EPOCH})
        if p["level"] != "off":
            out[a] = p
    return out


def permissions(conn, account_id) -> dict:
    """What I allow my partner ("mine") and what my partner allows me ("theirs"), this link only."""
    link = _link(conn, account_id)
    return {"mine": levels(conn, link.id, account_id), "theirs": levels(conn, link.id, link.partner_id)}


def set_level(conn, account_id, area, level) -> dict:
    if area not in AREAS:
        raise Invalid("area")
    if level not in LEVELS:
        raise Invalid("level")
    link = _link(conn, account_id)
    cur = _rows(conn, link.id, account_id).get(area, {"level": "direct", "epoch": DEFAULT_EPOCH})
    # A new epoch only when turned on again from Off; Ask <-> Direct (and turning off) keeps it.
    epoch = _epoch() if cur["level"] == "off" and level != "off" else cur["epoch"]
    conn.execute(
        """INSERT INTO dedoom.partner_permissions (link_id, owner_id, area, level, epoch)
           VALUES (%s, %s, %s, %s, %s)
           ON CONFLICT (link_id, owner_id, area) DO UPDATE SET level = EXCLUDED.level, epoch = EXCLUDED.epoch,
               updated_at = now(), rev = nextval('dedoom.rev_seq')""",
        (link.id, account_id, area, level, epoch))
    if level == "off":
        _refuse(conn, "target_id = %s AND link_id = %s AND area = %s", (account_id, link.id, area), "revoked")
    return permissions(conn, account_id)


def _refuse(conn, where, args, why):
    conn.execute(f"""UPDATE dedoom.partner_controls SET status = 'rej', why = %s, updated_at = now(),
                         rev = nextval('dedoom.rev_seq') WHERE status IN ('wait', 'sent') AND {where}""",
                 (why, *args))


def end_link(conn, link_id):
    """The link ended: its permissions go, and open changes are refused."""
    conn.execute("DELETE FROM dedoom.partner_permissions WHERE link_id = %s", (link_id,))
    _refuse(conn, "link_id = %s", (link_id,), "unlinked")


COLUMNS = ("id", "link_id", "actor_id", "target_id", "area", "op", "epoch", "data", "reason", "status", "why",
           "applies", "client_at", "rev")


def read(conn, box, account_id, since_rev=0, control_id=None):
    where, args = "(actor_id = %s OR target_id = %s) AND rev > %s", [account_id, account_id, since_rev]
    if control_id is not None:
        where, args = "id = %s", [control_id]
    out = []
    for r in conn.execute(f"SELECT {', '.join(COLUMNS)} FROM dedoom.partner_controls WHERE {where} ORDER BY rev",
                          args).fetchall():
        d = dict(zip(COLUMNS, r))
        aad = f"partner_controls:{d['actor_id']}"
        data = box.open(d["data"], aad + ":data")
        d.update(data=json.loads(data) if data else None, reason=box.open(d["reason"], aad + ":reason"),
                 applies=box.open(d["applies"], f"partner_controls:{d['target_id']}:applies"),
                 client_at=records.to_wire("ms", d["client_at"]))
        out.append(d)
    return out


def submit(conn, box, account_id, body: dict) -> dict:
    """A change to the partner's phone. Refused (403/409) unless allowed now under the same access."""
    cid, op, epoch = body.get("id"), body.get("op"), body.get("epoch")
    if not isinstance(cid, str) or not ID_RE.match(cid):
        raise Invalid("id")
    if op not in OPS:
        raise Invalid("op")
    area = body.get("area", OPS[op])
    if area != OPS[op]:
        raise Invalid("area")
    if not isinstance(epoch, str) or not EPOCH_RE.match(epoch):
        raise Invalid("epoch")
    reason = body.get("reason")
    if not isinstance(reason, str) or not reason.strip() or len(reason) > MAX_REASON:
        raise Invalid("reason")
    data = body.get("data") or {}
    if not isinstance(data, dict):
        raise Invalid("data")
    raw = json.dumps(data, separators=(",", ":"))
    if len(raw) > MAX_DATA:
        raise Invalid("data")
    client_at = body.get("client_at")
    old = read(conn, box, None, control_id=cid)
    if old:
        if old[0]["actor_id"] != account_id:
            raise ControlError(409, "id_taken")
        return old[0]
    link = _link(conn, account_id)
    perm = levels(conn, link.id, link.partner_id).get(area)
    if perm is None:
        raise ControlError(403, "no_access")
    if perm["epoch"] != epoch:
        raise ControlError(409, "revoked")
    status = "sent" if perm["level"] == "direct" else "wait"
    aad = f"partner_controls:{account_id}"
    conn.execute(
        """INSERT INTO dedoom.partner_controls (id, link_id, actor_id, target_id, area, op, epoch, data, reason, status,
               client_at) VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)""",
        (cid, link.id, account_id, link.partner_id, area, op, epoch, box.seal(raw, aad + ":data"),
         box.seal(reason.strip(), aad + ":reason"), status, records.to_db("ms", client_at) if client_at else None))
    return read(conn, box, None, control_id=cid)[0]


def answer(conn, box, account_id, cid, body: dict) -> dict:
    """The owner's answer to an open change: ok (applied), no (declined) or rej (refused, with why)."""
    st, why, applies = body.get("status"), body.get("why"), body.get("applies")
    if st not in ("ok", "no", "rej"):
        raise Invalid("status")
    if why is not None and (not isinstance(why, str) or not WHY_RE.match(why)):
        raise Invalid("why")
    if applies is not None and (not isinstance(applies, str) or len(applies) > 300):
        raise Invalid("applies")
    rows = read(conn, box, None, control_id=cid)
    if not rows or rows[0]["target_id"] != account_id:
        raise ControlError(404, "unknown_control")
    c = rows[0]
    if c["status"] not in OPEN:
        raise ControlError(409, "state")
    if st == "ok":
        # Applied or approved: only under access that still holds (the same link, area and epoch).
        link = links.active(conn, account_id)
        perm = levels(conn, link.id, account_id).get(c["area"]) if link and link.id == c["link_id"] else None
        if perm is None or perm["epoch"] != c["epoch"]:
            _refuse(conn, "id = %s", (cid,), "revoked")
            raise ControlError(409, "revoked")
    conn.execute(
        """UPDATE dedoom.partner_controls SET status = %s, why = %s, applies = %s, updated_at = now(),
               rev = nextval('dedoom.rev_seq') WHERE id = %s""",
        (st, why if st == "rej" else None,
         box.seal(applies, f"partner_controls:{account_id}:applies") if applies else None, cid))
    return read(conn, box, None, control_id=cid)[0]
