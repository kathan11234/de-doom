package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The five-slot pill: Today | Apps | New task | Log | Settings, with the centre slot an action, not a tab.
 * Same fixed clock and sizes as [PillSimTest]; the resting pill keeps its four-tab size.
 */
class PillSimActionTest {
    private val w = PillSim.dockWidth(393.0 - 32.0, 1.0)
    private val h = PillSim.HEIGHT
    private lateinit var sim: PillSim
    private val picks = mutableListOf<Pair<Int, Boolean>>()
    private val actions = mutableListOf<Int>()

    private val zw get() = w / 5
    private fun cx(i: Int) = zw * (i + 0.5)
    private val cy get() = h * 0.4

    @Before
    fun setUp() {
        sim = PillSim(5, actionIndex = 2)
        sim.onSelect = { i, dragging -> picks += i to dragging }
        sim.onAction = { origin -> actions += origin }
        sim.layout(w, h)
        val cell = (w - 10.0) / 5
        for (i in 0 until 5) sim.setGlyphCentres(i, 5 + cell * (i + 0.5), 17.5, 5 + cell * (i + 0.5), 39.5)
        sim.render()
    }

    private fun adv(ms: Double) { sim.advance(ms / 1000.0); sim.render() }
    private fun settle() { repeat(600) { sim.advance(0.004) }; assertTrue("settles", sim.settled()); sim.render() }
    private fun slide(from: Int, to: Int, steps: Int = 12) {
        val a = cx(from); val b = cx(to)
        for (k in 1..steps) { sim.move(a + (b - a) * k / steps, cy); adv(16.0) }
    }

    @Test
    fun thePillKeepsItsFourTabSizeWithFiveSlots() {
        // dockWidth has no slot count: five slots share the width four tabs had.
        assertEquals(0.7 * 361, w, 1e-9)
        assertEquals(PillSim.HEIGHT, h, 0.0)
        val (l, r) = sim.lensTarget(2)
        assertEquals(w / 2, (l + r) / 2, 1e-9) // the centre slot is centred
    }

    @Test
    fun tapOnTheCentreRunsTheActionAndNeverSelectsIt() {
        sim.syncSelected(3)
        sim.down(cx(2), cy); adv(40.0); sim.up(false)
        assertEquals(listOf(3), actions)
        assertTrue("no tab change: $picks", picks.isEmpty())
        assertEquals(2, sim.selected) // the lens sits on New task while it is open
        settle()
        sim.syncSelected(3) // the sheet closed: the app returns the lens to the tab it was on
        settle()
        val (l, r) = sim.lensTarget(3)
        assertEquals(l, sim.lensL.x, 1e-6); assertEquals(r, sim.lensR.x, 1e-6)
        assertEquals(listOf(3), actions)
    }

    @Test
    fun slidingToTheCentreAndReleasingThereRunsTheActionWithTheStartingTab() {
        sim.syncSelected(0)
        sim.down(cx(0), cy)
        slide(0, 2)
        assertEquals(2, sim.hover)
        assertEquals("the tab passed on the way opened live; the centre did not", listOf(1 to true), picks)
        assertTrue("nothing runs while held", actions.isEmpty())
        sim.up(false)
        assertEquals("origin is the tab under the finger when the touch began", listOf(0), actions)
        assertTrue("the centre was never reported as a tab", picks.none { it.first == 2 })
    }

    @Test
    fun slidingPastTheCentreNeverRunsTheAction() {
        sim.syncSelected(0)
        sim.down(cx(0), cy)
        slide(0, 4, steps = 24)
        sim.up(false)
        assertTrue("no action: $actions", actions.isEmpty())
        assertEquals(listOf(1 to true, 3 to true, 4 to true), picks)
        assertEquals(4, sim.selected)
        // And back the other way.
        picks.clear()
        sim.down(cx(4), cy)
        slide(4, 0, steps = 24)
        sim.up(false)
        assertTrue(actions.isEmpty())
        assertEquals(listOf(3 to true, 1 to true, 0 to true), picks)
    }

    @Test
    fun aDragThatStartsOnTheCentreAndLeavesSelectsTheTabItEndsOn() {
        sim.syncSelected(1)
        sim.down(cx(2), cy)
        slide(2, 3)
        sim.up(false)
        assertTrue(actions.isEmpty())
        assertEquals(listOf(3 to true), picks)
    }

