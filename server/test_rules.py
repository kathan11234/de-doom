"""Tests for rules.py: the changes a phone may make to its own breaks, requests and penalties.
No database (a fake stands in for the lookups).  python3 server/test_rules.py

One test per place in app/src/main/java/com/dedoom/app/*.kt that sets a status (Rules.kt line
numbers at 558d600), plus the partner-only changes an owner must not make.
"""
import os
import sys
import unittest
from dataclasses import dataclass
from typing import Optional

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rules  # noqa: E402
from records import KINDS, Forbidden  # noqa: E402

BREAKS, REQUESTS, PENALTIES = KINDS["breaks"], KINDS["requests"], KINDS["penalties"]
DAY = "2026-12-01"
DAY_MS = 86_400_000


@dataclass
class Me:
    account_id: int = 1
    username: str = "sam"
    session_id: Optional[int] = 10
    enforcer: bool = True


class FakeDb:
    def __init__(self, sick=None, auto_sick=0, accepted=False, passes=0, today=DAY):
        self.sick, self.auto_sick, self.accepted, self.passes, self.day = sick, auto_sick, accepted, passes, today
        self.removed_for = []

    def today(self, owner_id):
        return self.day

    def sick_request(self, owner_id, day):
        return self.sick

    def auto_sick_count(self, owner_id, month):
        return self.auto_sick

    def has_accepted_penalty(self, owner_id, break_id):
        return self.accepted

    def use_skip_pass(self, owner_id):
        if self.passes <= 0:
            return False
        self.passes -= 1
        return True

    def remove_unaccepted_penalties(self, owner_id, break_id):
        self.removed_for.append(break_id)
        return ["p1"]


def brk(status="open", **kw):
    return dict({"id": "WAKE_" + DAY, "day": DAY, "rule": "wake", "detail": "No wake check", "status": status,
                 "needed": 2, "appeal": None, "appeal_at": None, "hold_for": None, "client_at": 1}, **kw)


def check(kind, old, new, db=None, me=None):
    return rules.check(None, me or Me(), kind, old, new, db=db or FakeDb())


def change(old, db=None, me=None, **kw):
    return check(BREAKS, old, dict(old, **kw), db, me)


