#!/usr/bin/env python3
"""
de-doom push (dedoom-push.service): wakes phones with Firebase Cloud Messaging when their data changed.

The API's change feed NOTIFYs channel dedoom_push after each commit (feed.Batch.notify_push), one
payload per account: {"a": account, "s": newest seq, "x": [alert kinds], "o": session that made it}.
This service merges what arrives per account and sends one data-only message to each phone of that
account with a live session:

    {"t": "changes", "seq": "N"}                      plain changes: normal priority, at most once per
                                                      MIN_GAP_S per account (the phone reads up to N anyway)
    {"t": "changes", "seq": "N", "alerts": "break"}   a partner asked, decided, picked, linked...: at once,
                                                      high priority

No record data ever goes to Google: the phone reads the change from GET /v1/changes. The phone that
made the change is left out. A token Firebase no longer knows is deleted. A notification missed while
this service was down is not replayed: phones also read the feed when opened and every 15 minutes.

Separate from the API on purpose: the API may only talk to this machine (IPAddressDeny), and it
holds the data key; this service holds the Firebase key and talks to Google, but never sees the
data key or any record. Environment: DEDOOM_PG (+ db_password credential or DEDOOM_PG_PASSWORD_FILE),
the Firebase service-account key (fcm_key credential or DEDOOM_FCM_KEY_FILE).
"""
import json
import os
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
for p in (os.path.join(HERE, "vendor"), HERE):
    if os.path.isdir(p) and p not in sys.path:
        sys.path.insert(0, p)

import fcm  # noqa: E402

CHANNEL = "dedoom_push"  # feed.PUSH_CHANNEL
MERGE_S = 1.0  # plain changes wait this long for more of the same account
MIN_GAP_S = 20.0  # at most one plain-change push per account per this long
RETRY_S = (30, 120, 600)  # after RETRY results; then given up (the phone still reads the feed)


def log(msg):
    print(f"dedoom-push: {msg}", file=sys.stderr, flush=True)


class Push:
    __slots__ = ("account", "seq", "alerts", "exclude", "attempt")

    def __init__(self, account, seq, alerts, exclude, attempt=0):
        self.account, self.seq, self.alerts, self.exclude, self.attempt = account, seq, alerts, exclude, attempt

    def data(self):
        d = {"t": "changes"}
        if self.seq is not None:
            d["seq"] = self.seq
        if self.alerts:
            d["alerts"] = ",".join(self.alerts)
        return d


class Coalescer:
    """What is waiting to be sent, per account. Pure logic: the caller passes the time in."""

    def __init__(self):
        self.pending = {}  # account -> {"seq", "alerts", "origins", "due", "attempt"}
        self.last_plain = {}  # account -> when its last plain-change push went

    def add(self, account, seq, alerts, origin, now, attempt=0):
        p = self.pending.setdefault(account, {"seq": None, "alerts": set(), "origins": set(), "due": None,
                                              "attempt": attempt})
        if seq is not None:
            p["seq"] = seq if p["seq"] is None else max(p["seq"], seq)
        p["alerts"].update(alerts)
        p["origins"].add(origin)
        p["attempt"] = max(p["attempt"], attempt)
        if alerts:
            due = now
        else:
            due = max(now + MERGE_S, self.last_plain.get(account, float("-inf")) + MIN_GAP_S)
        p["due"] = due if p["due"] is None else min(p["due"], due)

    def retry(self, push: Push, now):
        """Sends [push] again later, merged with anything newer; False when it was the last try."""
        if push.attempt >= len(RETRY_S):
            return False
        a = self.pending.setdefault(push.account, {"seq": None, "alerts": set(), "origins": set(), "due": None,
                                                   "attempt": 0})
        if push.seq is not None:
            a["seq"] = push.seq if a["seq"] is None else max(a["seq"], push.seq)
        a["alerts"].update(push.alerts)
        a["origins"].add(push.exclude)
        a["attempt"] = max(a["attempt"], push.attempt + 1)
        due = now + RETRY_S[push.attempt]
        a["due"] = due if a["due"] is None else min(a["due"], due)
        return True

    def next_due(self):
        return min((p["due"] for p in self.pending.values()), default=None)

    def pop_due(self, now):
        out = []
        for account in [a for a, p in self.pending.items() if p["due"] <= now]:
            p = self.pending.pop(account)
            if not p["alerts"]:
                self.last_plain[account] = now
            # Leave a session out only if every merged change came from it.
            exclude = next(iter(p["origins"])) if len(p["origins"]) == 1 else None
            out.append(Push(account, p["seq"], sorted(p["alerts"]), exclude, p["attempt"]))
        return out


