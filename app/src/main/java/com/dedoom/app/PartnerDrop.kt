package com.dedoom.app

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * The two water drops of the Partner dashboard, and the card a held drop turns into (the approved preview,
 * Dec 2026). A tap only moves the water. Held for DropMorph.HOLD_MS, the drop itself grows into its card: one
 * piece of glass, one symbol, one number ([DropState.p]) from the drop's own bounds to the card and back.
 * DropMorph.kt has the arithmetic, PartnerDash.kt what the cards say.
 */

enum class DropKind(val title: String) { MOON("Night Lock"), BOLT("Emergency unlock") }

/** Which drop is a card now, and how far. Held by the app's shell, as the card lies over the dock too. */
@Stable
class DropState(private val scope: CoroutineScope) {
    /** The drop that is on its way or open; null: both rest on the page. */
    var kind by mutableStateOf<DropKind?>(null)
        private set
    var open by mutableStateOf(false)
        private set
    /** 0 the drop, 1 the card. Read while drawing. */
    var p by mutableFloatStateOf(0f)
        private set
    /** The held drop and the dashboard around it, px in the root, as they were at rest. */
    var from by mutableStateOf(Rect.Zero)
        private set
    var box by mutableStateOf(Rect.Zero)
        private set
    /** How bright the symbol was when it left. */
    var glow = 1f
        private set
    /** Whether the Partner page is the one in front: the symbols pulse only then. */
    var front by mutableStateOf(true)
    var reduce = false

    internal var boxAt: LayoutCoordinates? = null
    private var job: Job? = null
    /** Given the focus back when its card is a drop again. */
    internal val focus = DropKind.entries.associateWith { FocusRequester() }

    fun show(k: DropKind, at: LayoutCoordinates, brightness: Float) {
        if (kind != null || !at.isAttached) return
        from = Rect(at.positionInRoot(), at.size.toSize())
        box = boxAt?.takeIf { it.isAttached }?.let { Rect(it.positionInRoot(), it.size.toSize()) } ?: from
        glow = brightness
        kind = k
        go(true)
    }

    fun hide() { if (kind != null && open) go(false) }

    /** Caught on its way back: it opens again from where it is. */
    fun again() { if (kind != null && !open) go(true) }

    /** Another page came: nothing to go back into. */
    fun gone() {
        job?.cancel()
        open = false
        p = 0f
        kind = null
    }

    private fun go(to: Boolean) {
        job?.cancel()
        open = to
        val start = p
        val goal = if (to) 1f else 0f
        job = scope.launch {
            if (!reduce) animate(0f, 1f, animationSpec = tween(DropMorph.ms(to, start), easing = LinearEasing)) { v, _ ->
                p = start + (goal - start) * DropMorph.pace(v)
            }
            p = goal
            if (!to) {
                val was = kind
                kind = null
                withFrameMillis {}
                was?.let { runCatching { focus.getValue(it).requestFocus() } }
            }
        }
    }
}

internal val LocalDrops = staticCompositionLocalOf<DropState?> { null }

// ============================== colours ==============================

/** The approved preview's glass and symbols, light and dark, where the app's own [Pal] has no such colour. */
internal object DropPal {
    private fun of(light: Long, dark: Long) = Color(if (Look.dark.value) dark else light)
    val shine get() = of(0xEEFFFFFF, 0x44FFFFFF)
    val shade get() = of(0x3370899B, 0x5C080B14)
    val frost get() = of(0x65FFFFFF, 0x22BFD9E0)
    val edge get() = of(0x6BC4CDD5, 0x33ADCCDF)
    val rim get() = of(0xFFFFFFFF, 0x48FFFFFF)
    val base get() = of(0xFFEDF0F4, 0xFF242C35)
    val surface get() = of(0xFFF7F8FA, 0xFF303A46)
    val face get() = of(0xFFE1E6EB, 0xFF26303B)
    val line get() = of(0xFFD4D9DE, 0xFF495561)
    val lift get() = of(0x341F3041, 0x80050913)
    val red get() = of(0xFFAD382D, 0xFFFF9C92)
    val gold get() = of(0xFF8C5C10, 0xFFF4C577)
    val approve get() = of(0xFFDCE9CF, 0xFF384B30)
    val veil get() = of(0x47273142, 0x5E060B16) to of(0x61182539, 0x80030814)
    fun hue(k: DropKind) = if (k == DropKind.BOLT) of(0x46FF8160, 0x2EFA5C44) else of(0x52FFD87C, 0x30FFC85A)

