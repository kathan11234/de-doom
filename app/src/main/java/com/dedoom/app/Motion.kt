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

// ============================== reactive background ==============================

/**
 * The in-app background's reactions: a slight drift with any swipe or drag (pill, tickets, Later strip,
 * lists), a soft localized light under a tap, and a light that travels with a switch's thumb. Still when
 * idle: nothing redraws once the last reaction has settled. Drawn only (layout and touch never change);
 * the lens glass draws the same reaction for the part of the wallpaper it shows, so it stays visible
 * through every glass. Reduced motion: the background stays static.
 *
 * Main thread only (fed from pointer input, stepped by the app's frame clock).
 */
internal object BgMotion {
    /** Bumped every frame while a reaction moves; the background and lens glass read it while drawing. */
    val frame = mutableIntStateOf(0)

    /**
     * Bumped when a reaction starts (a new light, a drag, a switch). Each lens glass reads it, then reads
     * [frame] only while [reaches] says the reaction touches it, so a light redraws just the glass under it.
     */
    val epoch = mutableIntStateOf(0)

    /** False under reduced motion: no drift, no lights. */
    var enabled = true
        set(v) {
            field = v
            if (!v) reset()
        }

    // ---- drift (px, wallpaper offset)
    var driftX = 0f; private set
    var driftY = 0f; private set
    private var velX = 0f
    private var velY = 0f
    private var dragging = false
    private var seedX = 0f // drift when the current drag began, in the unclamped (atanh) space
    private var seedY = 0f
    private var maxDrift = 24f
    private var gain = 0.07f

    // ---- lights (root px)
    class Light {
        var x = 0f; var y = 0f
        var fromX = 0f; var fromY = 0f; var toX = 0f; var toY = 0f
        var moveAt = 0L; var moveNs = 0L
        var born = 0L
        var releasedAt = 0L // 0 = still held
        var fadeNs = FADE_NS
        var radius = 0f
        var strength = 1f
        /** Computed each frame for drawing. */
        var alpha = 0f
    }
    private val lights = ArrayList<Light>(MAX_LIGHTS)
    private var lastPress = 0L
    private var now = 0L
    private var running = false
    private val kicks = Channel<Unit>(Channel.CONFLATED)

    private const val MAX_LIGHTS = 2
    private const val RISE_NS = 80_000_000L
    private const val FADE_NS = 340_000_000L
    private const val QUICK_FADE_NS = 140_000_000L
    private const val HOLD_MAX_NS = 900_000_000L

    /** Density-dependent sizes, set once by [Runner]. */
    private var tapRadius = 220f
    private var toggleRadius = 160f

    fun reset() {
        driftX = 0f; driftY = 0f; velX = 0f; velY = 0f; dragging = false
        lights.clear()
        frame.intValue++
        epoch.intValue++
    }

    /** True while a reaction shows in the root-px rect ([x], [y], [w], [h]): a drift, or a light over it. */
    fun reaches(x: Float, y: Float, w: Float, h: Float): Boolean {
        if (dragging || driftX != 0f || driftY != 0f) return true
        for (l in lights) {
            var x0 = l.x; var x1 = l.x; var y0 = l.y; var y1 = l.y
            if (l.moveNs > 0) {
                x0 = minOf(x0, l.fromX, l.toX); x1 = maxOf(x1, l.fromX, l.toX)
                y0 = minOf(y0, l.fromY, l.toY); y1 = maxOf(y1, l.fromY, l.toY)
            }
            val r = l.radius
            if (x1 + r > x && x0 - r < x + w && y1 + r > y && y0 - r < y + h) return true
        }
        return false
    }

    /** A finger went down at [x], [y] (root px): a soft light rises under it. */
    fun press(x: Float, y: Float) {
        if (!enabled) return
        val t = System.nanoTime()
        lastPress = t
        if (lights.size >= MAX_LIGHTS) lights.removeAt(0) // never stack: the oldest gives way
        lights += Light().apply {
            this.x = x; this.y = y; toX = x; toY = y
            born = t; radius = tapRadius
        }
        epoch.intValue++
        kick()
    }