class Breaks(unittest.TestCase):
    # Rules.kt:223 addBreak
    def test_addBreak_open_or_practice(self):
        check(BREAKS, None, brk("open"))
        check(BREAKS, None, brk("practice"))

    def test_addBreak_on_hold_needs_the_pending_sick_request(self):
        check(BREAKS, None, brk("on_hold", hold_for="s1"), FakeDb(sick={"id": "s1", "status": "pending"}))
        with self.assertRaises(Forbidden):
            check(BREAKS, None, brk("on_hold", hold_for="s1"))
        with self.assertRaises(Forbidden):
            check(BREAKS, None, brk("on_hold", hold_for="s2"), FakeDb(sick={"id": "s1", "status": "pending"}))

    def test_addBreak_denied_only_with_three_needed(self):
        check(BREAKS, None, brk("denied", needed=3))
        with self.assertRaises(Forbidden):
            check(BREAKS, None, brk("denied", needed=2))

    def test_new_break_cannot_start_excused(self):
        for s in ("cancelled", "skipped", "penalized", "appealed"):
            with self.assertRaises(Forbidden, msg=s):
                check(BREAKS, None, brk(s))

    # Rules.kt:79 requestSick, free
    def test_requestSick_free_cancels_open_appealed_or_practice_break(self):
        for s in ("open", "appealed", "practice"):
            db = FakeDb(sick={"id": "s1", "status": "auto"})
            touched = change(brk(s), db, status="cancelled", detail="No wake check · sick day")
            self.assertEqual([("penalties", ("p1",))], touched)
            self.assertEqual(["WAKE_" + DAY], db.removed_for)

    def test_cancel_without_a_free_sick_day_is_forbidden(self):
        for sick in (None, {"id": "s1", "status": "pending"}, {"id": "s1", "status": "denied"}):
            with self.assertRaises(Forbidden):
                change(brk("open"), FakeDb(sick=sick), status="cancelled")

    # Rules.kt:80 requestSick, needs the partner
    def test_requestSick_pending_holds_break(self):
        change(brk("open"), FakeDb(sick={"id": "s1", "status": "pending"}), status="on_hold", hold_for="s1")
        with self.assertRaises(Forbidden):
            change(brk("open"), FakeDb(sick={"id": "s1", "status": "pending"}), status="on_hold", hold_for="zz")

    # Rules.kt:174 useSkip
    def test_useSkip_skips_open_break_and_spends_a_pass(self):
        db = FakeDb(passes=1)
        self.assertEqual([("state", ())], change(brk("open"), db, status="skipped"))
        self.assertEqual(0, db.passes)

    def test_useSkip_without_a_pass_is_forbidden(self):
        with self.assertRaises(Forbidden):
            change(brk("open"), FakeDb(passes=0), status="skipped")
        with self.assertRaises(Forbidden):
            change(brk("denied"), FakeDb(passes=3), status="skipped")

    # Rules.kt:208 appeal (canAppeal)
    def test_appeal_open_break(self):
        db = FakeDb()
        change(brk("open"), db, status="appealed", appeal="Alarm was broken", appeal_at=5)
        self.assertEqual(["WAKE_" + DAY], db.removed_for)

    def test_appeal_penalized_break_without_accepted_penalty(self):
        change(brk("penalized"), FakeDb(accepted=False), status="appealed", appeal="x", appeal_at=5)

    def test_cannot_appeal_penalized_with_accepted_penalty(self):
        with self.assertRaises(Forbidden):
            change(brk("penalized"), FakeDb(accepted=True), status="appealed", appeal="x", appeal_at=5)

    def test_appeal_needs_text(self):
        with self.assertRaises(Forbidden):
            change(brk("open"), status="appealed", appeal="", appeal_at=5)

    def test_cannot_appeal_twice_or_from_other_states(self):
        for s in ("appealed", "denied", "on_hold", "cancelled", "skipped", "practice"):
            with self.assertRaises(Forbidden, msg=s):
                change(brk(s), status="appealed", appeal="x", appeal_at=5)

    def test_appeal_from_a_second_device(self):
        change(brk("open"), me=Me(enforcer=False), status="appealed", appeal="x", appeal_at=5)

    def test_second_device_cannot_add_or_skip_breaks(self):
        for old, new in ((None, brk("open")), (brk("open"), brk("skipped"))):
            with self.assertRaises(Forbidden) as e:
                check(BREAKS, old, new, FakeDb(passes=1), Me(enforcer=False))
            self.assertEqual("not_enforcer", e.exception.reason)

    # Rules.kt:355, 359, 385, 453: partner decisions and picks, applied by the server (partner.py)
    def test_owner_cannot_make_partner_changes(self):
        for old, new in (("appealed", "cancelled"), ("appealed", "denied"), ("open", "penalized"),
                         ("denied", "penalized"), ("on_hold", "open"), ("on_hold", "cancelled"), ("open", "denied")):
            with self.assertRaises(Forbidden, msg=f"{old}->{new}"):
                change(brk(old), FakeDb(passes=1), status=new)  # no sick day: only a partner can do these

    def test_other_fields_cannot_change_without_a_status_change(self):
        for kw in ({"needed": 0}, {"detail": "nothing happened"}, {"hold_for": "x"}, {"appeal": "late edit"}):
            with self.assertRaises(Forbidden, msg=kw):
                change(brk("open"), **kw)

    def test_unchanged_row_is_fine(self):
        self.assertEqual([], change(brk("open")))