    /** Light, middle and dark of a symbol. */
    fun ink(k: DropKind, on: Boolean): Triple<Color, Color, Color> = when {
        k == DropKind.MOON && on -> Triple(of(0xFFFFF4C5, 0xFFFFF5D2), of(0xFFF4C658, 0xFFF6D881), of(0xFFA06B17, 0xFFB38230))
        k == DropKind.MOON -> Triple(of(0xFFE1E4E8, 0xFFD8DCE2), of(0xFFA1A7B1, 0xFFAEB7C3), of(0xFF737D8B, 0xFF6C7F94))
        on -> Triple(of(0xFFFF9180, 0xFFFFB194), of(0xFFE54D3E, 0xFFFF6958), of(0xFFAB3028, 0xFFD24139))
        else -> Triple(of(0xFFCCD1D9, 0xFFCBD2DB), of(0xFF959DA9, 0xFF9EABBC), of(0xFF6E7886, 0xFF64778C))
    }
}

private fun Color.fade(k: Float) = copy(alpha = alpha * k)
private val Color.none get() = copy(alpha = 0f)

/** A CSS linear-gradient over [r]: [deg] clockwise from up, corner to corner. */
internal fun cssLinear(deg: Float, r: Rect, vararg stops: Pair<Float, Color>): Brush {
    val a = Math.toRadians(deg.toDouble())
    val x = sin(a).toFloat()
    val y = -cos(a).toFloat()
    val half = (abs(r.width * x) + abs(r.height * y)) / 2
    val v = Offset(x * half, y * half)
    return Brush.linearGradient(*stops, start = r.center - v, end = r.center + v)
}

/** A soft ellipse of light in [r]: its centre and half axes in parts of it, gone at [end]. */
private fun DrawScope.glowSpot(r: Rect, cx: Float, cy: Float, rx: Float, ry: Float, color: Color, end: Float = 1f) {
    val at = Offset(r.left + r.width * cx, r.top + r.height * cy)
    val a = r.width * rx
    if (a <= 0f || color.alpha <= 0f) return
    withTransform({ scale(1f, r.height * ry / a, at) }) {
        drawCircle(Brush.radialGradient(0f to color, end to color.none, 1f to color.none, center = at, radius = a), a, at)
    }
}

/** The paths and paint the glass needs, kept between frames. */
internal class GlassTools {
    val path = Path()
    val hole = Path()
    val paint = android.graphics.Paint().apply { isAntiAlias = true }
}

/** A CSS inset shadow: light or shade along the inside of [path], moved by [dx], [dy], [blur] soft (dp). */
private fun DrawScope.inset(tools: GlassTools, r: Rect, dx: Float, dy: Float, blur: Float, color: Color) {
    if (color.alpha <= 0f) return
    val far = 24 * density
    tools.hole.rewind()
    tools.hole.fillType = PathFillType.EvenOdd
    tools.hole.addRect(Rect(r.left - far, r.top - far, r.right + far, r.bottom + far))
    tools.hole.addPath(tools.path, Offset(dx * density, dy * density))
    tools.paint.color = color.toArgb()
    tools.paint.maskFilter = lensBlur(blur * density)
    clipPath(tools.path) { drawIntoCanvas { it.nativeCanvas.drawPath(tools.hole.asAndroidPath(), tools.paint) } }
}

private fun corners(r: Rect, x: FloatArray, y: FloatArray) = RoundRect(
    r.left, r.top, r.right, r.bottom,
    CornerRadius(x[0], y[0]), CornerRadius(x[1], y[1]), CornerRadius(x[2], y[2]), CornerRadius(x[3], y[3]),
)

