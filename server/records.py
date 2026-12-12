"""
The app's record types, described once (design doc sections 7 and 8), and the generic code that
validates, encrypts, reads and writes them.

Wire form (JSON): column names; times as epoch milliseconds; days "YYYY-MM-DD"; months "YYYY-MM";
lowercase enums; encrypted columns as plain strings (sealed here, per table, column and owner).
Every row read carries rev, updated_at and imported besides its fields. A write names the rev it
was based on (base_rev; null for a new row): a stale one is a Conflict carrying the current row.
"""
import datetime as dt
import json
import re
from dataclasses import dataclass
from typing import Callable, Dict, Optional, Tuple

from psycopg import errors as pg_errors
from psycopg.types.json import Jsonb

ID_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,64}$")
PKG_RE = re.compile(r"^[A-Za-z0-9_.]{1,255}$")
DOMAIN_RE = re.compile(r"^[a-z0-9.-]{1,253}$")
TZ_RE = re.compile(r"^[A-Za-z0-9_+/-]{1,64}$")
MORE_RE = re.compile(r"^[A-Za-z0-9_.*]{0,255}$")
EVENT_RE = re.compile(r"^[A-Z_]{1,32}$")
DAY_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
MONTH_RE = re.compile(r"^\d{4}-(0[1-9]|1[0-2])$")
MAX_MS = 4_102_444_800_000  # 2100-01-01
EPOCH = dt.datetime(1970, 1, 1, tzinfo=dt.timezone.utc)
SERVER_FIELDS = ("rev", "updated_at", "imported", "created_at", "account_id")


class Invalid(Exception):
    def __init__(self, field):
        super().__init__(field)
        self.field = field


class Conflict(Exception):
    def __init__(self, current):
        super().__init__("conflict")
        self.current = current


class Forbidden(Exception):
    def __init__(self, reason):
        super().__init__(reason)
        self.reason = reason


@dataclass(frozen=True)
class Field:
    type: str  # text, enc, int, bool, date, month, ms, enum, ints, json
    max: int = 0
    lo: int = 0
    hi: int = 0
    re: "Optional[re.Pattern]" = None  # quoted: the field name hides module re (Python 3.12 evaluates it)
    values: Tuple[str, ...] = ()


def text(most, pattern=None):
    return Field("text", max=most, re=pattern)


def enc(most):
    return Field("enc", max=most)


def int_(lo, hi):
    return Field("int", lo=lo, hi=hi)


def bool_():
    return Field("bool")


def date():
    return Field("date")


def month():
    return Field("month")


def ms():
    return Field("ms")


def enum(*values):
    return Field("enum", values=values)


def ints(most, lo, hi):
    return Field("ints", max=most, lo=lo, hi=hi)


def json_(most_bytes):
    return Field("json", max=most_bytes)


@dataclass(frozen=True)
class Kind:
    name: str  # in the URL
    table: str
    key: Tuple[str, ...]  # () = one row per account
    fields: Dict[str, Field]  # includes the key fields and client_at
    partner: str = "no"  # "no" | "window" (rows inside the link window) | "current" (the whole record)
    when: Tuple[str, ...] = ()  # window columns, first non-null counts
    partner_fields: Optional[Tuple[str, ...]] = None  # None = all fields
    deletable: bool = False
    enforcer_only: bool = False
    append_only: bool = False  # events: POST only, the server makes the key
    required: Tuple[str, ...] = ()  # needed to create a row
    fixed: Tuple[str, ...] = ()  # cannot change once the row exists


def _kind(name, table, key, fields, **kw):
    fields = dict(fields, client_at=ms())
    return Kind(name, table, key, fields, **kw)


RULES = ("wake", "college", "workout", "study", "cutoff", "app_off")
MINUTE = int_(0, 1439)

