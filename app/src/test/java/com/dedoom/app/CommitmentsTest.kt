package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommitmentsTest {
    private val min = 60_000L
    private val due = 1_000_000_000L

    // ---------------- Home's Later ----------------

    private fun later(rest: List<Plan.Item>, more: List<Plan.Item> = emptyList(), acts: Set<String> = emptySet()) =
        Plan.later(rest, more, due + 1000 * min, { it.id in acts }) { it }.map { it.id }

    @Test fun laterIsTodaysRestAndTomorrowByTime() = assertEquals(
        listOf("study", "cutoff", "workout_next"),
        later(listOf(Plan.Item("cutoff", due + 5 * min, Plan.State.UPCOMING), Plan.Item("study", due, Plan.State.DUE)), listOf(Plan.Item("workout_next", due + 900 * min, Plan.State.UPCOMING))),
    )

    @Test fun laterLeavesOutWhatIsOverUnlessItCanStillBeDone() {
        val over = listOf(Plan.Item("workout", due, Plan.State.DONE), Plan.Item("wake", due, Plan.State.MISSED), Plan.Item("study", due, Plan.State.EXCUSED))
        assertEquals(emptyList<String>(), later(over))
        assertEquals(listOf("wake"), later(over, acts = setOf("wake")))
    }

    @Test fun laterEndsWithTomorrowAndNamesNothingTwice() {
        assertEquals(emptyList<String>(), later(listOf(Plan.Item("wake_next", due + 1000 * min, Plan.State.UPCOMING))))
        assertEquals(listOf("leave"), later(listOf(Plan.Item("leave", due, Plan.State.UPCOMING)), listOf(Plan.Item("leave", due + min, Plan.State.UPCOMING))))
    }

    @Test fun laterPutsWhatRunsNowFirst() = assertEquals(
        listOf("study", "cutoff"),
        later(listOf(Plan.Item("cutoff", due, Plan.State.UPCOMING), Plan.Item("study", due + 9 * min, Plan.State.RUNNING))),
    )

    // ---------------- arrival ----------------

    @Test fun arrivalBeforeDue() = assertEquals(Plan.Arrival.BEFORE, Plan.arrival(due, 0, due - 1))

    @Test fun arrivalWindowOpensAtDueForTenMinutes() {
        assertEquals(Plan.Arrival.WINDOW, Plan.arrival(due, 0, due))
        assertEquals(Plan.Arrival.WINDOW, Plan.arrival(due, 0, due + 10 * min - 1))
    }

    @Test fun noCheckInAfterWindowIsUnverifiedNotMissed() =
        assertEquals(Plan.Arrival.UNVERIFIED, Plan.arrival(due, 0, due + 10 * min))

    @Test fun checkInInsideWindowIsOnTime() {
        assertEquals(Plan.Arrival.ON_TIME, Plan.arrival(due, due - 5 * min, due + 60 * min))
        assertEquals(Plan.Arrival.ON_TIME, Plan.arrival(due, due + 10 * min, due + 60 * min))
    }

    @Test fun checkInAfterWindowIsLate() =
        assertEquals(Plan.Arrival.LATE, Plan.arrival(due, due + 10 * min + 1, due + 60 * min))

    // ---------------- peeks ----------------

    @Test fun firstPeekIsAvailable() {
        val s = Plan.peek(0, due)
        assertTrue(s.available)
        assertFalse(s.running)
    }

    @Test fun peekRunsFiveMinutes() {
        val s = Plan.peek(due, due + 4 * min)
        assertTrue(s.running)
        assertFalse(s.available)
        assertEquals(due + 5 * min, s.untilMs)
    }

    @Test fun nextPeekTwentyMinutesAfterTheLastStart() {
        val cooling = Plan.peek(due, due + 5 * min)
        assertFalse(cooling.running)
        assertFalse(cooling.available)
        assertEquals(due + 20 * min, cooling.nextMs)
        assertTrue(Plan.peek(due, due + 20 * min).available)
    }

    @Test fun peekStartInTheFutureDoesNotLockPeeksOut() {
        // A clock moved backwards must not leave peeks blocked for a long time.
        assertTrue(Plan.peek(due + 60 * min, due).available)
    }

    // ---------------- limits ----------------

    @Test fun limitLeftCountsApprovedExtra() {
        assertEquals(15 * 60, Plan.limitLeftSec(15, 0, 0))
        assertEquals(0, Plan.limitLeftSec(15, 0, 15 * 60))
        assertEquals(10 * 60, Plan.limitLeftSec(15, 10, 15 * 60))
        assertEquals(0, Plan.limitLeftSec(15, 0, 99 * 60))
    }

    // ---------------- order ----------------

    private fun item(id: String, dueMin: Long, s: Plan.State) = Plan.Item(id, due + dueMin * min, s)

    @Test fun soonestOpenCommitmentLeads() {
        val (lead, rest) = Plan.order(
            listOf(item("cutoff", 300, Plan.State.UPCOMING), item("workout", 290, Plan.State.DUE), item("wake", 700, Plan.State.UPCOMING)),
        ) { it }
        assertEquals("workout", lead?.id)
        assertEquals(listOf("cutoff", "wake"), rest.map { it.id })
    }

    @Test fun openCheckInLeadsOverSoonerItems() {
        val (lead, _) = Plan.order(listOf(item("leave", -5, Plan.State.UPCOMING), item("college", 0, Plan.State.CHECK_IN))) { it }
        assertEquals("college", lead?.id)
    }

    @Test fun settledItemsGoLastMostRecentFirst() {
        val (lead, rest) = Plan.order(
            listOf(
                item("wake", -120, Plan.State.DONE),
                item("college", -30, Plan.State.UNVERIFIED),
                item("workout", 300, Plan.State.DUE),
            ),
        ) { it }
        assertEquals("workout", lead?.id)
        assertEquals(listOf("college", "wake"), rest.map { it.id })
    }

    @Test fun nothingOpenMeansNoLead() {
        val (lead, rest) = Plan.order(listOf(item("wake", -1, Plan.State.DONE))) { it }
        assertNull(lead)
        assertEquals(1, rest.size)
    }

    @Test fun unverifiedIsSettledButNotMissed() {
        assertTrue(Plan.State.UNVERIFIED.settled)
        assertTrue(Plan.State.UNVERIFIED != Plan.State.MISSED)
    }

    @Test fun inTextRoundsUp() {
        assertEquals("1 min", Plan.inText(1))
        assertEquals("1 h", Plan.inText(60 * min))
        assertEquals("2 h 5 min", Plan.inText(125 * min))
        assertEquals("0 min", Plan.inText(-5))
    }

    @Test fun aSavedVerdictWinsOverAChangedStartTime() {
        assertEquals(Plan.Arrival.ON_TIME, Plan.arrival(due - 60 * 60_000L, due - 5, due, onTime = true))
        assertEquals(Plan.Arrival.LATE, Plan.arrival(due + 60 * 60_000L, due - 5, due, onTime = false))
    }

    /** H15: a planned routine keeps its place during its own time. */
    @Test fun aPlannedRoutineIsNowFromStartToEnd() {
        val start = due
        val end = due + 60 * min
        assertEquals(Plan.Slot.BEFORE, Plan.slot(start, end, start - 10 * min))
        assertEquals(Plan.Slot.NOW, Plan.slot(start, end, start))
        assertEquals(Plan.Slot.NOW, Plan.slot(start, end, start + 10 * min))
        assertEquals(Plan.Slot.AFTER, Plan.slot(start, end, end))
        assertEquals("no end: an hour", Plan.Slot.NOW, Plan.slot(start, null, start + 59 * min))
        assertEquals(Plan.Slot.AFTER, Plan.slot(start, null, start + 60 * min))
    }

    @Test fun aLineNeverBreaksInsideATime() {
        assertEquals("Due 11:00\u00A0pm · in 10\u00A0h\u00A018\u00A0min", Plan.unbroken("Due 11:00 pm · in 10 h 18 min"))
        assertEquals("Today: 20 push-ups", Plan.unbroken("Today: 20 push-ups"))
    }
}