    /** The finger moved by ([dx], [dy]) px after the touch became a drag: the background drifts with it. */
    fun drag(totalDx: Float, totalDy: Float) {
        if (!enabled) return
        if (!dragging) {
            dragging = true
            seedX = atanhSafe(driftX / maxDrift) * maxDrift
            seedY = atanhSafe(driftY / maxDrift) * maxDrift
            // A drag is not a tap: its light leaves quickly.
            val t = System.nanoTime()
            lights.lastOrNull()?.let { if (it.releasedAt == 0L) { it.releasedAt = t; it.fadeNs = QUICK_FADE_NS } }
            epoch.intValue++
        }
        val nx = maxDrift * tanh((seedX + totalDx * gain) / maxDrift)
        val ny = maxDrift * tanh((seedY + totalDy * gain) / maxDrift)
        velX = 0f; velY = 0f
        driftX = nx; driftY = ny
        kick()
    }

    /** The finger lifted (or the gesture was taken away): lights fade, the drift settles back. */
    fun release() {
        if (!enabled) return
        dragging = false
        val t = System.nanoTime()
        lights.forEach { if (it.releasedAt == 0L) it.releasedAt = t }
        kick()
    }

    /** True when a finger went down within [ms]: a switch only lights up for a change the user made. */
    fun recentPress(ms: Long = 700): Boolean = enabled && System.nanoTime() - lastPress < ms * 1_000_000L

    /**
     * A switch moved its thumb from [from] to [to] (root px) over [durMs]: the light under the finger
     * (or a new one) travels with the thumb, then fades. One light, never a second one on top.
     */
    fun toggle(from: Offset, to: Offset, durMs: Int) {
        if (!enabled) return
        val t = System.nanoTime()
        val l = lights.lastOrNull()?.takeIf { t - it.born < 800_000_000L }
            ?: Light().apply { x = from.x; y = from.y; born = t; radius = toggleRadius }.also {
                if (lights.size >= MAX_LIGHTS) lights.removeAt(0)
                lights += it
            }
        l.fromX = l.x; l.fromY = l.y
        l.toX = to.x; l.toY = to.y
        l.moveAt = t; l.moveNs = durMs * 1_000_000L
        l.radius = toggleRadius
        l.releasedAt = t + l.moveNs // fade starts as the thumb lands
        epoch.intValue++
        kick()
    }

    private fun kick() { kicks.trySend(Unit) }