KINDS = {k.name: k for k in (
    _kind("profile", "profiles", (), {"display_name": enc(100), "phone": enc(32)},
          partner="current", partner_fields=("display_name",)),
    _kind("settings", "settings", (), {
        "tz": text(64, TZ_RE), "wake_min": MINUTE, "leave_min": MINUTE, "noalarm_unlock_min": MINUTE,
        "alarm_days": ints(7, 1, 7), "cutoff_ramp": ints(16, 0, 1439), "ramp_start": date(), "install_day": date(),
        "lock_games": bool_(), "study_goal_min": int_(0, 1440), "college_min": MINUTE, "college_lat": enc(32),
        "college_lng": enc(32), "college_since": date(), "workout_plan": json_(8192),
    }, partner="current", partner_fields=("tz",)),
    _kind("app-rules", "app_rules", ("package",), {"package": text(255, PKG_RE), "mode": enum("soft", "hard")},
          deletable=True, required=("mode",)),
    _kind("site-rules", "site_rules", ("domain",), {"domain": text(253, DOMAIN_RE), "mode": enum("soft", "hard")},
          deletable=True, required=("mode",)),
    _kind("days", "days", ("day",), {
        "day": date(), "wake_done_at": ms(), "wake_on_time": bool_(), "alarm_stop_at": ms(), "college_in_at": ms(),
        "college_off": bool_(), "study_min": int_(0, 1440), "study_pomos": int_(0, 200), "passes_used": int_(0, 1000),
        "blocks": int_(0, 100000), "sick": bool_(), "exam": bool_(), "workout": json_(4096), "night_logged": bool_(),
        "missed_logged": bool_(),
    }, partner="window", when=("day",), enforcer_only=True),
    _kind("breaks", "breaks", ("id",), {
        "id": text(64, ID_RE), "day": date(), "rule": enum(*RULES), "detail": enc(500),
        "status": enum("practice", "open", "on_hold", "appealed", "denied", "penalized", "cancelled", "skipped"),
        "needed": int_(0, 10), "appeal": enc(1000), "appeal_at": ms(), "hold_for": text(64, ID_RE),
    }, partner="window", when=("day",), enforcer_only=True, required=("day", "rule"),
        fixed=("day", "rule", "client_at")),
    _kind("requests", "requests", ("id",), {
        "id": text(64, ID_RE), "kind": enum("sick", "unlock", "exam"), "reason": enc(1000), "day": date(),
        "minutes": int_(0, 1440), "instant": bool_(), "status": enum("auto", "pending", "approved", "denied"),
        "decided_at": ms(), "cutoff_min": int_(-1, 1439), "more": text(255, MORE_RE), "label": text(100),
    }, partner="window", when=("day", "client_at"), required=("kind",),
        fixed=("kind", "reason", "day", "minutes", "instant", "more", "label", "client_at")),
    _kind("penalty-options", "penalty_options", ("id",), {
        "id": text(64, ID_RE),
        "type": enum("block_contact", "no_calls_to_partner", "app_limit", "app_lock", "games_lock", "earlier_cutoff",
                     "extra_workout"),
        "label": text(100), "pkg": text(255, MORE_RE), "number": enc(32), "minutes": int_(0, 1440), "deleted_at": ms(),
    }, partner="current", deletable=True, required=("type", "label")),
    _kind("penalties", "penalties", ("id",), {
        "id": text(64, ID_RE), "break_id": text(64, ID_RE), "option": json_(2048), "option_number": enc(32),
        "picked_at": ms(), "starts_at": ms(), "ends_at": ms(), "accepted": bool_(), "ended_early_at": ms(),
        "removed_at": ms(),
    }, partner="window", when=("picked_at",), required=("break_id", "option", "picked_at"),
        fixed=("break_id", "option", "option_number", "picked_at", "client_at")),
    _kind("fitness-months", "fitness_months", ("month",), {
        "month": month(), "pushups": int_(0, 1000000), "squats": int_(0, 1000000), "jog_min": int_(0, 100000),
    }, partner="window", when=("month",)),
    _kind("call-overrides", "call_overrides", ("at",), {"at": ms()},
          partner="window", when=("at",), enforcer_only=True),
    _kind("state", "account_state", (), {
        "streak": int_(0, 100000), "reward_streak": int_(0, 100000), "bonus_hours": int_(0, 100000),
        "skip_passes": int_(0, 1000), "both_milestone": int_(0, 100000), "sos_until": ms(), "unlock_until": ms(),
        "extra_until": ms(), "pass_until": ms(), "guard_on": bool_(), "live": json_(2048), "last_seen_at": ms(),
    }, partner="current", partner_fields=("streak", "guard_on", "live"), enforcer_only=True),  # spec 11
    _kind("events", "events", ("id",), {"id": int_(1, 2 ** 62), "type": text(32, EVENT_RE), "detail": enc(2000)},
          append_only=True, required=("type",)),
    # My Tasks (PrivateTasksCore.kt: TITLE_MAX 100, NOTE_MAX 500). Owner only: partner "no", rules never read it.
    _kind("private-tasks", "private_tasks", ("id",), {
        "id": text(64, ID_RE), "title": enc(100), "note": enc(500), "day": date(), "done": bool_(), "done_at": ms(),
    }, deletable=True, required=("title", "day")),
)}
BY_TABLE = {k.table: k for k in KINDS.values()}


