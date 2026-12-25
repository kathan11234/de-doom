package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class WeekCoreTest {
    private val now = 100 * 86_400_000L
    private val sun = LocalDate.of(2026, 12, 20)
    private fun day(back: Long, wake: String = "", college: String = "", workout: String = "nothing yet", study: String = "") =
        DayResult(sun.minusDays(back).toString(), wake, college, workout, study)
    private fun broken(back: Long, s: BStatus) = Break("$back$s", sun.minusDays(back).toString(), Rule.WORKOUT, 1, status = s)
    private fun week(days: List<DayResult> = emptyList(), breaks: List<Break> = emptyList(), events: List<Event> = emptyList()) = WeekCore.of(days, breaks, events, sun, now)

    @Test fun oneWinPerRoutineAndDay() {
        assertEquals("five wake checks on time", 5, week((0L..4L).map { day(it, wake = "on time") }).wins)
        assertEquals("three workouts stopped at once", 0, week(listOf(day(0)), events = List(3) { Event(now - it, "WORKOUT", "0 push-ups") }).wins)
        assertEquals("late, unverified or an empty plan is no win", 0, week(listOf(day(0, "late", "late", "done · nothing yet", "30 min"), day(1, "missed", "unverified"))).wins)
        assertEquals("all four", 4, week(listOf(day(6, "on time", "arrived", "done · 20 push-ups", "60 min ✓"))).wins)
        assertEquals("last week's", 0, week(listOf(day(7, "on time"))).wins)
    }

    @Test fun onlyRulesThatStillStand() =
        assertEquals(2, week(breaks = listOf(broken(0, BStatus.OPEN), broken(1, BStatus.CANCELLED), broken(2, BStatus.SKIPPED), broken(3, BStatus.PENALIZED), broken(7, BStatus.OPEN))).broken)

    @Test fun excusesAndUnlocksOfTheLastSevenDays() {
        val d = 86_400_000L
        val w = week(events = listOf(Event(now, "EXCUSED", ""), Event(now - 6 * d, "UNLOCK", ""), Event(now - 7 * d, "UNLOCK", ""), Event(now + 1, "EXCUSED", "")))
        assertEquals(WeekCore.Week(0, 0, 1, 1), w)
    }

    @Test fun oldPartnerDataSaysNothing() {
        assertTrue(WeekCore.current(now - 3600_000L, now))
        assertFalse(WeekCore.current(now - 86_400_001L, now))
        assertFalse("nothing arrived", WeekCore.current(0, now))
    }

    @Test fun lineNamesOnlyWhatHappened() {
        assertEquals("0 wins · no rules broken", WeekCore.line(WeekCore.Week(0, 0, 0, 0)))
        assertEquals("1 win · 2 rules broken · 1 excuse · 3 emergency unlocks", WeekCore.line(WeekCore.Week(1, 2, 1, 3)))
    }

    @Test fun dueOnceOnSundayEvening() {
        val sunEvening = LocalDateTime.of(2026, 12, 20, 19, 5) // a Sunday
        assertTrue(WeekCore.due(sunEvening, ""))
        assertFalse(WeekCore.due(sunEvening, WeekCore.key(sunEvening)))
        assertFalse(WeekCore.due(sunEvening.withHour(18), ""))
        assertFalse(WeekCore.due(sunEvening.minusDays(1), ""))
        // Next Sunday is a new week.
        assertTrue(WeekCore.due(sunEvening.plusDays(7), WeekCore.key(sunEvening)))
    }
}
