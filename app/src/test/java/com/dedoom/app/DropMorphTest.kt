package com.dedoom.app

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class DropMorphTest {
    private val from = Rect(300f, 180f, 386f, 266f)
    private val to = Rect(16f, 150f, 396f, 420f)
    private fun at(t: Float, bolt: Boolean = true) = DropMorph(from, to, t, bolt)
    private fun near(a: Rect, b: Rect, d: Float = .01f) { assertEquals(a.left, b.left, d); assertEquals(a.top, b.top, d); assertEquals(a.right, b.right, d); assertEquals(a.bottom, b.bottom, d) }

    @Test fun startsAsTheDropAndEndsAsTheCard() = listOf(true, false).forEach { b ->
        near(from, at(0f, b).skin); near(to, at(1f, b).skin)
        val a = Rect(310f, 183f, 378f, 263f); val s = Rect(350f, 165f, 382f, 204f)
        near(a, at(0f, b).symbol(a, s)); near(s, at(1f, b).symbol(a, s))
        assertEquals(0f, at(0f, b).turn, .01f); assertEquals(0f, at(1f, b).turn, .01f)
        assertEquals(0f, at(0f, b).body, 0f); assertEquals(1f, at(1f, b).body, 0f)
        at(0f, b).corners.forEach { assertEquals(43f, it, .01f) }; at(1f, b).corners.forEach { assertEquals(29f, it, .01f) }
    }

    @Test fun spreadsSidewaysFirstAndNeverJumps() {
        val h = at(.3f).skin
        assertTrue((h.width - 86) / (to.width - 86) > (h.height - 86) / (to.height - 86))
        var last = at(0f).skin
        for (i in 1..200) at(i / 200f).skin.let { assertTrue("$i", kotlin.math.abs(it.left - last.left) < 8 && kotlin.math.abs(it.width - last.width) < 9 && kotlin.math.abs(it.top - last.top) < 8 && kotlin.math.abs(it.height - last.height) < 9); last = it }
    }

    @Test fun theSymbolTakesACurve() {
        val a = Rect(310f, 183f, 378f, 263f); val s = Rect(350f, 165f, 382f, 204f)
        val mid = at(.5f).symbol(a, s).center
        assertTrue(mid.y < (a.center.y + s.center.y) / 2 - 5)
    }

    @Test fun theVeilAndThePageFollow() {
        assertEquals(0f, at(0f).veil, 0f); assertEquals(1f, at(1f).veil, 0f)
        assertEquals(1f, at(0f).pageScale, 0f); assertEquals(.971f, at(1f).pageScale, .001f)
        for (i in 0..4) { assertEquals(0f, at(.3f).part(i), 0f); assertEquals(1f, at(1f).part(i), 0f) }
        assertTrue(at(.6f).part(0) > at(.6f).part(2))
    }

    @Test fun halfwayTakesItsShareOfTheTime() {
        assertEquals(360, DropMorph.ms(true, 0f)); assertEquals(260, DropMorph.ms(false, 1f))
        assertEquals(130, DropMorph.ms(false, .5f)); assertEquals(52, DropMorph.ms(false, .05f))
        assertEquals(0f, DropMorph.pace(0f), 0f); assertEquals(.5f, DropMorph.pace(.5f), .001f); assertEquals(1f, DropMorph.pace(1f), 0f)
    }

    @Test fun theCardStaysOnScreen() {
        val box = Rect(16f, 90f, 396f, 400f)
        assertEquals(245f - 100 + 18, DropMorph.top(box, 200f, 40f, 780f), .01f)
        assertEquals(40f, DropMorph.top(box, 740f, 40f, 780f), .01f)
        assertEquals(780f - 200, DropMorph.top(box.translate(0f, 600f), 200f, 40f, 780f), .01f)
        assertEquals(40f, DropMorph.top(box, 900f, 40f, 780f), .01f)
    }

    /** A pill's time rides like a symbol, turns less and keeps its shape. */
    @Test fun aTimeRidesToo() {
        val pill = Rect(200f, 100f, 288f, 144f); val a = Rect(212f, 118f, 276f, 138f); val s = Rect(320f, 165f, 396f, 189f)
        for (right in listOf(true, false)) {
            fun m(t: Float) = DropMorph(pill, to, t, right, time = true)
            near(pill, m(0f).skin); near(to, m(1f).skin); near(a, m(0f).symbol(a, s)); near(s, m(1f).symbol(a, s))
            assertTrue(kotlin.math.abs(m(.5f).turn) in 1f..3.1f)
        }
        assertTrue(DropMorph(pill, to, .5f, true, true).turn * DropMorph(pill, to, .5f, false, true).turn < 0)
    }

    private fun DropPull.run(ms: Int, frame: Int = 16) { repeat(ms / frame) { step(frame / 1000f) } }

    @Test fun thePulledGlassFollowsWithinBounds() = listOf(true, false).forEach { round ->
        val g = DropPull(round)
        assertTrue(g.still)
        g.pull(400f, -400f); g.run(1200)
        assertEquals(10f, g.x, .2f); assertEquals(if (round) -9f else -6f, g.y, .2f)
        assertTrue(g.wide in 1.05f..1.14f); assertTrue(g.tall in .87f..1f); assertFalse(g.still)
        g.corners.forEach { assertTrue(it > 10f) }
    }

    @Test fun letGoItSpringsBackAndRests() {
        val g = DropPull(true)
        g.pull(60f, 0f); g.run(400); g.release()
        var past = false; var ms = 0
        while (g.step(.016f) && ms < 5000) { ms += 16; if (g.x < -.3f) past = true }
        assertTrue("swings past the middle once", past); assertTrue("$ms", ms < 1500)
        assertTrue(g.still); assertEquals(1f, g.wide, 0f); assertEquals(0f, g.tilt, 0f)
    }

    @Test fun theSpringIsTheSameAtAnyFrameRate() {
        val a = DropPull(false); val b = DropPull(false)
        for (g in listOf(a, b)) g.pull(30f, 8f)
        a.run(240, 8); b.run(240, 24)
        assertEquals(a.x, b.x, .01f); assertEquals(a.y, b.y, .01f)
    }

    @Test fun idleStaysSmallAndTakesTurns() {
        for (place in 0..3) for (t in 0L..20_000L step 40) {
            val (x, y) = DropIdle.ripple(place, t)
            assertTrue(x in .98f..1.04f && y in .97f..1.03f)
            assertTrue(DropIdle.sheen(place, t) in 0f..1f); assertTrue(DropIdle.pulse(place, t) in .73f..1.01f)
        }
        // Mostly at rest, and never two controls starting together.
        assertEquals(1f to 1f, DropIdle.ripple(0, 5000)); assertNotEquals(1f to 1f, DropIdle.ripple(0, 300)); assertEquals(1f to 1f, DropIdle.ripple(3, 300))
    }
}
