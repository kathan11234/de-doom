package com.dedoom.app

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test

/** The Partner pill's way into its page: the glass (the preview's drawPartner()) and the one step it takes on the stack. */
class MorphShapeTest {
    private val pill = Rect(286f, 20f, 377f, 57f)
    private fun at(p: Float) = MorphShape(pill, 393f, 664f, p, 1f)

    @Test fun startsAsThePillAndEndsAsThePage() {
        val a = at(0f)
        assertEquals(pill, Rect(a.left, a.top, a.right, a.bottom))
        assertEquals(pill.height / 2, a.corner, .001f)
        assertEquals(0f, a.wave, .001f)
        val b = at(1f)
        assertEquals(Rect(0f, 0f, 393f, 664f), Rect(b.left, b.top, b.right, b.bottom))
        assertEquals(0f, b.corner, .001f)
        assertEquals(0f, b.wave, .001f)
        assertEquals(0f, b.wash, .001f)
    }

    /** Numbers worked out from the preview's own script. */
    @Test fun matchesThePreview() {
        val g = at(.3f)
        val e = { v: Double -> v * v * (3 - 2 * v) }
        assertEquals(286 * (1 - e(.3 / .62)), g.left.toDouble(), .01)
        assertEquals(20 * (1 - e(.3 / .68)), g.top.toDouble(), .01)
        val bottom = 57 + (664 - 57) * e(.17 / .87)
        assertEquals(bottom, g.bottom.toDouble(), .01)
        assertEquals(Math.sin(Math.PI * .3) * minOf(32.0, (bottom - g.top) * .17), g.wave.toDouble(), .01)
        assertEquals(18.5 + 20 * Math.sin(Math.PI * .3), g.corner.toDouble(), .01)
    }

    @Test fun leftFirstThenDown() {
        val g = at(.13f)
        assertEquals(pill.bottom, g.bottom, .001f)
        assertTrue(g.left < pill.left - 20)
        var last = at(0f)
        for (i in 1..100) {
            val n = at(i / 100f)
            assertTrue(n.left <= last.left && n.bottom >= last.bottom && n.right >= last.right && n.top <= last.top)
            assertTrue(n.right - n.left >= 2 * n.corner - .01f && n.bottom - n.top >= 2 * n.corner - .01f)
            last = n
        }
        // The wave meets the corners.
        assertEquals(at(.5f).bottom, at(.5f).edge(0f), .001f)
        assertEquals(at(.5f).bottom, at(.5f).edge(1f), .01f)
    }

    @Test fun thePartsComeInOrder() {
        for (i in 0..2) assertTrue(MorphShape.part(.55f, i) > MorphShape.part(.55f, i + 1))
        assertEquals(MorphShape.part(.7f, 3), MorphShape.part(.7f, 9), 0f)
        for (i in 0..9) assertEquals(1f, MorphShape.part(1f, i), 0f)
        assertEquals(290f, MorphShape.range(758f, 1f), .01f)
    }

    @Test fun theHeaderCanBePushedShutWithinTheScreen() {
        for (y in listOf(50f, 60f, 90f)) assertTrue(1 - (y - 10f) / MorphShape.upRange(y, 758f, 1f) < .4f)
        assertEquals(290f, MorphShape.upRange(700f, 758f, 1f), .01f)
    }

    // ---------------- the stack ----------------

    private val clock = BroadcastFrameClock()
    private var now = 0L
    private fun nav(vararg open: String) = SlideNav(open.toList(), CoroutineScope(Dispatchers.Unconfined + clock)) { it == "P" }.apply {
        pill = this@MorphShapeTest.pill
        stage = Size(393f, 664f)
    }
    private fun frames(n: Int) = repeat(n) { now += 16_666_667; clock.sendFrame(now) }
    private fun SlideNav<String>.rest(vararg pages: String) {
        frames(150)
        assertEquals(pages.toList(), stack.toList())
        assertEquals(pages.toList(), shown.toList())
        assertEquals(0f, t, 0f)
    }

    @Test fun tapOpensAndBackCloses() {
        val n = nav()
        n.push("P"); assertEquals(1f, n.t, 0f)
        frames(12); assertTrue(n.p in .1f.. .95f)
        n.push("P"); n.rest("P")
        n.pop(); assertTrue(n.isEmpty); assertEquals(listOf("P"), n.shown.toList())
        n.rest()
    }

    @Test fun turnsRoundWhereItIs() {
        val n = nav()
        n.push("P"); frames(14)
        val p = n.p
        n.pop(); assertEquals(p, n.p, .001f)
        frames(12); val q = n.p; assertTrue(q > 0f)
        n.push("P"); assertEquals(q, n.p, .001f)
        n.rest("P")
    }

    @Test fun theFingerPullsItBothWays() {
        val n = nav()
        assertTrue(n.pullStart("P")); assertFalse("one finger only", n.pullStart("P"))
        n.pull(.6f); assertEquals(.6f, n.p, .001f)
        n.pull(.1f); assertEquals(.1f, n.p, .001f)
        n.pull(-1f); assertEquals(0f, n.p, .001f)
        n.pullEnd(false); n.rest()
        n.pullStart("P"); n.pull(.39f); n.pullEnd(false); n.rest()
        n.pullStart("P"); n.pull(.41f); n.pullEnd(false); n.rest("P")
        // From the header: up shuts it, not far enough or taken away leaves it open.
        n.pullStart("P"); n.pull(-.3f); n.pullEnd(false); n.rest("P")
        n.pullStart("P"); n.pull(-.9f); n.pullEnd(true); n.rest("P")
        n.pullStart("P"); n.pull(-.9f); n.pullEnd(false); n.rest()
        n.pullStart("P"); n.pull(.9f); n.pullEnd(true); n.rest()
    }

