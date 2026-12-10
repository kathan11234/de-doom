"""
Partner actions (design doc section 8): a decision on an appeal or request, a penalty pick,
ending a penalty early, extra time (grant) and reporting a broken rule (flag). The server
stores each action and, in the same transaction, makes its result on the partner's records,
as Rules.applyPartner did on the phone (Rules.kt at 558d600). The target's phone only receives
the result.

Action ids come from the actor's phone: sending the same id again returns the stored action and
applies nothing. Times are the server's.
"""
import datetime as dt
import secrets

import links
import records
import rules
from records import KINDS, Conflict, Field, Forbidden, Invalid, check_value

PRACTICE_DAYS = 7  # Rules.PRACTICE_DAYS
UNLOCK_PREFIX = "UNLOCK_"  # EmergencyPenalty.PREFIX
UNLOCK_MAX = 1  # EmergencyPenalty.MAX
MORE_NIGHT = "*night"  # Request.MORE_NIGHT
ROLE = "Your partner"  # Roles.PARTNER: no names in records
ID_ALPHA = "abcdefghijkmnpqrstuvwxyz23456789"

FIELDS = {
    "id": records.text(64, records.ID_RE),
    "kind": records.enum("decision", "pick", "end_early", "grant", "flag"),
    "target_record": records.text(64, records.ID_RE),
    "approve": records.bool_(),
    "option_ids": Field("option_ids"),
    "minutes": records.int_(1, 1440),
    "cutoff_min": records.int_(-1, 1439),
    "day": records.date(),
    "rule": records.enum(*records.RULES),
    "note": records.enc(500),
    "client_at": records.ms(),
}
NEEDS = {"decision": ("target_record", "approve"), "pick": ("target_record", "option_ids"),
         "end_early": ("target_record",), "grant": ("minutes",), "flag": ("day",)}
COLUMNS = ("id", "kind", "target_record", "approve", "option_ids", "minutes", "cutoff_min", "day", "rule", "note",
           "client_at")


class ActionError(Exception):
    def __init__(self, status, error):
        super().__init__(error)
        self.status, self.error = status, error


def clean(body: dict) -> dict:
    out = {}
    for name, v in body.items():
        f = FIELDS.get(name)
        if f is None:
            raise Invalid(name)
        if f.type == "option_ids":
            if not isinstance(v, list) or len(v) > 10 or not all(isinstance(x, str) and records.ID_RE.match(x) for x in v):
                raise Invalid(name)
            out[name] = v
        else:
            out[name] = check_value(f, v, name)
    for name in ("id", "kind") + NEEDS.get(out.get("kind"), ()):
        if out.get(name) is None:
            raise Invalid(name)
    return out


def emergency_allowed(break_id, needed, picked, agreed):
    """EmergencyPenalty.allowed: ids on the agreed list, at most the break's limit; for a denied
    emergency unlock at most one, and a repeated id counts once."""
    denial = break_id.startswith(UNLOCK_PREFIX)
    ids = list(dict.fromkeys(picked)) if denial else picked
    limit = max(0, min(needed, UNLOCK_MAX)) if denial else needed
    return [i for i in ids if i in agreed][:limit]


def _new_id():
    return "".join(secrets.choice(ID_ALPHA) for _ in range(10))


def read_actions(conn, box, account_id, since_rev=0, action_id=None):
    where, args = "(actor_id = %s OR target_id = %s) AND rev > %s", [account_id, account_id, since_rev]
    if action_id is not None:
        where, args = "id = %s", [action_id]
    rows = conn.execute(
        f"""SELECT {', '.join(COLUMNS)}, actor_id, target_id, rev, updated_at, imported FROM dedoom.partner_actions
            WHERE {where} ORDER BY rev""", args).fetchall()
    out = []
    for r in rows:
        d = dict(zip(COLUMNS, r))
        actor, target, rev, updated, imported = r[len(COLUMNS):]
        d.update(note=box.open(d["note"], f"partner_actions.note:{actor}") or None,
                 day=records.to_wire("date", d["day"]), client_at=records.to_wire("ms", d["client_at"]),
                 actor_id=actor, target_id=target, rev=rev, updated_at=records.to_wire("ms", updated), imported=imported)
        out.append(d)
    return out


