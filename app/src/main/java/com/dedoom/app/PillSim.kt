package com.dedoom.app

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Which tab a touch on the dock means. Since Dec 2026 the dock draws [DockMotion]'s lens instead of the bending
 * described here; it uses this class for its zones, live switching, taps and cancels only.
 *
 * The glass tab pill's motion, ported from the approved pill motion lab prototype (pill-motion-lab.html)
 * with the values Kathan picked there: rim coupling 0.02 and icon stretch 0.25.
 *
 * Pure Kotlin, no Android: the dock (PillDock) feeds it pointer positions and frame times and draws
 * what [render] leaves in the output arrays; unit tests drive the very same code with a fixed clock.
 * Every length is in dp, relative to the resting pill's top-left corner.
 *
 * One continuous deformation field moves every drawn thing (outline, rim, shadow, selection lens, glow
 * and the tab glyphs), so they bend together. Drag up or down: the rim on the pull side bends most,
 * centred on the finger, the far rim follows by the rim coupling. Drag left or right: the cap on the
 * pull side stretches and bulges, the far cap follows by the rim coupling, the stretched glass thins
 * a little. Resistance is progressive (rubber band), release springs back fast with a small natural
 * overshoot, and the final outline is clamped to a fixed box around the resting pill whatever the drag.
 *
 * While a held drag is on, the selection lens sits exactly under the finger (no spring, no lag, whatever
 * the speed or direction). 0.3.3: tabs switch live again. As the finger crosses into a tab's zone (past
 * a small boundary buffer, so edges never flicker) that tab is reported at once through [onSelect], before
 * release; sliding back reports them in reverse. The tab under the finger on release stays; release only
 * lets the lens spring once into that tab's slot.
 */
