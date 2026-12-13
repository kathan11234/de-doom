package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.cos
import kotlin.math.sin

/**
 * Geometry and gesture cases for the pill dock's motion ([PillSim]), on a fixed clock.
 * Sizes are in dp for a 393 dp wide phone (dock row = 393 - 32), the pill 54 dp tall.
 */
class PillSimTest {
    private val w = PillSim.dockWidth(393.0 - 32.0, 1.0)
    private val h = PillSim.HEIGHT
    private lateinit var sim: PillSim
    private val picks = mutableListOf<Pair<Int, Boolean>>()

    private val cw get() = w / 4
    private fun cx(i: Int) = cw * (i + 0.5)
    private val cy get() = h * 0.4

    @Before
    fun setUp() {
        sim = PillSim(4)
        sim.onSelect = { i, dragging -> picks += i to dragging }
        sim.layout(w, h)
        val cell = (w - 10.0) / 4
        for (i in 0 until 4) sim.setGlyphCentres(i, 5 + cell * (i + 0.5), 17.5, 5 + cell * (i + 0.5), 39.5)
        sim.render()
    }

    private fun adv(ms: Double) { sim.advance(ms / 1000.0); sim.render() }
    private fun settle() { repeat(600) { sim.advance(0.004) }; assertTrue("settles", sim.settled()); sim.render() }
    private fun f(x: Double, y: Double): DoubleArray = DoubleArray(2).also { sim.field(x, y, it) }
    private fun isIdentity(m: DoubleArray) =
        abs(m[0] - 1) < 1e-9 && abs(m[1]) < 1e-9 && abs(m[2]) < 1e-9 && abs(m[3] - 1) < 1e-9 && abs(m[4]) < 1e-9 && abs(m[5]) < 1e-9

    /** Every outline point and every control point of the drawn curve stays inside the final caps. */
    private fun assertInsideCaps(what: String) {
        val o = sim.outline
        var i = 0
        while (i < o.size) {
            assertTrue("$what: point x ${o[i]}", o[i] >= -20.0 - 1e-9 && o[i] <= w + 20.0 + 1e-9)
            assertTrue("$what: point y ${o[i + 1]}", o[i + 1] >= -18.0 - 1e-9 && o[i + 1] <= h + 14.0 + 1e-9)
            i += 2
        }
        val b = sim.outlineBox
        // The curve is inside its control polygon; with the 0.5 dp rim stroke it still stays ≤ 20 / 18 / 14.
        assertTrue("$what: curve left ${b[0]}", b[0] >= -19.5 - 1e-9)
        assertTrue("$what: curve right ${b[2] - w}", b[2] <= w + 19.5 + 1e-9)
        assertTrue("$what: curve top ${b[1]}", b[1] >= -17.5 - 1e-9)
        assertTrue("$what: curve bottom ${b[3] - h}", b[3] <= h + 13.5 + 1e-9)
        for (k in 0 until 4) {
            val m = sim.iconM[k]
            assertTrue("$what: icon $k travel ${m[4]},${m[5]}", abs(m[4]) <= 16.0 + 1e-9 && m[5] >= -14.4 - 1e-9 && m[5] <= 11.2 + 1e-9)
            for (j in 0..3) assertTrue("$what: icon $k stretch", abs(m[j] - (if (j == 0 || j == 3) 1.0 else 0.0)) <= 0.45 + 1e-9)
            val l = sim.labelM[k]
            for (j in 0..3) assertTrue("$what: label $k stretch", abs(l[j] - (if (j == 0 || j == 3) 1.0 else 0.0)) <= 0.08 + 1e-9)
        }
    }

    // ---------------------------------------------------------------- size

