package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** Build 59: tonight's status, the owner's own one-night change, partner reasons and the bedtime gap. */
class NightTonightTest {
    private fun at(d: String, h: Int, m: Int = 0): Long = LocalDate.parse(d).atTime(h, m).toEpochSecond(ZoneOffset.UTC) * 1000
    private val noon: (LocalDate) -> Long = { it.atTime(12, 0).toEpochSecond(ZoneOffset.UTC) * 1000 }
    private val m = LocalDate.parse("2026-12-19")
    private val planned = at("2026-12-18", 23, 30)
    private fun owner(overs: List<NightOver> = emptyList()) = NightShareCore.Owner(m, m, overs, noon)

    // ---------------- tonight's status ----------------

    @Test fun weeklyPlanScheduled() {
        val t = NightShareCore.tonight(planned, null, locked = false, now = at("2026-12-18", 21))
        assertEquals(NightShareCore.State.SCHEDULED, t.state)
        assertEquals(NightShareCore.Source.PLAN, t.source)
        assertEquals(planned, t.start)
        assertNull(t.reason)
    }

    @Test fun partnerChangeCarriesItsReasonToTheOwner() {
        val now = at("2026-12-18", 21)
        val e = NightEdit("abcdef1", now - 1000, NightShareCore.Act.START, m.toString(), at("2026-12-18", 23, 51), "  Exam tomorrow,\nsleep a bit later  ")
        val r = NightShareCore.judge(listOf(e), emptySet(), owner(), now).single()
        assertEquals("", r.ack.why)
        val o = r.over!!
        assertEquals(NightShareCore.By.PARTNER, o.by)
        assertEquals("Exam tomorrow,\nsleep a bit later", o.reason)
        assertEquals(now, o.setAt)
        val t = NightShareCore.tonight(planned, o, locked = false, now = now)
        assertEquals(NightShareCore.State.SCHEDULED, t.state)
        assertEquals(at("2026-12-18", 23, 51), t.start)
        assertEquals(NightShareCore.Source.PARTNER, t.source)
        assertEquals("Exam tomorrow,\nsleep a bit later", t.reason)
        assertEquals(planned, t.planned)
    }

    @Test fun olderPartnerEditWithoutReasonStillApplies() {
        // Sent by a phone before build 59: no reason field at all.
        val json = """{"id":"abcdef2","at":${at("2026-12-18", 20)},"act":"start","morning":"2026-12-19","start":${at("2026-12-18", 23, 51)}}"""
        val e = JsonCfg.decodeFromString(NightEdit.serializer(), json)
        val r = NightShareCore.judge(listOf(e), emptySet(), owner(), at("2026-12-18", 20, 1)).single()
        assertEquals("", r.ack.why)
        val t = NightShareCore.tonight(planned, r.over, locked = false, now = at("2026-12-18", 21))
        assertEquals(NightShareCore.Source.PARTNER, t.source)
        assertNull(t.reason) // shown as "No reason provided", never invented
        assertTrue(NightShareCore.activityLine("Your partner", r.ack, { "11:51 pm" }, e.reason).endsWith("No reason provided"))
    }

    @Test fun storedOverrideFromBeforeBuild59ReadsAsPartnerWithNoReason() {
        val json = """{"morning":"2026-12-19","start":${at("2026-12-18", 23, 51)},"at":${at("2026-12-18", 20)}}"""
        val o = JsonCfg.decodeFromString(NightOver.serializer(), json)
        val t = NightShareCore.tonight(planned, o, locked = false, now = at("2026-12-18", 21))
        assertEquals(NightShareCore.Source.PARTNER, t.source)
        assertNull(t.reason)
        assertEquals(0L, t.setAt)
    }

    @Test fun activeSinceIsWhenTheLockActuallyStarted() {
        // The plan locked at 11:30 pm.
        val t1 = NightShareCore.tonight(planned, null, locked = true, now = at("2026-12-19", 0, 10))
        assertEquals(NightShareCore.State.ACTIVE, t1.state)
        assertEquals(planned, t1.since)
        // The partner moved it to 11:51 pm earlier in the evening: active since 11:51, source and reason kept.
        val o = NightOver(m.toString(), start = at("2026-12-18", 23, 51), at = at("2026-12-18", 21), by = NightShareCore.By.PARTNER, reason = "Exam", setAt = at("2026-12-18", 21))
        val t2 = NightShareCore.tonight(planned, o, locked = true, now = at("2026-12-19", 0, 10))
        assertEquals(at("2026-12-18", 23, 51), t2.since)
        assertEquals(NightShareCore.Source.PARTNER, t2.source)
        assertEquals("Exam", t2.reason)
        // Turn on now pressed at 9:00 pm, applied when the phone got it at 9:02 pm.
        val on = NightOver(m.toString(), start = at("2026-12-18", 21), at = at("2026-12-18", 21), by = NightShareCore.By.PARTNER, setAt = at("2026-12-18", 21, 2))
        assertEquals(at("2026-12-18", 21, 2), NightShareCore.tonight(planned, on, locked = true, now = at("2026-12-18", 22)).since)
    }

