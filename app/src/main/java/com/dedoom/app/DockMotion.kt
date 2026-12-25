package com.dedoom.app

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/*
 * How the dock's glass moves (Dec 2026, the approved "Original refraction" preview, its mode 'prism').
 * Which tab a touch means is [PillSim]'s; this is only what is seen: a lens that travels with the finger
 * inside a nearly still pill, and the droplet that leans to the dock near its right end, joins it through a
 * narrow bridge and springs back. Plain Kotlin, unit-tested in DockMotionTest. Lengths in dp, from the pill's left edge.
 */

/**
 * The motion at one moment. [pressure]: how much the lens is there; [tilt] -1..1 the finger's way up or down;
 * [drift] its direction; [finger] where the lens is; [focus] the light on the chosen tab; [link] and [relay]:
 * how far the droplet is drawn in; [pulse] its swell. The default is the dock at rest.
 */
data class Glide(
    val cell: Float = 61f,
    val finger: Float = 0f,
    val focus: Float = 0f,
    val pressure: Float = 0f,
    val tilt: Float = 0f,
    val drift: Float = 0f,
    val link: Float = 0f,
    val relay: Float = 0f,
    val pulse: Float = 0f,
) {
    /** What the lens does to the pill at one x: [y] and [thickness] in dp, the rest for the glyph there. */
    class Bend(val y: Float, val thickness: Float, val slope: Float, val shift: Float, val stretch: Float, val bend: Float)

    /** The preview's profile(); the shader has the same lines. */
    fun at(x: Float): Bend {
        val p = pressure.coerceIn(0f, 1.12f)
        val a = (x - finger) / cell
        val local = bell(a * .9f)
        val ring = bell((abs(a) - .68f) * 4f)
        return Bend(
            y = tilt.coerceIn(-1f, 1f) * p * 3f * local,
            thickness = p * (2f * local - 1.5f * ring),
            slope = .12f * p * a * local,
            shift = -9f * p * a * local,
            stretch = 1f + p * (.27f * local - .09f * ring),
            bend = p * (local - .35f * ring),
        )
    }

    /** An icon's scale at [x]; the chosen tab's is a little larger. */
    fun iconScale(x: Float): Float = (at(x).stretch + .035f * bell((x - focus) / cell)).coerceIn(.85f, 1.24f)
    fun labelScale(x: Float): Float = (1f + .025f * at(x).bend).coerceIn(.94f, 1.05f)
    fun angle(x: Float): Float = (at(x).slope * 11f).coerceIn(-8f, 8f)

    companion object {
        fun bell(x: Float): Float = exp(-x * x)
    }
}

/** The springs behind [Glide], and the droplet's own timeline ([DockPose]). Fed by the dock, stepped by its frame loop. */
class DockMotion(private val n: Int) {
    private val pressure = PillSim.Spring(0.0)
    private val tilt = PillSim.Spring(0.0)
    private val drift = PillSim.Spring(0.0)
    private val focus = PillSim.Spring(0.0)
    private val link = PillSim.Spring(0.0).apply { set(0.0, 265.0, .78) }
    private val relay = PillSim.Spring(0.0).apply { set(0.0, 155.0, .8) }
    private val pulse = PillSim.Spring(0.0).apply { set(0.0, 160.0, .72) }
    private val springs = listOf(pressure, tilt, drift, focus, link, relay, pulse)
    private val list = PillSim.Spring(0.0)

    private var w = 0.0
    private var cell = 61.0
    private var finger = 0.0
    private var last = 0.0
    private var held = false
    private var arrival = 0.0
    private var reduce = false

    /** Seconds on the droplet's timeline: [DockPose.ABSORB] .. [DockPose.REST]. */
    var birth: Float = DockPose.REST
    /** How far the droplet has become the list of notifications (NoticePose): 0 the droplet, 1 the open list. */
    val opening: Float get() = list.x.toFloat().coerceIn(0f, 1f)
    /** The list has the touches: open, on its way there or pulled, and while closing until it is nearly the droplet again. */
    val taken: Boolean get() = list.t > 0.0 || opening > LET_GO
    /** The first screen is still being built: the droplet's timeline stands still. */
    var waiting = false

    fun centre(i: Int): Double = PillSim.PAD + cell * (i + .5)

    fun layout(width: Double, selected: Int) {
        if (width == w || width <= 0.0) return
        w = width
        cell = (w - 2 * PillSim.PAD) / n
        finger = centre(selected)
        focus.snap(finger)
    }