# ---------------------------------------------------------------- validation

def check_value(f: Field, v, name):
    """Returns the wire value of [v] for field [f], or raises Invalid(name). None clears a field."""
    if v is None:
        return None
    t = f.type
    if t in ("text", "enc", "enum"):
        if not isinstance(v, str):
            raise Invalid(name)
        if t == "enum":
            if v not in f.values:
                raise Invalid(name)
        elif len(v) > f.max or (f.re is not None and not f.re.match(v)):
            raise Invalid(name)
        if "\x00" in v or any("\ud800" <= ch <= "\udfff" for ch in v):  # PostgreSQL text cannot hold these
            raise Invalid(name)
        return v
    if t == "int":
        if isinstance(v, bool) or not isinstance(v, int) or not f.lo <= v <= f.hi:
            raise Invalid(name)
        return v
    if t == "bool":
        if not isinstance(v, bool):
            raise Invalid(name)
        return v
    if t == "ms":
        if isinstance(v, bool) or not isinstance(v, int) or not 0 <= v <= MAX_MS:
            raise Invalid(name)
        return v
    if t == "date":
        if not isinstance(v, str) or not DAY_RE.match(v):
            raise Invalid(name)
        try:
            dt.date.fromisoformat(v)
        except ValueError:
            raise Invalid(name) from None
        return v
    if t == "month":
        if not isinstance(v, str) or not MONTH_RE.match(v):
            raise Invalid(name)
        return v
    if t == "ints":
        if not isinstance(v, list) or len(v) > f.max or any(
                isinstance(x, bool) or not isinstance(x, int) or not f.lo <= x <= f.hi for x in v):
            raise Invalid(name)
        return v
    if t == "json":
        if not isinstance(v, (dict, list)) or len(json.dumps(v, separators=(",", ":"))) > f.max:
            raise Invalid(name)
        return v
    raise AssertionError(t)


def clean(kind: Kind, body: dict) -> dict:
    """The body's fields in wire form, validated. Key fields come from the URL, not the body."""
    out = {}
    for name, v in body.items():
        f = kind.fields.get(name)
        if f is None or name in kind.key or name in SERVER_FIELDS or (v is None and name in kind.required):
            raise Invalid(name)
        # An empty encrypted text is stored as NULL (crypto_box.seal), so a required one may not be empty.
        if f.type == "enc" and name in kind.required and v == "":
            raise Invalid(name)
        out[name] = check_value(f, v, name)
    return out


def parse_key(kind: Kind, raw: str):
    """The key value from the URL (single-column keys only)."""
    (name,) = kind.key
    f = kind.fields[name]
    v = raw
    if f.type in ("ms", "int"):
        if not raw.isdigit() or len(raw) > 18:
            raise Invalid(name)
        v = int(raw)
    return check_value(f, v, name)