    @Test
    fun restingSizeIs70PercentOfThePrototypeRowAndFitsSmallScreensAndLargeText() {
        assertEquals(0.7 * 361, PillSim.dockWidth(361.0, 1.0), 1e-9) // 393 dp phone
        assertEquals(0.7 * 380, PillSim.dockWidth(380.0, 1.0), 1e-9) // 412 dp phone
        assertEquals(308.0, PillSim.dockWidth(768.0, 1.0), 1e-9) // capped like the prototype (0.7 × 440)
        assertEquals(218.0, PillSim.dockWidth(288.0, 1.0), 1e-9) // 320 dp phone: every tab keeps 52 dp
        assertEquals(4 * 52 * 1.3 + 10, PillSim.dockWidth(361.0, 1.3), 1e-9) // enlarged text widens it
        assertEquals(328.0, PillSim.dockWidth(328.0, 2.0), 1e-9) // never wider than the row
        for (avail in 202..900) for (fs in listOf(0.85, 1.0, 1.15, 1.3, 1.5, 2.0)) {
            val dw = PillSim.dockWidth(avail.toDouble(), fs)
            assertTrue(dw <= avail + 1e-9)
            assertTrue("tab ≥ 48 dp at $avail/$fs", (dw - 10) / 4 >= 48.0 - 1e-9)
        }
        assertEquals(54.0, PillSim.HEIGHT, 0.0)
        assertEquals(0.02, PillSim.RIM_COUPLING, 0.0)
        assertEquals(0.25, PillSim.ICON_STRETCH, 0.0)
    }

    // ---------------------------------------------------------------- rest

    @Test
    fun restIsThePlainCapsuleWithUntouchedGlyphs() {
        assertFalse(sim.active)
        val b = sim.outlineBox
        assertEquals(0.0, b[0], 0.6); assertEquals(w, b[2], 0.6); assertEquals(0.0, b[1], 0.6); assertEquals(h, b[3], 0.6)
        for (k in 0 until 4) { assertTrue(isIdentity(sim.iconM[k])); assertTrue(isIdentity(sim.labelM[k])) }
        val (l, r) = sim.lensTarget(0)
        assertEquals(l, sim.lensL.x, 0.0); assertEquals(r, sim.lensR.x, 0.0)
    }

    // ---------------------------------------------------------------- up, down, reversal

    @Test
    fun upPullBendsTheTopRimAtTheFingerWithProgressiveResistanceAndIconsFollow() {
        sim.down(cx(1), cy)
        val ys = mutableListOf<Double>()
        for (d in listOf(40.0, 80.0, 120.0)) { sim.move(cx(1), cy - d); adv(250.0); ys += -sim.dy.x }
        assertEquals("the tab under the finger is shown as chosen", 1, sim.hover)
        assertEquals("and opened as soon as the press became a drag", listOf(1 to true), picks)
        assertTrue("progressive $ys", ys[0] > 5 && ys[1] - ys[0] < ys[0] && ys[2] - ys[1] < ys[1] - ys[0] && ys[2] <= 18.0)
        val top = f(sim.fx.x, 0.0)[1]
        val bot = f(sim.fx.x, h)[1]
        val farX = if (sim.fx.x > w / 2) h / 2 else w - h / 2
        assertTrue("top rim bends strongly: $top", top < -10)
        assertTrue("bottom rim follows only by the 0.02 coupling: $bot", bot < 0 && bot > top * 0.1)
        assertTrue("bends, not a rigid move: far top ${f(farX, 0.0)[1]}", abs(f(farX, 0.0)[1]) < abs(top) * 0.5)
        assertTrue("far bottom almost still", abs(f(farX, h)[1]) < 1.0)
        assertTrue("outline rises", sim.outlineBox[1] < -10)
        val m1 = sim.iconM[1]
        val m3 = sim.iconM[3]
        assertTrue("icon under the finger stretches up and travels: ${m1.toList()}", m1[3] > 1.02 && m1[5] < -4)
        assertTrue("stretch strongest near the finger", m1[3] - 1 > abs(m3[3] - 1) + 0.01)
        assertTrue("neighbours shear slightly with the bend", abs(sim.iconM[0][1]) > 1e-4 || abs(sim.iconM[2][1]) > 1e-4)
        val lm = sim.labelM[1]
        assertTrue("label distorts far less than the icon", abs(lm[3] - 1) < abs(m1[3] - 1) && abs(lm[3] - 1) <= 0.08)
        assertInsideCaps("up")
    }