    @Test
    fun aDragThatStaysOnTheCentreRunsTheAction() {
        sim.syncSelected(4)
        sim.down(cx(2), cy)
        for (k in 1..6) { sim.move(cx(2), cy - 6.0 * k); adv(16.0) } // pulled up, never left the slot
        sim.up(false)
        assertEquals(listOf(4), actions)
        assertTrue(picks.isEmpty())
    }

    @Test
    fun aCancelledGestureOverTheCentreRunsNothingAndPutsTheLensBack() {
        sim.syncSelected(1)
        sim.down(cx(1), cy)
        slide(1, 2)
        assertEquals(2, sim.hover)
        sim.up(cancelled = true)
        assertTrue(actions.isEmpty())
        assertEquals(1, sim.selected)
        settle()
        val (l, r) = sim.lensTarget(1)
        assertEquals(l, sim.lensL.x, 1e-6); assertEquals(r, sim.lensR.x, 1e-6)
    }

    @Test
    fun aCancelledTapOnTheCentreRunsNothing() {
        sim.syncSelected(0)
        sim.down(cx(2), cy); sim.up(cancelled = true)
        assertTrue(actions.isEmpty()); assertTrue(picks.isEmpty())
        assertEquals(0, sim.selected)
    }

    @Test
    fun otherTabsStillSwitchByTapAndHeldSlide() {
        sim.syncSelected(0)
        sim.down(cx(3), cy); sim.up(false)
        assertEquals(listOf(3 to false), picks)
        sim.down(cx(3), cy); slide(3, 4); sim.up(false)
        assertEquals(listOf(3 to false, 4 to true), picks)
        assertTrue(actions.isEmpty())
    }

    @Test
    fun keyboardSelectionOfTheCentreDoesNotReportATab() {
        sim.syncSelected(0)
        sim.select(2, PillSim.Source.KEY)
        assertTrue(picks.isEmpty())
        sim.select(3, PillSim.Source.KEY)
        assertEquals(listOf(3 to false), picks)
    }

    @Test
    fun withoutAnActionSlotNothingChanges() {
        val plain = PillSim(4)
        val got = mutableListOf<Int>()
        var acted = false
        plain.onSelect = { i, _ -> got += i }
        plain.onAction = { acted = true }
        plain.layout(w, h)
        plain.down(w / 4 * 2.5, cy); plain.up(false)
        assertEquals(listOf(2), got)
        assertTrue(!acted)
    }

    @Test
    fun aTapOnTheShownTabIsReportedSoTheAppCanGoToItsRoot() {
        val plain = PillSim(4)
        val got = mutableListOf<Pair<Int, Boolean>>()
        plain.onSelect = { i, d -> got += i to d }
        plain.layout(w, h)
        plain.syncSelected(3)
        plain.down(w / 4 * 3.5, cy); plain.up(false)
        assertEquals(listOf(3 to false), got)
        assertEquals(3, plain.selected)
        // A held slide that ends where it started is not a tap: nothing extra is reported.
        plain.down(w / 4 * 3.5, cy)
        for (k in 1..4) plain.move(w / 4 * 3.5, cy - 8.0 * k)
        plain.up(false)
        assertEquals(listOf(3 to false), got)
    }

    /**
     * Known limit, flagged rather than fixed by resizing the pill: five slots in the unchanged pill are
     * narrower than the pill's own 52 dp tab minimum on most phones, and narrower than 48 dp below
     * about 390 dp of screen width. These numbers change only if the pill's size rule changes.
     */
    @Test
    fun fiveSlotWidthsInTheUnchangedPill() {
        fun slot(screen: Double, fs: Double) = (PillSim.dockWidth(screen - 32.0, fs) - 2 * PillSim.PAD) / 5
        assertEquals(43.9, slot(360.0, 1.0), 0.05)   // 360 dp phone (the test phone at its current display size)
        assertEquals(48.54, slot(393.0, 1.0), 0.05)
        assertEquals(51.2, slot(412.0, 1.0), 0.05)
        assertEquals(54.08, slot(412.0, 1.3), 0.05)  // large text widens the pill (four-tab rule) a little
        assertEquals(63.6, slot(360.0, 2.0), 0.05)   // largest text: the pill fills the row
        assertTrue(slot(390.0, 1.0) >= 48.0 && slot(389.0, 1.0) < 48.0)
    }
}