class PillSim(
    val n: Int = 4,
    var rim: Double = RIM_COUPLING,
    var icon: Double = ICON_STRETCH,
    /** Distance before a press becomes a drag. */
    var slop: Double = SLOP,
    /**
     * A slot that is an action, not a tab (the centre "New task"), or -1 for none. It is never reported
     * through [onSelect]: a tap on it, or a drag released on it, calls [onAction] instead. A held drag
     * may pass over it (the lens follows the finger as usual) without anything happening.
     */
    val actionIndex: Int = -1,
) {
    enum class Source { TAP, DRAG, KEY }

    /** A damped spring (semi-implicit Euler, stepped at ≤ 4 ms). */
    class Spring(var x: Double) {
        var v = 0.0
        var t = x
        var k = 420.0
        var z = 0.55
        fun step(dt: Double) {
            val a = -k * (x - t) - 2.0 * z * sqrt(k) * v
            v += a * dt
            x += v * dt
        }
        fun set(target: Double, k: Double, z: Double) { t = target; this.k = k; this.z = z }
        fun snap(to: Double) { x = to; t = to; v = 0.0 }
        val still: Boolean get() = abs(x - t) < 0.02 && abs(v) < 0.02
    }

    private class Gesture(val x0: Double, val y0: Double, var zone: Int, val origin: Int) { var drag = false }

    /** Called when a tab becomes selected by touch or [select]; dragging = a held drag switched it. */
    var onSelect: (index: Int, dragging: Boolean) -> Unit = { _, _ -> }

    /** The action slot was tapped, or a drag was released on it; [origin] = the tab selected when the touch began. */
    var onAction: (origin: Int) -> Unit = {}

    /**
     * The slot the user is on: the selected one, or while a held drag is on, the one under the finger
     * (with hysteresis). Labels follow it. Reported through [onHover] when it changes.
     */
    var hover = 0; private set
    var onHover: (index: Int) -> Unit = {}

    /** The last selected slot that is a tab (the lens returns here when it leaves the action slot unused). */
    var lastTab = 0; private set

    var w = 0.0; private set
    var h = 0.0; private set
    var reduce = false; private set
    var selected = 0; private set

    val dx = Spring(0.0) // pull, + right
    val dy = Spring(0.0) // pull, + down
    val fx = Spring(0.0) // the finger's x along the pill
    var gx = 0.0; private set // where the pill was grabbed: sideways stretch centres here
    val lensL = Spring(0.0)
    val lensR = Spring(0.0)
    var lensA = 1.0; private set
    private var pendSpring: Spring? = null
    private var pendTarget = 0.0
    private var pendAt = 0.0
    private var now = 0.0
    private var g: Gesture? = null

    val holding: Boolean get() = g != null
    val dragging: Boolean get() = g?.drag == true

    // ---- glyph centres at rest (set by the layout)
    val iconCx = DoubleArray(n); val iconCy = DoubleArray(n)
    val labelCx = DoubleArray(n); val labelCy = DoubleArray(n)

    // ---- outputs of render()
    private var rest = DoubleArray(0)
    /** Deformed outline points (x, y pairs). */
    var outline = DoubleArray(0); private set
    /** Closed curve through [outline]: start point, then 6 numbers per cubic segment, inside [hull]. */
    var outlineCurve = DoubleArray(0); private set
    val outlineBox = DoubleArray(4) // minX, minY, maxX, maxY of the curve's control polygon
    private var lensRest = DoubleArray(0)
    var lens = DoubleArray(0); private set
    var lensCurve = DoubleArray(0); private set
    val lensBox = DoubleArray(4)
    var glowX = 0.0; private set
    var glowY = 0.0; private set
    var glowAlpha = 0.0; private set
    /** True while anything is deformed; false = draw the plain resting capsule. */
    var active = false; private set
    /** Per glyph: a, b, c, d, e, f as in a 2D affine matrix about the glyph's centre (x' = a x + c y + e). */
    val iconM = Array(n) { doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0) }
    val labelM = Array(n) { doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0) }

    /** The box the drawn outline may never leave: [minX, minY, maxX, maxY]. */
    fun hull(out: DoubleArray = DoubleArray(4)): DoubleArray {
        out[0] = -(HULL_SIDE - EDGE_INSET); out[1] = -(UP_R - EDGE_INSET)
        out[2] = w + HULL_SIDE - EDGE_INSET; out[3] = h + DOWN_R - EDGE_INSET
        return out
    }

    // ======================= layout =======================

    /** The resting pill is [width]×[height]; call again whenever it changes. */
    fun layout(width: Double, height: Double) {
        val sizeChanged = width != w || height != h
        w = width; h = height
        if (sizeChanged || rest.isEmpty()) {
            rest = capsulePts(0.0, 0.0, w, h, 5.0)
            outline = DoubleArray(rest.size)
        }
        val (l, r) = lensTarget(selected)
        lensL.snap(l); lensR.snap(r); pendSpring = null
        if (g == null) { fx.snap(w / 2.0); gx = w / 2.0 }
        render()
    }

    /** Sets where glyph [i]'s icon and label centres are at rest. */
    fun setGlyphCentres(i: Int, icx: Double, icy: Double, lcx: Double, lcy: Double) {
        iconCx[i] = icx; iconCy[i] = icy; labelCx[i] = lcx; labelCy[i] = lcy
    }

    private fun cellW() = (w - 2.0 * PAD) / n
    fun lensTarget(i: Int): Pair<Double, Double> {
        val c = PAD + cellW() * (i + 0.5)
        val half = cellW() * LENS_HALF
        return (c - half) to (c + half)
    }

    // ======================= the field =======================

    /** Displacement of the resting point (x, y) into [out] (ux, uy). */
    fun field(x: Double, y: Double, out: DoubleArray) {
        val dX = dx.x
        val dY = dy.x
        val c = rim
        var ux = 0.0
        var uy = 0.0
        if (dY != 0.0) {
            val sig = max(70.0, w * 0.28)
            val ex = x - fx.x
            val gxv = exp(-(ex * ex) / (2.0 * sig * sig))
            val hx = 0.12 + 0.88 * gxv
            val t = (if (dY < 0) (h - y) / h else y / h).coerceIn(0.0, 1.0)
            val ny = c + (1.0 - c) * t.pow(1.6)
            uy += dY * hx * ny
            ux += -(ex / sig) * abs(dY) * 0.10 * gxv * ny // a stretched bulge narrows slightly toward the finger
        }
        if (dX != 0.0) {
            val s = (if (dX > 0) x / w else (w - x) / w).coerceIn(0.0, 1.0)
            val p = s.pow(2.2)
            val yy = (y - h / 2.0) / (h / 2.0)
            val ex = (x - gx) * sign(dX)
            val ramp = 0.5 * (1.0 + tanh(ex / 32.0)) // material ahead of the grab point is carried, behind it stays
            val gf = exp(-(ex * ex) / (2.0 * 40.0 * 40.0)) // under the grab point
            ux += dX * (c + (1.0 - c) * (0.4 * p + 0.6 * ramp)) + dX * 0.28 * s.pow(4) * (1.0 - min(1.0, yy * yy))
            uy += -(y - h / 2.0) * (abs(dX) / h) * (0.2 * p + 0.25 * gf) // stretched glass thins a little
        }
        out[0] = ux.coerceIn(-HULL_SIDE, HULL_SIDE)
        out[1] = uy.coerceIn(-UP_R, DOWN_R)
    }

    private val tmp = DoubleArray(2)
    private fun deform(src: DoubleArray, dst: DoubleArray) {
        var i = 0
        while (i < src.size) {
            field(src[i], src[i + 1], tmp)
            dst[i] = src[i] + tmp[0]; dst[i + 1] = src[i + 1] + tmp[1]
            i += 2
        }
    }

    // ======================= gestures =======================

    private fun zoneAt(x: Double) = floor(x / (w / n)).toInt().coerceIn(0, n - 1)

    fun down(x: Double, y: Double) {
        if (g != null || w <= 0.0) return
        g = Gesture(x, y, zoneAt(x), if (selected == actionIndex) lastTab else selected)
        if (hypot(dx.x, dy.x) < 1.0) { fx.snap(x.coerceIn(h / 2.0, w - h / 2.0)); gx = x.coerceIn(0.0, w) }
    }

    fun move(x: Double, y: Double) {
        val gs = g ?: return
        val ddx = x - gs.x0
        val ddy = y - gs.y0
        if (!gs.drag && hypot(ddx, ddy) > slop) { gs.drag = true; enterZone(gs.zone) }
        if (!gs.drag) return
        // Live switching while held: zones are fixed quarters of the resting pill, with hysteresis.
        val cw = w / n
        val cand = zoneAt(x)
        if ((cand > gs.zone && x >= cand * cw + SWITCH_T) || (cand < gs.zone && x <= (cand + 1) * cw - SWITCH_T)) {
            gs.zone = cand; enterZone(cand)
        }
        trackLens(x)
        if (reduce) { dx.snap(0.0); dy.snap(0.0) }
        else {
            dy.set(if (ddy < 0) -rubber(-ddy, UP_R) else rubber(ddy, DOWN_R), 1600.0, 0.95)
            dx.set(rubberS(ddx, SIDE_R), 1600.0, 0.95)
            fx.set(x.coerceIn(h / 2.0, w - h / 2.0), 900.0, 1.0)
        }
    }

    /** The lens centred under the finger at [x], kept inside the pill: set directly, never sprung. */
    private fun trackLens(x: Double) {
        val half = cellW() * LENS_HALF
        val c = x.coerceIn(PAD + half, w - PAD - half)
        lensL.snap(c - half); lensR.snap(c + half); pendSpring = null
        lensA = 1.0 // direct manipulation: always shown, also with reduced motion
    }

    /**
     * A held drag entered slot [i]: a tab opens now (the lens stays under the finger); the action slot
     * only lights up, and runs if the drag is released there.
     */
    private fun enterZone(i: Int) {
        setHover(i)
        if (i == actionIndex || i == selected) return
        selected = i
        lastTab = i
        onSelect(i, true)
    }

    private fun setHover(i: Int) {
        if (i == hover) return
        hover = i
        onHover(i)
    }

    /**
     * Finger lifted ([cancelled] = false) or the gesture was taken away. [x], [y]: where it lifted, when
     * known. A fast flick's last position often comes only with the lift, so it counts like a final
     * move: the tab under the finger on release is the one that stays.
     */
    fun up(cancelled: Boolean, x: Double = Double.NaN, y: Double = Double.NaN) {
        val gs = g ?: return
        if (!cancelled && gs.drag && !x.isNaN() && !y.isNaN()) move(x, y)
        g = null
        if (gs.drag) {
            // A held drag: its tab is already open. The lens springs once from the finger into that slot.
            // Released on the action slot, the action runs; cancelled there, the lens goes back to the tab.
            if (!cancelled && gs.zone == actionIndex) { selected = actionIndex; moveLens(actionIndex); onAction(gs.origin) }
            else moveLens(selected)
            setHover(selected)
        } else if (gs.zone == actionIndex) {
            // The action slot: a tap, or a drag released there, runs the action. The lens stays on it
            // (the app keeps it there while the action is open). Cancelled: the lens goes back.
            if (!cancelled) {
                if (!gs.drag) { selected = actionIndex; moveLens(actionIndex) }
                onAction(gs.origin)
            } else if (selected == actionIndex) { selected = lastTab; moveLens(lastTab) }
        } else if (!cancelled && !gs.drag) {
            // A tap on the tab already shown is reported too, so the app can go back to that tab's root.
            if (gs.zone == selected) onSelect(gs.zone, false) else select(gs.zone, Source.TAP)
        }
        dy.set(0.0, 420.0, 0.55) // natural spring-back with a little overshoot
        dx.set(0.0, 420.0, 0.6)
        fx.t = fx.x; fx.v = 0.0
    }

    // ======================= selection =======================

    /** Selects [i]: moves the lens and reports it through [onSelect]. */
    fun select(i: Int, src: Source) {
        if (i == selected || i !in 0 until n) return
        val prev = selected
        selected = i
        setHover(i)
        moveLens(i)
        if (src == Source.KEY && !reduce) { // a small sideways nudge so keyboard switching feels like the same material
            if (abs(dx.x) < 1.0) gx = PAD + cellW() * (i + 0.5)
            dx.v += (if (i > prev) 1 else -1) * 260.0; dx.k = 420.0; dx.z = 0.6
        }
        // Passing over the action slot only moves the lens; it never selects anything in the app.
        if (i == actionIndex) return
        lastTab = i
        onSelect(i, src == Source.DRAG)
    }

    /** The app changed the selection itself: move the lens there without reporting back. */
    fun syncSelected(i: Int) {
        if (i !in 0 until n) return
        if (i != actionIndex) lastTab = i
        if (i == selected) return
        selected = i
        if (g?.drag != true) { setHover(i); moveLens(i) }
    }

    private fun moveLens(i: Int) {
        val (l, r) = lensTarget(i)
        if (reduce) { lensL.snap(l); lensR.snap(r); pendSpring = null; lensA = 0.0; return } // fade in at the new tab
        val toRight = r > lensR.x
        val lead = if (toRight) lensR else lensL
        val trail = if (toRight) lensL else lensR
        lead.set(if (toRight) r else l, 520.0, 0.62) // leading edge reaches first, small overshoot
        pendSpring = trail; pendTarget = if (toRight) l else r; pendAt = now + 0.09 // trailing edge catches up
    }

    fun setReduce(on: Boolean) {
        if (on == reduce) return
        reduce = on
        if (on) {
            dx.snap(0.0); dy.snap(0.0)
            val (l, r) = lensTarget(selected)
            lensL.snap(l); lensR.snap(r); pendSpring = null
        }
    }

    // ======================= clock =======================

    private fun step(dt: Double) {
        now += dt
        val p = pendSpring
        if (p != null && now >= pendAt) { p.set(pendTarget, 340.0, 0.74); pendSpring = null }
        dx.step(dt); dy.step(dt); fx.step(dt); lensL.step(dt); lensR.step(dt)
        if (lensA < 1.0) lensA = min(1.0, lensA + dt / 0.14)
    }

    /** Advances the physics by [sec] seconds in fixed small steps. */
    fun advance(sec: Double) {
        var t = sec
        while (t > 1e-9) { val s = min(0.004, t); step(s); t -= s }
    }

    /** True (and snapped exactly to rest) once nothing moves and no finger is down. */
    fun settled(): Boolean {
        if (g != null || pendSpring != null || lensA < 1.0) return false
        if (!(dx.still && dy.still && fx.still && lensL.still && lensR.still)) return false
        dx.snap(dx.t); dy.snap(dy.t); fx.snap(fx.t); lensL.snap(lensL.t); lensR.snap(lensR.t)
        return true
    }

    // ======================= render =======================

    private val jA = DoubleArray(2); private val jB = DoubleArray(2); private val jC = DoubleArray(2); private val jD = DoubleArray(2)
    private val u = DoubleArray(2)
    private val hullBox = DoubleArray(4)

    private fun glyph(m: DoubleArray, cx: Double, cy: Double, gain: Double, lim: Double) {
        val e = 3.0
        field(cx + e, cy, jA); field(cx - e, cy, jB); field(cx, cy + e, jC); field(cx, cy - e, jD)
        field(cx, cy, u)
        val j0 = (jA[0] - jB[0]) / (2 * e) // dux/dx
        val j1 = (jC[0] - jD[0]) / (2 * e) // dux/dy
        val j2 = (jA[1] - jB[1]) / (2 * e) // duy/dx
        val j3 = (jC[1] - jD[1]) / (2 * e) // duy/dy
        m[0] = 1.0 + (gain * j0).coerceIn(-lim, lim)
        m[1] = (gain * j2).coerceIn(-lim, lim)
        m[2] = (gain * j1).coerceIn(-lim, lim)
        m[3] = 1.0 + (gain * j3).coerceIn(-lim, lim)
        m[4] = u[0] * TRAVEL
        m[5] = u[1] * TRAVEL
    }

    /** Recomputes every output from the current state. */
    fun render() {
        if (w <= 0.0) return
        active = abs(dx.x) > 0.02 || abs(dy.x) > 0.02
        deform(rest, outline)
        hull(hullBox)
        outlineCurve = curve(outline, outlineCurve, hullBox, outlineBox)

        // Selection lens: a wide, tinted, soft-sided pane of the same glass, bent by the same field.
        val lw = max(h - 2.0 * LENS_INSET_Y, lensR.x - lensL.x)
        lensRest = capsulePts(lensL.x, LENS_INSET_Y, lw, h - 2.0 * LENS_INSET_Y, 6.0, lensRest)
        if (lens.size != lensRest.size) lens = DoubleArray(lensRest.size)
        deform(lensRest, lens)
        // The lens bends with the glass but keeps its centre where it is placed (under the finger while
        // dragging), so the sideways stretch never pulls it ahead of or behind the finger.
        field(lensL.x + lw / 2.0, h / 2.0, u)
        if (u[0] != 0.0) { var k = 0; while (k < lens.size) { lens[k] -= u[0]; k += 2 } }
        lensCurve = curve(lens, lensCurve, null, lensBox)

        // A faint light where the glass is pulled (an extra cue, never the only one).
        val dX = dx.x
        val dY = dy.x
        val gpx: Double
        val gpy: Double
        if (abs(dY) >= abs(dX)) { gpx = fx.x; gpy = if (dY < 0) 4.0 else h - 4.0 }
        else { gpx = if (dX > 0) w - h / 2.0 else h / 2.0; gpy = h / 2.0 }
        field(gpx, gpy, u)
        glowX = gpx + u[0]; glowY = gpy + u[1]
        glowAlpha = min(1.0, hypot(dX, dY) / 40.0) * 0.6

        // Glyphs ride the same field: they travel with the surface and stretch with it, labels far less.
        for (i in 0 until n) {
            if (!active) { identity(iconM[i]); identity(labelM[i]); continue }
            val boost = if (i == selected) 1.15 else 1.0
            glyph(iconM[i], iconCx[i], iconCy[i], ICON_GAIN * icon * boost, 0.45)
            glyph(labelM[i], labelCx[i], labelCy[i], LABEL_GAIN * icon, LABEL_LIMIT)
        }
    }

    companion object {
        /** Kathan's picks in the prototype. */
        const val RIM_COUPLING = 0.02
        const val ICON_STRETCH = 0.25

        /** Rubber-band drive per direction: half of each is reached at that same finger distance. */
        const val UP_R = 18.0
        const val DOWN_R = 14.0
        const val SIDE_R = 18.0
        /** No point of the outline moves more than this sideways. */
        const val HULL_SIDE = 20.0
        /** The drawn outline stays this far inside the hull, so its 1 dp rim stroke does too. */
        const val EDGE_INSET = 0.5
        const val SLOP = 6.0
        /** Distance past a tab border before a held drag switches tab (hysteresis). */
        const val SWITCH_T = 10.0
        /** Tabs sit this far inside the pill on the left and right. */
        const val PAD = 5.0
        const val LENS_INSET_Y = 5.0
        const val LENS_HALF = 0.62
        const val ICON_GAIN = 0.42
        const val LABEL_GAIN = 0.12
        const val LABEL_LIMIT = 0.08
        const val TRAVEL = 0.8

        /** Resting size: 70 % of the prototype's earlier pill (row width up to 440), 54 tall. */
        const val WIDTH_FRACTION = 0.7
        const val MAX_ROW = 440.0
        const val HEIGHT = 54.0
        /** Each tab keeps at least this width (times the font scale when text is enlarged). */
        const val MIN_TAB = 52.0

        /** Resting pill width for [avail] dp of row (screen width minus side margins) and the font scale. */
        fun dockWidth(avail: Double, fontScale: Double): Double {
            val base = WIDTH_FRACTION * min(avail, MAX_ROW)
            val minW = TABS * MIN_TAB * max(1.0, fontScale) + 2 * PAD
            return max(base, minW).coerceAtMost(avail)
        }
        private const val TABS = 4

        fun rubber(d: Double, r: Double): Double = if (d <= 0) 0.0 else r * d / (d + r)
        fun rubberS(d: Double, r: Double): Double = if (d < 0) -rubber(-d, r) else rubber(d, r)

        private fun identity(m: DoubleArray) { m[0] = 1.0; m[1] = 0.0; m[2] = 0.0; m[3] = 1.0; m[4] = 0.0; m[5] = 0.0 }

        /** Evenly spaced points around a w×h capsule, clockwise from the top-left end of the top edge. */
        fun capsulePts(x0: Double, y0: Double, w: Double, h: Double, step: Double, reuse: DoubleArray? = null): DoubleArray {
            val r = h / 2.0
            val straight = max(0.0, w - 2.0 * r)
            val arc = Math.PI * r
            val perim = 2.0 * straight + 2.0 * arc
            val count = max(24, (perim / step).roundToInt())
            val pts = if (reuse != null && reuse.size == count * 2) reuse else DoubleArray(count * 2)
            for (i in 0 until count) {
                var d = i.toDouble() / count * perim
                val x: Double
                val y: Double
                if (d < straight) { x = x0 + r + d; y = y0 }
                else {
                    d -= straight
                    if (d < arc) { val a = -Math.PI / 2 + d / r; x = x0 + r + straight + r * kotlin.math.cos(a); y = y0 + r + r * kotlin.math.sin(a) }
                    else {
                        d -= arc
                        if (d < straight) { x = x0 + r + straight - d; y = y0 + h }
                        else { d -= straight; val a = Math.PI / 2 + d / r; x = x0 + r + r * kotlin.math.cos(a); y = y0 + r + r * kotlin.math.sin(a) }
                    }
                }
                pts[2 * i] = x; pts[2 * i + 1] = y
            }
            return pts
        }

        /**
         * Closed Catmull-Rom curve through [p] as cubic segments: [start x, start y, then per segment
         * c1x c1y c2x c2y x y]. With a [box], every point and control point is clamped into it; a cubic
         * stays inside its control points' hull, so the drawn curve stays inside the box too.
         * Writes the control polygon's bounds into [bb].
         */
        fun curve(p: DoubleArray, reuse: DoubleArray?, box: DoubleArray?, bb: DoubleArray): DoubleArray {
            val m = p.size / 2
            val out = if (reuse != null && reuse.size == 2 + 6 * m) reuse else DoubleArray(2 + 6 * m)
            bb[0] = Double.MAX_VALUE; bb[1] = Double.MAX_VALUE; bb[2] = -Double.MAX_VALUE; bb[3] = -Double.MAX_VALUE
            fun cx(v: Double) = if (box == null) v else v.coerceIn(box[0], box[2])
            fun cy(v: Double) = if (box == null) v else v.coerceIn(box[1], box[3])
            out[0] = cx(p[0]); out[1] = cy(p[1])
            for (i in 0 until m) {
                val a = ((i - 1 + m) % m) * 2
                val b = i * 2
                val c = ((i + 1) % m) * 2
                val e = ((i + 2) % m) * 2
                val o = 2 + 6 * i
                out[o] = cx(p[b] + (p[c] - p[a]) / 6.0)
                out[o + 1] = cy(p[b + 1] + (p[c + 1] - p[a + 1]) / 6.0)
                out[o + 2] = cx(p[c] - (p[e] - p[b]) / 6.0)
                out[o + 3] = cy(p[c + 1] - (p[e + 1] - p[b + 1]) / 6.0)
                out[o + 4] = cx(p[c])
                out[o + 5] = cy(p[c + 1])
            }
            var k = 0
            while (k < out.size) {
                val x = out[k]; val y = out[k + 1]
                if (x < bb[0]) bb[0] = x; if (x > bb[2]) bb[2] = x
                if (y < bb[1]) bb[1] = y; if (y > bb[3]) bb[3] = y
                k += 2
            }
            return out
        }
    }
}
