package com.dedoom.app

import android.graphics.BitmapShader
import android.graphics.Shader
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.math.tanh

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
 * The Smoked Ice wallpaper's state (0.3.3): its drift clock and its clearings. The frost drifts on its
 * own while the app is visible (the texture itself flows and changes shape); a tap clears one small soft
 * patch, a swipe opens one continuous channel that follows the finger and refrosts behind it, closing
 * as one surface on release, and a switch drags a tiny clearing along with its thumb that fades back. Drawn only (layout and touch never change), behind everything and inside each
 * lens glass (see [SmokedIce]). Stops while the app is hidden; reduced motion: a still picture, no
 * clearings.
 *
 * Pacing: about 30 frames a second while only the frost flows, every frame while a touch reaction is
 * moving or fading. Main thread only (fed from pointer input, stepped by the app's frame clock).
 */
internal object BgMotion {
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

    /** A point clearing: a tap's small patch, or the tiny one a switch thumb drags along. */
    private class Spot {
        var x = 0f; var y = 0f
        var fromX = 0f; var fromY = 0f; var toX = 0f; var toY = 0f
        var moveAt = 0L; var moveNs = 0L
        var born = 0L
        var fadeFrom = Long.MAX_VALUE
        var fadeNs = TAP_FADE_NS
        var radius = 0f
        /** Computed each frame for drawing. */
        var strength = 0f
    }

    /** A point on a swipe's path; [s] and [r] are this frame's clearing strength and radius there. */
    private class Pt(var x: Float, var y: Float, var t: Long) {
        var s = 0f
        var r = 0f
    }

    /**
     * One swipe's frost deformation: a single soft channel along the finger's recent path (the last
     * point is the finger). Fully clear at the finger, it closes again behind it, by distance along
     * the path and by age, so the trailing edge refrosts smoothly; a reversal folds the same channel
     * back on itself (strengths never add up). On release the whole channel closes as one.
     */
    private class Strand(val born: Long) {
        val pts = ArrayList<Pt>(MAX_STRAND + 1)
        var releasedAt = 0L // 0 = the finger is still down
    }

    private val spots = ArrayList<Spot>(SmokedIce.MAX_SPOTS)
    private val strands = ArrayList<Strand>(2)
    private var strand: Strand? = null // the one under the finger now
    private var downX = 0f
    private var downY = 0f
    private var down = false
    private var dragging = false
    private var lastPress = 0L
    private val kicks = Channel<Unit>(Channel.CONFLATED)

    private const val RISE_NS = 120_000_000L
    private const val TAP_HOLD_NS = 90_000_000L
    private const val TAP_FADE_NS = 900_000_000L
    private const val TOGGLE_FADE_NS = 650_000_000L
    /** Behind the finger the channel stays clear this long, then has refrosted by [WAKE_AGE_NS]. */
    private const val WAKE_HOLD_NS = 80_000_000L
    private const val WAKE_AGE_NS = 700_000_000L
    /** After release the whole channel closes over this long, as one surface. */
    private const val CLOSE_NS = 480_000_000L
    /** Points per swipe (two swipes fit the shader: the one closing and the one under the finger). */
    private const val MAX_STRAND = SmokedIce.MAX_TRAIL / 2

    /** Density-dependent sizes, set once by [Runner]. */
    private var tapRadius = 120f
    private var wakeRadius = 110f
    private var toggleRadius = 46f
    private var wakeStep = 22f
    private var wakeLength = 300f

    fun reset() {
        spots.clear()
        strands.clear()
        strand = null
        down = false
        dragging = false
        frame.intValue++
        epoch.intValue++
    }

    /**
     * Writes this frame's reactions for the shader: spots as (x, y, radius, strength) into [spotOut];
     * swipe points as (x, y, radius, strength) into [trailOut], where a negative radius starts a new
     * swipe (no segment joins it to the point before); the points' bounding box (left, top, right,
     * bottom, empty when none) into [box]. Returns the number of swipe points.
     */
    fun fill(spotOut: FloatArray, trailOut: FloatArray, box: FloatArray): Int {
        java.util.Arrays.fill(spotOut, 0f)
        java.util.Arrays.fill(trailOut, 0f)
        var i = 0
        for (c in spots) {
            if (i + 4 > spotOut.size) break
            if (c.strength <= 0.003f) continue
            spotOut[i] = c.x; spotOut[i + 1] = c.y; spotOut[i + 2] = c.radius; spotOut[i + 3] = c.strength
            i += 4
        }
        var n = 0
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (s in strands) {
            var first = true
            for (p in s.pts) {
                if ((n + 1) * 4 > trailOut.size) break
                val rad = maxOf(p.r, 1f)
                trailOut[n * 4] = p.x; trailOut[n * 4 + 1] = p.y
                trailOut[n * 4 + 2] = if (first) -rad else rad
                trailOut[n * 4 + 3] = p.s
                l = minOf(l, p.x - rad); t = minOf(t, p.y - rad); r = maxOf(r, p.x + rad); b = maxOf(b, p.y + rad)
                first = false
                n++
            }
        }
        if (n == 0) { box[0] = 0f; box[1] = 0f; box[2] = -1f; box[3] = -1f } else { box[0] = l; box[1] = t; box[2] = r; box[3] = b }
        return n
    }

    /** True while a reaction shows in the root-px rect ([x], [y], [w], [h]). */
    fun reaches(x: Float, y: Float, w: Float, h: Float): Boolean {
        for (c in spots) {
            var x0 = c.x; var x1 = c.x; var y0 = c.y; var y1 = c.y
            if (c.moveNs > 0) {
                x0 = minOf(x0, c.fromX, c.toX); x1 = maxOf(x1, c.fromX, c.toX)
                y0 = minOf(y0, c.fromY, c.toY); y1 = maxOf(y1, c.fromY, c.toY)
            }
            val r = c.radius
            if (x1 + r > x && x0 - r < x + w && y1 + r > y && y0 - r < y + h) return true
        }
        for (s in strands) for (p in s.pts) {
            val r = maxOf(p.r, wakeRadius)
            if (p.x + r > x && p.x - r < x + w && p.y + r > y && p.y - r < y + h) return true
        }
        return false
    }

    /** A finger went down at [x], [y] (root px). Nothing shows yet: a tap or a swipe decides. */
    fun press(x: Float, y: Float) {
        if (!enabled) return
        lastPress = System.nanoTime()
        down = true
        dragging = false
        downX = x; downY = y
    }

    /**
     * The finger moved, ([totalDx], [totalDy]) px from where it went down, after the touch became a
     * drag: the swipe's channel grows from where it went down and follows the finger.
     */
    fun drag(totalDx: Float, totalDy: Float) {
        if (!enabled || !down) return
        val t = System.nanoTime()
        val x = downX + totalDx
        val y = downY + totalDy
        val s = strand
        if (!dragging || s == null) {
            dragging = true
            val ns = Strand(t)
            ns.pts += Pt(downX, downY, t)
            ns.pts += Pt(x, y, t)
            if (strands.size >= 2) strands.removeAt(0)
            strands += ns
            strand = ns
            epoch.intValue++
        } else {
            val pts = s.pts
            val head = pts.last()
            val prev = pts[pts.size - 2]
            head.x = x; head.y = y; head.t = t
            val dx = x - prev.x
            val dy = y - prev.y
            // Every step travelled leaves the finger's point behind on the path; a new one follows on.
            if (dx * dx + dy * dy >= wakeStep * wakeStep) {
                pts += Pt(x, y, t)
                if (pts.size > MAX_STRAND) pts.removeAt(0)
            }
        }
        kick()
    }

    /**
     * The finger lifted (or the gesture was taken away). A swipe's channel closes; an actual [tap]
     * (no drag, not held, not cancelled) clears one small patch that gently refrosts.
     */
    fun release(tap: Boolean) {
        if (!enabled) return
        val t = System.nanoTime()
        strand?.let { if (it.releasedAt == 0L) it.releasedAt = t }
        strand = null
        if (down && !dragging && tap) {
            if (spots.size >= SmokedIce.MAX_SPOTS) spots.removeAt(0)
            spots += Spot().apply {
                x = downX; y = downY; toX = downX; toY = downY
                born = t; radius = tapRadius
                fadeFrom = t + RISE_NS + TAP_HOLD_NS; fadeNs = TAP_FADE_NS
            }
            epoch.intValue++
        }
        down = false
        dragging = false
        kick()
    }

    /** True when a finger went down within [ms]: a switch only clears for a change the user made. */
    fun recentPress(ms: Long = 700): Boolean = enabled && System.nanoTime() - lastPress < ms * 1_000_000L

    /**
     * A switch moved its thumb from [from] to [to] (root px) over [durMs]: a tiny clearing follows the
     * thumb, then fades back. The tap's own patch becomes that one (never a second one on top).
     */
    fun toggle(from: Offset, to: Offset, durMs: Int) {
        if (!enabled) return
        val t = System.nanoTime()
        val c = spots.lastOrNull()?.takeIf { t - it.born < 800_000_000L }
            ?: Spot().apply { born = t }.also {
                if (spots.size >= SmokedIce.MAX_SPOTS) spots.removeAt(0)
                spots += it
            }
        c.x = from.x; c.y = from.y
        c.fromX = from.x; c.fromY = from.y
        c.toX = to.x; c.toY = to.y
        c.moveAt = t; c.moveNs = durMs * 1_000_000L
        c.radius = toggleRadius
        c.fadeFrom = t + c.moveNs // refrosts as the thumb lands
        c.fadeNs = TOGGLE_FADE_NS
        epoch.intValue++
        kick()
    }

    private fun kick() { kicks.trySend(Unit) }

    private fun ease(t: Float) = t * t * (3f - 2f * t)

    private fun ramp(t: Long, from: Long, to: Long): Float = ease(((t - from).toFloat() / (to - from)).coerceIn(0f, 1f))

    /** One frame for the touch reactions. False once none is left. */
    private fun stepTouch(t: Long): Boolean {
        val si = spots.iterator()
        while (si.hasNext()) {
            val c = si.next()
            val rise = ((t - c.born).toFloat() / RISE_NS).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) }
            val fade = if (t < c.fadeFrom) 1f else 1f - ((t - c.fadeFrom).toFloat() / c.fadeNs).coerceIn(0f, 1f)
            if (fade <= 0f) { si.remove(); continue }
            if (c.moveNs > 0) {
                val p = ((t - c.moveAt).toFloat() / c.moveNs).coerceIn(0f, 1f)
                val e = Motion.Settle.transform(p)
                c.x = c.fromX + (c.toX - c.fromX) * e
                c.y = c.fromY + (c.toY - c.fromY) * e
            }
            // Refrosting eases in and out, so the frost closes softly, never pops.
            c.strength = rise * ease(fade)
        }
        val it = strands.iterator()
        while (it.hasNext()) {
            val s = it.next()
            val held = s.releasedAt == 0L
            val close = if (held) 1f else 1f - ((t - s.releasedAt).toFloat() / CLOSE_NS).coerceIn(0f, 1f)
            if (close <= 0f) { if (s === strand) strand = null; it.remove(); continue }
            val shut = ease(close)
            val g = ramp(t, s.born, s.born + RISE_NS) * shut
            val pts = s.pts
            var arc = 0f
            for (i in pts.indices.reversed()) {
                val p = pts[i]
                if (i < pts.size - 1) {
                    val q = pts[i + 1]
                    val dx = q.x - p.x
                    val dy = q.y - p.y
                    arc += sqrt(dx * dx + dy * dy)
                }
                // The finger's own point stays clear while it is held still.
                val age = if (held && i == pts.size - 1) 1f else 1f - ramp(t, p.t + WAKE_HOLD_NS, p.t + WAKE_AGE_NS)
                val len = 1f - ease(((arc - 0.3f * wakeLength) / (0.7f * wakeLength)).coerceIn(0f, 1f))
                val k = age * len
                p.s = g * k
                // The channel narrows as it refrosts, from the edges in.
                p.r = wakeRadius * (0.4f + 0.6f * k) * (0.55f + 0.45f * shut)
            }
            // The fully refrosted tail goes (at least the finger's segment stays).
            while (pts.size > 2 && pts[0].s <= 0f && pts[1].s <= 0f) pts.removeAt(0)
        }
        return spots.isNotEmpty() || strands.isNotEmpty()
    }

    /** Runs the wallpaper's clock while the app is visible; put once in the app. */
    @Composable
    fun Runner(reduce: Boolean) {
        val d = androidx.compose.ui.platform.LocalDensity.current.density
        LaunchedEffect(d) {
            tapRadius = 46f * d
            wakeRadius = 44f * d
            toggleRadius = 18f * d
            wakeStep = 8f * d
            wakeLength = 120f * d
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
                while (true) {
                    val drifting = live
                    val busy = spots.isNotEmpty() || strands.isNotEmpty()
                    if (!drifting && !busy) {
                        kicks.receive() // still wallpaper: wake only for a reaction (older phones)
                        last = -1L
                    } else if (!busy) {
                        // The frost flowing alone: about 30 frames a second, at once when a touch reacts.
                        withTimeoutOrNull(30) { kicks.receive() }
                    }
                    val t = withFrameNanos { it }
                    if (last >= 0 && live) time += ((t - last) / 1e9f).coerceIn(0f, 0.1f)
                    last = t
                    stepTouch(System.nanoTime())
                    frame.intValue++
                }
            }
        }
    }

    // ---- drawing (older phones: clearings over the still frost)

    /** Draws the reactions as soft discs of the base colour; this scope's top-left is at [origin] (root px). */
    fun drawLights(scope: DrawScope, origin: Offset, dark: Boolean) {
        if (live || (spots.isEmpty() && strands.isEmpty())) return
        val col = SmokedIce.underColor(dark)
        fun disc(x: Float, y: Float, r: Float, a: Float) {
            if (a <= 0.004f || r < 1f) return
            val p = Offset(x - origin.x, y - origin.y)
            with(scope) {
                if (p.x + r < 0f || p.y + r < 0f || p.x - r > size.width || p.y - r > size.height) return
                drawCircle(
                    Brush.radialGradient(
                        0f to col.copy(alpha = a), 0.2f to col.copy(alpha = a), 1f to col.copy(alpha = 0f),
                        center = p, radius = r,
                    ),
                    radius = r, center = p,
                )
            }
        }
        for (c in spots) disc(c.x, c.y, c.radius, c.strength)
        for (s in strands) for (p in s.pts) disc(p.x, p.y, p.r, p.s)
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
    graphicsLayer {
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
    AnimatedContent(
        targetState = target,
        modifier = modifier,
        contentKey = key,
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
    ) { content(it) }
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
                    val warm = launch(Dispatchers.Default) { WallCache.get(size.width, size.height, dark, density) }
                    val shot = runCatching { layer.toImageBitmap() }.getOrNull()
                    warm.join()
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