    @Test fun offTonight() {
        val o = NightOver(m.toString(), off = at("2026-12-18", 22), at = at("2026-12-18", 22), by = NightShareCore.By.PARTNER, reason = "Birthday", setAt = at("2026-12-18", 22))
        val t = NightShareCore.tonight(planned, o, locked = false, now = at("2026-12-18", 23, 45))
        assertEquals(NightShareCore.State.OFF, t.state)
        assertEquals("Birthday", t.reason)
    }

    // ---------------- the owner's own change ----------------

    @Test fun ownOneNightCutoffAndReset() {
        val now = at("2026-12-18", 20)
        val (o, no) = NightShareCore.own(m, at("2026-12-19", 0, 15), lockedNow = false, now = now, noon = noon)
        assertNull(no)
        assertEquals(NightShareCore.By.SELF, o!!.by)
        assertEquals(now, o.setAt)
        val t = NightShareCore.tonight(planned, o, locked = false, now = now)
        assertEquals(NightShareCore.Source.SELF, t.source)
        assertEquals(at("2026-12-19", 0, 15), t.start)
        assertNull(t.reason)
        // The lock follows it: open at 11:45 pm, locked at 12:20 am.
        assertFalse(NightShareCore.isNight(at("2026-12-18", 23, 45), planned, noon(m), null, o))
        assertTrue(NightShareCore.isNight(at("2026-12-19", 0, 20), planned, noon(m), null, o))

        // Use weekly plan tonight.
        val (reset, no2) = NightShareCore.own(m, 0, lockedNow = false, now = now + 60_000, noon = noon)
        assertNull(no2)
        val kept = NightShareCore.keepOvers(listOf(o), listOf(reset!!)).single()
        assertFalse(NightShareCore.changes(kept))
        val t2 = NightShareCore.tonight(planned, kept, locked = false, now = now + 60_000)
        assertEquals(NightShareCore.Source.PLAN, t2.source)
        assertEquals(planned, t2.start)
        assertTrue(NightShareCore.isNight(at("2026-12-18", 23, 45), planned, noon(m), null, kept))
    }

    @Test fun ownChangeNeverUnlocksAnActiveLock() {
        val (o, no) = NightShareCore.own(m, at("2026-12-19", 2), lockedNow = true, now = at("2026-12-19", 0), noon = noon)
        assertNull(o)
        assertEquals(NightShareCore.OwnNo.LOCKED, no)
        val (o2, no2) = NightShareCore.own(m, 0, lockedNow = true, now = at("2026-12-19", 0), noon = noon)
        assertNull(o2)
        assertEquals(NightShareCore.OwnNo.LOCKED, no2)
    }

    @Test fun ownCutoffOutsideTheNightIsRefused() {
        val (o, no) = NightShareCore.own(m, at("2026-12-19", 13), lockedNow = false, now = at("2026-12-18", 20), noon = noon)
        assertNull(o)
        assertEquals(NightShareCore.OwnNo.OUTSIDE, no)
    }

    @Test fun ownChangeReplacesPartnerChangeAndOlderPartnerEditsAreRefused() {
        val partner = NightOver(m.toString(), start = at("2026-12-18", 23, 51), at = at("2026-12-18", 20), by = NightShareCore.By.PARTNER, reason = "x", setAt = at("2026-12-18", 20))
        val (own, _) = NightShareCore.own(m, 0, lockedNow = false, now = at("2026-12-18", 21), noon = noon)
        val list = NightShareCore.keepOvers(listOf(partner), listOf(own!!))
        assertEquals(NightShareCore.Source.PLAN, NightShareCore.tonight(planned, list.single(), false, at("2026-12-18", 21)).source)
        // A partner edit made before the owner's change arrives late: refused, as for any older edit.
        val late = NightEdit("abcdef3", at("2026-12-18", 20, 30), NightShareCore.Act.START, m.toString(), at("2026-12-19", 1), "late")
        val r = NightShareCore.judge(listOf(late), emptySet(), owner(list), at("2026-12-18", 21, 5)).single()
        assertEquals(NightShareCore.Why.OLDER, r.ack.why)
        // A newer one applies.
        val newer = late.copy(id = "abcdef4", at = at("2026-12-18", 21, 3))
        assertEquals("", NightShareCore.judge(listOf(newer), emptySet(), owner(list), at("2026-12-18", 21, 5)).single().ack.why)
    }

