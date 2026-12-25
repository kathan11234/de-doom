package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class NowBellTest {
    private fun size(screen: Float, font: Float = 1f): DockSize {
        val w = DockSize.width(screen, font)
        return DockSize(DockSize.x(screen, w), w, 54f)
    }
    private val s = size(393f)
    private val screens = listOf(320f, 360f, 393f, 412f, 800f)

    @Test fun restsAsInThePreview() {
        assertEquals(254f, s.w, 0f)
        assertEquals(25.1f, s.x, 0.1f)
        val p = DockPose(s, DockPose.REST)
        assertEquals(31f, p.start, 0f)
        assertEquals(s.w - 31f, p.end, 0.001f)
        assertEquals(0f, p.lift, 0f)
        assertEquals(287f * s.unit, p.dropR, 0.01f)
        assertEquals(28.3f, p.r, 0f)
        assertEquals(1f, p.face, 0f)
        assertFalse(p.joined)
    }

    @Test fun theDropGrowsJoinedPinchesOffAndBouncesOnce() {
        assertEquals("nothing outside the pill yet", 0f, DockPose(s, 0f).r, 0f)
        val grown = DockPose(s, 0.6f)
        assertTrue("stretched, narrowed and lifted", grown.end > s.w - 31f && grown.rad < 27f && grown.lift < -3f)
        val poses = (0..200).map { DockPose(s, it / 100f) }
        val apart = poses.indexOfFirst { !it.joined }
        assertTrue("the neck snaps around 0.9 s, not $apart", apart in 80..100)
        assertTrue("never joined again", poses.drop(apart).none { it.joined })
        assertTrue("the pill recoils", poses.drop(apart).any { it.start < 30f })
        val over = poses.maxOf { it.dropR } - s.dropX
        assertTrue("overshoots a little, $over", over in 3f..8f)
    }

    /** The whole timeline is continuous, from the resting drop drawn in to the new one at rest. */
    @Test fun nothingJumps() {
        var last = DockPose(s, DockPose.REST)
        var t = DockPose.ABSORB
        while (t <= DockPose.REST + 0.01f) {
            val p = DockPose(s, t)
            fun near(a: Float, b: Float, what: String, by: Float) = assertTrue("$what jumps at $t: $a to $b", abs(a - b) < by)
            // An empty drop may be anywhere.
            if (p.r > 1f && last.r > 1f) near(last.dropR, p.dropR, "drop", 8f)
            near(last.r, p.r, "size", 2f); near(last.end, p.end, "pill", 6f); near(last.rad, p.rad, "height", 1f)
            near(last.lift, p.lift, "lift", 1f); near(last.dropY, p.dropY, "height of the drop", 1.5f); near(last.face, p.face, "icon", 0.15f)
            last = p
            t += 0.01f
        }
    }

    @Test fun theDropStaysClearOfThePillAndTheScreenEdge() {
        for (screen in screens) for (font in listOf(1f, 1.3f, 2f)) {
            val z = size(screen, font)
            assertTrue("tabs keep room on $screen", (z.w - 10f) / 4f >= 52f)
            for (t in 0..200) {
                val p = DockPose(z, t / 100f)
                assertTrue("inside the screen at $t on $screen x$font", z.x + p.dropR + p.r <= screen - 4f)
            }
            // Held at Settings through the hardest pulse, it may touch the pill but never the edge.
            val g = Glide((z.w - 10f) / 4f, z.w, z.w, 1f, 1f, 1f, 1f, 1f, .2f)
            for (tilt in listOf(-1f, 0f, 1f)) {
                val p = DockPose(z, DockPose.REST, g = g.copy(tilt = tilt))
                assertTrue("clear of the edge on $screen x$font", z.x + p.dropR + p.r <= screen - 4f)
            }
            val alone = DockPose(z, DockPose.REST, g = g.copy(link = 0f, relay = 0f, pressure = 0f))
            assertTrue("a pulse alone never joins them", !alone.joined)
        }
    }

    @Test fun swapTradesTheSizes() {
        val open = DockPose(s, DockPose.REST, swap = 1f)
        assertEquals("the pill is a circle", open.start, open.end, 0.01f)
        assertEquals("the drop keeps its right end", s.dropX, open.dropR, 0f)
        assertEquals(DockPose.SWAP_GAP, (open.dropL - open.r) - (open.end + open.rad), 0.01f)
        assertFalse(open.joined)
        assertTrue("a neck on the way", DockPose(s, DockPose.REST, swap = 0.5f).joined)
    }

    @Test fun outlinesFollowTheGlass() {
        assertEquals("pill and drop", 2, DockPose(s, DockPose.REST).outlines().size)
        assertEquals("one piece while it grows", 1, DockPose(s, 0.6f).outlines().size)
        assertEquals("no drop yet", 1, DockPose(s, 0f).outlines().size)
        for (t in listOf(0f, 0.6f, 0.85f, 2f)) {
            val p = DockPose(s, t)
            for (ring in p.outlines()) for (i in ring.indices step 2) assertEquals(0f, p.distance(ring[i], ring[i + 1]), 0.1f)
        }
    }

    @Test fun clocks() {
        assertEquals("24:13", DropFace.clock((24 * 60 + 13) * 1000L))
        assertEquals("09:59", DropFace.clock(599_999))
        assertEquals("00:00", DropFace.clock(-5000))
        assertEquals("1:02:10", DropFace.clock(3_730_000))
        assertEquals("30", DropFace.brief(29 * 60_000L + 1000))
        assertEquals("60", DropFace.brief(3_600_000))
        assertEquals("1h+", DropFace.brief(3_601_000))
        assertEquals("59s", DropFace.brief(59_000))
    }

    @Test fun ringDrains() {
        assertEquals(0.5f, DropFace.ring(500, 1000, 2000), 0.001f)
        assertEquals("no start known: part of an hour", 0.25f, DropFace.ring(900_000, 0, 5_000_000), 0.001f)
        assertEquals(1f, DropFace.ring(9_000_000, 0, 9_000_000), 0f)
    }

    @Test fun largeTextOnASmallPhoneKeepsBothSidesFree() {
        for (screen in screens) for (font in listOf(1f, 1.3f, 2f)) {
            val z = size(screen, font)
            assertTrue("left on $screen x$font", z.x >= 8f)
            assertTrue("right on $screen x$font", z.x + z.right <= screen - 8f)
        }
    }

    /** The preview's times: the icon comes from 0.69 s on, when the drop is nearly clear of the pill. */
    @Test fun theIconComesAfterTheDrop() {
        assertEquals(0f, DockPose(s, .69f).face, 0f)
        assertEquals(1f, DockPose(s, .92f).face, .001f)
    }
}