/** The readings' and the sync pill's clear glass, on corners of its own: top left, top right, bottom right, bottom left. */
@Composable
internal fun Modifier.clearPane(tl: Dp, tr: Dp, br: Dp, bl: Dp): Modifier {
    val dark = Look.dark.value
    val tools = remember { GlassTools() }
    return drawBehind {
        dark.hashCode()
        val r = Rect(Offset.Zero, size)
        tools.path.rewind()
        tools.path.addRoundRect(RoundRect(r, CornerRadius(tl.toPx()), CornerRadius(tr.toPx()), CornerRadius(br.toPx()), CornerRadius(bl.toPx())))
        drawLensShadow(tools.path, 5.dp, 2.dp, DropPal.shade, tools.paint)
        drawPath(tools.path, cssLinear(150f, r, 0f to DropPal.frost, .96f to DropPal.frost.none, 1f to DropPal.frost.none))
        inset(tools, r, 0f, -1f, 2f, DropPal.edge)
        inset(tools, r, 0f, 1f, 1f, DropPal.shine)
    }.graphicsLayer()
}

/** The drop's glass on [GlassTools.path], within [r]: clear in the middle, frosted to the rim, lit at both ends. */
private fun DrawScope.dropGlass(tools: GlassTools, r: Rect, k: Float, glintTurn: Float, glintAlpha: Float) {
    val shine = DropPal.shine.fade(k)
    val frost = DropPal.frost.fade(k)
    val edge = DropPal.edge.fade(k)
    drawLensShadow(tools.path, 6.dp, 3.dp, DropPal.shade.fade(k), tools.paint)
    clipPath(tools.path) {
        val at = Offset(r.left + r.width * .53f, r.top + r.height * .53f)
        drawRect(
            Brush.radialGradient(0f to frost.none, .48f to frost.none, .62f to frost, .73f to edge, 1f to edge, center = at, radius = hypot(r.width, r.height) * .53f),
            r.topLeft, r.size,
        )
        glowSpot(r, .69f, .91f, .56f, .28f, shine, .78f)
        glowSpot(r, .31f, .13f, .55f, .3f, shine, .8f)
    }
    inset(tools, r, 1f, 0f, 2f, shine)
    inset(tools, r, 0f, -3f, 5f, edge)
    inset(tools, r, 0f, 2f, 2f, shine)
    val inner = r.deflate(3 * density)
    rotate(glintTurn, inner.center) { glowSpot(inner, .29f, .14f, .22f, .08f, shine.fade(glintAlpha), .89f) }
}

// ============================== the symbols ==============================

/** night-lock.svg and emergency-unlock.svg, on their 64-unit grid. */
private object Symbols {
    private fun p(d: String) = PathParser().parsePathString(d).toPath()
    val moon by lazy { p("M23 4.43A29 29 0 1 0 59.57 41A25.9 25.9 0 0 1 23 4.43Z") }
    val moonLight by lazy { p("M20 7.7A27.1 27.1 0 0 0 5.8 38.4") }
    val moonShade by lazy { p("M15.8 47.8A24.3 24.3 0 0 0 54 41.8") }
    val bolt by lazy { p("M38.8 3.8 12.4 35.2Q11 37 13.6 37H28L23.5 60 51 26.7Q52.2 25 49.8 25H34L40.2 4.4Q40.6 2.3 38.8 3.8Z") }
    val boltFacet by lazy { p("M38.8 5.5 15 34.8H29.4L24.9 57.3 36.3 31.3 22.9 31.3Z") }
}

