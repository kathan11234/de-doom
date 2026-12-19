package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardGapCoreTest {
    private val min = 60_000L

    @Test fun gapStartsAtTheCleanStopElseTheLastBeat() {
        assertEquals(1000L, GuardGapCore.from(stoppedAt = 1000, beat = 500, now = 1000 + 5 * min))
        assertEquals(500L, GuardGapCore.from(stoppedAt = 0, beat = 500, now = 500 + 5 * min))
    }

    @Test fun shortOrMissingGapsAreIgnored() {
        assertNull(GuardGapCore.from(0, 0, 10 * min))
        assertNull(GuardGapCore.from(1000, 0, 1000 + min))
        // A clock set back: the stop looks like it is in the future.
        assertNull(GuardGapCore.from(10 * min, 0, 5 * min))
    }

    @Test fun onlyAGapWithRealUseIsLogged() {
        assertTrue(GuardGapCore.worthLogging(cleanStop = false, usedSec = 600))
        assertFalse(GuardGapCore.worthLogging(cleanStop = true, usedSec = 20))
        // Without Usage access only a clean stop counts.
        assertTrue(GuardGapCore.worthLogging(cleanStop = true, usedSec = null))
        assertFalse(GuardGapCore.worthLogging(cleanStop = false, usedSec = null))
    }

    @Test fun textRoundsAppTimeUp() {
        assertEquals(
            "Lock guard wasn't running from 23:10 to 23:40 while the phone was used (2 min of app time)",
            GuardGapCore.text("23:10", "23:40", 61),
        )
    }
}