    @Test
    fun downPullBendsTheBottomRimAndResistsMore() {
        sim.down(cx(3), cy)
        for (k in 1..8) { sim.move(cx(3), cy + 8 * k); adv(30.0) }
        adv(300.0)
        val top = f(sim.fx.x, 0.0)[1]
        val bot = f(sim.fx.x, h)[1]
        assertTrue("bottom rim bends most: $bot / $top", bot > 8 && top > 0 && top < bot * 0.1)
        assertTrue("down drive under 14: ${sim.dy.x}", sim.dy.x < 14.0)
        assertTrue("icon travels down: ${sim.iconM[3][5]}", sim.iconM[3][5] > 1)
        assertInsideCaps("down")
    }

    @Test
    fun verticalReversalWithinOnePressFlipsWhichRimLeads() {
        sim.down(cx(1), cy)
        sim.move(cx(1), cy - 100); adv(300.0)
        assertTrue(sim.dy.x < -10)
        assertTrue(sim.iconM[1][5] < 0)
        sim.move(cx(1), cy + 70); adv(300.0)
        val top = f(sim.fx.x, 0.0)[1]
        val bot = f(sim.fx.x, h)[1]
        assertTrue("now pulled down: ${sim.dy.x}", sim.dy.x > 5)
        assertTrue("bottom leads, top follows: $bot / $top", bot > top && top >= 0)
        assertTrue("icon now travels down", sim.iconM[1][5] > 0)
        assertEquals(1, sim.hover)
        assertInsideCaps("reversal")
    }

    @Test
    fun horizontalReversalWithinOnePressFlipsWhichCapLeads() {
        sim.down(cx(2), cy)
        for (k in 1..8) { sim.move(cx(2) + 3 * k, cy); adv(30.0) }
        adv(300.0)
        assertTrue(f(w, h / 2)[0] > 8)
        for (k in 1..16) { sim.move(cx(2) + 24 - 3 * k, cy); adv(30.0) }
        adv(300.0)
        val rc = f(w, h / 2)[0]
        val lc = f(0.0, h / 2)[0]
        assertTrue("left cap now leads: $lc / $rc", lc < -8 && rc < 0 && rc > lc * 0.1)
        assertTrue("left icons now travel left", sim.iconM[0][4] < 0)
        assertEquals("stayed inside the pressed tab's zone", 2, sim.hover)
        assertInsideCaps("sideways reversal")
    }

    // ---------------------------------------------------------------- left / right caps

    @Test
    fun rightPullStretchesTheRightCapWhichBulgesAndThins() {
        sim.down(cx(2), cy)
        for (k in 1..8) { sim.move(cx(2) + 3 * k, cy); adv(30.0) }
        adv(300.0)
        assertEquals(2, sim.hover)
        val rc = f(w, h / 2)[0]
        val lc = f(0.0, h / 2)[0]
        val corner = f(w - h / 2, 0.0)[0]
        assertTrue("right cap stretches: $rc", rc > 8 && sim.outlineBox[2] > w + 8)
        assertTrue("far cap follows only a little: $lc", lc > 0 && lc < rc * 0.1)
        assertTrue("cap bulges (mid-height leads corners)", rc > corner + 1)
        assertTrue("stretched end thins", f(w - h / 2, 0.0)[1] > 0.3 && f(w - h / 2, h)[1] < -0.3)
        val m3 = sim.iconM[3]
        assertTrue("icon near the pulled cap stretches and travels: ${m3.toList()}", m3[0] > 1.003 && m3[4] > 2)
        val m2 = sim.iconM[2]
        assertTrue("icon under the finger widens, thins and travels: ${m2.toList()}", m2[0] > 1.01 && m2[3] < 1.0 && m2[4] > 3)
        assertInsideCaps("right")
    }

