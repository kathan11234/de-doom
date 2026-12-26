package com.dedoom.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * A dashboard control at [t] of its way into its card (0 the control at [from], 1 the card at [to]), in dp: the
 * approved preview's liquid(). The glass spreads sideways first and swings past a little before it settles, its
 * corners bend while it travels, and the symbol (or, [time], the time) rides a curve into the card's corner.
 * Every value comes from [t] alone, so it can turn back anywhere and closing runs the same way. [right]: it goes to
 * the card's right corner. Unit-tested in DropMorphTest.
 */
class DropMorph(from: Rect, to: Rect, t: Float, right: Boolean, private val time: Boolean = false) {
    private val t = t.coerceIn(0f, 1f)
    private val sign = if (right) 1f else -1f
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
        val start = from.height / 2
        val round = start + (CARD_CORNER - start) * travel
        val bend = 18 * swell
        val a = floatArrayOf(round + bend, round - bend * .35f, round + bend * .7f, round + bend * 1.5f)
        if (right) a.reversedArray() else a
    }

    /** The reflection that passes over the glass: how far along (of its width) and how bright. */
    val glide = -.48f + 1.16f * this.t
    val gloss = swell * .6f

    private val arc = sin(travel * PI.toFloat())
    private val drop = if (right) 14 else 4

    /** The symbol or time from [a] on the control to [b] in the card's header: its centre, size and turn. */
    fun symbol(a: Rect, b: Rect): Rect {
        val x = b.center.x + (a.center.x - b.center.x) * (1 - travel) - sign * 23 * arc
        val y = b.center.y + (a.center.y - b.center.y) * (1 - travel) - drop * arc
        val more = (if (time) .04f else .18f) * arc
        fun size(from: Float, to: Float) = to * (1 + (from / to - 1) * (1 - travel) + more)
        val w = size(a.width, b.width)
        val h = size(a.height, b.height)
        return Rect(Offset(x - w / 2, y - h / 2), Size(w, h))
    }

    val turn = sign * (if (time) -3 else -11) * arc

    /** The tint and blur over the screen ([veil]), and how far the page behind steps back. */
    val veil = veil(this.t)
    val pageScale = pageScale(travel)

    /** Card glass over the control's own clear glass: they trade places as it leaves, so nothing jumps. */
    val body = ease(this.t / .14f)

    /** The card's [i]th part. */
    fun part(i: Int) = ease((this.t - .38f - min(3, i) * .05f) / .4f)

    companion object {
        const val OPEN_MS = 360
        const val CLOSE_MS = 260
        /** Held this long, the card shows for as long as the finger stays. */
        const val HOLD_MS = 320L
        /** A finger that moved further (dp) is dragging: neither a tap nor a hold any more. */
        const val STRAY = 14f
        const val CARD_CORNER = 29f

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

/**
 * A control's glass under a finger (dp): it leans after the finger, stretches, and springs back when let go (the
 * approved preview's glassDrop()). The step is exact for any frame length. Unit-tested in DropMorphTest.
 */
class DropPull(private val round: Boolean) {
    private val at = FloatArray(3)
    private val speed = FloatArray(3)
    private val to = FloatArray(3)
    private var held = false

    /** The finger is [x], [y] from the control's centre. */
    fun pull(x: Float, y: Float) {
        held = true
        to[0] = 10 * tanh(x / if (round) 21 else 33)
        to[1] = (if (round) 9 else 6) * tanh(y / 18)
        to[2] = -.36f + abs(x) / 100
    }

    /** Let go: back to the middle with a wobble. */
    fun release() {
        if (!held) return
        held = false
        speed[0] += to[0] * 8
        speed[1] += to[1] * 8
        speed[2] += 26 + abs(to[0]) * .85f
        to.fill(0f)
    }

    fun rest() {
        held = false
        at.fill(0f); speed.fill(0f); to.fill(0f)
    }

    /** [seconds] on. False once it has settled. */
    fun step(seconds: Float): Boolean {
        val dt = seconds.coerceIn(0f, 1 / 30f)
        val fall = exp(-dt * DECAY)
        val c = cos(dt * SWING)
        val s = sin(dt * SWING)
        for (i in 0..2) {
            val off = at[i] - to[i]
            val v = speed[i]
            at[i] = to[i] + fall * (off * c + (v + DECAY * off) * s / SWING)
            speed[i] = fall * (v * c - ((DECAY * DECAY + SWING * SWING) * off + DECAY * v) * s / SWING)
        }
        val moving = (0..2).any { abs(at[it] - to[it]) > .01f || abs(speed[it]) > .1f }
        if (!moving && !held) rest()
        return moving
    }

    val still get() = !held && at.all { it == 0f }
    val x get() = at[0]
    val y get() = at[1]
    private val stretch get() = .13f * tanh(at[2])
    val wide get() = 1 + stretch
    val tall get() = 1 - stretch * .9f
    val tilt get() = at[0] * at[1] * .065f
    /** How much of the way the symbol or the words go along. */
    val follow = if (round) .88f else .68f
    /** Where the reflection sits, across the glass. */
    val light get() = ((if (round) 31 else 28) + at[0] * 2.8f).coerceIn(12f, 80f) / 100

    /** Corner widths clockwise from the top left (dp); down they are half the height. */
    val corners: FloatArray
        get() {
            val r = if (round) 27 else 22
            val bend = 6 * tanh(at[0] / 8)
            val lift = 4 * tanh(at[1] / 6)
            return floatArrayOf(r + bend + lift, r - bend + lift, r - bend - lift, r + bend - lift)
        }

    private companion object {
        const val DECAY = 9f
        const val SWING = 19f
    }
}

/** What the four controls do by themselves, from one clock in ms: a small ripple now and then, light that drifts, a pulse. */
object DropIdle {
    /** Every 10 s, one control after the other: across and down. */
    fun ripple(place: Int, ms: Long): Pair<Float, Float> {
        val v = Math.floorMod(ms - place * 650L, 10_000L) / 10_000f
        if (v >= .08f) return 1f to 1f
        val i = AT.indexOfLast { it <= v }.coerceIn(0, AT.size - 2)
        val k = DropMorph.ease((v - AT[i]) / (AT[i + 1] - AT[i]))
        return X[i] + (X[i + 1] - X[i]) * k to Y[i] + (Y[i + 1] - Y[i]) * k
    }

    private val AT = floatArrayOf(0f, .03f, .05f, .08f)
    private val X = floatArrayOf(1f, 1.035f, .99f, 1f)
    private val Y = floatArrayOf(1f, .975f, 1.025f, 1f)

    /** The light on a pill, 0 left to 1 right and back, 5 s each way. */
    fun sheen(place: Int, ms: Long): Float = there(ms + place * 1500L, 10_000L)

    /** An active symbol's brightness, 3 s a pulse; the moon starts nearer its brightest. */
    fun pulse(place: Int, ms: Long): Float = .74f + .26f * there(ms + place * 700L, 3000L)

    private fun there(ms: Long, whole: Long): Float {
        val v = Math.floorMod(ms, whole) * 2f / whole
        return DropMorph.ease(if (v < 1) v else 2 - v)
    }
}