    @Test fun nextNightIsBackOnTheWeeklyPlan() {
        val (o, _) = NightShareCore.own(m, at("2026-12-19", 1), lockedNow = false, now = at("2026-12-18", 20), noon = noon)
        val list = NightShareCore.keepOvers(emptyList(), listOf(o!!))
        val next = m.plusDays(1)
        assertNull(list.lastOrNull { it.morning == next.toString() })
        val nextPlanned = at("2026-12-19", 23, 30)
        val t = NightShareCore.tonight(nextPlanned, null, locked = false, now = at("2026-12-19", 13))
        assertEquals(NightShareCore.Source.PLAN, t.source)
        assertEquals(nextPlanned, t.start)
    }

    @Test fun nightNowStillReadsOnOlderPhones() {
        // A new phone's snapshot, read by the older field set: unknown keys are ignored.
        val n = NightNow("2026-12-19", 1L, changed = true, by = NightShareCore.By.SELF, reason = "")
        val back = JsonCfg.decodeFromString(NightNow.serializer(), JsonCfg.encodeToString(NightNow.serializer(), n))
        assertEquals(n, back)
        val old = JsonCfg.decodeFromString(NightNow.serializer(), """{"morning":"2026-12-19","start":1,"changed":true}""")
        assertEquals("", old.by) // read as the partner's change, as before
    }

    // ---------------- reasons ----------------

    @Test fun reasonsAreCleaned() {
        assertEquals("", NightShareCore.cleanReason("   \n "))
        assertEquals("a\nb", NightShareCore.cleanReason(" a\n\u0007b "))
        assertEquals(NightShareCore.MAX_REASON, NightShareCore.cleanReason("x".repeat(1000)).length)
    }

    @Test fun activityLineShowsTheReason() {
        val ack = NightAck("abcdef5", 0, NightShareCore.Act.START, 5)
        assertEquals(
            "Your partner set tonight's Night Lock to start at 11:51 pm. Reason: Exam",
            NightShareCore.activityLine("Your partner", ack, { "11:51 pm" }, "Exam"),
        )
        val no = NightAck("abcdef6", 0, NightShareCore.Act.START, 5, NightShareCore.Why.OLDER)
        assertEquals(
            "Your partner's change (start at 11:51 pm) wasn't applied: a newer change was already applied",
            NightShareCore.activityLine("Your partner", no, { "11:51 pm" }, "Exam"),
        )
    }

    // ---------------- bedtime gap ----------------

    @Test fun gapAcrossMidnight() {
        // 11:30 pm lock, 12:30 am bedtime: 1 hour.
        assertEquals(60L, NightShareCore.gapMin(m, m.minusDays(1).atTime(23, 30), 30))
        // The partner moves the lock to 11:51 pm; bedtime stays: 39 minutes.
        assertEquals(39L, NightShareCore.gapMin(m, m.minusDays(1).atTime(23, 51), 30))
        // Lock after midnight, bedtime later still.
        assertEquals(90L, NightShareCore.gapMin(m, m.atTime(0, 30), 2 * 60))
        // Evening bedtime before an evening lock.
        assertEquals(45L, NightShareCore.gapMin(m, m.minusDays(1).atTime(22, 0), 22 * 60 + 45))
        // A start with seconds (Turn on now at 12:37:05) counts from the minute shown: 12:37 to 2:10 is 93.
        assertEquals(93L, NightShareCore.gapMin(m, m.atTime(0, 37, 5), 2 * 60 + 10))
        assertEquals("1 hr", NightShareCore.fmtGap(60))
        assertEquals("39 min", NightShareCore.fmtGap(39))
        assertEquals("1 hr 21 min", NightShareCore.fmtGap(81))
    }

    @Test fun noPositiveGapWhenBedtimeIsAtOrBeforeTheCutoff() {
        assertNull(NightShareCore.gapMin(m, m.minusDays(1).atTime(23, 30), 23 * 60))
        assertNull(NightShareCore.gapMin(m, m.minusDays(1).atTime(23, 30), 23 * 60 + 30))
        // Lock after midnight, bedtime 11:30 pm the evening before.
        assertNull(NightShareCore.gapMin(m, m.atTime(0, 30), 23 * 60 + 30))
        assertNotNull(NightShareCore.gapMin(m, m.minusDays(1).atTime(23, 30), 23 * 60 + 31))
    }

    @Test fun bedtimeIsBackedUpAsARoutine() {
        assertEquals(BackupSchema.Kind.ROUTINE, BackupSchema.kind(BackupSchema.STORE, "bedtime_min"))
    }
}
