package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.time.LocalDate

class WakeDaysTest {
    private val thu = LocalDate.parse("2026-12-24")
    private val none = UserAlarmCore.Wake(6 * 60 + 20, emptySet())
    private val week = UserAlarmCore.Wake(6 * 60 + 20, setOf(1, 2, 3, 4, 5, 6))

    @Test fun daysPickedAfterTheAlarmTimeStartTomorrow() {
        val kept = WakeDays.after(thu.atTime(10, 0), emptyList(), none, week)
        assertEquals(DayWake(thu, none.min, false), WakeDays.find(kept, thu))
        // Yesterday had no alarm either, and gets none now.
        assertEquals(false, WakeDays.find(kept, thu.minusDays(1))!!.alarmDay)
        assertNull(WakeDays.find(kept, thu.plusDays(1)))
    }

    @Test fun anAlarmStillAheadChangesThisMorning() {
        // Set in bed at 12:35 am for 6:00 am: this morning uses 6:00.
        assertNull(WakeDays.find(WakeDays.after(thu.atTime(0, 35), emptyList(), week, week.copy(min = 360)), thu))
    }

    @Test fun aMorningWhoseAlarmRangKeepsIt() {
        // Rang at 6:20, moved to 7:00 at 6:25; days removed in the evening.
        assertEquals(DayWake(thu, 380, true), WakeDays.find(WakeDays.after(thu.atTime(6, 25), emptyList(), week, week.copy(min = 420)), thu))
        assertEquals(DayWake(thu, 380, true), WakeDays.find(WakeDays.after(thu.atTime(18, 0), emptyList(), week, none), thu))
    }

    @Test fun aSecondEditGoesByWhatTheDayHad() {
        val eight = week.copy(min = 480)
        // 8:00, at 7:30 moved to 7:00 (passed: today stays at 8:00), at 7:40 to 7:50 (still ahead: today follows).
        val one = WakeDays.after(thu.atTime(7, 30), emptyList(), eight, week.copy(min = 420))
        assertEquals(480, WakeDays.find(one, thu)!!.min)
        assertNull(WakeDays.find(WakeDays.after(thu.atTime(7, 40), one, week.copy(min = 420), week.copy(min = 470)), thu))
        // Days already over stay as first kept, for two weeks.
        val next = WakeDays.after(thu.plusDays(1).atTime(9, 0), one, week.copy(min = 420), none)
        assertEquals(480, WakeDays.find(next, thu)!!.min)
        assertEquals(WakeDays.KEEP + 1, next.size)
    }

    @Test fun storedAndReadBack() {
        val l = listOf(DayWake(thu, 380, true), DayWake(thu.plusDays(1), 0, false))
        assertEquals(l, WakeDays.decode(WakeDays.encode(l)))
        assertEquals(emptyList<DayWake>(), WakeDays.decode(null))
        assertEquals(emptyList<DayWake>(), WakeDays.decode("x;1,2"))
    }
}

class WakeRunTest {
    private val day = LocalDate.parse("2026-12-24")

    @Test fun reopenedTheSameMorningGoesOn() {
        val r = WakeRun(day, test = false, open = true)
        repeat(40) { r.step() }
        assertSame(r, WakeRun.of(r, day, false, true))
        assertEquals(40, r.steps)
        // Not the next morning, and not mixed with a test.
        assertNotSame(r, WakeRun.of(r, day.plusDays(1), false, true))
        assertNotSame(r, WakeRun.of(r, day, true, true))
    }

    @Test fun stepsBeforeFourNeverCountForTheMorning() {
        val r = WakeRun(day, test = false, open = false)
        repeat(59) { r.step() }
        assertSame(r, WakeRun.of(r, day, false, false))
        assertEquals(0, WakeRun.of(r, day, false, true).steps)
    }

    @Test fun theCounterLeavesOutStepsWhileTheScreenWasClosed() {
        val r = WakeRun(day, test = false, open = true)
        r.counter(1000f)
        r.counter(1020f)
        r.pause()
        r.counter(1500f)
        assertEquals(20, r.steps)
        r.counter(1505f)
        assertEquals(25, r.steps)
    }
}