    fun setReduce(on: Boolean) {
        reduce = on
        if (!on) return
        for (s in springs) if (s !== focus) s.snap(0.0)
        focus.snap(focus.t)
        list.snap(list.t)
        arrival = 0.0
        waiting = false
        birth = DockPose.REST
    }

    fun down(x: Double) {
        if (w <= 0.0) return
        held = true
        finger = x.coerceIn(0.0, w)
        last = x
        if (reduce) return
        pressure.set(.32, 520.0, .83)
        relay.set(.38, 180.0, .8)
        link.set(ease((finger / w - .45) / .48) * .45, 265.0, .78)
    }

    /** A held drag at [x], [dy] below where it began. */
    fun drag(x: Double, dy: Double) {
        if (!held) return
        val delta = x - last
        last = x
        finger = x.coerceIn(0.0, w)
        focus.snap(finger)
        if (reduce) return
        tilt.set(PillSim.rubberS(dy, 28.0) / 28.0, 780.0, .81)
        if (abs(delta) > .05) {
            val way = (delta / 3.0).coerceIn(-1.0, 1.0)
            if (way * drift.x < 0) drift.v += way * 12.0
            drift.set(way, 730.0, .82)
        }
        pressure.set(1.0, 690.0, .86)
        pressure.x = max(.74, pressure.x)
        link.set(ease((finger / w - .42) / .49), 265.0, .78)
        relay.set(.58 + .42 * finger / w, 180.0, .8)
    }

    /** Let go: the light goes to the tab [selected] and everything springs back. */
    fun up(selected: Int) {
        held = false
        select(selected)
        if (reduce) return
        pressure.set(0.0, 235.0, .75)
        link.set(0.0, 230.0, .65)
        relay.set(0.0, 125.0, .76)
        tilt.set(0.0, 290.0, .66)
        drift.set(0.0, 250.0, .72)
    }

    /** The app or a key chose tab [i]. While a finger holds the lens it stays there. */
    fun select(i: Int) {
        if (held) return
        if (reduce) focus.snap(centre(i)) else focus.set(centre(i), 350.0, .77)
    }

    /** Opens or closes the list from wherever it is, at the speed it has. A finger on the dock lets go. */
    fun show(on: Boolean) {
        if (held) up(((finger - PillSim.PAD) / cell).toInt().coerceIn(0, n - 1))
        list.set(if (on) 1.0 else 0.0, if (on) 114.0 else 165.0, if (on) .84 else .88)
        if (reduce) list.snap(list.t)
    }

    /** A finger pulls the list open or shut: it is exactly there. */
    fun scrub(p: Float) = list.snap(p.coerceIn(0f, 1f).toDouble())

    /** The first news: the droplet grows out of the dock. Already on its way: the arrival blends in as a pulse. */
    fun grow() {
        if (reduce) return
        if (birth >= DockPose.REST) birth = DockPose.ABSORB else pulse()
    }

    /** Later news: adds to the swell's speed, so quick ones build on each other and never restart it. */
    fun pulse() {
        if (!reduce) arrival = min(MAX_KICK, arrival + KICK)
    }

    fun advance(sec: Double) {
        if (!waiting) birth = min(DockPose.REST, birth + sec.toFloat())
        // A drop still growing takes the pulse once it has parted.
        if (birth >= .92f && arrival > 0.0) {
            pulse.v = min(MAX_KICK, pulse.v + arrival)
            arrival = 0.0
        }
        var t = sec
        while (t > 1e-9) {
            val s = min(.004, t)
            for (x in springs) x.step(s)
            list.step(s)
            t -= s
        }
    }

    /** True, and exactly at rest, once nothing moves. */
    fun settled(): Boolean {
        if (abs(list.v) > .005 || abs(list.x - list.t) > .0005) return false
        list.snapToTarget()
        if (held || !waiting && (arrival > 0.0 || birth < DockPose.REST)) return false
        if (springs.any { abs(it.v) > (if (it === focus) .05 else .005) || abs(it.x - it.t) > (if (it === focus) .02 else .001) }) return false
        for (s in springs) s.snapToTarget()
        return true
    }

    private fun PillSim.Spring.snapToTarget() { x = t; v = 0.0 }

    fun glide() = Glide(
        cell.toFloat(), finger.toFloat(), focus.x.toFloat(), pressure.x.toFloat(), tilt.x.toFloat(),
        drift.x.toFloat(), link.x.toFloat(), relay.x.toFloat(), pulse.x.toFloat(),
    )

    private companion object {
        const val KICK = 2.5
        const val LET_GO = .15f
        const val MAX_KICK = 3.4
        fun ease(v: Double): Double = v.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }
    }
}
