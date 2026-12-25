package com.dedoom.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.sqrt

// ============================== Motion (0.3.2, 0.3.3) ==============================
// One place for how things move: short, immediate, interruptible. Nothing here ever waits before an
// action runs; animations only describe what already happened. New input always takes over from the
// current visual state instead of queueing behind an animation. Reduced motion (animator duration
// scale 0) keeps feedback immediate and drops movement.
//
// 0.3.3, where the bounce lives: most in the glass controls (the pill and the task tickets), one small
// spring settle on buttons, switch thumbs, the theme lens and the selected date chip. Whole pages,
// lists, text, warnings and confirmations never bounce: they fade, slide or ease without overshoot.

/** Shared durations and curves, so tabs, sub-pages, sheets and lists feel like one app. */
object Motion {
    /** Tab to tab: a direct crossfade. */
    const val TAB_FADE = 170
    /** Sub-page in and out: a short fade with a small slide. */
    const val PAGE_IN = 200
    const val PAGE_OUT = 140
    const val PAGE_SLIDE = 250
    /** Content swapped in place (Next Up, the dated log, status lines). */
    const val SWAP = 180
    /** Reduced motion: fades only, this short. */
    const val REDUCED = 90
    /** Light / dark colour crossfade. */
    const val THEME = 260
    /** Switch thumbs and tracks. */
    const val SWITCH = 170

    /** Status words that changed in place: a short brighten, then back (no movement). */
    const val FLASH = 650

    /** Quick to start, gentle to land: the curve for anything that settles. */
    val Settle = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val Standard = FastOutSlowInEasing
}

// ============================== live wallpaper: clearings and clock ==============================

/**
 * The Smoked Ice wallpaper's state (0.3.3): its drift clock and its clearings. The frost flows on its
 * own while the app is visible (the texture itself drifts and changes shape); a swipe deforms the frost
 * as one continuous surface that follows the finger (clear at the finger, refrosting smoothly behind
 * it, closing as one on release; see [FrostField]). Buttons and toggles clear nothing: they move the
 * smoke that is already there (see [Push]): a pressed button pushes the wisps around its edge, where
 * they curl a little, slow down and settle; a toggle's thumb nudges the smoke near it its own way; a tap
 * anywhere else gives the smoke under the finger a small push. Drawn only (layout and touch never
 * change), behind everything and inside each lens glass (see [SmokedIce]). Stops while the app is
 * hidden; reduced motion: a still picture, no reactions.
 *
 * Pacing: about 30 frames a second while only the frost flows, every frame while a touch reaction is
 * moving or fading. Main thread only (fed from pointer input, stepped by the app's frame clock).
 */
internal object BgMotion {
    /** Just under 1/60 s, so a 60 Hz screen never skips a frame. */
    private const val MIN_FRAME_NS = 15_000_000L

    /** Bumped every wallpaper frame; the background and the lens glass read it while drawing. */
    val frame = mutableIntStateOf(0)

    /** Bumped when a clearing starts (older phones: lets each glass check whether one reaches it). */
    val epoch = mutableIntStateOf(0)

    /** False under reduced motion: a still wallpaper, no clearings. */
    var enabled = true
        set(v) {
            field = v
            if (!v) reset()
        }

    /** True while the live (shader) wallpaper is drawn: Android 13+, motion allowed. */
    val live: Boolean get() = enabled && SmokedIce.supported

    /** Seconds of drift so far (advances only while the app is visible). */
    var time = 0f; private set

    /** Kept for the lens sampler's older path: the wallpaper itself never shifts any more. */
    const val driftX = 0f
    const val driftY = 0f

    // ---- touch reactions (root px)

    /**
     * One control's push on the smoke: a displacement of the frost around a capsule (a button's outline,
     * a toggle thumb's path, or a point under a finger). Nothing is drawn: the shader samples the frost
     * from where it was, so the same wisps visibly move. [amount] (0..1) rises fast and slows to rest
     * (meeting resistance), holds, then relaxes over a few seconds, too slowly to see against the drift.
     */
    private class Push {
        var cx = 0f; var cy = 0f
        /** Half the capsule's centre segment (px): it runs from c - h to c + h. */
        var hx = 0f; var hy = 0f
        /** Distance from the segment where the push is strongest, and how far beyond it it fades out. */
        var peak = 0f; var reach = 0f
        /** The largest displacement (px), and the curl it turns through on the way (radians, signed). */
        var size = 0f; var curl = 0f
        /** A toggle moves the smoke along ([dx], [dy]); a button pushes it outward from its outline. */
        var along = false
        var dx = 0f; var dy = 0f
        var born = 0L
        var outNs = BUTTON_OUT_NS
        var from = 0f
        var relaxFrom = Long.MAX_VALUE
        var relaxNs = RELAX_NS
        var relaxStart = 0f
        /** This frame's amount, 0..1. */
        var amount = 0f
    }

    private val pushes = ArrayList<Push>(SmokedIce.MAX_PUSHES)
    /** A tap not yet claimed by a button or a toggle (it becomes a small push of its own). */
    private var tapAt = 0L
    private var tapX = 0f
    private var tapY = 0f
    /** When a button or toggle last reacted (a tap right after belongs to it). */
    private var claimedAt = 0L
    private var curlFlip = false
    private var downX = 0f
    private var downY = 0f
    private var down = false
    private var dragging = false
    /** This touch belongs to the dock, its droplet or the Partner pill: it wipes nothing. */
    private var glass = false
    private var lastPress = 0L
    private val kicks = Channel<Unit>(Channel.CONFLATED)

    // ---- the swipe's deformation: one field, painted by the finger, refrosting as a whole

    private var wipe = FrostField(8f)
    /** Where the finger last painted (root px), and when this swipe began. */
    private var fingerX = 0f
    private var fingerY = 0f
    private var wipeBorn = 0L
    /** When the finger lifted (0 while it is down, or when no swipe is closing). */
    private var closingAt = 0L
    private var lastStep = 0L
    /** This frame's closing fade of the whole field (1 while the finger is down). */
    var wipeGain = 0f; private set

