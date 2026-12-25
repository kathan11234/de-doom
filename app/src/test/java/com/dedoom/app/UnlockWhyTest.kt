package com.dedoom.app

import com.dedoom.app.UnlockWhy.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnlockWhyTest {
    private fun of(sos: Long = 0, extra: Long = 0, unlock: Long = 0) = UnlockWhy.of(sos, extra, unlock).map { it.reason to it.until }

    @Test fun eachUnlockNamesItsReasonAndEnd() {
        assertTrue(of().isEmpty())
        assertEquals(listOf(Reason.EMERGENCY to 10L), of(sos = 10))
        assertEquals(listOf(Reason.BONUS to 20L), of(unlock = 20))
        // Partner time is kept under both ends: it is not a bonus hour.
        assertEquals(listOf(Reason.EXTRA to 30L), of(extra = 30, unlock = 30))
    }

    @Test fun severalAtOnceAreAllListed() {
        assertEquals(listOf(Reason.EMERGENCY to 10L, Reason.EXTRA to 30L, Reason.BONUS to 60L), of(10, 30, 60))
    }

    @Test fun oneFromThePartnerIsNotAnEmergencyToReview() {
        val w = UnlockWhy.of(10, 0, 0, given = true).single()
        assertEquals(Reason.GIVEN, w.reason)
        assertTrue(w.reason.detail.endsWith("No review."))
    }
}