/** [k]'s symbol stretched to [r] (the bolt is taller than wide), turned [turn] degrees. */
internal fun DrawScope.drawSymbol(k: DropKind, on: Boolean, r: Rect, turn: Float = 0f, alpha: Float = 1f) {
    val (tip, face, shade) = DropPal.ink(k, on)
    withTransform({
        rotate(turn, r.center)
        translate(r.left, r.top)
        scale(r.width / 64f, r.height / 64f, Offset.Zero)
    }) {
        if (k == DropKind.MOON) {
            drawPath(Symbols.moon, face, alpha)
            drawPath(Symbols.moon, shade, alpha, Stroke(1.1f, join = StrokeJoin.Round))
            drawPath(Symbols.moonLight, tip, alpha, Stroke(1.4f, cap = StrokeCap.Round))
            drawPath(Symbols.moonShade, shade, .43f * alpha, Stroke(.9f, cap = StrokeCap.Round))
        } else {
            val b = Symbols.bolt.getBounds()
            fun at(x: Float, y: Float) = Offset(b.left + b.width * x, b.top + b.height * y)
            drawPath(Symbols.bolt, Brush.linearGradient(0f to tip, .48f to face, 1f to shade, start = at(.2f, 0f), end = at(.7f, 1f)), alpha)
            drawPath(Symbols.bolt, shade, alpha, Stroke(1.2f))
            drawPath(Symbols.boltFacet, tip, .55f * alpha)
        }
    }
}

/** On the drop, and in the card's header (dp). */
internal fun symbolSize(k: DropKind, card: Boolean): Size = when {
    k == DropKind.MOON -> if (card) Size(34f, 34f) else Size(62f, 62f)
    else -> if (card) Size(32f, 39f) else Size(68f, 80f)
}

private val breathe = CubicBezierEasing(.42f, 0f, .58f, 1f)

/** An active symbol's brightness [ms] into its pulse of 3 s; the moon starts nearer its brightest. */
private fun pulse(k: DropKind, ms: Long): Float {
    val v = ((ms + if (k == DropKind.MOON) 1400 else 0) % 3000) / 1500f
    return .74f + .26f * breathe.transform(if (v < 1f) v else 2f - v)
}

// ============================== the drop ==============================

/**
 * A drop on the dashboard. A tap only makes the water move; held, it opens ([DropState.show]). With a keyboard or
 * a screen reader, activating it opens the card at once. [label]: the state in words.
 */