    /** The field as a picture: three bitmaps in turn (the one being drawn is never rewritten). */
    private val wipeBitmaps = arrayOfNulls<android.graphics.Bitmap>(3)
    private var wipeIx = 0
    private var wipePx = IntArray(0)
    private var wipeDirty = false
    /** The newest field picture, and its version (bumped with every new picture). */
    var wipeBitmap: android.graphics.Bitmap? = null; private set
    var wipeVersion = 0; private set

    /** A button's push: out (fast, then slowing to rest), held, then relaxed out of sight. */
    private const val BUTTON_OUT_NS = 1_100_000_000L
    private const val HOLD_NS = 400_000_000L
    private const val RELAX_NS = 5_000_000_000L
    /** A toggle turned back hands over quickly to its new push. */
    private const val HANDOVER_NS = 700_000_000L
    /** A tap waits this long for its button or toggle to claim it before it pushes on its own. */
    private const val CLAIM_NS = 300_000_000L
    /** A fresh swipe's stroke comes up to full strength over this long (no pop where it starts). */
    private const val WIPE_RISE_NS = 110_000_000L
    /**
     * The whole field refrosts at one rate: from fully clear to frosted in this long. The shader keeps
     * a cell looking clear down to about 0.6, so behind the finger the path stays open for a moment,
     * then closes smoothly, its soft edges first.
     */
    private const val REFROST_S = 1.15f
    /** After release the whole field closes over this long, as one surface. */
    private const val CLOSE_NS = 520_000_000L

    /** Density (px per dp), set by [Runner]. */
    private var dp = 2.5f
    private var wipeRadius = 110f

    fun reset() {
        pushes.clear()
        tapAt = 0L
        wipe.clear()
        wipeGain = 0f
        closingAt = 0L
        wipeDirty = true
        down = false
        dragging = false
        frame.intValue++
        epoch.intValue++
    }

    /**
     * Writes this frame's pushes for the shader, four floats each: [pa] (segment centre x, y, half
     * segment x, y), [pb] (peak distance, reach, displacement px, curl radians), [pc] (direction x, y,
     * 1 for a toggle's push along, 0); then the field's box (left, top, right, bottom in px; empty when
     * nothing is wiped) into [box]. Returns the field's fade (0 when there is nothing to draw).
     */
    fun fill(pa: FloatArray, pb: FloatArray, pc: FloatArray, box: FloatArray): Float {
        java.util.Arrays.fill(pa, 0f); java.util.Arrays.fill(pb, 0f); java.util.Arrays.fill(pc, 0f)
        var i = 0
        for (p in pushes) {
            if (i + 4 > pa.size) break
            val a = p.amount
            if (a <= 0.001f) continue
            pa[i] = p.cx; pa[i + 1] = p.cy; pa[i + 2] = p.hx; pa[i + 3] = p.hy
            pb[i] = p.peak; pb[i + 1] = p.reach; pb[i + 2] = p.size * a
            // The curl grows as the push goes on, so the wisp's path bends instead of running straight.
            pb[i + 3] = p.curl * a * sqrt(a)
            pc[i] = p.dx; pc[i + 1] = p.dy; pc[i + 2] = if (p.along) 1f else 0f
            i += 4
        }
        val f = wipe
        if (f.isEmpty || wipeGain <= 0f || wipeBitmap == null) {
            box[0] = 0f; box[1] = 0f; box[2] = -1f; box[3] = -1f
            return 0f
        }
        // A cell's value spreads one cell around it (linear filtering): pad the box by two.
        box[0] = (f.x0 - 2) * f.cell; box[1] = (f.y0 - 2) * f.cell
        box[2] = (f.x1 + 3) * f.cell; box[3] = (f.y1 + 3) * f.cell
        return wipeGain
    }

    /** Pixels per field cell (the shader samples the field at p / [wipeCell]). */
    val wipeCell: Float get() = wipe.cell

    /** True while a reaction shows in the root-px rect ([x], [y], [w], [h]). */
    fun reaches(x: Float, y: Float, w: Float, h: Float): Boolean {
        val f = wipe
        if (!f.isEmpty) {
            val l = (f.x0 - 2) * f.cell; val t = (f.y0 - 2) * f.cell
            val r = (f.x1 + 3) * f.cell; val b = (f.y1 + 3) * f.cell
            if (r > x && l < x + w && b > y && t < y + h) return true
        }
        return false
    }

    /** A finger went down at [x], [y] (root px). Nothing shows yet: a tap or a swipe decides. */
    fun press(x: Float, y: Float) {
        if (!enabled) return
        lastPress = System.nanoTime()
        down = true
        dragging = false
        glass = false
        downX = x; downY = y
    }

    /** The touch that just began is on glass of its own (the dock, the droplet, the Partner pill): the frost under it stays. */
    fun onGlass() { glass = true }

    /** The finger's stroke strength now: a fresh swipe comes up softly, then stays full. */
    private fun wipeStrength(t: Long) = ramp(t, wipeBorn, wipeBorn + WIPE_RISE_NS)

    /**
     * The finger moved, ([totalDx], [totalDy]) px from where it went down, after the touch became a
     * drag: the frost is wiped along the whole way from the last position to this one (one stroke,
     * however far the finger went since the last event), so the deformation follows it continuously.
     */
    fun drag(totalDx: Float, totalDy: Float) {
        if (!enabled || !down || glass) return
        val t = System.nanoTime()
        val x = downX + totalDx
        val y = downY + totalDy
        if (!dragging) {
            dragging = true
            ensureWipe()
            // A swipe still closing becomes part of this one: fold its fade into the field (nothing
            // visibly changes), so one surface keeps deforming instead of a second trail starting.
            if (closingAt != 0L) wipe.scale(wipeGain)
            closingAt = 0L
            wipeGain = 1f
            wipeBorn = t
            fingerX = downX; fingerY = downY
            epoch.intValue++
        }
        wipe.stroke(fingerX, fingerY, x, y, wipeRadius, wipeStrength(t))
        fingerX = x; fingerY = y
        wipeDirty = true
        kick()
    }

