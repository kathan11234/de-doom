"""
The one-time move of an existing install's local data (design doc section 12, step 2-3).

POST /v1/import {"pair_hash": hex | null, "paired_at": ms | null,
                 "records": {"<kind>": [rows with their key fields]}, "events": [rows], "actions": [rows]}

History, not new actions: rows are validated but skip the status rules, and are marked imported.
A second call (a retry after a lost answer) changes nothing. An account that already
has data on the server and never imported gets 409 has_data: the server wins, the phone replaces
its cache. Two old partners who import the same pairing-code hash are linked again, from their
old paired_at, so neither loses sight of the other's history. The pairing code itself is never
sent or kept: the phone sends SHA-256(code), the server keeps SHA-256 of that.
"""
import hashlib
import re

import links
import partner
import records
from records import KINDS, Invalid

HEX64 = re.compile(r"^[0-9a-f]{64}$")
MAX_ROWS = 20000


class ImportError_(Exception):
    def __init__(self, status, error):
        super().__init__(error)
        self.status, self.error = status, error


def _rows(v, name):
    if not isinstance(v, list) or not all(isinstance(r, dict) for r in v):
        raise Invalid(name)
    return v


def run(conn, box, me, body: dict, batch) -> dict:
    pair_hash, paired_at = body.get("pair_hash"), body.get("paired_at")
    if pair_hash is not None and (not isinstance(pair_hash, str) or not HEX64.match(pair_hash)):
        raise Invalid("pair_hash")
    paired_at = records.check_value(records.ms(), paired_at, "paired_at")
    groups = body.get("records") or {}
    if not isinstance(groups, dict):
        raise Invalid("records")
    if sum(len(v) for v in groups.values() if isinstance(v, list)) > MAX_ROWS:
        raise Invalid("records")

    (imported_at,) = conn.execute("SELECT imported_at FROM dedoom.accounts WHERE id = %s FOR UPDATE",
                                  (me.account_id,)).fetchone()
    if imported_at is not None:
        # One import per account: the whole import is one transaction, so a second call can only be a
        # retry after a lost answer. Taking rows again would let history skip the status rules.
        return {"imported": {}, "already_imported": True, "linked": links.active(conn, me.account_id) is not None}
    if conn.execute(
            """SELECT EXISTS (SELECT 1 FROM dedoom.breaks WHERE account_id = %(a)s)
               OR EXISTS (SELECT 1 FROM dedoom.days WHERE account_id = %(a)s)
               OR EXISTS (SELECT 1 FROM dedoom.settings WHERE account_id = %(a)s)""",
            {"a": me.account_id}).fetchone()[0]:
        raise ImportError_(409, "has_data")

    counts = {}
    for name, rows in groups.items():
        kind = KINDS.get(name)
        if kind is None or kind.append_only:
            raise Invalid("records")
        n = 0
        for row in _rows(rows, name):
            key = tuple(records.check_value(kind.fields[k], row.get(k), k) for k in kind.key)
            if any(k is None for k in key):
                raise Invalid(kind.key[0])
            values = records.clean(kind, {k: v for k, v in row.items() if k not in kind.key})
            if records.insert_imported(conn, box, kind, me.account_id, key, values):
                batch.record(me.account_id, kind, key)
                n += 1
        counts[name] = n

    events = _rows(body.get("events") or [], "events")
    counts["events"] = 0
    kind = KINDS["events"]
    for row in events:
        new = records.append(conn, box, kind, me.account_id, records.clean(kind, row), imported=True)
        batch.record(me.account_id, kind, (new["id"],))
        counts["events"] += 1

    counts["actions"] = 0
    for row in _rows(body.get("actions") or [], "actions"):
        a = partner.clean(row)
        # Old ids were unique on one phone only: keep them apart per account, same id on a re-run.
        a["id"] = f"i{me.account_id}:{a['id']}"[:64]
        done = conn.execute(
            """INSERT INTO dedoom.partner_actions (id, actor_id, kind, target_record, approve, option_ids, minutes,
                   cutoff_min, day, rule, note, client_at, imported)
               VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, true) ON CONFLICT (id) DO NOTHING""",
            (a["id"], me.account_id, a["kind"], a.get("target_record"), a.get("approve"), a.get("option_ids"),
             a.get("minutes"), a.get("cutoff_min"), records.to_db("date", a.get("day")), a.get("rule"),
             box.seal(a.get("note"), f"partner_actions.note:{me.account_id}"),
             records.to_db("ms", a.get("client_at")))).rowcount
        counts["actions"] += done

    hashed = hashlib.sha256(bytes.fromhex(pair_hash)).digest() if pair_hash else None
    conn.execute(
        """UPDATE dedoom.accounts SET imported_at = coalesce(imported_at, now()), enforcer_session = %s,
               import_pair_hash = coalesce(%s, import_pair_hash), import_paired_at = coalesce(%s, import_paired_at)
           WHERE id = %s""", (me.session_id, hashed, records.to_db("ms", paired_at), me.account_id))
    return {"imported": counts, "linked": _relink(conn, me.account_id, hashed, batch)}


def _relink(conn, me_id, hashed, batch) -> bool:
    """Links two old partners who both imported the same pairing-code hash, from their old paired_at."""
    if hashed is None or links.active(conn, me_id) is not None:
        return False
    row = conn.execute(
        # The later of the two pairing times (never after now): neither side can widen the other's view,
        # and someone who paired with others before only shows this partner the time they shared.
        """SELECT o.id, CASE WHEN o.import_paired_at IS NULL OR m.import_paired_at IS NULL THEN now()
                  ELSE least(greatest(o.import_paired_at, m.import_paired_at), now()) END
           FROM dedoom.accounts o, dedoom.accounts m
           WHERE m.id = %s AND o.import_pair_hash = %s AND o.id <> m.id ORDER BY o.imported_at DESC LIMIT 1""",
        (me_id, hashed)).fetchone()
    if row is None or links.active(conn, row[0]) is not None:
        return False
    other, started = row
    try:
        link_id = links.create(conn, me_id, other, started)
    except links.LinkError:
        return False
    for actor, target in ((me_id, other), (other, me_id)):
        conn.execute("""UPDATE dedoom.partner_actions SET link_id = %s, target_id = %s
                        WHERE actor_id = %s AND imported AND link_id IS NULL""", (link_id, target, actor))
    batch.link([me_id, other], link_id)
    return True
