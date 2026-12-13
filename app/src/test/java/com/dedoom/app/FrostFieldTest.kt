package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The swipe's frost field: one continuous wipe, no pile-up on reversal, smooth refrost. */
class FrostFieldTest {
    private val cell = 8f
    private val radius = 115f // 46 dp at 2.5 px/dp

    private fun field() = FrostField(cell).apply { resize(1080, 2400) }

    /** Plays a finger path the way BgMotion does: one stroke from each position to the next. */
    private fun FrostField.drag(path: List<Pair<Float, Float>>) {
        for (i in 1 until path.size) {
            val (ax, ay) = path[i - 1]
            val (bx, by) = path[i]
            stroke(ax, ay, bx, by, radius, 1f)
        }
    }

    @Test
    fun aFastSwipeIsOneUnbrokenStroke() {
        // A fast flick: only a few far-apart move events (~140 px each).
        val f = field()
        f.drag(listOf(900f to 1300f, 760f to 1300f, 620f to 1310f, 480f to 1320f, 340f to 1320f, 200f to 1320f))
        // Along the whole path, every pixel step is fully wiped: no gaps, dots or beads between events.
        var x = 200f
        while (x <= 900f) {
            val y = 1300f + (900f - x) / 700f * 20f
            assertEquals("gap at x=$x", 1f, f.at(x, y), 0.02f)
            x += 2f
        }
    }

    @Test
    fun theEdgeIsSoftAndEvenAlongThePath() {
        val f = field()
        f.drag((0..70).map { (900f - it * 10f) to 1300f })
        // Across the path the value eases out to nothing at the radius...
        assertEquals(1f, f.at(500f, 1300f), 0.02f)
        assertTrue(f.at(500f, 1300f + radius * 0.75f) in 0.05f..0.95f)
        assertEquals(0f, f.at(500f, 1300f + radius + cell * 2), 0f)
        // ...and the same profile holds everywhere along it (no circles stamped at the events).
        for (dy in listOf(30f, 60f, 80f, 100f)) {
            val ref = f.at(520f, 1300f + dy)
            for (x in 300..800 step 3) assertEquals("x=$x dy=$dy", ref, f.at(x.toFloat(), 1300f + dy), 0.06f)
        }
    }

    @Test
    fun aReversalFoldsBackWithoutPilingUp() {
        val f = field()
        val out = (0..50).map { (900f - it * 12f) to 1300f }
        val back = (0..40).map { (300f + it * 12f) to (1300f + it * 0.5f) }
        f.drag(out + back)
        for (v in f.values) assertTrue(v <= 1f)
        // Where the way back runs over the way out it is one wipe, not a second, stronger trail.
        val before = f.values.copyOf()
        f.drag(back)
        assertTrue(before.contentEquals(f.values))
    }

    @Test
    fun theTrailRefrostsEdgesFirstThenCloses() {
        val f = field()
        f.drag((0..40).map { (900f - it * 10f) to 1300f })
        val centre = f.at(700f, 1300f)
        val edge = f.at(700f, 1300f + radius * 0.8f)
        f.refrost(edge) // exactly enough for the soft edge to close
        assertEquals(0f, f.at(700f, 1300f + radius * 0.8f), 0f)
        assertEquals(centre - edge, f.at(700f, 1300f), 0.001f)
        f.refrost(1f)
        assertTrue(f.isEmpty)
        for (v in f.values) assertEquals(0f, v, 0f)
    }

    @Test
    fun closingFoldsIntoTheValues() {
        val f = field()
        f.drag(listOf(800f to 1000f, 400f to 1000f))
        f.scale(0.5f)
        assertEquals(0.5f, f.at(600f, 1000f), 0.01f)
        f.scale(0f)
        assertTrue(f.isEmpty)
    }

    @Test
    fun picturesAreOpaqueGrey() {
        val f = field()
        f.drag(listOf(800f to 1000f, 400f to 1000f))
        val px = IntArray(f.cols * f.rows)
        f.toPixels(px)
        val c = px[(1000f / cell).toInt() * f.cols + (600f / cell).toInt()]
        assertEquals(0xFFFFFFFF.toInt(), c)
        assertEquals(0xFF000000.toInt(), px[0])
    }
}
