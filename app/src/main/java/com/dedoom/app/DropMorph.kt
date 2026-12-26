package com.dedoom.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The drop at [t] of its way into the card (0 the drop at [from], 1 the card at [to]), in dp: the approved
 * preview's liquid(). The glass spreads sideways first and swings past a little before it settles, its corners
 * bend while it travels, and the symbol rides a curve into the card's corner. Every value comes from [t] alone,
 * so it can turn back anywhere and Back runs the same way. Unit-tested in DropMorphTest.
 */
class DropMorph(from: Rect, to: Rect, t: Float, bolt: Boolean) {
    private val t = t.coerceIn(0f, 1f)
    private val sign = if (bolt) 1f else -1f
    val travel = ease(this.t)
    private val swell = sin(this.t * PI.toFloat())
    private val spread = 1 - (1 - this.t).pow(3)
    private val rise = ease(min(1f, this.t * 1.34f))

    val skin: Rect = run {
        val w = from.width + (to.width - from.width) * spread + sin(this.t * 2 * PI.toFloat()) * swell * 9
        val h = from.height + (to.height - from.height) * rise + sin(this.t * 2.3f * PI.toFloat()) * swell * 11
        val left = (from.center.x - to.center.x) * (1 - spread) + (to.width - w) / 2 - sign * 5 * swell
        val top = (from.center.y - to.center.y) * (1 - rise) + (to.height - h) / 2 - 7 * swell
        Rect(Offset(to.left + left, to.top + top), Size(w, h))
    }

    /** Top left, top right, bottom right, bottom left: across, and the same turned round for down. */
    val corners: FloatArray = run {
        val round = 43 - 14 * travel
        val bend = 18 * swell
        val a = floatArrayOf(round + bend, round - bend * .35f, round + bend * .7f, round + bend * 1.5f)
        if (bolt) a.reversedArray() else a
    }

    /** The reflection that passes over the glass: how far along (of its width) and how bright. */
    val glide = -.48f + 1.16f * this.t
    val gloss = swell * .6f

    private val arc = sin(travel * PI.toFloat())
    private val drop = if (bolt) 14 else 4

    /** The symbol from [a] on the drop to [b] in the card's header: its centre, size and turn. */
    fun symbol(a: Rect, b: Rect): Rect {
        val x = b.center.x + (a.center.x - b.center.x) * (1 - travel) - sign * 23 * arc
        val y = b.center.y + (a.center.y - b.center.y) * (1 - travel) - drop * arc
        fun size(from: Float, to: Float) = to * (1 + (from / to - 1) * (1 - travel) + .18f * arc)
        val w = size(a.width, b.width)
        val h = size(a.height, b.height)
        return Rect(Offset(x - w / 2, y - h / 2), Size(w, h))
    }

    val turn = sign * -11 * arc
    val lift = arc

    /** The tint and blur over the screen ([veil]), and how far the page behind steps back. */
    val veil = veil(this.t)
    val pageScale = pageScale(travel)

    /** Card glass over the drop's own clear glass: they trade places as it leaves, so nothing jumps. */
    val body = ease(this.t / .14f)

    /** The card's [i]th part. */
    fun part(i: Int) = ease((this.t - .38f - min(3, i) * .05f) / .4f)

    companion object {
        const val OPEN_MS = 670
        const val CLOSE_MS = 490
        const val HOLD_MS = 420L
        /** A finger that moves further (dp) didn't mean to hold. */
        const val STRAY = 14f

        fun pageScale(travel: Float) = 1 - .029f * travel
        fun veil(t: Float) = ease(t / .82f)

        fun ease(v: Float): Float = v.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

        /** The clock of the whole way: slow, fast, slow. */
        fun pace(v: Float): Float = v.coerceIn(0f, 1f).let { if (it < .5f) 2 * it * it else 1 - 2 * (1 - it) * (1 - it) }

        /** Turning back halfway takes its share of the time, at least a fifth. */
        fun ms(open: Boolean, from: Float): Int =
            ((if (open) OPEN_MS else CLOSE_MS) * abs((if (open) 1f else 0f) - from).coerceIn(.2f, 1f)).toInt()

        /** The card's top (dp): around the dashboard, always clear of the status bar, and of the dock while it fits. */
        fun top(box: Rect, h: Float, roof: Float, floor: Float): Float =
            maxOf(roof, min(floor - h, box.center.y - h / 2 + 18))
    }
}

/** The water in a tapped drop, [p] of its 700 ms: squash, wobble, settle. */
class DropRipple(p: Float) {
    val scaleX: Float
    val scaleY: Float
    val turn: Float
    /** Corner sizes in parts of the drop, clockwise from the top left. */
    val corners: FloatArray
    val glintTurn: Float
    val glintAlpha: Float

    init {
        val i = AT.indexOfLast { it <= p }.coerceIn(0, AT.size - 2)
        val k = settle(((p - AT[i]) / (AT[i + 1] - AT[i])).coerceIn(0f, 1f))
        val a = KEYS[i]
        val b = KEYS[i + 1]
        fun v(n: Int) = a[n] + (b[n] - a[n]) * k
        scaleX = v(0); scaleY = v(1); turn = v(2)
        corners = floatArrayOf(v(3), v(4), v(5), v(6))
        val g = if (p < .4f) out(p / .4f) else 1 - out((p - .4f) / .6f)
        glintTurn = -32 + 60 * g
        glintAlpha = 1 - .4f * g
    }

    companion object {
        const val MS = 700
        private val AT = floatArrayOf(0f, .16f, .39f, .61f, .8f, 1f)
        private val REST = floatArrayOf(1f, 1f, 0f, .5f, .5f, .5f, .5f)
        private val KEYS = arrayOf(
            REST,
            floatArrayOf(1.12f, .89f, 0f, .45f, .53f, .46f, .52f),
            floatArrayOf(.92f, 1.09f, -7f, .56f, .44f, .54f, .46f),
            floatArrayOf(1.05f, .96f, 5f, .48f, .55f, .44f, .52f),
            floatArrayOf(.98f, 1.02f, 0f, .5f, .5f, .5f, .5f),
            REST,
        )
        private val curve = androidx.compose.animation.core.CubicBezierEasing(.24f, .77f, .26f, 1f)
        private fun settle(v: Float) = if (v <= 0f) 0f else if (v >= 1f) 1f else curve.transform(v)
        private fun out(v: Float) = v.coerceIn(0f, 1f).let { 1 - (1 - it) * (1 - it) }
    }
}