@Composable
internal fun PartnerDrop(kind: DropKind, on: Boolean, label: String, modifier: Modifier = Modifier) {
    val drops = LocalDrops.current ?: rememberLooseDrops()
    val reduce = rememberReducedMotion()
    val dark = Look.dark.value
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val source = remember { MutableInteractionSource() }
    val tools = remember { GlassTools() }
    var at by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var held by remember { mutableStateOf(false) }
    val press by animateFloatAsState(if (held) 1f else 0f, tween(if (reduce) 0 else 240), label = "drop-press")
    val ripple = remember { Animatable(1f) }
    val away = drops.kind == kind
    var bright by remember { mutableFloatStateOf(1f) }
    val beating = on && !reduce && !away && drops.front
    LaunchedEffect(beating) {
        if (!beating) { bright = 1f; return@LaunchedEffect }
        val start = withFrameMillis { it }
        // About 30 times a second is smooth for so slow a change; no frames at all while the app is hidden.
        while (true) {
            withFrameMillis { bright = pulse(kind, it - start) }
            delay(20)
        }
    }
    val show = { at?.let { drops.show(kind, it, if (on) bright else 1f) } }
    val open by rememberUpdatedState(show)
    val splash by rememberUpdatedState { if (!reduce) scope.launch { ripple.snapTo(0f); ripple.animateTo(1f, tween(DropRipple.MS, easing = LinearEasing)) } }
    Box(
        modifier
            .size(86.dp)
            .onGloballyPositioned { at = it }
            .focusRequester(drops.focus.getValue(kind))
            .indication(source, GlassFocusIndication)
            .onKeyEvent {
                val hit = it.key == Key.Enter || it.key == Key.NumPadEnter || it.key == Key.DirectionCenter || it.key == Key.Spacebar
                if (hit && it.type == KeyEventType.KeyUp) open()
                hit
            }
            .focusable(interactionSource = source)
            .pointerInput(kind) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    held = true
                    var tapped = false
                    try {
                        withTimeout(DropMorph.HOLD_MS) {
                            while (true) {
                                val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                // Taken by the page's scroll, or by the system.
                                if (ch.isConsumed) break
                                if ((ch.position - down.position).getDistance() > DropMorph.STRAY * density) break
                                if (!ch.pressed) { tapped = true; ch.consume(); break }
                            }
                        }
                    } catch (_: PointerEventTimeoutCancellationException) {
                        held = false
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        open()
                        // The same finger does nothing more, however it leaves.
                        do {
                            val e = awaitPointerEvent()
                            e.changes.forEach { it.consume() }
                        } while (e.changes.any { it.pressed })
                    } finally {
                        held = false
                    }
                    if (tapped) splash()
                }
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "${kind.title}, $label"
                onClick("Open details") { open(); true }
                onLongClick("Open details") { open(); true }
            }
            .graphicsLayer {
                // The card has this glass and this symbol now.
                alpha = if (away) 0f else 1f
                val s = 1f - .06f * press
                scaleX = s
                scaleY = s
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val w = DropRipple(ripple.value)
                scaleX = w.scaleX * (1 - .05f * press)
                scaleY = w.scaleY * (1 + .03f * press)
                rotationZ = w.turn
            }.drawBehind {
                dark.hashCode()
                val w = DropRipple(ripple.value)
                val r = Rect(Offset.Zero, size)
                val hold = floatArrayOf(.45f, .53f, .48f, .53f)
                val x = FloatArray(4) { (w.corners[it] + (hold[it] - .5f) * press) * size.width }
                tools.path.rewind()
                tools.path.addRoundRect(corners(r, x, x))
                dropGlass(tools, r, 1f, w.glintTurn, w.glintAlpha)
            },
        )
        val s = symbolSize(kind, card = false)
        Box(
            Modifier.size(s.width.dp, s.height.dp).graphicsLayer {
                alpha = if (beating) bright else 1f
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }.drawBehind {
                dark.hashCode()
                drawSymbol(kind, on, Rect(Offset.Zero, size))
            },
        )
    }
}

/** A dashboard outside the app's shell: nothing to open into. */
@Composable
private fun rememberLooseDrops(): DropState {
    val scope = rememberCoroutineScope()
    return remember { DropState(scope) }
}

// ============================== the card ==============================

private const val BLUR = 4f

/** On everything under the card: a little blur and less colour, as far as the card is open (Android 12 on). */
internal fun Modifier.underDrop(drops: DropState): Modifier {
    var last = 0f
    var effect: RenderEffect? = null
    return graphicsLayer {
        val k = if (drops.kind == null) 0f else DropMorph.veil(drops.p)
        // In steps: a new effect only where the eye could tell.
        val step = (k * 24).roundToInt() / 24f
        if (step != last) { effect = if (step > 0f && Build.VERSION.SDK_INT >= 31) blurred(step, density) else null; last = step }
        renderEffect = effect
    }
}

@androidx.annotation.RequiresApi(31)
private fun blurred(k: Float, d: Float): RenderEffect {
    // CSS blurs by a deviation, Android by a radius.
    val radius = ((BLUR * d * k - .5f) / .57735f).coerceAtLeast(.1f)
    val soft = android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP)
    val dull = android.graphics.ColorMatrix().apply { setSaturation(1 - .16f * k) }
    return android.graphics.RenderEffect.createColorFilterEffect(android.graphics.ColorMatrixColorFilter(dull), soft).asComposeRenderEffect()
}

/** The Partner page itself, a small step back while a card is open. The wallpaper stays. */
internal fun Modifier.behindDrop(drops: DropState): Modifier = graphicsLayer {
    if (drops.kind == null) return@graphicsLayer
    val t = DropMorph.ease(drops.p)
    val s = DropMorph.pageScale(t)
    scaleX = s
    scaleY = s
    translationY = 3 * t * density
}

