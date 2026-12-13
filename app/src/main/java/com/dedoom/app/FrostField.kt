package com.dedoom.app

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The swipe's frost deformation (0.3.3 wallpaper fix): one low-resolution field over the wallpaper,
 * each cell holding how far the frost is wiped away there (0 = frosted, 1 = fully clear). The finger
 * paints a continuous soft stroke into it (each move joins the last position to the new one, so
 * there are no separate spots, gaps or dots, however fast the finger moves); the strongest value
 * wins, so a stroke that crosses itself or reverses never piles up; and the whole field refrosts at
 * one steady rate, so the trail behind the finger closes smoothly and its soft edges close first.
 *
 * Pure Kotlin (no Android): coordinates are wallpaper pixels, [cell] pixels per cell.
 */
internal class FrostField(val cell: Float) {
    var cols = 0; private set
    var rows = 0; private set
    var values = FloatArray(0); private set

    /** Bounding box of the non-zero cells, inclusive; empty when [x0] > [x1]. */
    var x0 = 0; private set
    var y0 = 0; private set
    var x1 = -1; private set
    var y1 = -1; private set

    val isEmpty: Boolean get() = x0 > x1 || y0 > y1

    /** Sizes the field for a [w]×[h] px wallpaper (clears it when the size changes). */
    fun resize(w: Int, h: Int) {
        val c = ceil(w / cell).toInt().coerceAtLeast(1) + 1
        val r = ceil(h / cell).toInt().coerceAtLeast(1) + 1
        if (c == cols && r == rows) return
        cols = c; rows = r
        values = FloatArray(c * r)
        x0 = 0; y0 = 0; x1 = -1; y1 = -1
    }

    fun clear() {
        if (!isEmpty) for (y in y0..y1) java.util.Arrays.fill(values, y * cols + x0, y * cols + x1 + 1, 0f)
        x0 = 0; y0 = 0; x1 = -1; y1 = -1
    }

    /**
     * Wipes a soft stroke of [radius] px from ([ax], [ay]) to ([bx], [by]) px, [strength] 0..1 at its
     * centre line, easing to nothing at the edge. Keeps the stronger of old and new in every cell.
     */
    fun stroke(ax: Float, ay: Float, bx: Float, by: Float, radius: Float, strength: Float) {
        if (cols == 0 || strength <= 0f || radius <= 0f) return
        val r = radius / cell
        val pax = ax / cell; val pay = ay / cell
        val pbx = bx / cell; val pby = by / cell
        val cx0 = max(0, floor(min(pax, pbx) - r).toInt())
        val cy0 = max(0, floor(min(pay, pby) - r).toInt())
        val cx1 = min(cols - 1, ceil(max(pax, pbx) + r).toInt())
        val cy1 = min(rows - 1, ceil(max(pay, pby) + r).toInt())
        if (cx0 > cx1 || cy0 > cy1) return
        val dx = pbx - pax
        val dy = pby - pay
        val len2 = dx * dx + dy * dy
        val inner = r * INNER
        for (y in cy0..cy1) {
            val py = y + 0.5f
            val row = y * cols
            for (x in cx0..cx1) {
                val px = x + 0.5f
                val h = if (len2 > 1e-6f) (((px - pax) * dx + (py - pay) * dy) / len2).coerceIn(0f, 1f) else 0f
                val ex = px - (pax + dx * h)
                val ey = py - (pay + dy * h)
                val d = sqrt(ex * ex + ey * ey)
                if (d >= r) continue
                val t = ((d - inner) / (r - inner)).coerceIn(0f, 1f)
                val v = strength * (1f - t * t * (3f - 2f * t))
                if (v > values[row + x]) values[row + x] = v
            }
        }
        if (isEmpty) { x0 = cx0; y0 = cy0; x1 = cx1; y1 = cy1 } else {
            x0 = min(x0, cx0); y0 = min(y0, cy0); x1 = max(x1, cx1); y1 = max(y1, cy1)
        }
    }

    /** Refrosts every cell by [amount] (all at the same rate) and shrinks the box to what is left. */
    fun refrost(amount: Float) {
        if (isEmpty) return
        var nx0 = Int.MAX_VALUE; var ny0 = Int.MAX_VALUE; var nx1 = -1; var ny1 = -1
        for (y in y0..y1) {
            val row = y * cols
            for (x in x0..x1) {
                val v = values[row + x]
                if (v <= 0f) continue
                val n = v - amount
                if (n <= 0f) { values[row + x] = 0f; continue }
                values[row + x] = n
                if (x < nx0) nx0 = x
                if (x > nx1) nx1 = x
                if (y < ny0) ny0 = y
                if (y > ny1) ny1 = y
            }
        }
        if (nx1 < 0) { x0 = 0; y0 = 0; x1 = -1; y1 = -1 } else { x0 = nx0; y0 = ny0; x1 = nx1; y1 = ny1 }
    }

    /** Multiplies every cell by [k] (folds a closing field's fade into its values). */
    fun scale(k: Float) {
        if (isEmpty) return
        if (k <= 0f) { clear(); return }
        for (y in y0..y1) {
            val row = y * cols
            for (x in x0..x1) values[row + x] *= k
        }
    }

    /** Writes the field as opaque grey pixels (value in every channel) into [out] (cols × rows). */
    fun toPixels(out: IntArray) {
        java.util.Arrays.fill(out, 0, cols * rows, OPAQUE_BLACK)
        if (isEmpty) return
        for (y in y0..y1) {
            val row = y * cols
            for (x in x0..x1) {
                val v = values[row + x]
                if (v <= 0f) continue
                val g = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
                out[row + x] = OPAQUE_BLACK or (g shl 16) or (g shl 8) or g
            }
        }
    }

    fun at(x: Float, y: Float): Float {
        val cx = (x / cell).toInt()
        val cy = (y / cell).toInt()
        if (cx < 0 || cy < 0 || cx >= cols || cy >= rows) return 0f
        return values[cy * cols + cx]
    }

    private companion object {
        /** The stroke is fully strong inside this share of its radius, then eases out to the edge. */
        const val INNER = 0.18f
        const val OPAQUE_BLACK = 0xFF shl 24
    }
}
