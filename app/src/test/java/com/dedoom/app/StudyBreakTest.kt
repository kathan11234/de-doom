package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyBreakTest {
    private val t0 = 1_800_000_000_000L
    private val m = 60_000L

    @Test fun aBreakStopsTheClockAndResumingKeepsWhatIsLeft() {
        val b = StudyBreak.begin(t0 + 20 * m, t0 + 60 * m)!!
        assertEquals(40 * m, b.left)
        assertEquals(t0 + 25 * m, b.until)
        assertEquals(20 * m, b.studied(t0))
        // Resumed long after the break: still 40 minutes to go, still 20 done, 60 planned.
        val now = t0 + 90 * m
        val (start, end) = b.resume(t0, now)
        assertEquals(40 * m, end - now)
        assertEquals(20 * m, now - start)
        assertEquals(60 * m, end - start)
        // A second break counts from there.
        assertEquals(30 * m, StudyBreak.begin(now + 10 * m, end)!!.studied(start))
    }

    @Test fun noBreakFromAFinishedSession() = assertNull(StudyBreak.begin(t0, t0))

    @Test fun leftPausedItEndsWithItsDayButNotDuringTheBreak() {
        assertFalse(StudyBreak.expired(t0, breakOver = true, deadline = t0 + 1))
        assertFalse(StudyBreak.expired(t0, breakOver = false, deadline = t0 - 1))
        assertTrue(StudyBreak.expired(t0, breakOver = true, deadline = t0))
    }

    /** H16: the clock was set back during the pause; the planned length stays. */
    @Test fun resumingAfterTheClockWasSetBackKeepsTheMinutes() {
        val b = StudyBreak.begin(t0 + 20 * m, t0 + 60 * m)!!
        val (start, end) = b.resume(t0, t0 - 30 * m)
        assertEquals(60 * m, end - start)
        assertEquals(20 * m, t0 - 30 * m - start)
    }
}
