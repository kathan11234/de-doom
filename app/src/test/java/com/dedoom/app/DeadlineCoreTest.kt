package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeadlineCoreTest {
    private val min = 60_000L

    @Test fun clockSetBackDoesNotStretchATimer() {
        // Set at elapsed 1000 for 10 min; 11 min later the clock was set back an hour.
        assertFalse(DeadlineCore.active(wallUntil = 100 * min, wallNow = 100 * min - 49 * min, elUntil = 1000 + 10 * min, elSet = 1000, elNow = 1000 + 11 * min, bootThen = 3, bootNow = 3))
    }

    @Test fun clockSetForwardDoesNotCutATimerShort() {
        assertTrue(DeadlineCore.active(wallUntil = 100 * min, wallNow = 200 * min, elUntil = 1000 + 10 * min, elSet = 1000, elNow = 1000 + 5 * min, bootThen = 3, bootNow = 3))
    }

    @Test fun afterARestartTheClockDecides() {
        assertTrue(DeadlineCore.active(100 * min, 95 * min, elUntil = 50 * min, elSet = 40 * min, elNow = 2 * min, bootThen = 3, bootNow = 4))
        assertFalse(DeadlineCore.active(100 * min, 101 * min, elUntil = 50 * min, elSet = 40 * min, elNow = 2 * min, bootThen = 3, bootNow = 4))
        // No boot count: a smaller time since start means a restart.
        assertTrue(DeadlineCore.active(100 * min, 95 * min, elUntil = 50 * min, elSet = 40 * min, elNow = 2 * min, bootThen = -1, bootNow = -1))
    }

    @Test fun clearedOrOldTimers() {
        assertFalse(DeadlineCore.active(0, 0, elUntil = 99 * min, elSet = 0, elNow = 1, bootThen = 1, bootNow = 1))
        // Set before this version: only the clock time is known.
        assertTrue(DeadlineCore.active(10 * min, 5 * min, 0, 0, 1, -1, 1))
    }

    @Test fun clockJumpText() {
        assertNull(ClockWatchCore.text(90_000))
        assertEquals("Phone clock set back by 2 min by hand", ClockWatchCore.text(-2 * min))
        assertEquals("Phone clock set forward by 1 h by hand", ClockWatchCore.text(60 * min))
        assertEquals("Phone clock set back by 2 h 5 min by hand", ClockWatchCore.text(-(125 * min)))
    }

    @Test fun theClockIsAheadUntilItIsSetBackBeforeThatMoment() {
        val h = 3600_000L
        assertEquals(100 * h, ClockWatchCore.ahead(0, 100 * h, 72 * h, auto = false))
        // The network's own correction is no wrong date.
        assertEquals(0, ClockWatchCore.ahead(0, 100 * h, 72 * h, auto = true))
        assertEquals(100 * h, ClockWatchCore.ahead(100 * h, 101 * h, 0, auto = false))
        assertEquals(0, ClockWatchCore.ahead(100 * h, 29 * h, -72 * h, auto = true))
    }

    /** H16: study minutes come from what is left, which a clock change doesn't touch. */
    @Test fun whatIsLeftIgnoresTheClockUntilARestart() {
        assertEquals(59 * min, DeadlineCore.left(100 * min, wallNow = 101 * min, elUntil = 70 * min, elSet = 10 * min, elNow = 11 * min, bootThen = 3, bootNow = 3))
        assertEquals(-min, DeadlineCore.left(100 * min, wallNow = 101 * min, elUntil = 70 * min, elSet = 10 * min, elNow = min, bootThen = 3, bootNow = 4))
    }
}