def key_text(kind: Kind, key: tuple) -> str:
    return "" if not key else str(key[0])


# ---------------------------------------------------------------- wire <-> database

def to_db(t, v):
    if v is None:
        return None
    if t == "ms":
        return EPOCH + dt.timedelta(milliseconds=v)
    if t == "date":
        return dt.date.fromisoformat(v)
    if t == "json":
        return Jsonb(v)
    return v


def to_wire(t, v):
    if v is None:
        return None
    if t == "ms":
        return (v - EPOCH) // dt.timedelta(milliseconds=1)
    if t == "date":
        return v.isoformat()
    return v


def aad(kind: Kind, column, owner_id):
    return f"{kind.table}.{column}:{owner_id}"


def _db_value(box, kind, owner_id, name, v):
    f = kind.fields[name]
    return box.seal(v, aad(kind, name, owner_id)) if f.type == "enc" else to_db(f.type, v)


def _columns(kind, fields=None):
    names = list(kind.key) + [n for n in kind.fields if n not in kind.key and (fields is None or n in fields)]
    return names


def _row(box, kind, owner_id, names, values):
    out = {}
    for n, v in zip(names, values):
        f = kind.fields[n]
        out[n] = box.open(v, aad(kind, n, owner_id)) if f.type == "enc" and v is not None else to_wire(f.type, v)
        if f.type == "enc" and out[n] == "":
            out[n] = None
    rev, updated, imported = values[len(names):]
    out.update(rev=rev, updated_at=to_wire("ms", updated), imported=imported)
    return out


def _select(kind, names):
    return ", ".join(names + ["rev", "updated_at", "imported"])


def _key_where(kind):
    return "".join(f" AND {k} = %s" for k in kind.key)


def _key_args(kind, key):
    return [to_db(kind.fields[k].type, v) for k, v in zip(kind.key, key)]


def window_sql(kind: Kind, start: dt.datetime):
    """SQL condition and args: the row falls on or after [start] (the link's started_at)."""
    parts, args, nulls = [], [], []
    for col in kind.when:
        t = kind.fields[col].type
        bound = {"date": start.date(), "month": start.strftime("%Y-%m"), "ms": start}[t]
        parts.append("(" + " AND ".join(nulls + [f"{col} >= %s"]) + ")")
        args.append(bound)
        nulls.append(f"{col} IS NULL")
    return "(" + " OR ".join(parts) + ")", args


# ---------------------------------------------------------------- reading and writing

def read(conn, box, kind: Kind, owner_id: int, since_rev: int = 0, fields=None, window_from=None):
    names = _columns(kind, fields)
    where, args = "account_id = %s AND rev > %s", [owner_id, since_rev]
    if window_from is not None:
        cond, wargs = window_sql(kind, window_from)
        where += " AND " + cond
        args += wargs
    rows = conn.execute(f"SELECT {_select(kind, names)} FROM dedoom.{kind.table} WHERE {where} ORDER BY rev",
                        args).fetchall()
    return [_row(box, kind, owner_id, names, r) for r in rows]


def read_one(conn, box, kind: Kind, owner_id: int, key: tuple, lock=False, fields=None,
             window_from=None) -> Optional[dict]:
    names = _columns(kind, fields)
    where, args = "", []
    if window_from is not None:
        where, args = window_sql(kind, window_from)
        where = " AND " + where
    row = conn.execute(
        f"SELECT {_select(kind, names)} FROM dedoom.{kind.table} WHERE account_id = %s{_key_where(kind)}{where}"
        + (" FOR UPDATE" if lock else ""), [owner_id] + _key_args(kind, key) + args).fetchone()
    return None if row is None else _row(box, kind, owner_id, names, row)