    /**
     * The finger lifted (or the gesture was taken away). A swipe's deformation closes as one surface.
     * An actual [tap] (no drag, not held, not cancelled) waits briefly for its button or toggle
     * ([button], [toggle]) to move the smoke; if none does, it gives the smoke under the finger a small
     * push of its own.
     */
    fun release(tap: Boolean) {
        if (!enabled) return
        val t = System.nanoTime()
        if (dragging) closingAt = t
        if (down && !dragging && tap && live && t - claimedAt > CLAIM_NS) {
            tapAt = t; tapX = downX; tapY = downY
        }
        down = false
        dragging = false
        kick()
    }

    /** True when a finger went down within [ms]: a switch only clears for a change the user made. */
    fun recentPress(ms: Long = 700): Boolean = enabled && System.nanoTime() - lastPress < ms * 1_000_000L

    /**
     * A switch moved its thumb from [from] to [to] (root px) over [durMs]; [radius] is the thumb's
     * (px, 0 for a default). The smoke around the thumb's path is nudged the same way, following the
     * thumb a little behind it, and settles. Turned back, the old nudge hands over to the new one.
     */
    fun toggle(from: Offset, to: Offset, durMs: Int, radius: Float = 0f) {
        if (!enabled || !live) return
        val t = System.nanoTime()
        claim(t)
        val vx = to.x - from.x
        val vy = to.y - from.y
        val len = sqrt(vx * vx + vy * vy)
        if (len < 1f) return
        val cx = (from.x + to.x) / 2f
        val cy = (from.y + to.y) / 2f
        // The same switch's earlier nudge (either way) relaxes quickly into this one: no jump, no pile-up.
        for (p in pushes) if (p.along && near(p, cx, cy)) relax(p, t, HANDOVER_NS)
        val r = if (radius > 0f) radius else 16f * dp
        add(Push().apply {
            this.cx = cx; this.cy = cy; hx = vx / 2f; hy = vy / 2f
            along = true; dx = vx / len; dy = vy / len
            peak = r + 6f * dp; reach = 60f * dp
            size = (len * 0.8f).coerceIn(8f * dp, 22f * dp)
            outNs = maxOf(durMs * 1_000_000L * 9 / 5, 450_000_000L)
            born = t
        })
        kick()
    }

    /**
     * A button was pressed and released: the smoke under and beside its outline ([bounds], root px; a
     * capsule) is pushed outward around its edge, curling a little, and slows to rest nearby. Pressed
     * again, the same push goes on from where it is (never further than one push).
     */
    fun button(bounds: Rect) {
        if (!enabled || !live || bounds.isEmpty) return
        val t = System.nanoTime()
        val tapped = tapAt != 0L && t - tapAt < CLAIM_NS * 2
        val tx = if (tapped) tapX else bounds.center.x
        claim(t)
        val cx = bounds.center.x
        val cy = bounds.center.y
        val r = minOf(bounds.width, bounds.height) / 2f
        val existing = pushes.firstOrNull { !it.along && near(it, cx, cy) }
        val p = existing ?: Push().also { add(it) }
        p.cx = cx; p.cy = cy
        if (bounds.width >= bounds.height) { p.hx = bounds.width / 2f - r; p.hy = 0f } else { p.hx = 0f; p.hy = bounds.height / 2f - r }
        p.size = 26f * dp
        // Rising no faster than the smoke can follow without folding (slope well under 1).
        p.peak = maxOf(r + 12f * dp, p.size * 2f)
        p.reach = 70f * dp
        if (existing == null) p.curl = if (tx < cx) 0.6f else -0.6f
        p.from = p.amount
        p.born = t
        p.outNs = BUTTON_OUT_NS
        p.relaxFrom = Long.MAX_VALUE
        kick()
    }

    /**
     * A tap's own push, when no button or toggle claimed it: a small one, under the finger. Taps on
     * the same spot go on with the same push (rapid taps never add up).
     */
    private fun tapPush(x: Float, y: Float, t: Long) {
        val existing = pushes.firstOrNull {
            !it.along && it.hx == 0f && it.hy == 0f && (it.cx - x) * (it.cx - x) + (it.cy - y) * (it.cy - y) < (24f * dp) * (24f * dp)
        }
        val p = existing ?: Push().also {
            curlFlip = !curlFlip
            it.curl = if (curlFlip) 0.5f else -0.5f
            add(it)
        }
        p.cx = x; p.cy = y
        p.size = 14f * dp
        p.peak = maxOf(16f * dp, p.size * 2f); p.reach = 50f * dp
        p.outNs = 900_000_000L
        p.from = p.amount
        p.born = t
        p.relaxFrom = Long.MAX_VALUE
    }

    private fun claim(t: Long) { claimedAt = t; tapAt = 0L }

    private fun near(p: Push, x: Float, y: Float): Boolean {
        val dx = p.cx - x
        val dy = p.cy - y
        return dx * dx + dy * dy < (8f * dp) * (8f * dp)
    }

    private fun relax(p: Push, t: Long, ns: Long) {
        if (p.relaxFrom <= t && p.relaxNs <= ns) return
        p.relaxStart = p.amount
        p.relaxFrom = t
        p.relaxNs = ns
        p.born = minOf(p.born, t - p.outNs) // out and hold are over
    }

    /** Adds [p]; when all are in use, the one with the least left goes (it is nearly settled). */
    private fun add(p: Push) {
        if (pushes.size >= SmokedIce.MAX_PUSHES) pushes.remove(pushes.minByOrNull { it.amount })
        pushes += p
    }

    private fun kick() { kicks.trySend(Unit) }

    private fun ease(t: Float) = t * t * (3f - 2f * t)

    private fun ramp(t: Long, from: Long, to: Long): Float = ease(((t - from).toFloat() / (to - from)).coerceIn(0f, 1f))

    /** Sizes the field to the wallpaper (cells about 3 dp). */
    private fun ensureWipe() {
        val s = WallFrame.size
        val w = if (s.width > 0) s.width else 1080
        val h = if (s.height > 0) s.height else 2400
        wipe.resize(w, h)
        if (wipePx.size < wipe.cols * wipe.rows) wipePx = IntArray(wipe.cols * wipe.rows)
    }