class Apply:
    """One action's effects on the target's records."""

    def __init__(self, conn, box, link, target):
        self.conn, self.box, self.link, self.target = conn, box, link, target
        self.touched = []  # (owner id, kind name, key)
        (self.now,) = conn.execute("SELECT now()").fetchone()
        self.now_ms = records.to_wire("ms", self.now)

    def one(self, name, key):
        """The target's record, or None if missing or from outside the link window (both read as 404)."""
        kind = KINDS[name]
        return records.read_one(self.conn, self.box, kind, self.target, (key,), lock=True,
                                window_from=links.window_from(self.conn, kind, self.link, self.target))

    def write(self, name, key, old, **values):
        kind = KINDS[name]
        k = (key,) if kind.key else ()
        records.write(self.conn, self.box, kind, self.target, k, values, old["rev"] if old else None,
                      lambda o, n: None)
        self.touched.append((self.target, name, k))

    def extend_state(self, minutes, unlock=True, extra=True, sos=False):
        until = self.now + dt.timedelta(minutes=minutes)
        self.conn.execute(
            """INSERT INTO dedoom.account_state (account_id, unlock_until, extra_until, sos_until)
               VALUES (%(a)s, %(u)s, %(e)s, %(s)s)
               ON CONFLICT (account_id) DO UPDATE SET
                 unlock_until = CASE WHEN %(u)s::timestamptz IS NULL THEN account_state.unlock_until
                     ELSE greatest(account_state.unlock_until, account_state.sos_until, %(u)s) END,
                 extra_until = greatest(account_state.extra_until, %(e)s),
                 sos_until = greatest(account_state.sos_until, %(s)s),
                 rev = nextval('dedoom.rev_seq'), updated_at = now()""",
            {"a": self.target, "u": until if unlock else None, "e": until if extra else None,
             "s": until if sos else None})
        self.touched.append((self.target, "state", ()))

    def in_practice(self):
        return self.now < self.link.started_at + dt.timedelta(days=PRACTICE_DAYS)

    def add_break(self, bid, rule, day, detail, needed=2, denied=False):
        """Rules.addBreak: nothing if it exists or the day is a sick day (except app_off)."""
        if self.one("breaks", bid) is not None:
            return
        sick = rules.Db(self.conn).sick_request(self.target, day)
        if sick and sick["status"] in ("auto", "approved") and rule != "app_off":
            return
        status, hold = "open", None
        if self.in_practice():
            status = "practice"
        elif sick and sick["status"] == "pending":
            status, hold = "on_hold", sick["id"]
        elif denied:
            status = "denied"
        self.write("breaks", bid, None, day=day, rule=rule, detail=detail, status=status, needed=needed,
                   hold_for=hold, client_at=self.now_ms)

    def decision(self, a):
        b = self.one("breaks", a["target_record"])
        if b is not None:
            if b["status"] != "appealed":
                raise ActionError(409, "state")
            if a["approve"]:
                self.write("breaks", b["id"], b, status="cancelled")
            else:
                self.write("breaks", b["id"], b, status="denied", needed=3)
            return
        r = self.one("requests", a["target_record"])
        if r is None:
            raise ActionError(404, "unknown_record")
        if r["status"] != "pending":
            raise ActionError(409, "state")
        ok = a["approve"]
        values = {"status": "approved" if ok else "denied", "decided_at": self.now_ms}
        if r["kind"] == "exam" and a.get("cutoff_min") is not None:
            values["cutoff_min"] = a["cutoff_min"]
        self.write("requests", r["id"], r, **values)
        if r["kind"] == "sick":
            held = self.conn.execute("SELECT id FROM dedoom.breaks WHERE account_id = %s AND hold_for = %s "
                                     "AND status = 'on_hold'", (self.target, r["id"])).fetchall()
            for (bid,) in held:
                self.write("breaks", bid, self.one("breaks", bid), status="cancelled" if ok else "open", hold_for=None)
        elif r["kind"] == "unlock":
            minutes = r.get("minutes") or 0
            if r["instant"]:
                if not ok:
                    day = r.get("day") or self.now.date().isoformat()
                    self.add_break(UNLOCK_PREFIX + r["id"], "cutoff", day, "Emergency unlock judged not an emergency",
                                   needed=UNLOCK_MAX, denied=True)
            elif r.get("more"):
                # An app's daily extra minutes are not stored here: the phone adds the minutes of
                # today's approved more-time requests for that app (it sees this approval).
                if ok and r["more"] == MORE_NIGHT and minutes:
                    self.extend_state(minutes)
            elif ok and minutes:
                self.extend_state(minutes, unlock=False, extra=False, sos=True)

    def pick(self, a):
        b = self.one("breaks", a["target_record"])
        if b is None:
            raise ActionError(404, "unknown_record")
        if b["status"] not in ("open", "denied"):
            raise ActionError(409, "state")
        options = {o["id"]: o for o in records.read(self.conn, self.box, KINDS["penalty-options"], self.target)
                   if o["deleted_at"] is None}
        picked = emergency_allowed(b["id"], b["needed"], a["option_ids"], list(options))
        if not picked:
            raise ActionError(409, "nothing_to_pick")
        for oid in picked:
            o = options[oid]
            snapshot = {k: o[k] for k in ("id", "type", "label", "pkg", "minutes") if o.get(k) is not None}
            self.write("penalties", _new_id(), None, break_id=b["id"], option=snapshot, option_number=o["number"],
                       picked_at=self.now_ms, client_at=a.get("client_at"))
        self.write("breaks", b["id"], self.one("breaks", b["id"]), status="penalized")

    def end_early(self, a):
        p = self.one("penalties", a["target_record"])
        if p is None:
            raise ActionError(404, "unknown_record")
        if p["ended_early_at"] is not None or p["removed_at"] is not None:
            raise ActionError(409, "state")
        self.write("penalties", p["id"], p, ended_early_at=self.now_ms)

    def grant(self, a):
        self.extend_state(a["minutes"])

    def flag(self, a):
        start = links.window_from(self.conn, KINDS["breaks"], self.link, self.target)
        today = rules.Db(self.conn).today(self.target)
        if not start.date().isoformat() <= a["day"] <= today:
            raise ActionError(409, "day")
        note = a.get("note") or ""
        self.add_break("F_" + a["id"], a.get("rule") or "app_off", a["day"], f"Reported by {ROLE}: {note}")