/** What the card's content gets: how its parts come in, and where its symbol lands. */
internal class DropCardScope(private val drops: DropState, private val morph: () -> DropMorph) {
    fun part(i: Int): Modifier = Modifier.graphicsLayer {
        val a = if (drops.p >= 1f) 1f else morph().part(i)
        alpha = a
        translationY = (1 - a) * 10 * density
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }

    internal var slot by mutableStateOf<LayoutCoordinates?>(null, androidx.compose.runtime.neverEqualPolicy())
    fun symbol(k: DropKind): Modifier = symbolSize(k, card = true).let { Modifier.size(it.width.dp, it.height.dp) }.onGloballyPositioned { slot = it }
    val close: () -> Unit = { drops.hide() }
}

/**
 * The held drop as a card over the whole screen, dock included. Nothing under it can be touched; a tap outside,
 * the × or Back sends it back into the drop from wherever it is. [floor]: room kept free at the bottom.
 */
@Composable
internal fun DropOverlay(drops: DropState, floor: Dp, roof: Dp, on: (DropKind) -> Boolean, content: @Composable DropCardScope.(DropKind) -> Unit) {
    val kind = drops.kind ?: return
    val dark = Look.dark.value
    val d = LocalDensity.current.density
    val reduce = rememberReducedMotion()
    var origin by remember { mutableStateOf(Offset.Zero) }
    var to by remember { mutableStateOf(Rect.Zero) }
    val bolt = kind == DropKind.BOLT
    fun dp(r: Rect) = Rect(r.left / d, r.top / d, r.right / d, r.bottom / d)
    val morph = { DropMorph(dp(drops.from.translate(-origin)), dp(to), drops.p, bolt) }
    val scope = remember(kind) { DropCardScope(drops, morph) }
    val tools = remember { GlassTools() }
    fun outline() {
        val m = morph()
        val x = FloatArray(4) { m.corners[it] * d }
        val s = m.skin
        tools.path.rewind()
        tools.path.addRoundRect(corners(Rect(s.left * d, s.top * d, s.right * d, s.bottom * d), x, x.reversedArray()))
    }
    val lit = on(kind)
    // Also while it closes: a second Back mustn't leave the page under it.
    BackHandler { drops.hide() }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(drops) {
                detectTapGestures { p -> if (!to.contains(p)) drops.hide() else drops.again() }
            }
            // A keyboard stays in the card while it is open.
            .focusProperties { onExit = { if (drops.open) cancelFocusChange() } }
            .focusGroup()
            .semantics { paneTitle = kind.title }
            .drawBehind {
                dark.hashCode()
                val m = morph()
                val all = Rect(Offset.Zero, size)
                val (a, b) = DropPal.veil
                // Below Android 12 there is no blur: the tint alone keeps the page quiet.
                val more = if (Build.VERSION.SDK_INT >= 31) 1f else 1.5f
                drawRect(cssLinear(145f, all, 0f to a.copy(alpha = (a.alpha * more).coerceAtMost(1f)), 1f to b.copy(alpha = (b.alpha * more).coerceAtMost(1f))), alpha = m.veil)
                glowSpot(all, if (bolt) .88f else .08f, if (bolt) .08f else .1f, .9f, .64f, DropPal.hue(kind).fade(m.veil))
            },
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer().drawBehind {
            dark.hashCode()
            if (to.isEmpty) return@drawBehind
            outline()
            cardGlass(tools, morph(), kind)
        })
        // The words stay inside the glass while it is still small.
        Box(Modifier.fillMaxSize().drawWithContent {
            if (drops.p >= 1f || to.isEmpty) return@drawWithContent drawContent()
            outline()
            clipPath(tools.path) { this@drawWithContent.drawContent() }
        }) {
            Layout({
                // Shrinks and grows in place when a request goes or comes.
                Box(if (reduce) Modifier else Modifier.animateContentSize(tween(Motion.SWAP + 40, easing = Motion.Settle))) { scope.content(kind) }
            }) { m, c ->
                // On a narrow phone the card is a little wider than the page's cards.
                val out = if (c.maxWidth < 370 * density) 6.dp.toPx() else 0f
                val left = (drops.box.left - origin.x - out).coerceAtLeast(8.dp.toPx())
                val w = (drops.box.width + 2 * out).coerceAtMost(c.maxWidth - 2 * left).coerceAtLeast(1f)
                val tall = (c.maxHeight - roof.toPx() - 16.dp.toPx()).roundToInt().coerceAtLeast(0)
                val a = m.first().measure(Constraints(w.roundToInt(), w.roundToInt(), 0, tall))
                val top = DropMorph.top(dp(drops.box.translate(-origin)), a.height / d, roof.value, (c.maxHeight - floor.toPx()) / d) * d
                layout(c.maxWidth, c.maxHeight) {
                    to = Rect(Offset(left, top), Size(w, a.height.toFloat()))
                    a.place(left.roundToInt(), top.roundToInt())
                }
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer().drawBehind {
            dark.hashCode()
            val slot = scope.slot?.takeIf { it.isAttached } ?: return@drawBehind
            val m = morph()
            val s = symbolSize(kind, card = false)
            val start = dp(drops.from.translate(-origin)).center.let { Rect(it.x - s.width / 2, it.y - s.height / 2, it.x + s.width / 2, it.y + s.height / 2) }
            val r = m.symbol(start, dp(Rect(slot.positionInRoot() - origin, slot.size.toSize())))
            // It leaves as bright as its pulse had it, and comes back as its pulse begins.
            val rest = if (!lit) 1f else if (drops.open) drops.glow else pulse(kind, 0)
            drawSymbol(kind, lit, Rect(r.left * d, r.top * d, r.right * d, r.bottom * d), m.turn, rest + (1 - rest) * m.travel)
        })
    }
}