    /** One frame for the touch reactions. False once none is left. */
    private fun stepTouch(t: Long): Boolean {
        val dt = if (lastStep == 0L) 0f else ((t - lastStep) / 1e9f).coerceIn(0f, 0.1f)
        lastStep = t
        if (tapAt != 0L && t - tapAt >= CLAIM_NS) {
            tapAt = 0L
            if (live) tapPush(tapX, tapY, t)
        }
        val pi = pushes.iterator()
        while (pi.hasNext()) {
            val p = pi.next()
            val outEnd = p.born + p.outNs
            if (p.relaxFrom == Long.MAX_VALUE && t >= outEnd + HOLD_NS) { p.relaxFrom = outEnd + HOLD_NS; p.relaxStart = 1f; p.relaxNs = RELAX_NS }
            p.amount = when {
                t >= p.relaxFrom -> {
                    val u = ((t - p.relaxFrom).toFloat() / p.relaxNs).coerceIn(0f, 1f)
                    p.relaxStart * (1f - ease(u))
                }
                t < outEnd -> {
                    // Fast at first, then slower and slower, as if the smoke met resistance.
                    val u = ((t - p.born).toFloat() / p.outNs).coerceIn(0f, 1f)
                    val k = 1f - (1f - u) * (1f - u) * (1f - u)
                    p.from + (1f - p.from) * k
                }
                else -> 1f
            }
            // (relaxFrom is Long.MAX_VALUE until the push relaxes: never add to it.)
            if (p.relaxFrom != Long.MAX_VALUE && t - p.relaxFrom >= p.relaxNs) pi.remove()
        }
        val f = wipe
        if (!f.isEmpty || dragging) {
            f.refrost(dt / REFROST_S)
            // Held still, the finger keeps its own place clear (the head of the same stroke).
            if (dragging) f.stroke(fingerX, fingerY, fingerX, fingerY, wipeRadius, wipeStrength(t))
            if (closingAt != 0L) {
                val close = 1f - ((t - closingAt).toFloat() / CLOSE_NS).coerceIn(0f, 1f)
                wipeGain = ease(close)
                if (close <= 0f) { f.clear(); closingAt = 0L; wipeGain = 0f }
            }
            wipeDirty = true
        }
        if (wipeDirty) {
            wipeDirty = false
            if (f.cols > 0) {
                f.toPixels(wipePx)
                wipeIx = (wipeIx + 1) % wipeBitmaps.size
                val b = wipeBitmaps[wipeIx]?.takeIf { it.width == f.cols && it.height == f.rows }
                    ?: android.graphics.Bitmap.createBitmap(f.cols, f.rows, android.graphics.Bitmap.Config.ARGB_8888)
                        .also { wipeBitmaps[wipeIx] = it }
                b.setPixels(wipePx, 0, f.cols, 0, 0, f.cols, f.rows)
                wipeBitmap = b
                wipeVersion++
            }
        }
        return pushes.isNotEmpty() || !f.isEmpty || dragging
    }

    /** Runs the wallpaper's clock while the app is visible; put once in the app. */
    @Composable
    fun Runner(reduce: Boolean) {
        val d = androidx.compose.ui.platform.LocalDensity.current.density
        LaunchedEffect(d) {
            dp = d
            wipeRadius = 44f * d
            val cell = (3f * d).coerceAtLeast(4f)
            if (wipe.cell != cell) wipe = FrostField(cell)
        }
        LaunchedEffect(reduce) { enabled = !reduce; frame.intValue++ }
        // The system's "remove animations" applies at once, even while nothing recomposes (an idle
        // screen): the frost stops on a still picture, and flows again when it is turned back off.
        val ctx = androidx.compose.ui.platform.LocalContext.current
        DisposableEffect(ctx) {
            val cr = ctx.contentResolver
            val obs = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    enabled = android.provider.Settings.Global.getFloat(
                        cr, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
                    ) != 0f
                    frame.intValue++
                    kick()
                }
            }
            cr.registerContentObserver(
                android.provider.Settings.Global.getUriFor(android.provider.Settings.Global.ANIMATOR_DURATION_SCALE), false, obs,
            )
            onDispose { cr.unregisterContentObserver(obs) }
        }
        DisposableEffect(Unit) { onDispose { reset() } }
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle, reduce) {
            // Only while the app can be seen: hidden, nothing is drawn or scheduled.
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                var last = -1L
                lastStep = 0L
                while (true) {
                    val drifting = live
                    val busy = !wipe.isEmpty || dragging || tapAt != 0L
                    if (!drifting && !busy) {
                        kicks.receive() // still wallpaper: wake only for a reaction (older phones)
                        last = -1L
                        lastStep = 0L
                    }
                    // The flowing frost draws at up to 60 frames a second (build 64); a 90 or 120 Hz screen
                    // skips frames rather than drawing it more often.
                    val t = withFrameNanos { it }
                    if (last >= 0 && !busy && t - last < MIN_FRAME_NS) continue
                    if (last >= 0 && live) time += ((t - last) / 1e9f).coerceIn(0f, 0.1f)
                    last = t
                    stepTouch(System.nanoTime())
                    frame.intValue++
                }
            }
        }
    }

    // ---- drawing (older phones: clearings over the still frost)

    /** Draws a swipe's field in the base colour; this scope's top-left is at [origin] (root px). */
    fun drawLights(scope: DrawScope, origin: Offset, dark: Boolean) {
        if (live || wipe.isEmpty) return
        val col = SmokedIce.underColor(dark)
        // The swipe's field, as one soft picture: its grey value becomes the base colour's opacity.
        val bmp = wipeBitmap ?: return
        if (wipe.isEmpty || wipeGain <= 0f) return
        val k = wipeGain * 1.3f // about what the shader's clear curve gives (it keeps a veil of frost)
        val m = android.graphics.ColorMatrix(
            floatArrayOf(
                0f, 0f, 0f, 0f, col.red * 255f,
                0f, 0f, 0f, 0f, col.green * 255f,
                0f, 0f, 0f, 0f, col.blue * 255f,
                k, 0f, 0f, 0f, 0f,
            ),
        )
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = android.graphics.ColorMatrixColorFilter(m)
        }
        val cell = wipe.cell
        val l = -origin.x
        val t = -origin.y
        scope.drawContext.canvas.nativeCanvas.drawBitmap(
            bmp, null, android.graphics.RectF(l, t, l + bmp.width * cell, t + bmp.height * cell), paint,
        )
    }

    /**
     * The wallpaper behind the screen: the live frost on Android 13+ (unless motion is reduced), else
     * the still frost [img] with any clearings over it.
     */
    fun drawWall(scope: DrawScope, img: ImageBitmap?, dark: Boolean, origin: Offset, density: Float) {
        if (live && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            val w = WallFrame.size
            // [density] comes from outside: inside a layer recording the scope's own density can't be read.
            scope.drawRect(SmokedIce.brush(w.width.toFloat(), w.height.toFloat(), dark, time, density))
            return
        }
        if (img != null) scope.drawImage(img)
        drawLights(scope, origin, dark)
    }
}

