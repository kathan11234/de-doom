package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticePoseTest {
    private val s = DockSize(DockSize.x(393f, 254f), 254f, 54f)
    private fun at(p: Float, dock: DockPose = DockPose(s, DockPose.REST)) = NoticePose(393f, 40f, s.x, 801f, 31f, dock, p)

    /** Left, top, width, height, corner, icon x and y, from the reference's own placeNotice() on a 393 by 852 screen. */
    @Test fun matchesTheReference() {
        val gold = arrayOf(
            floatArrayOf(0.000f, 293.135f, 772.700f, 56.600f, 56.600f, 28.300f, 28.300f, 28.300f),
            floatArrayOf(0.100f, 293.135f, 759.350f, 56.600f, 56.600f, 28.300f, 28.300f, 28.300f),
            floatArrayOf(0.250f, 280.122f, 700.338f, 70.893f, 56.600f, 28.300f, 28.568f, 28.300f),
            floatArrayOf(0.500f, 184.059f, 557.090f, 176.408f, 99.774f, 27.902f, 30.543f, 29.633f),
            floatArrayOf(0.750f, 66.954f, 453.715f, 305.033f, 229.657f, 26.704f, 32.952f, 33.643f),
            floatArrayOf(0.900f, 23.062f, 447.000f, 353.243f, 291.406f, 26.135f, 33.855f, 35.549f),
            floatArrayOf(1.000f, 16.000f, 447.000f, 361.000f, 306.000f, 26.000f, 34.000f, 36.000f),
        )
        for (g in gold) {
            val n = at(g[0])
            listOf(n.x, n.y, n.w, n.h, n.corner, n.iconX, n.iconY).forEachIndexed { i, v -> assertEquals("p ${g[0]}, value $i", g[i + 1], v, .02f) }
        }
    }

    @Test fun startsAsTheWidePill() {
        val open = DockPose(s, DockPose.REST, swap = 1f)
        val n = at(0f, open)
        assertEquals(s.x + open.dropL - open.r, n.x, .01f)
        assertEquals(open.dropR - open.dropL + 2 * open.r, n.w, .01f)
        assertEquals("its icon at the right end", s.x + open.dropR, n.x + n.iconX, .01f)
    }

    @Test fun theIconNeverCrossesTheHeading() {
        for (swap in listOf(0f, .5f, 1f)) for (i in 0..100) {
            val p = i / 100f
            val n = at(p, DockPose(s, DockPose.REST, swap = swap, opening = p))
            assertTrue("$swap $p", 57f + n.headShift - n.iconX >= 22.9f)
        }
    }

    @Test fun theDockGivesItsDropAway() {
        assertEquals(0f, DockPose(s, DockPose.REST, opening = .2f).r, 0f)
        assertEquals(s.r, DockPose(s, DockPose.REST, opening = .2f).full, .01f)
        assertEquals("the dock itself stays", 254f, DockPose(s, DockPose.REST, opening = 1f).let { it.end + it.rad }, .01f)
    }

    @Test fun staysOnTheScreen() {
        for (w in listOf(280f, 320f, 360f, 800f)) for (cy in listOf(300f, 560f, 1200f)) for (scale in listOf(1f, 2f)) {
            val c = NoticePose.card(w, 36f, cy, 31f, scale)
            assertTrue(c.left >= 16f && c.right <= w - 16f && c.width <= 480f)
            assertEquals("above the dock", cy - 48f, c.bottom, .01f)
            assertTrue("$w $cy $scale: ${c.top}", c.top >= 36f)
        }
    }

    @Test fun growsWithATallScreen() {
        assertEquals("40% of the reference's screen", 340.8f, NoticePose.card(393f, 36f, 801f, 31f, 1f, 852f).height, .01f)
        assertEquals("40% of a tall one", 384f, NoticePose.card(432f, 36f, 890f, 31f, 1f, 960f).height, .01f)
        assertEquals("three rows on a short one", 306f, NoticePose.card(360f, 36f, 650f, 31f, 1f, 720f).height, .01f)
    }

    // ---- the spring

    private fun dock() = DockMotion(4).apply { layout(254.0, 0) }
    private fun DockMotion.run(sec: Double, each: () -> Unit = {}) = repeat((sec * 60).toInt()) { advance(1 / 60.0); each() }

    @Test fun opensAndClosesForGood() {
        val m = dock()
        m.show(true); m.run(.45)
        assertTrue("nearly there in half a second", m.opening > .95f)
        m.run(1.5)
        assertTrue(m.settled()); assertEquals(1f, m.opening, 0f)
        m.show(false); m.run(1.5)
        assertTrue(m.settled()); assertEquals("the pill is exactly back", 0f, m.opening, 0f)
    }

    @Test fun turnsAroundWithoutAJump() {
        val m = dock()
        m.show(true); m.run(.15)
        var last = m.opening
        assertTrue(last > .1f && last < .95f)
        m.show(false)
        assertEquals(last, m.opening, 0f)
        m.run(1.5) { assertTrue(kotlin.math.abs(m.opening - last) < .16f); last = m.opening }
        assertTrue(m.settled()); assertEquals(0f, m.opening, 0f)
    }

    @Test fun aFingerHoldsItAnywhere() {
        val m = dock()
        for (p in listOf(.3f, .9f, .2f, .6f)) { m.scrub(p); m.run(.1); assertEquals(p, m.opening, .0001f) }
        assertTrue(m.settled())
        m.scrub(3f); assertEquals(1f, m.opening, 0f)
    }

    @Test fun reducedMotionJumps() {
        val m = dock().apply { setReduce(true) }
        m.show(true); assertEquals(1f, m.opening, 0f)
        m.show(false); assertEquals(0f, m.opening, 0f)
    }

    @Test fun openingLetsGoOfTheDock() {
        val m = dock()
        m.down(36.0); m.drag(120.0, 0.0); m.run(.2)
        m.show(true); m.run(2.0)
        assertTrue(m.settled())
        assertEquals(0f, m.glide().pressure, 0f)
    }
}