    /** One frame: lights' envelopes and positions, the drift's spring back. False once all is still. */
    private fun step(t: Long, dt: Float): Boolean {
        now = t
        val it = lights.iterator()
        while (it.hasNext()) {
            val l = it.next()
            if (l.releasedAt == 0L && t - l.born > HOLD_MAX_NS) l.releasedAt = t
            val rise = ((t - l.born).toFloat() / RISE_NS).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) }
            val fade = if (l.releasedAt == 0L || t < l.releasedAt) 1f
            else 1f - ((t - l.releasedAt).toFloat() / l.fadeNs).coerceIn(0f, 1f)
            if (fade <= 0f) { it.remove(); continue }
            if (l.moveNs > 0) {
                val p = ((t - l.moveAt).toFloat() / l.moveNs).coerceIn(0f, 1f)
                val e = Motion.Settle.transform(p)
                l.x = l.fromX + (l.toX - l.fromX) * e
                l.y = l.fromY + (l.toY - l.fromY) * e
            }
            l.alpha = rise * fade * fade * l.strength
        }
        if (!dragging) {
            // Critically damped spring back to rest (about a third of a second).
            val k = 260f
            val c = 2f * sqrt(k)
            velX += (-k * driftX - c * velX) * dt
            velY += (-k * driftY - c * velY) * dt
            driftX += velX * dt
            driftY += velY * dt
            if (abs(driftX) < 0.25f && abs(driftY) < 0.25f && abs(velX) < 2f && abs(velY) < 2f) {
                driftX = 0f; driftY = 0f; velX = 0f; velY = 0f
            }
        }
        return dragging || lights.isNotEmpty() || driftX != 0f || driftY != 0f
    }

    /** Runs the frame clock while something reacts; put once in the app. */
    @Composable
    fun Runner(reduce: Boolean) {
        val d = androidx.compose.ui.platform.LocalDensity.current.density
        LaunchedEffect(d) {
            tapRadius = 92f * d
            toggleRadius = 64f * d
            maxDrift = 10f * d
            gain = 0.06f
        }
        LaunchedEffect(reduce) { enabled = !reduce }
        DisposableEffect(Unit) { onDispose { reset() } }
        LaunchedEffect(Unit) {
            for (k in kicks) {
                if (running) continue
                running = true
                var last = -1L
                while (true) {
                    val t = withFrameNanos { it }
                    val more = step(t, if (last < 0) 0f else ((t - last) / 1e9f).coerceIn(0f, 0.05f))
                    last = t
                    frame.intValue++
                    if (!more) break
                }
                running = false
            }
        }
    }

    // ---- drawing

    /** Where lights are drawn from: dark warm light on smoked glass, a soft cream light on cream. */
    private fun lightColor(dark: Boolean) = if (dark) Color(0xFFFFD7A6) else Color(0xFFFFF4E2)
    private fun lightPeak(dark: Boolean) = if (dark) 0.17f else 0.62f

    /**
     * Draws the lights into this scope, whose top-left is at [origin] in root px. Clip first: the lens
     * glass clips to its own shape.
     */
    fun drawLights(scope: DrawScope, origin: Offset, dark: Boolean) {
        if (lights.isEmpty()) return
        val col = lightColor(dark)
        val peak = lightPeak(dark)
        with(scope) {
            for (l in lights) {
                val a = l.alpha * peak
                if (a <= 0.004f) continue
                val c = Offset(l.x - origin.x, l.y - origin.y)
                val r = l.radius
                if (c.x + r < 0f || c.y + r < 0f || c.x - r > size.width || c.y - r > size.height) continue
                drawCircle(
                    Brush.radialGradient(
                        0f to col.copy(alpha = a), 0.45f to col.copy(alpha = a * 0.45f), 1f to col.copy(alpha = 0f),
                        center = c, radius = r,
                    ),
                    radius = r, center = c,
                )
            }
        }
    }

    private var bgImage: ImageBitmap? = null
    private var bgShader: BitmapShader? = null
    private var bgBrush: ShaderBrush? = null
    private val bgMatrix = android.graphics.Matrix()

    /** Draws [img] (the wallpaper) shifted by the drift; its edges stretch (clamp) into any gap. */
    fun drawWall(scope: DrawScope, img: ImageBitmap) {
        if (driftX == 0f && driftY == 0f) { scope.drawImage(img); return }
        if (img !== bgImage) {
            bgShader = BitmapShader(img.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            bgBrush = ShaderBrush(bgShader!!)
            bgImage = img
        }
        bgMatrix.setTranslate(driftX, driftY)
        bgShader!!.setLocalMatrix(bgMatrix)
        scope.drawRect(bgBrush!!)
    }

    private fun atanhSafe(v: Float): Float {
        val x = v.coerceIn(-0.995f, 0.995f)
        return 0.5f * ln((1f + x) / (1f - x))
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
                var drag = false
                try {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val tx = ch.position.x - down.position.x
                        val ty = ch.position.y - down.position.y
                        if (!drag && tx * tx + ty * ty > slop * slop) drag = true
                        if (drag) BgMotion.drag(tx, ty)
                    }
                } finally {
                    BgMotion.release()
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