/** Whether anybody is touching or scrolling the screen: screens built ahead of time wait for a quiet moment. */
internal object Quiet {
    private const val AFTER_MS = 350L
    private var since = 0L
    var touching = false
        set(on) { field = on; since = android.os.SystemClock.uptimeMillis() }

    /** Returns once no finger has been down for a moment (long enough for a short fling to end). */
    suspend fun wait() {
        while (touching || since != 0L && android.os.SystemClock.uptimeMillis() - since < AFTER_MS) kotlinx.coroutines.delay(100)
    }
}

/**
 * Feeds the background's reactions from every touch on the screen, without taking any: it only
 * watches (Initial pass, nothing consumed), so every control and gesture works exactly as before.
 */
fun Modifier.reactiveBackgroundInput(): Modifier = composed {
    val originState = remember { floatArrayOf(0f, 0f) }
    this
        .onGloballyPositioned { val p = it.positionInRoot(); originState[0] = p.x; originState[1] = p.y }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                Quiet.touching = true
                val ox = originState[0]
                val oy = originState[1]
                BgMotion.press(down.position.x + ox, down.position.y + oy)
                val slop = viewConfiguration.touchSlop
                val tapMax = viewConfiguration.longPressTimeoutMillis
                var drag = false
                var tap = false
                try {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) {
                            tap = !drag && ch.uptimeMillis - down.uptimeMillis < tapMax
                            break
                        }
                        val tx = ch.position.x - down.position.x
                        val ty = ch.position.y - down.position.y
                        if (!drag && tx * tx + ty * ty > slop * slop) drag = true
                        if (drag) BgMotion.drag(tx, ty)
                    }
                } finally {
                    Quiet.touching = false
                    BgMotion.release(tap)
                }
            }
        }
}

// ============================== bouncy buttons ==============================

/**
 * A small compression while pressed and one short, controlled bounce on release (about a quarter of a
 * second, a single overshoot, no wobble). The click itself runs at once, as before; a cancelled press
 * just returns to rest. Drawn only: the button's bounds and touch area never change.
 */
fun Modifier.pressBounce(source: InteractionSource, enabled: Boolean = true): Modifier = composed {
    val reduce = rememberReducedMotion()
    val scale = remember { Animatable(1f) }
    val on by rememberUpdatedState(enabled && !reduce)
    // Where the button is, for the smoke it pushes when tapped (the wallpaper; nothing on the button).
    val bounds = remember { arrayOf(Rect.Zero) }
    val pushes by rememberUpdatedState(enabled)
    LaunchedEffect(source) {
        source.interactions.collect { i ->
            if (!on) { if (scale.value != 1f) scale.snapTo(1f); return@collect }
            when (i) {
                is PressInteraction.Press -> launch { scale.animateTo(0.94f, spring(dampingRatio = 1f, stiffness = 1800f)) }
                is PressInteraction.Release -> launch {
                    scale.animateTo(1f, keyframes {
                        durationMillis = 260
                        1.035f at 95 using Motion.Standard
                        1f at 260 using Motion.Settle
                    })
                }
                is PressInteraction.Cancel -> launch { scale.animateTo(1f, tween(140, easing = Motion.Settle)) }
            }
        }
    }
    onGloballyPositioned { bounds[0] = it.boundsInRoot() }
        // A finger tap on this button moves the smoke around it. Seen from the touch itself (only
        // watched, nothing consumed), so it counts even when the button changes or disables itself on
        // click, before any press interaction would arrive.
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val slop = viewConfiguration.touchSlop
                val tapMax = viewConfiguration.longPressTimeoutMillis
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    val dx = ch.position.x - down.position.x
                    val dy = ch.position.y - down.position.y
                    if (dx * dx + dy * dy > slop * slop) break
                    if (!ch.pressed) {
                        val inside = ch.position.x >= 0f && ch.position.y >= 0f &&
                            ch.position.x <= size.width && ch.position.y <= size.height
                        if (pushes && inside && ch.uptimeMillis - down.uptimeMillis < tapMax) BgMotion.button(bounds[0])
                        break
                    }
                }
            }
        }
        .graphicsLayer {
            val s = scale.value
            scaleX = s
            scaleY = s
        }
}

/**
 * The indication for glass buttons that give [pressBounce]: no ripple (the press is the bounce, never
 * both), but a clear ring while the button has keyboard focus. The ring follows a capsule's outline.
 */
object GlassFocusIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = FocusRingNode(interactionSource)
    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = 0x6a55
}