    @Test
    fun leftPullStretchesTheLeftCap() {
        sim.down(cx(1), cy)
        for (k in 1..8) { sim.move(cx(1) - 3 * k, cy); adv(30.0) }
        adv(300.0)
        val rc = f(w, h / 2)[0]
        val lc = f(0.0, h / 2)[0]
        assertTrue("left cap stretches: $lc", lc < -8 && sim.outlineBox[0] < -8)
        assertTrue("far cap follows only a little: $rc", rc < 0 && rc > lc * 0.1)
        assertTrue("left icon travels left", sim.iconM[0][4] < -2 && sim.iconM[0][0] > 1.003)
        assertInsideCaps("left")
    }

    // ---------------------------------------------------------------- release

    @Test
    fun releaseSpringsBackFastWithASmallOvershoot() {
        sim.down(cx(1), cy)
        sim.move(cx(1), cy + 70); adv(300.0)
        val from = sim.dy.x
        sim.up(cancelled = false)
        var mn = Double.MAX_VALUE
        var backAt = -1.0
        for (k in 1..400) {
            sim.advance(0.004)
            mn = minOf(mn, sim.dy.x)
            if (backAt < 0 && abs(sim.dy.x) < 0.5 && abs(sim.dy.v) < 40) backAt = k * 0.004
        }
        assertTrue("small natural overshoot: from $from min $mn", mn < -0.2 && mn > -from * 0.4)
        assertTrue("back within 0.45 s: $backAt", backAt in 0.0..0.45)
        settle()
        assertFalse(sim.active)
        for (k in 0 until 4) assertTrue(isIdentity(sim.iconM[k]))
        assertEquals(0.0, sim.outlineBox[1], 0.6); assertEquals(h, sim.outlineBox[3], 0.6)
    }

    // ---------------------------------------------------------------- caps under extreme pulls

    @Test
    fun extremePullsInEveryDirectionStayInsideTheCapsWhileHeldAndThroughTheOvershoot() {
        var maxRight = 0.0
        var maxLeft = 0.0
        var maxUp = 0.0
        var maxDown = 0.0
        for (tab in 0 until 4) for (deg in 0 until 360 step 15) for (dist in listOf(30.0, 120.0, 600.0, 5000.0)) {
            setUp()
            val a = Math.toRadians(deg.toDouble())
            val x0 = cx(tab)
            sim.down(x0, cy)
            for (k in 1..4) {
                sim.move(x0 + dist * cos(a) * k / 4, cy + dist * sin(a) * k / 4)
                repeat(2) { sim.advance(0.004); sim.render(); assertInsideCaps("tab $tab $deg° $dist drag") }
            }
            repeat(75) { sim.advance(0.004); sim.render(); assertInsideCaps("tab $tab $deg° $dist hold") }
            maxRight = maxOf(maxRight, sim.outlineBox[2] - w); maxLeft = maxOf(maxLeft, -sim.outlineBox[0])
            maxUp = maxOf(maxUp, -sim.outlineBox[1]); maxDown = maxOf(maxDown, sim.outlineBox[3] - h)
            sim.up(cancelled = false)
            repeat(300) { sim.advance(0.004); sim.render(); assertInsideCaps("tab $tab $deg° $dist release") }
        }
        // The caps are reached (visibly saturated), not just respected.
        assertTrue("right reaches its cap: $maxRight", maxRight > 17.0 && maxRight <= 19.5 + 1e-9)
        assertTrue("left reaches its cap: $maxLeft", maxLeft > 17.0 && maxLeft <= 19.5 + 1e-9)
        assertTrue("top reaches its cap: $maxUp", maxUp > 15.0 && maxUp <= 17.5 + 1e-9)
        assertTrue("bottom reaches its cap: $maxDown", maxDown > 11.0 && maxDown <= 13.5 + 1e-9)
    }

