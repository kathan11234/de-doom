"""
What a phone may change in its own records (design doc section 7, "allowed status changes").

The phone still judges its day; the server only checks that each change is one Rules.kt makes,
backed by the record that justifies it. Changes a partner causes (decisions, picks, ending a
penalty early, releasing a sick-day hold) are made by the server itself in partner.py, never
by the owner's phone. Anything else is Forbidden (HTTP 409 with the current row).

check() returns the other records it changed in the same transaction, as (kind name, key)
pairs, so the caller can add them to the change feed.
"""
import datetime as dt

from records import Forbidden

SICK_FREE_PER_MONTH = 3  # Rules.kt
DAY_MS = 86_400_000  # Penalties.DAY_MS
FROM_SICK = ("open", "appealed", "practice")


class Db:
    """The lookups and side effects the rules need, inside the caller's transaction."""

    def __init__(self, conn):
        self.conn = conn

    def sick_request(self, owner_id, day):
        """The latest sick request for [day] that was not denied, as {"id", "status"}."""
        row = self.conn.execute(
            """SELECT id, status FROM dedoom.requests WHERE account_id = %s AND kind = 'sick' AND day = %s
               AND status <> 'denied' ORDER BY created_at DESC LIMIT 1""", (owner_id, day)).fetchone()
        return None if row is None else {"id": row[0], "status": row[1]}

    def today(self, owner_id):
        """The owner's date now ("YYYY-MM-DD"), in their settings.tz (UTC if unset or unknown)."""
        return self.conn.execute(
            """SELECT to_char(now() AT TIME ZONE coalesce((SELECT tz FROM dedoom.settings s WHERE s.account_id = %s
                   AND s.tz IN (SELECT name FROM pg_timezone_names)), 'UTC'), 'YYYY-MM-DD')""",
            (owner_id,)).fetchone()[0]

    def auto_sick_count(self, owner_id, month):
        return self.conn.execute(
            """SELECT count(*) FROM dedoom.requests WHERE account_id = %s AND kind = 'sick' AND status = 'auto'
               AND to_char(day, 'YYYY-MM') = %s""", (owner_id, month)).fetchone()[0]

    def has_accepted_penalty(self, owner_id, break_id):
        return self.conn.execute(
            """SELECT EXISTS (SELECT 1 FROM dedoom.penalties WHERE account_id = %s AND break_id = %s
               AND accepted AND removed_at IS NULL)""", (owner_id, break_id)).fetchone()[0]

    def use_skip_pass(self, owner_id):
        return self.conn.execute(
            """UPDATE dedoom.account_state SET skip_passes = skip_passes - 1, rev = nextval('dedoom.rev_seq'),
               updated_at = now() WHERE account_id = %s AND skip_passes > 0""", (owner_id,)).rowcount == 1

    def remove_unaccepted_penalties(self, owner_id, break_id):
        """Drops (marks removed_at) the penalties of a break that were not accepted yet."""
        return [r[0] for r in self.conn.execute(
            """UPDATE dedoom.penalties SET removed_at = now(), rev = nextval('dedoom.rev_seq'), updated_at = now()
               WHERE account_id = %s AND break_id = %s AND NOT accepted AND removed_at IS NULL RETURNING id""",
            (owner_id, break_id))]


def _changed(old, new):
    return {k for k in new if k in old and old[k] != new[k]}


def _only(changed, allowed):
    if not changed <= set(allowed):
        raise Forbidden("fields")


def check(conn, me, kind, old, new, db=None):
    db = db or Db(conn)
    if kind.name == "breaks":
        return _break(me, old, new, db)
    if kind.enforcer_only and not me.enforcer:
        raise Forbidden("not_enforcer")
    if kind.name == "requests":
        return _request(me, old, new, db)
    if kind.name == "penalties":
        return _penalty(old, new)
    return []


def _break(me, old, new, db):
    owner = me.account_id
    if old is None:
        if not me.enforcer:
            raise Forbidden("not_enforcer")
        s = new.get("status") or "open"
        if s in ("open", "practice"):
            return []
        if s == "denied" and (new.get("needed") or 0) >= 3:
            return []
        if s == "on_hold":
            sick = db.sick_request(owner, new["day"])
            if sick and sick["status"] == "pending" and new.get("hold_for") == sick["id"]:
                return []
        raise Forbidden("status")

    changed = _changed(old, new)
    a, b = old["status"], new["status"]
    if a == b:
        _only(changed, ())
        return []
    removed = lambda: [("penalties", (p,)) for p in db.remove_unaccepted_penalties(owner, old["id"])]  # noqa: E731

    if b == "appealed" and (a == "open" or (a == "penalized" and not db.has_accepted_penalty(owner, old["id"]))):
        _only(changed, ("status", "appeal", "appeal_at"))
        if not (new.get("appeal") or "").strip():
            raise Forbidden("appeal_text")
        return removed()
    if not me.enforcer:
        raise Forbidden("not_enforcer")
    if a in FROM_SICK and b == "cancelled":
        _only(changed, ("status", "detail"))
        sick = db.sick_request(owner, old["day"])
        if sick and sick["status"] == "auto":
            return removed()
    elif a in FROM_SICK and b == "on_hold":
        _only(changed, ("status", "hold_for"))
        sick = db.sick_request(owner, old["day"])
        if sick and sick["status"] == "pending" and new.get("hold_for") == sick["id"]:
            return removed()
    elif a == "open" and b == "skipped":
        _only(changed, ("status",))
        if db.use_skip_pass(owner):
            return [("state", ())]
    raise Forbidden("status")


def _request(me, old, new, db):
    if old is not None:
        _only(_changed(old, new), ())
        return []
    status = new.get("status") or "pending"
    if new.get("decided_at") is not None or new.get("cutoff_min") not in (None, -1):
        raise Forbidden("decision")
    if new["kind"] == "sick":
        if not new.get("day"):
            raise Forbidden("day")
        today = dt.date.fromisoformat(db.today(me.account_id))
        if abs((dt.date.fromisoformat(new["day"]) - today).days) > 1:  # Rules.requestSick: activityDay() only
            raise Forbidden("day")
        if status == "auto" and db.auto_sick_count(me.account_id, new["day"][:7]) < SICK_FREE_PER_MONTH:
            return []
    if status != "pending":
        raise Forbidden("status")
    return []


def _penalty(old, new):
    if old is None:
        raise Forbidden("partner_only")
    changed = _changed(old, new)
    if not changed:
        return []
    if old["accepted"] or old.get("removed_at") is not None:
        raise Forbidden("fields")
    _only(changed, ("accepted", "starts_at", "ends_at"))
    if new["accepted"] is False and "accepted" in changed:
        raise Forbidden("fields")
    # Penalties.accept: not once ended early; runs exactly one day from the moment it is accepted.
    if old.get("ended_early_at") is not None:
        raise Forbidden("fields")
    start, end = new.get("starts_at"), new.get("ends_at")
    if start is None or end is None or end - start != DAY_MS or start < (old.get("picked_at") or 0):
        raise Forbidden("fields")
    return []