private class FocusRingNode(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode {
    private var focused = false

    override fun onAttach() {
        coroutineScope.launch {
            val held = ArrayList<FocusInteraction.Focus>(1)
            source.interactions.collect { i ->
                when (i) {
                    is FocusInteraction.Focus -> held += i
                    is FocusInteraction.Unfocus -> held -= i.focus
                }
                val f = held.isNotEmpty()
                if (f != focused) { focused = f; invalidateDraw() }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!focused) return
        val inset = 2.dp.toPx()
        val h = size.height - 2 * inset
        drawRoundRect(
            GlassFocusRing,
            topLeft = Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(size.width - 2 * inset, h),
            cornerRadius = CornerRadius(h / 2f),
            style = Stroke(2.dp.toPx()),
        )
    }
}

private val GlassFocusRing = Color(0xFFE8B76A)

/**
 * The press for rows, tiles and other tappable surfaces that aren't buttons (0.3.6), the default
 * indication app-wide (DeDoomTheme): no ripple; a glass slab (the lens finish's veil and edge light)
 * rises under the finger inside the row and sinks away on release, under the row's words. A clear ring
 * shows keyboard focus. Controls with a face of their own (buttons, chips) use [GlassFocusIndication]
 * and [pressBounce] instead, and the dock and the task ticket's swipe surface use none.
 */
object GlassPressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = GlassPressNode(interactionSource)
    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = 0x6a56
}

private class GlassPressNode(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode {
    private val shown = Animatable(0f)
    private var focused = false
    private var job: Job? = null
    private val path = Path()

    override fun onAttach() {
        coroutineScope.launch {
            // Back on screen (navigation away and back): always start at rest.
            shown.snapTo(0f)
            invalidateDraw()
            val presses = ArrayList<PressInteraction.Press>(1)
            val focuses = ArrayList<FocusInteraction.Focus>(1)
            // The wanted state is kept here, not read from shown.targetValue: a quick tap sends Press and
            // Release together, before the rise has started, and must still end at rest (0.3.10; reading
            // targetValue left the glass stuck up after quick taps, e.g. Activity › Me / Partner).
            var want = 0f
            source.interactions.collect { i ->
                var cancelled = false
                when (i) {
                    is PressInteraction.Press -> presses += i
                    is PressInteraction.Release -> presses -= i.press
                    is PressInteraction.Cancel -> { presses -= i.press; cancelled = true }
                    is FocusInteraction.Focus -> focuses += i
                    is FocusInteraction.Unfocus -> focuses -= i.focus
                }
                val f = focuses.isNotEmpty()
                if (f != focused) { focused = f; invalidateDraw() }
                val to = if (presses.isNotEmpty()) 1f else 0f
                if (to != want) {
                    want = to
                    job?.cancel()
                    job = launch {
                        if (to > 0f) {
                            shown.animateTo(1f, tween(90, easing = Motion.Settle)) { invalidateDraw() }
                        } else {
                            // A tap lifted before the glass was up: let it finish rising, so every tap
                            // shows it for a moment. A cancelled press (dragged off, scrolled) just fades.
                            if (!cancelled && shown.value < 1f) {
                                shown.animateTo(1f, tween((90 * (1f - shown.value)).toInt().coerceAtLeast(16), easing = Motion.Settle)) { invalidateDraw() }
                            }
                            // Out a little slower than in.
                            shown.animateTo(0f, tween(280, easing = Motion.Settle)) { invalidateDraw() }
                        }
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() = drawGlassPress(shown.value, focused, path)
}

/**
 * What [GlassPressIndication] draws: the glass slab at strength [a] (0 = none) under the content, then
 * the focus ring while [focused]. Shared with [touchGlassPress], so both look exactly alike.
 */
private fun ContentDrawScope.drawGlassPress(a: Float, focused: Boolean, path: Path) {
    if (a > 0.004f && size.width > 0f && size.height > 0f) {
        val dark = Look.dark.value
        val ix = minOf(6.dp.toPx(), size.width * 0.06f)
        val iy = minOf(3.dp.toPx(), size.height * 0.08f)
        val w = size.width - 2 * ix
        val h = size.height - 2 * iy
        val r = minOf(18.dp.toPx(), h / 2f)
        path.reset()
        path.addRoundRect(androidx.compose.ui.geometry.RoundRect(ix, iy, ix + w, iy + h, CornerRadius(r)))
        val top = if (dark) Color.White.copy(alpha = 0.09f * a) else Color.White.copy(alpha = 0.40f * a)
        val bottom = if (dark) Color.White.copy(alpha = 0.035f * a) else Color.White.copy(alpha = 0.16f * a)
        clipPath(path) { drawRect(Brush.verticalGradient(listOf(top, bottom), startY = iy, endY = iy + h)) }
        drawLensEdges(path, dark, 0.9f, topLeft = Offset(ix, iy), extent = androidx.compose.ui.geometry.Size(w, h), alpha = a)
    }
    drawContent()
    if (!focused) return
    val inset = 2.dp.toPx()
    drawRoundRect(
        GlassFocusRing,
        topLeft = Offset(inset, inset),
        size = androidx.compose.ui.geometry.Size(size.width - 2 * inset, size.height - 2 * inset),
        cornerRadius = CornerRadius(minOf(18.dp.toPx(), (size.height - 2 * inset) / 2f)),
        style = Stroke(2.dp.toPx()),
    )
}

/**
 * The [GlassPressIndication] slab for a row in a scrolling list, driven by the finger itself (0.3.8):
 * it rises the moment a finger touches the row (no wait for the list's tap delay). A hold keeps it up;
 * a quick tap that lifts before it is fully up still lets it finish rising (about 90 ms) and then fades
 * it, so every tap shows it; it clears at once (fading) when the finger starts to scroll (moves past
 * the touch slop) or the gesture is cancelled. Touches are only watched, never consumed, so the row's
 * clickable still decides what is a tap. [source] adds keyboard presses and the focus ring. The latest
 * state always wins (collectLatest), so the glass never stays after a tap, a scroll or Back. Give the
 * clickable `indication = null`.
 */
fun Modifier.touchGlassPress(source: InteractionSource): Modifier = composed {
    var touching by remember { mutableStateOf(false) }
    /** Counts fingers lifted on the row without scrolling (taps and holds). */
    var lifts by remember { mutableIntStateOf(0) }
    var keyPresses by remember { mutableIntStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    val shown = remember { Animatable(0f) }
    LaunchedEffect(source) {
        val presses = ArrayList<PressInteraction.Press>(1)
        val focuses = ArrayList<FocusInteraction.Focus>(1)
        source.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> presses += i
                is PressInteraction.Release -> presses -= i.press
                is PressInteraction.Cancel -> presses -= i.press
                is FocusInteraction.Focus -> focuses += i
                is FocusInteraction.Unfocus -> focuses -= i.focus
            }
            keyPresses = presses.size
            focused = focuses.isNotEmpty()
        }
    }
    LaunchedEffect(Unit) {
        var seenLifts = 0
        androidx.compose.runtime.snapshotFlow { Triple(touching, keyPresses > 0, lifts) }
            .collectLatest { (t, k, n) ->
                val lifted = n != seenLifts
                seenLifts = n
                if (t || k) {
                    shown.animateTo(1f, tween(90, easing = Motion.Settle))
                } else {
                    // A tap lifted before the glass was up: let it finish rising first.
                    if (lifted && shown.value < 1f) {
                        shown.animateTo(1f, tween((90 * (1f - shown.value)).toInt().coerceAtLeast(16), easing = Motion.Settle))
                    }
                    // Out a little slower than in.
                    shown.animateTo(0f, tween(280, easing = Motion.Settle))
                }
            }
    }
    val path = remember { Path() }
    this
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touching = true
                var lifted = false
                try {
                    val slop = viewConfiguration.touchSlop
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) {
                            lifted = true
                            break
                        }
                        val dx = ch.position.x - down.position.x
                        val dy = ch.position.y - down.position.y
                        if (dx * dx + dy * dy > slop * slop) break // scrolling: not a press
                    }
                } finally {
                    // touching first, then the lift: either order of reading ends with the glass cleared.
                    touching = false
                    if (lifted) lifts++
                }
            }
        }
        .drawWithContent { drawGlassPress(shown.value, focused, path) }
}

/** A tappable row's resting face (0.3.7): rounded, not a pill. */
private val RowFaceShape = Corners.field

/** The face sits 8 dp in from the card's sides and 3 dp from the next row, so grouped rows still read as one card. */
private val RowFaceInset = androidx.compose.ui.unit.DpOffset(8.dp, 3.dp)

/**
 * A tappable row's own glass (0.3.7): the Start button's finish ([glassFace]) on a rounded face a little
 * inside the row, with a lighter rim and shadow so rows grouped in a card don't read as heavy pills. It
 * is always drawn, so the row looks the same at rest, before a tap and after Back. A press only
 * brightens this same face (in quickly, out a little slower; a cancelled press just fades back); it
 * never adds a second glass layer, so the row's clickable takes [GlassFocusIndication] (a focus ring
 * only), not the app-wide [GlassPressIndication]. Drawn behind the content; layout and touch unchanged.
 */
fun Modifier.rowGlass(source: InteractionSource): Modifier = composed {
    val lit = remember { Animatable(0f) }
    LaunchedEffect(source) {
        val presses = ArrayList<PressInteraction.Press>(1)
        // The wanted state is kept here, not read from lit.targetValue: a quick tap sends Press and
        // Release together, before the first animation has started, and must still end at rest.
        var want = 0f
        var job: Job? = null
        source.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> presses += i
                is PressInteraction.Release -> presses -= i.press
                is PressInteraction.Cancel -> presses -= i.press
            }
            val to = if (presses.isNotEmpty()) 1f else 0f
            if (to != want) {
                want = to
                job?.cancel()
                job = launch { lit.animateTo(to, tween(if (to > 0f) 90 else 260, easing = Motion.Settle)) }
            }
        }
    }
    val dark = Look.dark.value
    val wash = if (dark) Color.White.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.30f)
    glassFace(RowFaceShape, LocalGlassBed.current, edge = 0.6f, depth = 0.35f, inset = RowFaceInset)
        .drawWithCache {
            val ix = RowFaceInset.x.toPx()
            val iy = RowFaceInset.y.toPx()
            val inner = androidx.compose.ui.geometry.Size((size.width - 2 * ix).coerceAtLeast(0f), (size.height - 2 * iy).coerceAtLeast(0f))
            val path = Path().apply {
                addOutline(RowFaceShape.createOutline(inner, layoutDirection, this@drawWithCache))
                translate(Offset(ix, iy))
            }
            onDrawBehind {
                val a = lit.value
                if (a > 0.004f) clipPath(path) { drawRect(wash, alpha = a) }
            }
        }
}

