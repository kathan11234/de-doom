package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class TimerDeckTest {
    private val t0 = 1_800_000_000_000L
    private val min = 60_000L
    private fun timer(id: String, endsAt: Long = t0 + 30 * min, paused: Boolean = false, live: Boolean = true) =
        LiveNow.Island(id, id, Glyph.CLOCK, LiveNow.Go.PROTECT, endsAt = endsAt, id = id, paused = paused, still = if (paused) 5 * min else 0, live = live)
    private val a = timer("a"); private val b = timer("b"); private val c = timer("c")

    private fun deck(vararg l: LiveNow.Island) = TimerDeck().apply { update(l.toList(), t0) }
    private fun TimerDeck.swipe(by: Float, speed: Float = 0f) { grab(); repeat(10) { drag(by / 10) }; release(speed) }
    private fun TimerDeck.run(now: Long = t0) { var n = 0; while (offset != 0f && n++ < 200) settle(if (abs(offset) < .01f) 0f else offset * .8f, now) }

    @Test fun theMostUrgentShowsFirstAndSwipesGoRound() {
        val d = deck(a, b, c)
        assertEquals("a", d.current!!.id)
        assertEquals(2, d.others)
        d.swipe(-.5f); d.run(); assertEquals("b", d.current!!.id)
        d.swipe(-.5f); d.run(); assertEquals("c", d.current!!.id)
        d.swipe(-.5f); d.run(); assertEquals("a", d.current!!.id)
        d.swipe(.5f); d.run(); assertEquals("c", d.current!!.id)
        assertNull(d.side)
    }

    @Test fun aShortPullGoesBackAndAFlickGoesOn() {
        val d = deck(a, b)
        d.swipe(-.2f); assertEquals("a", d.current!!.id); d.run()
        d.swipe(-.1f, -6f); assertEquals("b", d.current!!.id); d.run()
        // Far enough, but thrown back: it stays.
        d.swipe(-.5f, 6f); assertEquals("b", d.current!!.id); d.run()
    }

    @Test fun oneTimerGivesALittleAndStays() {
        val d = deck(a)
        d.swipe(-3f, -9f)
        assertTrue(abs(d.offset) < .2f)
        assertNull(d.side)
        d.run()
        assertEquals("a", d.current!!.id)
        assertFalse("nothing to pull with nothing running", TimerDeck().grab())
        assertFalse("something hours away isn't a timer", deck(timer("later", live = false)).grab())
    }

    /** Where each card is on screen, in card widths. */
    private fun TimerDeck.places() = buildMap {
        side?.let { put(it.id, if (offset < 0) offset + 1 else offset - 1) }
        current?.let { put(it.id, offset) }
    }

    @Test fun noCardEverJumpsHoweverTheFingerMoves() {
        val r = Random(7)
        val d = deck(a, b, c)
        var was = d.places()
        fun check(step: Float) {
            val now = d.places()
            for ((id, x) in now) was[id]?.let { assertTrue("$id jumped from $it to $x", abs(it - x) <= step + 1e-3f || abs(abs(it - x) - 0f) > 1.9f) }
            assertTrue(abs(d.offset) <= 1f)
            was = now
        }
        repeat(4000) {
            when (r.nextInt(12)) {
                0 -> { d.grab(); check(0f) }
                1 -> { d.release(r.nextFloat() * 10 - 5); check(0f) }
                else -> if (d.held) { val v = r.nextFloat() * .5f - .25f; d.drag(v); check(abs(v)) } else {
                    val to = d.offset * .7f
                    val by = abs(d.offset - to)
                    d.settle(if (abs(to) < .01f) 0f else to, t0); check(by + .011f)
                }
            }
        }
    }

    @Test fun aFinishedTimerShowsDoneForTwoSecondsThenTheNextComes() {
        val end = t0 + 10_000
        val d = deck(timer("a", end), b, c)
        d.update(listOf(b, c), end + 20)
        assertTrue(d.done)
        assertEquals("a", d.current!!.id)
        d.update(listOf(b, c), end + 1_500)
        assertTrue("still there", d.done && d.offset == 0f)
        d.update(listOf(b, c), end + 2_050)
        assertFalse(d.done)
        assertEquals("b", d.current!!.id)
        assertEquals("a", d.side!!.id)
        assertTrue(d.sideDone)
        assertEquals("comes in from the side, not at once", 1f, d.offset, 0f)
        d.run(end + 2_400)
        assertNull(d.side)
        assertEquals(1, d.others)
    }

    @Test fun theLastOneFinishedLeavesWhatComesNext() {
        val end = t0 + 1000
        val later = timer("later", live = false)
        val d = deck(timer("a", end), later)
        d.update(listOf(later), end)
        assertTrue(d.done)
        d.update(listOf(later), end + 2_001)
        assertEquals("later", d.current!!.id)
        d.update(emptyList(), end + 3_000)
        assertNull(d.current)
    }

    @Test fun aPickedTimerFinishesToTheOneAfterIt() {
        val end = t0 + 1000
        val d = deck(a, timer("b", end), c)
        d.swipe(-.6f); d.run()
        d.update(listOf(a, c), end)
        assertTrue(d.done)
        d.update(listOf(a, c), end + 2_001)
        assertEquals("c", d.current!!.id)
        d.run(end + 2_500)
        d.update(listOf(a, c), end + 3_000)
        assertEquals("it stays there", "c", d.current!!.id)
    }

    @Test fun stoppedOrLongOverIsNotCelebrated() {
        val d = deck(a, b)
        d.update(listOf(b), t0 + min) // stopped by hand
        assertFalse(d.done)
        assertEquals("b", d.current!!.id)
        val e = deck(timer("a", t0 + 1000), b)
        e.update(listOf(b), t0 + 20 * min) // de-doom was in the background
        assertFalse(e.done)
    }

    @Test fun anExtendedTimerIsNotDone() {
        val d = deck(timer("a", t0 + 1000))
        d.update(listOf(timer("a", t0 + 120_000)), t0 + 1000)
        assertFalse(d.done)
        assertEquals(t0 + 120_000, d.current!!.endsAt)
    }

    @Test fun aStudyBreakThatEndsWaitsPaused() {
        val rest = timer("study", t0 + 1000)
        val d = deck(rest)
        val wait = timer("study", 0, paused = true)
        d.update(listOf(wait), t0 + 1000)
        assertTrue(d.done)
        d.update(listOf(wait), t0 + 3_100)
        assertFalse(d.done)
        assertTrue(d.current!!.paused)
        assertEquals("study", d.current!!.id)
        // With another one running, that one comes next, and Study waits beside it.
        val f = deck(rest, b)
        f.update(listOf(b, wait), t0 + 1000)
        assertTrue(f.done)
        f.update(listOf(b, wait), t0 + 3_100)
        f.run(t0 + 3_100)
        assertFalse(f.done)
        assertEquals("b", f.current!!.id)
        assertEquals(1, f.others)
        // Resumed by hand mid-break: no "done".
        val e = deck(rest.copy(endsAt = t0 + 5 * min))
        e.update(listOf(timer("study", t0 + 9 * min)), t0 + min)
        assertFalse(e.done)
    }

    @Test fun startsAndEndsMidSwipeWaitForTheCardsToRest() {
        val end = t0 + 1000
        val d = deck(timer("a", end), b)
        d.grab(); d.drag(-.3f)
        d.update(listOf(timer("new"), b), end + 10) // a ended, another began
        assertEquals("a", d.current!!.id)
        assertEquals("b", d.side!!.id)
        assertEquals(-.3f, d.offset, 1e-4f)
        d.release(0f)
        d.run(end + 200)
        assertTrue("it says so once at rest", d.done && d.current!!.id == "a")
        // The neighbour ended instead: it can't be gone to.
        val e = deck(a, b)
        e.grab(); e.drag(-.6f)
        e.update(listOf(a, c), t0 + min)
        e.release(-9f)
        assertEquals("a", e.current!!.id)
        e.run(t0 + min)
        assertEquals(1, e.others)
        e.swipe(-.6f); assertEquals("c", e.current!!.id)
    }

    @Test fun grabbedWhileMovingItGoesOnFromThere() {
        val d = deck(a, b)
        d.swipe(-.6f) // b on its way in
        val at = d.offset
        assertTrue(at > 0f && at < 1f)
        d.grab(); d.settle(.1f, t0)
        assertEquals("the finger has it", at, d.offset, 0f)
        d.drag(.3f); d.release(0f) // turned around
        assertEquals("a", d.current!!.id)
    }

    @Test fun somethingMoreUrgentComesInUnlessOneWasPicked() {
        val d = deck(b)
        d.update(listOf(a, b), t0)
        assertEquals("a", d.current!!.id)
        d.run()
        d.swipe(-.6f); d.run()
        d.update(listOf(c, a, b), t0)
        assertEquals("b", d.current!!.id)
    }

    @Test fun aHoldFillsOnlyAfterATapWouldBeOver() {
        assertEquals(0f, HoldPress.part(150), 0f)
        assertEquals(1f, HoldPress.part(HoldPress.MS), 0f)
    }
}