    @Test
    fun violentDiagonalReversalsAndReleaseMidFlightStayInsideTheCaps() {
        sim.down(cx(1), cy)
        val path = listOf(5000.0 to -5000.0, -5000.0 to 5000.0, 5000.0 to 5000.0, -5000.0 to -5000.0, 0.0 to 0.0, 3000.0 to -10.0)
        for ((x, y) in path) {
            sim.move(cx(1) + x, cy + y)
            repeat(10) { sim.advance(0.004); sim.render(); assertInsideCaps("reversal to $x,$y") }
        }
        // Release while the springs are still flying toward the last target.
        sim.up(cancelled = false)
        repeat(400) { sim.advance(0.004); sim.render(); assertInsideCaps("release mid-flight") }
        settle()
        assertFalse(sim.active)
    }

    @Test
    fun diagonalPullBendsTheTopRimAndTheCapTogether() {
        sim.down(cx(2), cy)
        for (k in 1..8) { sim.move(cx(2) + 2.5 * k, cy - 10 * k); adv(30.0) }
        adv(300.0)
        assertTrue("top rises", sim.outlineBox[1] < -10)
        assertTrue("right cap stretches", sim.outlineBox[2] > w + 6)
        assertInsideCaps("diagonal")
    }

    // ---------------------------------------------------------------- tabs

    @Test
    fun heldDragSwitchesTabsLiveWithHysteresis() {
        val hovers = mutableListOf<Int>()
        sim.onHover = { hovers += it }
        sim.down(cx(0), cy)
        var firstSwitchX = -1.0
        var x = cx(0)
        while (x <= cx(2)) {
            sim.move(x, cy - 10); adv(16.0)
            if (firstSwitchX < 0 && sim.selected == 1) firstSwitchX = x
            x += 4
        }
        assertTrue(sim.dragging)
        assertEquals(2, sim.hover)
        assertEquals("the tab under the finger is open before release", 2, sim.selected)
        assertEquals("each tab crossed opens in order", listOf(1 to true, 2 to true), picks)
        assertEquals(listOf(1, 2), hovers)
        assertTrue("switches a small step past the border: $firstSwitchX", firstSwitchX >= cw + 10 - 1e-9 && firstSwitchX < cw + 14 + 1e-9)
        sim.move(2 * cw - 4, cy - 10); adv(16.0)
        assertEquals("a wobble back over the border does not flip", 2, sim.selected)
        sim.move(2 * cw - 14, cy - 10); adv(16.0)
        assertEquals("a clear move back does", 1, sim.selected)
        sim.move(cx(2), cy - 10); adv(16.0)
        assertEquals(listOf(1 to true, 2 to true, 1 to true, 2 to true), picks)
        sim.up(cancelled = false)
        assertEquals("release opens nothing new: the tab under the finger stays", 4, picks.size)
        settle()
        val (l, r) = sim.lensTarget(2)
        assertEquals(2, sim.selected)
        assertEquals(2, sim.hover)
        assertEquals(l, sim.lensL.x, 0.1); assertEquals(r, sim.lensR.x, 0.1)
    }

    @Test
    fun slowDragAcrossAllFourAndBackRevealsEachInOrderThenInReverse() {
        sim.down(cx(0), cy)
        var x = cx(0)
        while (x <= cx(3)) { sim.move(x, cy); adv(16.0); x += 3 }
        assertEquals(listOf(1 to true, 2 to true, 3 to true), picks)
        picks.clear()
        while (x >= cx(0)) { sim.move(x, cy); adv(16.0); x -= 3 }
        assertEquals("reversing while held reveals them in reverse", listOf(2 to true, 1 to true, 0 to true), picks)
        sim.up(cancelled = false)
        assertEquals(0, sim.selected)
        settle()
    }