// ============================== small settles ==============================

/**
 * One small spring settle each time [key] changes after the first composition, while [active] (the
 * selected date chip): a quick dip in scale, then a single soft overshoot back to rest. Drawn only, so layout,
 * touch area and text stay exactly where they are. Reduced motion: nothing moves.
 */
fun Modifier.settleOnChange(key: Any?, active: Boolean = true): Modifier = composed {
    val reduce = rememberReducedMotion()
    val scale = remember { Animatable(1f) }
    val first = remember { booleanArrayOf(true) }
    val on by rememberUpdatedState(active)
    LaunchedEffect(key) {
        if (first[0]) { first[0] = false; return@LaunchedEffect }
        if (reduce || !on) { scale.snapTo(1f); return@LaunchedEffect }
        scale.snapTo(minOf(scale.value, 0.93f))
        scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 900f))
    }
    graphicsLayer {
        val s = scale.value
        scaleX = s
        scaleY = s
    }
}

/**
 * Status words that changed in place (Your Day's next routine): they ease in from slightly faded and
 * 3 dp low, without any overshoot (text never bounces). Only when [key] changes after the first
 * composition, so returning to a screen never replays it. Reduced motion: a brief fade only.
 */
fun Modifier.statusSettle(key: Any?): Modifier = composed {
    val reduce = rememberReducedMotion()
    val t = remember { Animatable(1f) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(key) {
        if (first[0]) { first[0] = false; return@LaunchedEffect }
        t.snapTo(0f)
        t.animateTo(1f, if (reduce) tween(Motion.REDUCED) else spring(dampingRatio = 1f, stiffness = 700f))
    }
    graphicsLayer {
        val v = t.value
        alpha = 0.45f + 0.55f * v
        if (!reduce) translationY = (1f - v) * 3.dp.toPx()
    }
}

/**
 * How bright a row's status is right now: 1 just after [key] changed (a rule that just applied), back
 * to 0 within [Motion.FLASH]. Only that row's words brighten; the card and the screen stay as they are.
 * Never on the first composition or when a value first arrives. Reduced motion: a shorter fade.
 */
@Composable
fun rememberStatusFlash(key: Any?): () -> Float {
    val reduce = rememberReducedMotion()
    val a = remember { Animatable(0f) }
    val prev = remember { arrayOf(key) }
    LaunchedEffect(key) {
        // Not on the first composition, and not when a value first arrives (loading, then shown).
        val was = prev[0]
        prev[0] = key
        if (was == null || key == null || was == key) return@LaunchedEffect
        a.snapTo(1f)
        a.animateTo(0f, tween(if (reduce) Motion.REDUCED * 3 else Motion.FLASH, easing = LinearEasing))
    }
    return { a.value }
}

// ============================== sheets ==============================

/**
 * Closes a bottom sheet the way it opened (slides down), then calls [onClosed]. Safe to call twice.
 * Use it for the sheet's own Close / Done buttons; swipes and Back already animate by themselves.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberSheetCloser(state: SheetState, onClosed: () -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(onClosed)
    val done = remember { booleanArrayOf(false) }
    return remember(state) {
        {
            if (!done[0]) {
                done[0] = true
                scope.launch { runCatching { state.hide() } }.invokeOnCompletion { current() }
            }
        }
    }
}

// ============================== content swapped in place ==============================

/** One content of a [Swap]: its key for good, its value as it is now. */
private class Held<T>(val key: Any?, value: T) {
    var value by mutableStateOf(value)
}

/**
 * Swaps [target]'s content with a short crossfade, as one block (no stagger); the height eases
 * between the two instead of jumping. [key] decides what counts as new content.
 */
@Composable
fun <T> Swap(
    target: T,
    modifier: Modifier = Modifier,
    key: (T) -> Any? = { it },
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable (T) -> Unit,
) {
    val reduce = rememberReducedMotion()
    // AnimatedContent is only told of a new key, never of a new value under the same one: until its next frame
    // that would leave it unsettled, and in the background, where no frame comes, recomposing without end.
    val k = key(target)
    val held = remember(k) { Held(k, target) }
    held.value = target
    AnimatedContent(
        targetState = held,
        modifier = modifier,
        contentKey = { it.key },
        contentAlignment = contentAlignment,
        transitionSpec = {
            if (reduce) {
                fadeIn(tween(Motion.REDUCED)) togetherWith fadeOut(tween(Motion.REDUCED)) using SizeTransform(clip = false) { _, _ -> tween(0) }
            } else {
                fadeIn(tween(Motion.SWAP, easing = LinearEasing)) togetherWith fadeOut(tween(Motion.SWAP * 2 / 3, easing = LinearEasing)) using
                    SizeTransform(clip = false) { _, _ -> tween(Motion.SWAP + 40, easing = Motion.Settle) }
            }
        },
        label = "swap",
    ) { content(it.value) }
}

/**
 * Swaps [target]'s content without ever showing two at once (0.3.10, Activity › Me / Partner): the old
 * content goes at once and only the newest fades in, so their text never overlaps and fast taps settle
 * on the latest choice. Use where the two contents are different screens of text; [Swap] crossfades.
 */
@Composable
fun <T> SwapSolo(
    target: T,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val reduce = rememberReducedMotion()
    // The first content (opening the screen, or coming back to it) shows at once; later ones fade in.
    val shownOnce = remember { booleanArrayOf(false) }
    androidx.compose.runtime.key(target) {
        val alpha = remember { Animatable(if (reduce || !shownOnce[0]) 1f else 0f) }
        androidx.compose.runtime.SideEffect { shownOnce[0] = true }
        LaunchedEffect(Unit) {
            if (alpha.value < 1f) alpha.animateTo(1f, tween(Motion.SWAP, easing = LinearEasing))
        }
        Box(modifier.graphicsLayer { this.alpha = alpha.value }) { content(target) }
    }
}

// ============================== light / dark ==============================

/** Switches the look; the host crossfades the colours. */
val LocalThemeSwitch = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

/** Where the sun / moon switch is (root px): it stays live during the crossfade so its thumb slides. */
internal object ThemeHole {
    var rect: Rect = Rect.Zero
}

/**
 * Light / dark without a white flash or a jump: the screen as it was is laid over the new look and
 * fades out, so every colour changes together. The sun / moon switch is left out of the old picture,
 * so its thumb is seen sliding. Layout never changes. A second switch mid-fade starts from what is
 * on screen. Reduced motion: the look changes at once.
 */
@Composable
fun ThemeCrossfadeHost(content: @Composable () -> Unit) {
    val c = LocalContext.current
    val layer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    val reduce = rememberReducedMotion()
    var old by remember { mutableStateOf<ImageBitmap?>(null) }
    val fade = remember { Animatable(0f) }
    val job = remember { arrayOfNulls<Job>(1) }
    val switch: (Boolean) -> Unit = remember(reduce) {
        { dark ->
            if (dark != Look.dark.value) {
                job[0]?.cancel()
                if (reduce) {
                    old = null
                    Look.set(c, dark)
                } else job[0] = scope.launch {
                    // The other look's wallpaper is drawn off the main thread while the old screen is captured.
                    val size = WallFrame.size
                    val density = androidx.compose.ui.unit.Density(c.resources.displayMetrics.density)
                    // The live frost needs no picture: then there is nothing to wait for.
                    val warm = if (BgMotion.live) null else launch(Dispatchers.Default) { WallCache.get(size.width, size.height, dark, density) }
                    val shot = runCatching { layer.toImageBitmap() }.getOrNull()
                    warm?.join()
                    Look.set(c, dark)
                    if (shot == null) { old = null; return@launch }
                    old = shot
                    fade.snapTo(1f)
                    fade.animateTo(0f, tween(Motion.THEME, easing = LinearEasing))
                    old = null
                }
            }
        }
    }
    CompositionLocalProvider(LocalThemeSwitch provides switch) {
        Box(
            Modifier.drawWithContent {
                val shot = old
                layer.record {
                    this@drawWithContent.drawContent()
                    if (shot != null) {
                        val a = fade.value
                        val hole = ThemeHole.rect
                        if (hole.isEmpty) drawImage(shot, alpha = a)
                        else {
                            val p = Path().apply {
                                addRoundRect(androidx.compose.ui.geometry.RoundRect(hole, CornerRadius(hole.height / 2f)))
                            }
                            clipPath(p, ClipOp.Difference) { drawImage(shot, alpha = a) }
                        }
                    }
                }
                drawLayer(layer)
            },
        ) { content() }
    }
}

/** Reports this element's bounds as the sun / moon switch's (see [ThemeCrossfadeHost]). */
fun Modifier.themeHole(): Modifier = onGloballyPositioned { ThemeHole.rect = it.boundsInRoot() }
