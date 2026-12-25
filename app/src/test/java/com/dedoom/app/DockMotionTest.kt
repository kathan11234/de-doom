package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DockMotionTest {
    private val s = DockSize(DockSize.x(393f, 254f), 254f, 54f)
    private fun dock(selected: Int = 0) = DockMotion(4).apply { layout(254.0, selected) }
    private fun DockMotion.pose() = DockPose(s, birth, g = glide())
    private fun DockMotion.run(sec: Double, each: (DockPose) -> Unit = {}) {
        repeat((sec * 60).toInt()) { advance(1 / 60.0); each(pose()) }
    }

    @Test fun restIsStillAndPlain() {
        val m = dock(1)
        m.advance(.1)
        assertTrue(m.settled())
        assertEquals(m.centre(1).toFloat(), m.glide().focus, 0f)
        for (x in 0..254 step 10) assertEquals(0f, m.glide().at(x.toFloat()).thickness, 0f)
    }

    @Test fun theLensStaysUnderTheFingerThroughReversals() {
        val m = dock()
        m.down(36.0)
        for (x in listOf(60.0, 200.0, 40.0, 254.0, 10.0, 128.0)) {
            m.drag(x, 0.0); m.advance(1 / 60.0)
            assertEquals(x.toFloat(), m.glide().finger, .001f)
            assertEquals(x.toFloat(), m.glide().focus, .001f)
        }
        m.up(2)
        m.run(2.0)
        assertTrue("settles", m.settled())
        assertEquals(m.centre(2).toFloat(), m.glide().focus, .001f)
    }

    @Test fun theDropletJoinsNearSettingsAndPartsAgain() {
        val m = dock()
        m.down(36.0)
        m.drag(100.0, 0.0); m.run(.6)
        assertFalse("apart at Activity", m.pose().joined)
        val apart = m.pose().dropR
        m.drag(m.centre(3), 12.0); m.run(.6)
        val near = m.pose()
        assertTrue("joined at Settings", near.joined)
        assertTrue("leans in", near.dropR < apart - 5f)
        assertTrue("grows a little", near.r > s.r * 1.03f)
        assertTrue("follows down", near.dropY > 2f)
        m.drag(m.centre(3), -12.0); m.run(.6)
        assertTrue("and up", m.pose().dropY < -2f)
        m.drag(m.centre(1), 0.0); m.run(.6)
        assertFalse("parts on the way back", m.pose().joined)
        m.drag(m.centre(3), 0.0); m.run(.6)
        m.up(3); m.run(2.0)
        assertTrue(m.settled())
        assertEquals("back in place", s.dropX, m.pose().dropR, .01f)
        assertFalse(m.pose().joined)
    }

    @Test fun rapidNewsBuildsOnItselfAndStaysBounded() {
        fun top(times: Int): Float {
            val m = dock()
            var most = 0f
            repeat(times) { m.pulse(); m.run(.1) { p -> most = maxOf(most, p.r) } }
            m.run(3.0) { p -> most = maxOf(most, p.r) }
            assertTrue(m.settled())
            assertEquals(s.r, m.pose().r, .001f)
            return most
        }
        val one = top(1)
        assertTrue("one swells, $one", one > s.r * 1.05f)
        assertTrue("three swell more", top(3) > one)
        assertTrue("never past a fifth", top(12) <= s.r * 1.2001f)
    }

    @Test fun newsWhileGrowingNeverRestartsIt() {
        val m = dock()
        m.grow()
        assertEquals(DockPose.ABSORB, m.birth, 0f)
        m.run(.6)
        val at = m.birth
        m.grow(); m.pulse()
        assertEquals(at, m.birth, 0f)
        m.run(3.0)
        assertTrue(m.settled())
    }

    /** Growing while a finger holds Settings: no jump in the droplet from one frame to the next. */
    @Test fun growingWhileHeldNeverJumps() {
        val m = dock()
        m.down(200.0); m.drag(m.centre(3), 10.0); m.run(1.0)
        m.grow()
        var last = m.pose()
        repeat(280) {
            m.advance(1 / 120.0)
            val p = m.pose()
            if (p.r > 1f && last.r > 1f) assertTrue("jumps at ${m.birth}", abs(p.dropR - last.dropR) < 8f && abs(p.dropY - last.dropY) < 2f)
            assertTrue("size jumps at ${m.birth}", abs(p.r - last.r) < 2.5f)
            last = p
        }
    }

    @Test fun waitingHoldsTheDropInTheDock() {
        val m = dock()
        m.birth = 0f; m.waiting = true
        m.run(1.0)
        assertEquals(0f, m.birth, 0f)
        assertTrue("no frames are drawn meanwhile", m.settled())
        m.waiting = false
        assertFalse(m.settled())
    }

    @Test fun reducedMotionOnlyMovesTheLight() {
        val m = dock()
        m.setReduce(true)
        m.down(30.0); m.drag(230.0, 12.0); m.grow(); m.pulse(); m.advance(.1)
        val g = m.glide()
        assertEquals(0f, g.pressure + abs(g.tilt) + g.link + g.relay + g.pulse, 0f)
        assertEquals(DockPose.REST, m.birth, 0f)
        m.up(3)
        assertEquals("at once", m.centre(3).toFloat(), m.glide().focus, .001f)
        assertTrue(m.settled())
    }

    @Test fun glyphsStayReadable() {
        for (f in 0..254 step 4) for (x in 0..254 step 4) {
            val g = Glide(61f, f.toFloat(), f.toFloat(), 1.12f, 1f)
            assertTrue(g.iconScale(x.toFloat()) in .85f..1.24f)
            assertTrue(g.labelScale(x.toFloat()) in .94f..1.05f)
            assertTrue(abs(g.at(x.toFloat()).shift) < 9f)
        }
    }

    @Test fun aClosingListLetsGoOfTheTouches() {
        val m = dock()
        assertFalse(m.taken)
        m.show(true); assertTrue("at once", m.taken); m.run(1.0); assertTrue(m.taken)
        m.show(false); m.run(.1); assertTrue("still in the way", m.taken)
        m.run(.2); assertFalse("within 0.3 s", m.taken); assertTrue("though not gone yet", m.opening > 0f)
        m.scrub(.05f); assertTrue("a finger pulls it", m.taken)
    }
}