    @Test
    fun lensSitsExactlyUnderTheFingerThroughAggressiveSwipesAndReversals() {
        val half = (w - 2 * PillSim.PAD) / 4 * PillSim.LENS_HALF
        fun expected(x: Double) = x.coerceIn(PillSim.PAD + half, w - PillSim.PAD - half)
        sim.down(cx(1), cy)
        // Big jumps back and forth within single frames, and moves with no frame between them at all.
        val xs = listOf(cx(1) + 10, cx(3), cx(0), w + 80, -60.0, cx(2), cx(2) - 3, cx(1) + 7, cx(3) + 2)
        for ((k, x) in xs.withIndex()) {
            sim.move(x, cy + (if (k % 2 == 0) -12.0 else 9.0))
            if (k % 3 != 0) adv(8.0) else sim.render()
            val c = (sim.lensL.x + sim.lensR.x) / 2
            assertEquals("lens placed under the finger at $x", expected(x), c, 1e-9)
            val b = sim.lensBox
            assertEquals("drawn lens stays centred on the finger at $x (glass stretched ${sim.dx.x})", expected(x), (b[0] + b[2]) / 2, 0.75)
            assertEquals("never fading while dragged", 1.0, sim.lensA, 0.0)
            assertEquals("the latest tab is the open one", sim.hover, sim.selected)
            assertInsideCaps("swipe $k")
        }
        assertEquals("the latest tab wins", 3 to true, picks.last())
        for (k in 1 until picks.size) assertTrue("no tab reported twice in a row: $picks", picks[k] != picks[k - 1])
        val n = picks.size
        sim.up(cancelled = false)
        assertEquals("release adds nothing", n, picks.size)
        assertEquals(3, sim.selected)
        settle()
    }

    @Test
    fun fastFlickWhoseLastPositionComesWithTheLiftStaysOnTheTabUnderTheFinger() {
        // Settings open, then a fast flick back to Home: the last move lands short of Home's
        // threshold (still Activity), the lift itself is over Home.
        sim.down(cx(3), cy); adv(8.0)
        sim.move(cx(3) - 20, cy); adv(8.0)
        sim.move(cx(1), cy); adv(8.0)
        sim.move(cw - PillSim.SWITCH_T / 2, cy); adv(8.0)
        assertEquals("still Activity before the lift", 1, sim.selected)
        sim.up(cancelled = false, cx(0), cy); adv(8.0)
        assertEquals("Home stays: it was under the finger on release", 0, sim.selected)
        assertEquals(0 to true, picks.last())
        settle()
        assertEquals(0, sim.selected)
    }

    @Test
    fun aCancelledFlickIgnoresWhereItWasTakenAway() {
        sim.down(cx(3), cy); adv(8.0)
        sim.move(cx(2), cy); adv(8.0)
        sim.up(cancelled = true, cx(0), cy); adv(8.0)
        assertEquals(2, sim.selected)
    }

    @Test
    fun cancelledDragKeepsTheOpenTabAndTheLensSettlesThere() {
        sim.syncSelected(1)
        settle()
        sim.down(cx(1), cy)
        for (k in 1..10) { sim.move(cx(1) + k * 14.0, cy); adv(16.0) }
        assertEquals(3, sim.hover)
        assertEquals(listOf(2 to true, 3 to true), picks)
        sim.up(cancelled = true)
        assertEquals("nothing more is reported", 2, picks.size)
        assertEquals(3, sim.selected)
        assertEquals(3, sim.hover)
        settle()
        val (l, r) = sim.lensTarget(3)
        assertEquals(l, sim.lensL.x, 0.1); assertEquals(r, sim.lensR.x, 0.1)
    }

    @Test
    fun releaseGivesTheLensOneQuickSpringIntoTheSlot() {
        sim.down(cx(1), cy)
        for (k in 1..6) { sim.move(cx(1) + k * 4.0, cy); adv(16.0) } // finger right of the tab's centre
        sim.up(cancelled = false)
        val (l, r) = sim.lensTarget(1)
        val target = (l + r) / 2
        var crossed = 0
        var side = sign((sim.lensL.x + sim.lensR.x) / 2 - target)
        var t = 0.0
        while (t < 600.0) {
            adv(8.0); t += 8.0
            val s = sign((sim.lensL.x + sim.lensR.x) / 2 - target)
            if (s != 0.0 && s != side) { crossed++; side = s }
        }
        assertTrue("one small overshoot at most, no wobble: $crossed", crossed <= 2)
        assertEquals(target, (sim.lensL.x + sim.lensR.x) / 2, 0.1)
        settle()
    }

