"""
Partner links (design doc sections 6 and 11). A link lets two people see each other's
partner-visible records from started_at until it ends; each person's history stays their own.
One active link per person (unique index on link_members). Invite codes are 8 characters from
the app's id alphabet, stored as SHA-256, single use, valid 24 hours.
"""
import datetime as dt
import hashlib
import secrets
from dataclasses import dataclass
from typing import Optional
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from psycopg import errors as pg_errors

ALPHA = "abcdefghijkmnpqrstuvwxyz23456789"  # Db.newId's alphabet: no 0/1/l/o
CODE_LEN = 8
INVITE_HOURS = 24


class LinkError(Exception):
    def __init__(self, status, error):
        super().__init__(error)
        self.status, self.error = status, error


@dataclass
class Link:
    id: int
    partner_id: int
    started_at: dt.datetime


def code_hash(code: str) -> bytes:
    return hashlib.sha256(code.strip().lower().encode()).digest()


def active(conn, account_id) -> Optional[Link]:
    row = conn.execute(
        """SELECT l.id, other.account_id, l.started_at FROM dedoom.link_members me
           JOIN dedoom.links l ON l.id = me.link_id
           JOIN dedoom.link_members other ON other.link_id = l.id AND other.account_id <> me.account_id AND other.active
           WHERE me.account_id = %s AND me.active AND l.ended_at IS NULL""", (account_id,)).fetchone()
    return None if row is None else Link(*row)


def _busy(conn, account_id):
    return conn.execute("SELECT EXISTS (SELECT 1 FROM dedoom.link_members WHERE account_id = %s AND active)",
                        (account_id,)).fetchone()[0]


def invite(conn, account_id) -> str:
    if _busy(conn, account_id):
        raise LinkError(409, "already_linked")
    code = "".join(secrets.choice(ALPHA) for _ in range(CODE_LEN))
    conn.execute("DELETE FROM dedoom.link_invites WHERE from_account = %s AND used_at IS NULL", (account_id,))
    conn.execute("INSERT INTO dedoom.link_invites (code_hash, from_account, expires_at) "
                 "VALUES (%s, %s, now() + %s * interval '1 hour')", (code_hash(code), account_id, INVITE_HOURS))
    return code


def create(conn, a, b, started_at) -> int:
    """A new active link between accounts [a] and [b]. LinkError 409 if either is linked already."""
    try:
        with conn.transaction():
            (link_id,) = conn.execute("INSERT INTO dedoom.links (started_at) VALUES (%s) RETURNING id",
                                      (started_at,)).fetchone()
            for x in (a, b):
                conn.execute("INSERT INTO dedoom.link_members (link_id, account_id, active) VALUES (%s, %s, true)",
                             (link_id, x))
    except pg_errors.UniqueViolation:
        raise LinkError(409, "already_linked") from None
    return link_id


def accept(conn, account_id, code) -> int:
    if not isinstance(code, str) or len(code) > 32:
        raise LinkError(404, "unknown_code")
    row = conn.execute(
        """SELECT from_account FROM dedoom.link_invites
           WHERE code_hash = %s AND used_at IS NULL AND expires_at > now() FOR UPDATE""", (code_hash(code),)).fetchone()
    if row is None:
        raise LinkError(404, "unknown_code")
    (inviter,) = row
    if inviter == account_id:
        raise LinkError(409, "own_code")
    if _busy(conn, account_id) or _busy(conn, inviter):
        raise LinkError(409, "already_linked")
    conn.execute("UPDATE dedoom.link_invites SET used_at = now() WHERE code_hash = %s", (code_hash(code),))
    (now,) = conn.execute("SELECT now()").fetchone()
    return create(conn, inviter, account_id, now)


def end(conn, account_id, ended_by=None) -> Optional[Link]:
    """Ends the account's active link, if any; returns it."""
    link = active(conn, account_id)
    row = conn.execute("SELECT link_id FROM dedoom.link_members WHERE account_id = %s AND active",
                       (account_id,)).fetchone()
    if row is None:
        return None
    conn.execute("UPDATE dedoom.links SET ended_at = greatest(now(), started_at), ended_by = %s WHERE id = %s",
                 (ended_by, row[0]))
    conn.execute("UPDATE dedoom.link_members SET active = false WHERE link_id = %s", (row[0],))
    import partner_controls  # here: it imports this module
    partner_controls.end_link(conn, row[0])
    return link


def window_from(conn, kind, link: Link, owner_id) -> Optional[dt.datetime]:
    """Where the partner's view of [owner_id]'s [kind] starts: the link start, in the owner's time
    zone (their days are local days); None for kinds that are shown whole."""
    if kind.partner != "window":
        return None
    row = conn.execute("SELECT tz FROM dedoom.settings WHERE account_id = %s", (owner_id,)).fetchone()
    try:
        zone = ZoneInfo(row[0]) if row and row[0] else dt.timezone.utc
    except (ZoneInfoNotFoundError, ValueError):
        zone = dt.timezone.utc
    return link.started_at.astimezone(zone)