def apply(conn, box, me, body: dict) -> dict:
    """Stores and applies one action. Returns {"action", "applied", "touched", "target_id"}."""
    a = clean(body)
    link = links.active(conn, me.account_id)
    if link is None:
        raise ActionError(403, "no_link")
    row = conn.execute(
        """INSERT INTO dedoom.partner_actions (id, link_id, actor_id, target_id, kind, target_record, approve,
               option_ids, minutes, cutoff_min, day, rule, note, client_at)
           VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
           ON CONFLICT (id) DO NOTHING RETURNING id""",
        (a["id"], link.id, me.account_id, link.partner_id, a["kind"], a.get("target_record"), a.get("approve"),
         a.get("option_ids"), a.get("minutes"), a.get("cutoff_min"), records.to_db("date", a.get("day")), a.get("rule"),
         box.seal(a.get("note"), f"partner_actions.note:{me.account_id}"), records.to_db("ms", a.get("client_at")))
    ).fetchone()
    if row is None:  # this id was sent before
        (old,) = read_actions(conn, box, None, action_id=a["id"])
        if old["actor_id"] != me.account_id:
            raise ActionError(409, "id_taken")
        return {"action": old, "applied": False, "touched": [], "target_id": old["target_id"]}
    run = Apply(conn, box, link, link.partner_id)
    try:
        getattr(run, a["kind"])(a)
    except (Conflict, Forbidden):
        raise ActionError(409, "state") from None
    (action,) = read_actions(conn, box, None, action_id=a["id"])
    return {"action": action, "applied": True, "touched": run.touched, "target_id": link.partner_id}
