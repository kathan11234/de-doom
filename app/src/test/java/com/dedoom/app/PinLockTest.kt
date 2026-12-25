package com.dedoom.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the PIN is asked for. Times count from the phone's start, not the clock on the wall. */
class PinLockTest {
    private fun ask(open: Boolean = true, stopped: Long, now: Long, pin: Boolean = true) = PinLock.ask(pin, open, stopped, now)

    @Test fun asksOnAFreshStartAndAfterMoreThanHalfAMinuteAway() {
        assertTrue(ask(open = false, stopped = 0, now = 5_000))
        assertFalse(ask(stopped = 100_000, now = 130_000))
        assertTrue(ask(stopped = 100_000, now = 130_001))
        assertTrue(ask(open = false, stopped = 100_000, now = 101_000)) // was already asking
    }

    @Test fun turningThePhoneDoesNotAskAgain() {
        assertFalse(ask(stopped = 100_000, now = 100_300))
        assertFalse(ask(stopped = 0, now = 100_300))
    }

    @Test fun aRestartedPhoneAsks() = assertTrue(ask(stopped = 900_000, now = 20_000))

    @Test fun neverWithoutAPin() = assertFalse(ask(open = false, stopped = 1, now = 900_000, pin = false))
}
