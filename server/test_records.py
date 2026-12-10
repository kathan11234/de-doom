"""Tests for records.py validation and wire conversions. No database.  python3 server/test_records.py"""
import datetime as dt
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import records as R  # noqa: E402


class Clean(unittest.TestCase):
    def test_unknown_field_rejected(self):
        with self.assertRaises(R.Invalid) as e:
            R.clean(R.KINDS["breaks"], {"day": "2026-12-01", "rule": "wake", "owner": 5})
        self.assertEqual("owner", e.exception.field)

    def test_server_fields_cannot_be_sent(self):
        for f in ("rev", "imported", "updated_at", "account_id"):
            with self.assertRaises(R.Invalid, msg=f):
                R.clean(R.KINDS["days"], {f: 1})

    def test_bad_enum_rejected(self):
        with self.assertRaises(R.Invalid) as e:
            R.clean(R.KINDS["breaks"], {"status": "OPEN"})
        self.assertEqual("status", e.exception.field)

    def test_day_format(self):
        k = R.KINDS["breaks"]
        self.assertEqual("2026-02-28", R.clean(k, {"day": "2026-02-28"})["day"])
        for bad in ("2026-02-30", "26-02-01", "2026-2-1", 20260201, None):
            with self.assertRaises(R.Invalid, msg=repr(bad)):
                R.clean(k, {"day": bad})

    def test_ms_must_be_an_int_in_range(self):
        k = R.KINDS["breaks"]
        self.assertEqual(1_800_000_000_000, R.clean(k, {"appeal_at": 1_800_000_000_000})["appeal_at"])
        for bad in (True, 1.5, "1800000000000", -1, 10 ** 15):
            with self.assertRaises(R.Invalid, msg=repr(bad)):
                R.clean(k, {"appeal_at": bad})

    def test_null_clears_optional_fields(self):
        self.assertIsNone(R.clean(R.KINDS["breaks"], {"appeal_at": None})["appeal_at"])

    def test_text_limits(self):
        k = R.KINDS["breaks"]
        R.clean(k, {"appeal": "x" * 1000})
        with self.assertRaises(R.Invalid):
            R.clean(k, {"appeal": "x" * 1001})
        with self.assertRaises(R.Invalid):
            R.clean(R.KINDS["app-rules"], {"mode": "hard", "package": "com.x;drop"})

    def test_int_list(self):
        k = R.KINDS["settings"]
        self.assertEqual([1, 2, 7], R.clean(k, {"alarm_days": [1, 2, 7]})["alarm_days"])
        for bad in ([0], [8], [1] * 8, "1,2", [True]):
            with self.assertRaises(R.Invalid, msg=repr(bad)):
                R.clean(k, {"alarm_days": bad})

    def test_json_size_limit(self):
        k = R.KINDS["state"]
        R.clean(k, {"live": {"night": True, "studyMin": 30}})
        with self.assertRaises(R.Invalid):
            R.clean(k, {"live": {"x": "y" * 3000}})

    def test_month_format(self):
        k = R.KINDS["fitness-months"]
        self.assertEqual("2026-12", R.parse_key(k, "2026-12"))
        for bad in ("2026-13", "2026-1", "2026-12-01"):
            with self.assertRaises(R.Invalid):
                R.parse_key(k, bad)

    def test_key_of_call_override_is_ms(self):
        self.assertEqual(1_800_000_000_000, R.parse_key(R.KINDS["call-overrides"], "1800000000000"))
        with self.assertRaises(R.Invalid):
            R.parse_key(R.KINDS["call-overrides"], "soon")

    def test_ids_allow_legacy_unlock_prefix(self):
        self.assertEqual("UNLOCK_ab3k9x2m7q", R.parse_key(R.KINDS["breaks"], "UNLOCK_ab3k9x2m7q"))
        with self.assertRaises(R.Invalid):
            R.parse_key(R.KINDS["breaks"], "a/b")


class Wire(unittest.TestCase):
    def test_ms_and_date_round_trip(self):
        t = 1_800_000_000_123
        self.assertEqual(t, R.to_wire("ms", R.to_db("ms", t)))
        self.assertEqual(dt.datetime(2027, 1, 15, 8, 0, 0, 123000, tzinfo=dt.timezone.utc), R.to_db("ms", t))
        self.assertEqual("2026-12-01", R.to_wire("date", R.to_db("date", "2026-12-01")))

    def test_every_kind_has_key_fields_declared(self):
        for name, k in R.KINDS.items():
            self.assertEqual(name, k.name)
            for f in k.key:
                self.assertIn(f, k.fields, f"{name}.{f}")
            for f in k.required + k.fixed + (k.partner_fields or ()) + k.when:
                self.assertIn(f, k.fields, f"{name}.{f}")
            self.assertIn(k.partner, ("no", "window", "current"))
            self.assertEqual(k.partner == "window", bool(k.when), name)

    def test_partner_visible_kinds_match_the_design(self):
        visible = {n for n, k in R.KINDS.items() if k.partner != "no"}
        self.assertEqual({"profile", "settings", "days", "breaks", "requests", "penalty-options", "penalties",
                          "fitness-months", "call-overrides", "state"}, visible)
        self.assertEqual(("display_name",), R.KINDS["profile"].partner_fields)


if __name__ == "__main__":
    unittest.main()
