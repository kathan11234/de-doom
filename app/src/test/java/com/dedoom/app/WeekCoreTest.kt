package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class WeekCoreTest {
    private val day = 86_400_000L
    private val now = 100 * day

    @Test fun countsTheLastSevenDaysOnly() {
        val ev = listOf(
            Event(now - 1, "WAKE_ON_TIME", ""),
            Event(now - 2, "WOKE_UP", ""), // only a note of when I got up
            Event(now - 2 * day, "STUDY_DONE", ""),
            Event(now - 3 * day, "WORKOUT", ""),
            Event(now - 4 * day, "BREAK", ""),
            Event(now - 5 * day, "EXCUSED", "Sick: Gym"),
            Event(now - 6 * day, "UNLOCK", ""),
            Event(now - 7 * day, "WAKE_ON_TIME", ""), // exactly a week ago: last week
            Event(now + 1, "WAKE_ON_TIME", ""), // later than the summary
            Event(now - day, "QUICK_PASS", ""), // neither a win nor a break
        )
        assertEquals(WeekCore.Week(wins = 3, broken = 1, excused = 1, unlocks = 1), WeekCore.of(ev, now))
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