/** The card's glass on [GlassTools.path]: it takes over from the drop's clear glass as it leaves. */
private fun DrawScope.cardGlass(tools: GlassTools, m: DropMorph, kind: DropKind) {
    val d = density
    val r = Rect(m.skin.left * d, m.skin.top * d, m.skin.right * d, m.skin.bottom * d)
    val k = m.body
    if (k < 1f) dropGlass(tools, r, 1 - k, -32f, 1f)
    if (k <= 0f) return
    val shine = DropPal.shine.fade(k)
    val edge = DropPal.edge.fade(k)
    drawLensShadow(tools.path, 36.dp, 18.dp, DropPal.lift.fade(k), tools.paint)
    drawLensShadow(tools.path, 14.dp, 5.dp, DropPal.shade.fade(k), tools.paint)
    drawPath(tools.path, cssLinear(143f, r, 0f to DropPal.surface, 1f to DropPal.base), k)
    clipPath(tools.path) {
        glowSpot(r, if (kind == DropKind.BOLT) .88f else .08f, if (kind == DropKind.BOLT) .08f else .1f, .85f, .73f, DropPal.hue(kind).fade(k), .92f)
        drawRect(cssLinear(155f, r, 0f to shine, .24f to shine.none, .79f to shine.none, 1f to DropPal.frost.fade(k)), r.topLeft, r.size)
        glowSpot(r, .32f, .01f, .44f, .12f, shine)
        if (m.gloss > 0f) {
            // One band of light, tilted, on its way across.
            val wide = r.width * 1.8f
            val tall = maxOf(r.height, r.width) * 2.4f
            val at = r.center + Offset(m.glide * r.width * 1.8f, 0f)
            val band = Rect(at.x - wide / 2, at.y - tall / 2, at.x + wide / 2, at.y + tall / 2)
            rotate(-28f, at) {
                drawRect(
                    Brush.linearGradient(.37f to shine.none, .51f to shine, .64f to shine.none, start = Offset(band.left, 0f), end = Offset(band.right, 0f)),
                    band.topLeft, band.size, alpha = m.gloss,
                )
            }
        }
    }
    inset(tools, r, 0f, -2f, 4f, edge)
    inset(tools, r, 1f, 0f, 2f, DropPal.rim.fade(k))
    inset(tools, r, 0f, 1.5f, 1f, shine)
}
