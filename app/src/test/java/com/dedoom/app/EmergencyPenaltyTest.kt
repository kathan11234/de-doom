package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergencyPenaltyTest {
    private val agreed = listOf("a", "b", "c")

    @Test fun denialBreaksAreRecognisedByTheirId() {
        assertTrue(EmergencyPenalty.isDenial("UNLOCK_r1"))
        assertFalse(EmergencyPenalty.isDenial("F_r1"))
        assertFalse(EmergencyPenalty.isDenial("2026-12-09_WAKE"))
    }

    @Test fun newDenialAllowsOne() = assertEquals(1, EmergencyPenalty.limit("UNLOCK_r1", EmergencyPenalty.MAX))

    @Test fun olderDenialStoredWithThreeAllowsOne() = assertEquals(1, EmergencyPenalty.limit("UNLOCK_r1", 3))

    @Test fun otherBreaksKeepTheirNumber() {
        assertEquals(2, EmergencyPenalty.limit("F_x", 2))
        assertEquals(3, EmergencyPenalty.limit("F_x", 3))
    }

    @Test fun denialTakesOnlyTheFirstPick() =
        assertEquals(listOf("b"), EmergencyPenalty.allowed("UNLOCK_r1", 3, listOf("b", "a", "c"), agreed))

    @Test fun denialRepeatCountsOnce() =
        assertEquals(listOf("a"), EmergencyPenalty.allowed("UNLOCK_r1", 1, listOf("a", "a", "a"), agreed))

    @Test fun denialSkipsIdsNotOnTheAgreedList() =
        assertEquals(listOf("c"), EmergencyPenalty.allowed("UNLOCK_r1", 1, listOf("zz", "c", "a"), agreed))

    @Test fun emptyAgreedListGivesNothing() =
        assertEquals(emptyList<String>(), EmergencyPenalty.allowed("UNLOCK_r1", 1, listOf("a"), emptyList()))

    @Test fun emptyPickGivesNothing() =
        assertEquals(emptyList<String>(), EmergencyPenalty.allowed("UNLOCK_r1", 1, emptyList(), agreed))

    @Test fun otherBreaksUnchanged() {
        // Same as before: ids on the list, in order, up to the break's own number (repeats not touched).
        assertEquals(listOf("a", "b", "c"), EmergencyPenalty.allowed("F_x", 3, listOf("a", "zz", "b", "c"), agreed))
        assertEquals(listOf("a", "a"), EmergencyPenalty.allowed("F_x", 2, listOf("a", "a", "b"), agreed))
    }
}
