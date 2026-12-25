package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class NightCoreTest {
    private val start = LocalDate.parse("2026-12-01")

    @Test fun rampWeeksCountFromTheNightBefore() {
        // The first night (Dec 1 → morning Dec 2) is week 0; a morning before the start is week 0 too.
        assertEquals(0, NightCore.rampWeek(start.plusDays(1), start, 4))
        assertEquals(0, NightCore.rampWeek(start.minusDays(3), start, 4))
        assertEquals(0, NightCore.rampWeek(start.plusDays(7), start, 4))
        assertEquals(1, NightCore.rampWeek(start.plusDays(8), start, 4))
        // Past the last week it stays on the last one.
        assertEquals(3, NightCore.rampWeek(start.plusDays(200), start, 4))
        assertEquals(0, NightCore.rampWeek(start.plusDays(200), start, 1))
    }

    @Test fun nightStartCrossesNoonTheRightWay() {
        val morning = LocalDate.parse("2026-12-20")
        assertEquals(LocalDateTime.of(2026, 12, 19, 12, 0), RulesCore.startAt(morning, 12 * 60))
        assertEquals(LocalDateTime.of(2026, 12, 20, 11, 59), RulesCore.startAt(morning, 12 * 60 - 1))
        assertEquals(LocalDateTime.of(2026, 12, 20, 0, 0), RulesCore.startAt(morning, 0))
    }

    @Test fun aStartInTheSpringForwardGapMovesLaterNeverEarlier() {
        // 1:30 doesn't exist in London on 29 Mar 2026: the lock starts at 2:30 summer time, not an hour early.
        val zone = ZoneId.of("Europe/London")
        val t = RulesCore.startAt(LocalDate.parse("2026-03-29"), 90).atZone(zone)
        assertEquals(LocalDateTime.of(2026, 3, 29, 2, 30), t.toLocalDateTime())
    }

    @Test fun wakeDeadlineIsThreeMinutesAfterStopOrGivingUp() {
        val alarm = 1_000_000L
        assertEquals(alarm + 60_000 + Night.WAKE_WINDOW_MS, NightCore.wakeDeadline(alarm, alarm + 60_000))
        assertEquals(alarm + Night.RING_MAX_MS + Night.WAKE_WINDOW_MS, NightCore.wakeDeadline(alarm, null))
    }

    @Test fun aStopAfterTheAlarmGaveUpDoesNotStartTheMinutesAgain() {
        val alarm = 1_000_000L
        val min = 60_000L
        // Alarm 6:20, Stop 7:30: still due at 6:33.
        assertEquals(alarm + 13 * min, NightCore.wakeDeadline(alarm, alarm + 70 * min))
        // It really rang 15 minutes late: the 10 minutes count from then.
        assertEquals(alarm + 28 * min, NightCore.wakeDeadline(alarm, null, alarm + 15 * min))
        assertEquals(alarm + 19 * min, NightCore.wakeDeadline(alarm, alarm + 16 * min, alarm + 15 * min))
    }

    @Test fun wokeUpEarlyOnlyOnMorningsWithoutAnAlarmFromFour() {
        val d = LocalDate.parse("2026-12-20")
        fun no(h: Int, m: Int, alarm: Boolean = false, done: Boolean = false, locked: Boolean = true) = NightCore.earlyNo(d.atTime(h, m), alarm, done, locked)
        assertEquals(NightCore.EarlyNo.NOT_MORNING, no(3, 59))
        assertNull(no(4, 0))
        assertNull(no(11, 59))
        assertEquals(NightCore.EarlyNo.NOT_MORNING, no(23, 30))
        assertEquals(NightCore.EarlyNo.ALARM_DAY, no(5, 0, alarm = true))
        assertEquals(NightCore.EarlyNo.DONE, no(5, 0, done = true))
        assertEquals(NightCore.EarlyNo.NOT_LOCKED, no(5, 0, locked = false))
    }

    @Test fun wakeCheckOpensAtFourOrAnEarlierAlarmAndClosesAtNoon() {
        val d = LocalDate.parse("2026-12-20")
        assertFalse(NightCore.wakeCheckOpen(d.atTime(3, 59), 7 * 60))
        assertTrue(NightCore.wakeCheckOpen(d.atTime(4, 0), 7 * 60))
        assertTrue(NightCore.wakeCheckOpen(d.atTime(3, 30), 3 * 60 + 30))
        assertTrue(NightCore.wakeCheckOpen(d.atTime(11, 59), 7 * 60))
        assertFalse(NightCore.wakeCheckOpen(d.atTime(12, 0), 7 * 60))
    }

    private fun earlier(min: Int, from: Long, until: Long, accepted: Boolean = true) =
        ActivePenalty("p$min", "b", PenaltyOption("o", PType.EARLIER_CUTOFF, "Bedtime earlier", minutes = min), 0, from, until, accepted)

    @Test fun earlierBedtimeTakesTheBiggestPenaltyOnAtTheNight() {
        val base = 100 * 60_000L
        assertEquals(0, NightCore.earlierMin(emptyList(), base))
        assertEquals(60, NightCore.earlierMin(listOf(earlier(60, 0, base + 1)), base))
        // Not accepted yet: no effect.
        assertEquals(0, NightCore.earlierMin(listOf(earlier(60, 0, base + 1, accepted = false)), base))
        // Over by the usual start but on at the earlier one: still counts.
        assertEquals(60, NightCore.earlierMin(listOf(earlier(60, 0, base - 30 * 60_000L)), base))
        // The biggest wins, capped at 3 hours.
        assertEquals(180, NightCore.earlierMin(listOf(earlier(30, 0, base + 1), earlier(500, base - 200 * 60_000L, base + 1)), base))
    }

    @Test fun aSecondCallWithinThreeMinutesGoesThrough() {
        assertFalse(NightCore.emergencyCall(0, 1_000))
        assertTrue(NightCore.emergencyCall(1_000, 1_000 + Calls.EMERGENCY_WINDOW_MS))
        assertFalse(NightCore.emergencyCall(1_000, 1_001 + Calls.EMERGENCY_WINDOW_MS))
    }

    @Test fun numbersMatchOnTheirLastTenDigits() {
        assertTrue(Penalties.sameNumber(Penalties.digits("+91 98765 43210"), Penalties.digits("098765 43210")))
        assertFalse(Penalties.sameNumber("12345", "12345"))
        assertFalse(Penalties.sameNumber("9876543210", "9876543211"))
    }

    @Test fun appLimitsReplaceByAppAndStopAtTheCap() {
        val a = AppLimit("com.a.app", "Zeta", 30)
        val b = AppLimit("com.b.app", "alpha", 20)
        assertEquals(listOf(b, a), LimitCore.put(listOf(a), b))
        assertEquals(listOf(a.copy(min = 45)), LimitCore.put(listOf(a), a.copy(min = 45)))
        val full = (1..LimitCore.MAX_LIMITS).map { AppLimit("com.x.a$it", "A$it", 10) }
        assertNull(LimitCore.put(full, AppLimit("com.new.app", "New", 10)))
        assertTrue(LimitCore.put(full, full[0].copy(min = 20)) != null)
        assertTrue(LimitCore.valid(a))
        assertFalse(LimitCore.valid(a.copy(min = LimitCore.MIN - 1)))
        assertFalse(LimitCore.validPkg("not a package"))
        assertFalse(LimitCore.validPkg("single"))
    }

    @Test fun anEarlierBedtimeCountsOnlyForItsOwnNight() {
        val m = LocalDate.parse("2026-12-23")
        val base = 1_000 * 60_000L
        val p = earlier(60, 0, 1).copy(night = "2026-12-23")
        assertEquals(60, NightCore.earlierMin(listOf(p), base, m))
        assertEquals(0, NightCore.earlierMin(listOf(p), base, m.plusDays(1)))
        assertEquals(0, NightCore.earlierMin(listOf(p.copy(endedEarlyAt = 5)), base, m))
        // One from before 0.6.1, started after the earlier start had passed, moves nothing.
        assertEquals(0, NightCore.earlierMin(listOf(earlier(60, base - 30 * 60_000L, base + 1)), base, m))
    }

    @Test fun anEarlierBedtimeTakesTheFirstNightItCanStillMove() {
        val m = LocalDate.parse("2026-12-23")
        val min = 60_000L
        val base = { d: LocalDate -> (d.toEpochDay() - m.toEpochDay()) * 1440 * min + 1000 * min }
        assertEquals(m, NightCore.bedtimeNight(939 * min, m, 60, base))
        assertEquals(m.plusDays(1), NightCore.bedtimeNight(940 * min, m, 60, base))
        // An exam night (null) can't be moved.
        assertEquals(m.plusDays(1), NightCore.bedtimeNight(0, m, 60) { if (it == m) null else base(it) })
    }

    @Test fun aNewStartAlreadyPastKeepsTheOldDueTime() {
        val d = LocalDate.parse("2026-12-22")
        assertTrue(NightCore.keepsDue(d.atTime(22, 20), d.atTime(23, 0), d.atTime(22, 0)))
        assertFalse(NightCore.keepsDue(d.atTime(21, 0), d.atTime(23, 0), d.atTime(22, 0)))
        assertFalse(NightCore.keepsDue(d.atTime(23, 10), d.atTime(23, 0), d.atTime(22, 0)))
    }
}