def write(conn, box, kind: Kind, owner_id: int, key: tuple, values: dict, base_rev: Optional[int],
          check: Callable[[Optional[dict], dict], None], imported=False) -> dict:
    """Creates or updates one row from wire values. check(old, new) may raise Forbidden."""
    old = read_one(conn, box, kind, owner_id, key, lock=True)
    if old is None:
        if base_rev:
            raise Conflict(None)
        missing = [r for r in kind.required if values.get(r) is None]
        if missing:
            raise Invalid(missing[0])
        new = dict(zip(kind.key, key), **values)
        check(None, new)
        cols = ["account_id"] + list(kind.key) + list(values) + (["imported"] if imported else [])
        args = [owner_id] + _key_args(kind, key) + [_db_value(box, kind, owner_id, n, v) for n, v in values.items()] \
            + ([True] if imported else [])
        try:
            with conn.transaction():
                conn.execute(f"INSERT INTO dedoom.{kind.table} ({', '.join(cols)}) VALUES "
                             f"({', '.join(['%s'] * len(cols))})", args)
        except pg_errors.UniqueViolation:  # made at the same moment by another request
            raise Conflict(read_one(conn, box, kind, owner_id, key)) from None
    else:
        if base_rev != old["rev"]:
            raise Conflict(old)
        changed = {n: v for n, v in values.items() if old.get(n) != v}
        if any(n in kind.fixed for n in changed):
            raise Forbidden("fixed")
        new = dict(old, **values)
        check(old, new)
        if not changed:  # a resend of what is stored: nothing to do, same rev
            return old
        sets = "".join(f"{n} = %s, " for n in changed)
        conn.execute(f"UPDATE dedoom.{kind.table} SET {sets}rev = nextval('dedoom.rev_seq'), updated_at = now() "
                     f"WHERE account_id = %s{_key_where(kind)}",
                     [_db_value(box, kind, owner_id, n, v) for n, v in changed.items()] + [owner_id]
                     + _key_args(kind, key))
    return read_one(conn, box, kind, owner_id, key)


def insert_imported(conn, box, kind: Kind, owner_id: int, key: tuple, values: dict) -> bool:
    """Adds one imported row unless a row with that key exists. Validated, no status rules. True if added."""
    missing = [r for r in kind.required if values.get(r) is None]
    if missing:
        raise Invalid(missing[0])
    cols = ["account_id"] + list(kind.key) + list(values) + ["imported"]
    args = [owner_id] + _key_args(kind, key) + [_db_value(box, kind, owner_id, n, v) for n, v in values.items()] + [True]
    return conn.execute(f"INSERT INTO dedoom.{kind.table} ({', '.join(cols)}) VALUES ({', '.join(['%s'] * len(cols))}) "
                        "ON CONFLICT DO NOTHING", args).rowcount == 1


def delete(conn, box, kind: Kind, owner_id: int, key: tuple, base_rev: Optional[int]):
    if not kind.deletable:
        raise Forbidden("not_deletable")
    old = read_one(conn, box, kind, owner_id, key, lock=True)
    if old is None:
        return
    if base_rev != old["rev"]:
        raise Conflict(old)
    conn.execute(f"DELETE FROM dedoom.{kind.table} WHERE account_id = %s{_key_where(kind)}",
                 [owner_id] + _key_args(kind, key))


def append(conn, box, kind: Kind, owner_id: int, values: dict, imported=False) -> dict:
    """Adds one row to an append-only kind (events); the server makes the key."""
    missing = [r for r in kind.required if values.get(r) is None]
    if missing:
        raise Invalid(missing[0])
    cols = ["account_id"] + list(values) + (["imported"] if imported else [])
    args = [owner_id] + [_db_value(box, kind, owner_id, n, v) for n, v in values.items()] + ([True] if imported else [])
    (new_id,) = conn.execute(f"INSERT INTO dedoom.{kind.table} ({', '.join(cols)}) VALUES "
                             f"({', '.join(['%s'] * len(cols))}) RETURNING id", args).fetchone()
    return read_one(conn, box, kind, owner_id, (new_id,))