    @Test
    fun lensLeadingEdgeMovesFirst() {
        val l0 = sim.lensL.x
        val r0 = sim.lensR.x
        sim.select(2, PillSim.Source.TAP)
        adv(70.0)
        assertTrue("leading edge first: ${sim.lensR.x - r0} / ${sim.lensL.x - l0}", sim.lensR.x - r0 > 10 && abs(sim.lensL.x - l0) < 1)
        settle()
    }

    @Test
    fun tapSelectsWithoutDeformationAndCancelSelectsNothing() {
        sim.down(cx(3), cy); adv(30.0); sim.up(cancelled = false); adv(10.0)
        assertEquals(3, sim.selected)
        assertEquals(listOf(3 to false), picks)
        assertTrue(abs(sim.dy.x) < 0.01 && abs(sim.dx.x) < 0.01)
        settle()
        sim.down(cx(1), cy); adv(30.0); sim.up(cancelled = true); adv(10.0)
        assertEquals(3, sim.selected)
    }

    @Test
    fun keyboardAndTalkBackSelectionGivesASmallNudgeAndTheAppCanSyncSilently() {
        sim.select(1, PillSim.Source.KEY)
        assertEquals(1, sim.selected)
        assertTrue(abs(sim.dx.v) > 100)
        assertEquals(listOf(1 to false), picks)
        repeat(50) { sim.advance(0.004); sim.render(); assertInsideCaps("nudge") }
        settle()
        sim.syncSelected(3)
        assertEquals(3, sim.selected)
        assertEquals("sync does not report back", 1, picks.size)
    }

    // ---------------------------------------------------------------- reduced motion

    @Test
    fun reducedMotionDisablesDeformationButKeepsSwitching() {
        sim.setReduce(true)
        sim.down(cx(1), cy)
        for (k in 1..6) { sim.move(cx(1), cy - 20 * k); adv(30.0) }
        assertEquals(0.0, sim.dy.x, 0.0)
        assertFalse(sim.active)
        assertEquals(0.0, sim.outlineBox[1], 0.6)
        for (k in 0 until 4) assertTrue(isIdentity(sim.iconM[k]))
        sim.move(cx(3), cy - 120); adv(30.0)
        assertEquals("the tab under the finger still lights up", 3, sim.hover)
        assertEquals("and opens live", 3, sim.selected)
        val half = (w - 2 * PillSim.PAD) / 4 * PillSim.LENS_HALF
        assertEquals("the lens is direct manipulation: under the finger (kept inside the pill)",
            cx(3).coerceAtMost(w - PillSim.PAD - half), (sim.lensL.x + sim.lensR.x) / 2, 1e-9)
        sim.up(cancelled = false)
        assertEquals(3, sim.selected)
        val (l3, _) = sim.lensTarget(3)
        assertEquals("on release it jumps to the tab, no slide", l3, sim.lensL.x, 0.0)
        assertTrue("and fades in", sim.lensA < 0.5)
        adv(200.0)
        assertEquals(1.0, sim.lensA, 0.0)
        sim.select(0, PillSim.Source.KEY)
        assertEquals("no nudge", 0.0, sim.dx.v, 0.0)
        settle()
    }

    @Test
    fun turningReducedMotionOnMidPullSnapsToRest() {
        sim.down(cx(1), cy)
        sim.move(cx(1), cy - 100); adv(200.0)
        assertTrue(sim.active)
        sim.setReduce(true); sim.render()
        assertFalse(sim.active)
        assertInsideCaps("reduce mid-pull")
        sim.up(cancelled = false)
        settle()
    }
}