    @Test fun backWhileTheFingerHoldsIt() {
        val n = nav("X")
        n.pullStart("P"); n.pull(.7f)
        n.pop(); n.pull(.9f); n.pullEnd(false)
        n.rest("X")
    }

    @Test fun edgeSwipe() {
        val n = nav()
        n.push("P"); n.rest("P")
        n.dragStart(); n.drag(.5f); assertEquals(.5f, n.p, .001f); n.dragCancel(); n.rest("P")
        n.dragStart(); n.drag(.5f); n.dragCommit(); assertEquals(.5f, n.p, .001f); n.rest()
    }

    @Test fun amongOtherPages() {
        val n = nav()
        n.push("P"); n.rest("P")
        n.push("Y"); assertEquals(0f, n.pillAlpha, .001f); assertEquals(0f, n.switchAlpha, 0f); frames(8); assertEquals(0f, n.switchAlpha, 0f); n.rest("P", "Y"); assertEquals(1f, n.pillAlpha, .001f)
        assertFalse("open further down: the tap goes back to it", n.pullStart("P"))
        n.push("P"); n.rest("P")
        n.push("Y"); n.rest("P", "Y"); n.clearByFade(); n.rest()
        n.push("X"); n.rest("X"); n.push("P"); n.rest("X", "P")
        n.clearByFade(); assertTrue("a tab sends it back into its pill", n.morphTop); n.rest()
        assertEquals(1f, n.pillAlpha, 0f); assertEquals(1f, n.barAlpha, 0f)
    }

    @Test fun reducedMotion() {
        val n = nav(); n.reduce = true
        n.push("P"); assertEquals(0f, n.t, 0f); assertEquals(listOf("P"), n.shown.toList())
        n.pop(); assertTrue(n.shown.isEmpty()); assertEquals(0f, n.t, 0f)
        n.pullStart("P"); n.pull(.3f); assertEquals(.3f, n.p, .001f); n.pullEnd(false); assertTrue(n.shown.isEmpty())
    }

    @Test fun theGlassesTradePlaces() {
        // The page's glass comes in as the pill's own goes: never both whole, never a jump.
        assertEquals(0f, at(0f).wash, 0f)
        for (i in 0..11) { val p = i / 100f; assertEquals(1f, at(p).wash + MorphShape.pill(p), .001f) }
    }

    @Test fun aSlideTurnsRoundWhereItIs() {
        for (edge in listOf(false, true)) {
            val n = nav()
            n.push("X"); frames(5)
            val at = n.t; assertTrue("on its way: $at", at in .05f.. .95f)
            if (edge) { n.dragStart(); assertEquals(at, n.t, 0f); n.drag(.1f); assertTrue(n.t >= at); n.dragCommit() } else n.pop()
            var last = at
            repeat(30) { frames(1); if (n.shown.isNotEmpty()) { assertTrue("never back in", n.t >= last - .001f); last = n.t } }
            n.rest()
        }
    }

    @Test fun thePageBelowHasTheTouchesOnceTheTopOneLeaves() {
        val n = nav("X", "Y")
        assertEquals(listOf(SlideRole.COVERED, SlideRole.UNDER, SlideRole.TOP), (-1..1).map(n::roleOf))
        n.dragStart(); n.drag(.5f); assertEquals("still held", SlideRole.UNDER, n.roleOf(0)); n.dragCommit()
        assertEquals(listOf(SlideRole.COVERED, SlideRole.BACK, SlideRole.LEAVING), (-1..1).map(n::roleOf))
        n.rest("X"); assertEquals(SlideRole.TOP, n.roleOf(0))
        // Under the glass only once it is whole again.
        n.pop(); n.rest(); n.push("P"); n.rest("P"); n.pop(); frames(3)
        assertEquals(SlideRole.UNDER, n.roleOf(-1))
        while (n.p > .13f) frames(1)
        assertEquals(SlideRole.BACK, n.roleOf(-1)); assertEquals(SlideRole.LEAVING, n.roleOf(0))
        n.push("P"); assertEquals(SlideRole.TOP, n.roleOf(0)); n.rest("P")
    }

    @Test fun aTabLeavesFromWhatWasSeenOfIt() {
        fun seen(n: SlideNav<String>): Float { n.clearByFade(); val s = n.baseSeen; n.rest(); return s }
        assertEquals(1f, seen(nav()), 0f)
        assertEquals("covered", 0f, seen(nav("X")), 0f)
        assertEquals("covered", 0f, seen(nav("X", "Y")), 0f)
        assertEquals("covered", 0f, seen(nav("P")), 0f)
        val n = nav(); n.push("X"); frames(5); val t = n.t; assertEquals(t, seen(n), 0f)
        n.push("P"); while (n.p < .3f) frames(1); assertEquals(MorphShape.under(n.p), seen(n), .001f)
    }
}