def parse(payload):
    """A NOTIFY payload, checked; None if it isn't one of ours."""
    try:
        d = json.loads(payload)
        account, seq, alerts, origin = d["a"], d.get("s"), d.get("x") or [], d.get("o")
    except (ValueError, KeyError, TypeError, AttributeError):
        return None
    ok_int = lambda v: isinstance(v, int) and not isinstance(v, bool) and v > 0  # noqa: E731
    if not ok_int(account) or (seq is not None and not ok_int(seq)) or (origin is not None and not ok_int(origin)):
        return None
    if not isinstance(alerts, list) or not all(isinstance(k, str) and k.replace("_", "").isalnum() for k in alerts):
        return None
    return account, seq, alerts, origin


LIVE_TOKENS = """SELECT t.session_id, t.token FROM dedoom.push_tokens t JOIN dedoom.sessions s ON s.id = t.session_id
                 WHERE t.account_id = %s AND s.revoked_at IS NULL AND s.expires_at > now()"""


def deliver(db, sender, push: Push):
    """Sends [push] to every live phone of its account except [push.exclude]. Returns (sent, gone, retry)."""
    sent = gone = 0
    retry = False
    for session_id, token in db.execute(LIVE_TOKENS, (push.account,)).fetchall():
        if session_id == push.exclude:
            continue
        r = sender.send(token, push.data(), high=bool(push.alerts))
        if r == fcm.OK:
            sent += 1
        elif r == fcm.GONE:
            db.execute("DELETE FROM dedoom.push_tokens WHERE session_id = %s AND token = %s", (session_id, token))
            gone += 1
        elif r == fcm.RETRY:
            retry = True
        else:
            log("a message was refused")
    return sent, gone, retry


def serve(conninfo, sender, clock=time.monotonic, stop=lambda: False, idle=30.0):
    """The service loop: one connection listens, one looks up tokens. Reconnects after errors."""
    import psycopg
    co = Coalescer()
    while not stop():
        try:
            with psycopg.connect(conninfo, autocommit=True) as listen, \
                    psycopg.connect(conninfo, autocommit=True) as db:
                listen.execute(f"LISTEN {CHANNEL}")
                log("listening")
                while not stop():
                    due = co.next_due()
                    wait = idle if due is None else max(0.0, min(idle, due - clock()))
                    for n in listen.notifies(timeout=wait, stop_after=1):
                        got = parse(n.payload)
                        if got is not None:
                            co.add(*got, now=clock())
                    for push in co.pop_due(clock()):
                        sent, gone, retry = deliver(db, sender, push)
                        if gone:
                            log(f"forgot {gone} stale phone(s)")
                        if retry and not co.retry(push, clock()):
                            log("gave up after retries")
        except psycopg.OperationalError as e:
            log(f"database: {type(e).__name__}; reconnecting")
            time.sleep(5)


def key_path():
    if os.environ.get("CREDENTIALS_DIRECTORY"):
        p = os.path.join(os.environ["CREDENTIALS_DIRECTORY"], "fcm_key")
        if os.path.exists(p):
            return p
    return os.environ.get("DEDOOM_FCM_KEY_FILE")


def main():
    from accounts_pg import conninfo_from_env
    path = key_path()
    if not path:
        sys.exit("dedoom-push: no Firebase key (fcm_key credential or DEDOOM_FCM_KEY_FILE)")
    sender = fcm.Sender(fcm.Key.from_file(path))
    serve(conninfo_from_env(), sender)


if __name__ == "__main__":
    main()