class Requests(unittest.TestCase):
    def req(self, **kw):
        return dict({"id": "r1", "kind": "sick", "reason": "fever", "day": DAY, "minutes": None, "instant": False,
                     "status": "pending", "decided_at": None, "cutoff_min": None, "more": None, "label": None,
                     "client_at": 1}, **kw)

    # Rules.kt:72 requestSick
    def test_sick_auto_when_under_the_monthly_limit(self):
        check(REQUESTS, None, self.req(status="auto"), FakeDb(auto_sick=2))

    def test_fourth_free_sick_day_must_be_pending(self):
        with self.assertRaises(Forbidden):
            check(REQUESTS, None, self.req(status="auto"), FakeDb(auto_sick=3))
        check(REQUESTS, None, self.req(status="pending"), FakeDb(auto_sick=3))

    def test_sick_request_needs_a_day(self):
        with self.assertRaises(Forbidden):
            check(REQUESTS, None, self.req(day=None))

    def test_sick_request_is_for_today_give_or_take_a_day(self):
        # Rules.requestSick always uses activityDay(); a back-dated free sick day would cancel old breaks.
        for day in ("2026-11-30", "2026-12-01", "2026-12-02"):
            check(REQUESTS, None, self.req(day=day, status="auto"))
        for day in ("2026-11-29", "2026-10-01", "2026-12-03"):
            with self.assertRaises(Forbidden, msg=day):
                check(REQUESTS, None, self.req(day=day, status="auto"))

    # Rules.kt:123 requestUnlock, 142 requestMoreTime, 184 requestExam
    def test_other_requests_start_pending(self):
        for kind in ("unlock", "exam"):
            check(REQUESTS, None, self.req(kind=kind))
            for s in ("auto", "approved", "denied"):
                with self.assertRaises(Forbidden, msg=f"{kind} {s}"):
                    check(REQUESTS, None, self.req(kind=kind, status=s))

    def test_new_request_cannot_carry_a_decision(self):
        with self.assertRaises(Forbidden):
            check(REQUESTS, None, self.req(decided_at=5))
        with self.assertRaises(Forbidden):
            check(REQUESTS, None, self.req(kind="exam", cutoff_min=60))

    # Rules.kt:440 decideRequest: the partner's (server-applied)
    def test_owner_cannot_decide_own_request(self):
        old = self.req()
        for kw in ({"status": "approved"}, {"status": "denied"}, {"decided_at": 5}, {"cutoff_min": 30}):
            with self.assertRaises(Forbidden, msg=kw):
                check(REQUESTS, old, dict(old, **kw))


class Penalties(unittest.TestCase):
    def pen(self, **kw):
        return dict({"id": "p1", "break_id": "b1", "option": {"type": "app_lock"}, "option_number": None,
                     "picked_at": 1, "starts_at": None, "ends_at": None, "accepted": False, "ended_early_at": None,
                     "removed_at": None, "client_at": 1}, **kw)

    # Penalties.kt:55 accept
    def test_accept_penalty_sets_its_times(self):
        old = self.pen()
        check(PENALTIES, old, dict(old, accepted=True, starts_at=10, ends_at=10 + DAY_MS))

    def test_accepted_penalty_lasts_a_day_from_after_the_pick(self):
        old = self.pen(picked_at=100)
        for start, end in ((100, 100), (100, 100 + DAY_MS - 1), (50, 50 + DAY_MS)):
            with self.assertRaises(Forbidden, msg=(start, end)):
                check(PENALTIES, old, dict(old, accepted=True, starts_at=start, ends_at=end))

    def test_ended_early_penalty_cannot_be_accepted(self):
        old = self.pen(ended_early_at=5)
        with self.assertRaises(Forbidden):
            check(PENALTIES, old, dict(old, accepted=True, starts_at=10, ends_at=10 + DAY_MS))

    def test_owner_cannot_create_a_penalty(self):
        with self.assertRaises(Forbidden):
            check(PENALTIES, None, self.pen())

    # Rules.kt:395 end early: the partner's (server-applied)
    def test_owner_cannot_end_early_or_unaccept_or_remove(self):
        old = self.pen(accepted=True, starts_at=10, ends_at=20)
        for kw in ({"ended_early_at": 15}, {"accepted": False}, {"removed_at": 15}, {"ends_at": 15}):
            with self.assertRaises(Forbidden, msg=kw):
                check(PENALTIES, old, dict(old, **kw))

    def test_removed_penalty_cannot_be_accepted(self):
        old = self.pen(removed_at=5)
        with self.assertRaises(Forbidden):
            check(PENALTIES, old, dict(old, accepted=True, starts_at=10, ends_at=10 + DAY_MS))


class Gate(unittest.TestCase):
    def test_second_device_cannot_write_judged_kinds(self):
        for name in ("days", "state", "call-overrides"):
            with self.assertRaises(Forbidden, msg=name):
                check(KINDS[name], None, {}, me=Me(enforcer=False))

    def test_second_device_can_write_manual_kinds(self):
        for name in ("settings", "fitness-months", "penalty-options", "app-rules"):
            check(KINDS[name], None, {}, me=Me(enforcer=False))


if __name__ == "__main__":
    unittest.main()
