package com.dedoom.app

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
 * The four controls of the Partner dashboard (the round glass of Night Lock and Emergency unlock, the pills of
 * Bedtime and Next alarm) and the card each turns into (the approved preview, 26 Dec 2026). A tap opens the card and
 * leaves it open; held for DropMorph.HOLD_MS it shows only as long as the finger stays; dragged, the glass follows
 * and springs back. One piece of glass, one symbol or time, one number ([DropState.p]) from the control's own bounds
 * to the card and back. DropMorph.kt has the arithmetic, PartnerDash.kt what the cards say.
 */

/** In the order their idle ripples run. [right]: its card's symbol sits right. [time]: a pill with a time, not a symbol. */
enum class DropKind(val title: String, val right: Boolean, val time: Boolean) {
    BOLT("Emergency unlock", true, false),
    ALARM("Next alarm", true, true),
    MOON("Night Lock", false, false),
    BED("Bedtime", false, true),
}

/** Which control is a card now, and how far. Held by the app's shell, as the card lies over the dock too. */
@Stable
class DropState(private val scope: CoroutineScope) {
    /** The control that is on its way or open; null: all rest on the page. */
    var kind by mutableStateOf<DropKind?>(null)
        private set
    var open by mutableStateOf(false)
        private set
    /** Open only while the finger that holds it stays: nothing in the card can be touched. */
    var peek by mutableStateOf(false)
        private set
    /** 0 the control, 1 the card. Read while drawing. */
    var p by mutableFloatStateOf(0f)
        private set
    /** Where its glass and its symbol or time come from, and the dashboard around it, px in the root. */
    var from by mutableStateOf(Rect.Zero)
        private set
    var mark by mutableStateOf(Rect.Zero)
        private set
    var box by mutableStateOf(Rect.Zero)
        private set
    /** How bright the symbol was when it left; it comes back the same. */
    var glow = 1f
        private set
    /** Whether the Partner page is the one in front: the controls move by themselves only then. */
    var front by mutableStateOf(true)
    var reduce = false

    /** The clock of [DropIdle]; it stands still while a card is open. */
    internal val clock = mutableLongStateOf(0L)
    internal var boxAt: LayoutCoordinates? = null
    private var job: Job? = null
    /** At rest again under the open card: the finger's pull is over. */
    private var landed: (() -> Unit)? = null
    /** Opened with a keyboard: its control gets the focus (and its ring) back when the card is a control again. */
    private var keys = false
    internal val focus = DropKind.entries.associateWith { FocusRequester() }

    /**
     * Opens [k] from [from], where the finger may have pulled it; once open, it belongs at [rest] again ([landed]).
     * False: another one is open or on its way.
     */
    fun show(k: DropKind, from: Rect, mark: Rect, brightness: Float, peek: Boolean = false, rest: Pair<Rect, Rect> = from to mark, keys: Boolean = false, landed: () -> Unit = {}): Boolean {
        if (kind != null || from.isEmpty) return false
        this.from = from
        this.mark = mark
        box = boxAt?.takeIf { it.isAttached }?.let { Rect(it.positionInRoot(), it.size.toSize()) } ?: from
        glow = brightness
        this.peek = peek
        this.keys = keys
        this.landed = {
            this.from = rest.first
            this.mark = rest.second
            landed()
        }
        kind = k
        go(true)
        return true
    }

    fun hide() { if (kind != null && open) go(false) }

    /** Caught on its way back: it opens again from where it is. */
    fun again() { if (kind != null && !open && !peek) go(true) }

    /** Another page came: nothing to go back into. */
    fun gone() {
        job?.cancel()
        open = false
        peek = false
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
            if (to) {
                landed?.invoke()
                landed = null
            } else {
                val was = kind
                kind = null
                peek = false
                withFrameMillis {}
                if (keys) was?.let { runCatching { focus.getValue(it).requestFocus() } }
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
    /** The approve pill: [face] with a little gold. */
    val approve get() = of(0xFFD3CEC6, 0xFF40423E)
    /** "Last night's sleep". */
    val sleep get() = of(0xFF805515, 0xFFFFDB82)
    val veil get() = of(0x47273142, 0x5E060B16) to of(0x61182539, 0x80030814)
    /** A pill's own colour, red for the alarm and yellow for bedtime. */
    fun tint(k: DropKind) = if (k == DropKind.ALARM) of(0xFFEE5245, 0xFFFF7363) else of(0xFFF0B728, 0xFFFFDA71)
    fun hue(k: DropKind) = if (k.right) of(0x46FF8160, 0x2EFA5C44) else of(0x52FFD87C, 0x30FFC85A)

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

/** The round glass on [GlassTools.path], within [r]: clear in the middle, frosted to the rim, lit at both ends. */
private fun DrawScope.dropGlass(tools: GlassTools, r: Rect, k: Float, light: Float = .31f) {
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
        glowSpot(r, light, .13f, .55f, .3f, shine, .8f)
    }
    inset(tools, r, 1f, 0f, 2f, shine)
    inset(tools, r, 0f, -3f, 5f, edge)
    inset(tools, r, 0f, 2f, 2f, shine)
    val inner = r.deflate(3 * density)
    rotate(-32f, inner.center) { glowSpot(inner, .29f, .14f, .22f, .08f, shine, .89f) }
}

/** A pill's glass on [GlassTools.path], within [r]: clear, with [tint] gathered at the bottom and around the edge. */
private fun DrawScope.pillGlass(tools: GlassTools, r: Rect, tint: Color, k: Float, light: Float = .28f) {
    val shine = DropPal.shine.fade(k)
    val frost = DropPal.frost.fade(k)
    val edge = DropPal.edge.fade(k)
    drawLensShadow(tools.path, 6.dp, 3.dp, DropPal.shade.fade(k), tools.paint)
    clipPath(tools.path) {
        drawRect(cssLinear(140f, r, 0f to frost, .52f to tint.copy(alpha = .09f * k), 1f to frost), r.topLeft, r.size)
        withTransform({ scale(1f, r.height * .73f / (r.width * .7f), r.center) }) {
            drawCircle(Brush.radialGradient(.48f to frost.none, .75f to frost, 1f to edge, center = r.center, radius = r.width * .7f), r.width * .7f, r.center)
        }
        glowSpot(r, .55f, 1.12f, .85f, .66f, tint.copy(alpha = .51f * k), .9f)
        glowSpot(r, light, .01f, .5f, .32f, shine, .88f)
        drawPath(tools.path, tint.copy(alpha = .42f * k), style = Stroke(2 * density))
    }
    inset(tools, r, 1f, 0f, 2f, DropPal.rim.fade(k))
    inset(tools, r, 0f, -3f, 5f, edge)
    inset(tools, r, 0f, 2f, 2f, shine)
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
    k == DropKind.MOON -> if (card) Size(34f, 34f) else Size(40f, 40f)
    else -> if (card) Size(32f, 39f) else Size(43f, 50f)
}

// ============================== the controls ==============================

internal const val DROP_SIZE = 54
private const val PILL_HEIGHT = 44

/** Two lines of its words, at large text too. */
@Composable
private fun pillHeight(): Dp = with(LocalDensity.current) { maxOf(PILL_HEIGHT.dp, 14.sp.toDp() + 22.sp.toDp() + 8.dp) }

/** The glass [DropPull] moves, drawn again only while it moves. */
@Stable
private class Pulled(kind: DropKind) {
    val glass = DropPull(!kind.time)
    private var frame by mutableIntStateOf(0)
    private var job: Job? = null
    var held by mutableStateOf(false)

    /** Read where it is drawn. */
    fun now(): DropPull { frame.hashCode(); return glass }

    fun wake(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            var last = withFrameMillis { it }
            while (true) {
                val more = withFrameMillis { t -> glass.step((t - last) / 1000f).also { last = t; frame++ } }
                if (!more) break
            }
        }
    }

    /** Under the open card: where it was pulled to doesn't count any more. */
    fun rest() { job?.cancel(); glass.rest(); frame++ }

    /** It stands where the finger has it while the card grows from there. */
    fun stand() { job?.cancel() }
}

/**
 * One of the four controls, [value] a pill's time or state. [label]: the state in words. A tap opens its card, a hold
 * shows it until the finger lifts, and a finger that moves away only pulls the glass. With a keyboard, activating it
 * opens the card.
 */
@Composable
internal fun PartnerDrop(kind: DropKind, on: Boolean, label: String, modifier: Modifier = Modifier, value: PillValue? = null) {
    val drops = LocalDrops.current ?: rememberLooseDrops()
    val reduce = rememberReducedMotion()
    val dark = Look.dark.value
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val d = LocalDensity.current.density
    val source = remember { MutableInteractionSource() }
    val tools = remember { GlassTools() }
    val pulled = remember(kind) { Pulled(kind) }
    var at by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var mark by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val press by animateFloatAsState(if (pulled.held && !kind.time) 1f else 0f, tween(if (reduce) 0 else 240), label = "drop-press")
    val away = drops.kind == kind
    val beating = on && !reduce

    fun show(peek: Boolean, keys: Boolean = false): Boolean {
        val whole = at?.takeIf { it.isAttached } ?: return false
        val rest = Rect(whole.positionInRoot(), whole.size.toSize())
        val words = mark?.takeIf { it.isAttached }?.let { m -> whole.localBoundingBoxOf(m, clipBounds = false).translate(rest.topLeft) }
        val size = symbolSize(kind, card = false)
        val g = pulled.glass
        val lean = Offset(g.x, g.y) * d
        // Measured where the finger has them; they belong that much further back.
        val sign = words?.takeIf { kind.time }?.translate(lean * -g.follow) ?: Rect(rest.center - Offset(size.width, size.height) * (d / 2), Size(size.width * d, size.height * d))
        val w = rest.width * g.wide / 2
        val h = rest.height * g.tall / 2
        val c = rest.center + lean
        val began = drops.show(
            kind, Rect(c.x - w, c.y - h, c.x + w, c.y + h), sign.translate(lean * g.follow),
            if (beating) DropIdle.pulse(kind.ordinal, drops.clock.longValue) else 1f, peek, rest to sign, keys,
        ) { pulled.rest() }
        if (began) pulled.stand()
        return began
    }
    val open by rememberUpdatedState<(Boolean, Boolean) -> Boolean>(::show)
    // Turned back before it had landed: it is still where the finger had it, and springs home from there.
    LaunchedEffect(away) { if (!away && !pulled.glass.still) { pulled.glass.release(); pulled.wake(scope) } }

    Box(
        modifier
            .then(if (kind.time) Modifier.height(pillHeight()) else Modifier.size(DROP_SIZE.dp))
            .onGloballyPositioned { at = it }
            .focusRequester(drops.focus.getValue(kind))
            .indication(source, GlassFocusIndication)
            .onKeyEvent {
                val hit = it.key == Key.Enter || it.key == Key.NumPadEnter || it.key == Key.DirectionCenter || it.key == Key.Spacebar
                if (hit && it.type == KeyEventType.KeyUp) open(false, true)
                hit
            }
            .focusable(interactionSource = source)
            .pointerInput(kind, reduce) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    // The glass is the finger's from here on: the page doesn't scroll with it.
                    down.consume()
                    if (drops.kind != null) return@awaitEachGesture
                    var stray = false
                    var tapped = false
                    var peeking = false
                    fun follow(p: Offset) {
                        if (reduce) return
                        pulled.glass.pull((p.x - size.width / 2f) / density, (p.y - size.height / 2f) / density)
                        pulled.wake(scope)
                    }
                    /** One event of this finger; false once it is over. */
                    fun take(ch: PointerInputChange?): Boolean {
                        if (ch == null || ch.isConsumed) return false
                        val far = (ch.position - down.position).getDistance() / density
                        if (far > DropMorph.STRAY) stray = true
                        if (!ch.pressed) { tapped = !stray; ch.consume(); return false }
                        if (kind.time || far > 4 || !pulled.glass.still) follow(ch.position)
                        ch.consume()
                        return true
                    }
                    pulled.held = true
                    if (kind.time) follow(down.position)
                    try {
                        var going = true
                        try {
                            withTimeout(DropMorph.HOLD_MS) {
                                while (going && !stray) going = take(awaitPointerEvent().changes.firstOrNull { it.id == down.id })
                            }
                        } catch (_: PointerEventTimeoutCancellationException) {
                            peeking = open(true, false)
                            if (peeking) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            // The same finger does nothing in the card, however it moves: it only ends the look.
                            if (peeking) do {
                                val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                val more = ch != null && ch.pressed && !ch.isConsumed
                                ch?.consume()
                            } while (more)
                        }
                        if (stray) while (going) going = take(awaitPointerEvent().changes.firstOrNull { it.id == down.id })
                    } finally {
                        pulled.held = false
                        // Taken away by the system too: a card nobody holds doesn't stay.
                        if (peeking) drops.hide()
                        else if (!(tapped && open(false, false)) && !pulled.glass.still) { pulled.glass.release(); pulled.wake(scope) }
                    }
                }
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "${kind.title}, $label"
                onClick("Open details") { open(false, false) }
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
            Modifier.matchParentSize().graphicsLayer {
                val g = pulled.now()
                val (x, y) = if (g.still && press == 0f && !reduce) DropIdle.ripple(kind.ordinal, drops.clock.longValue) else 1f to 1f
                translationX = g.x * density
                translationY = g.y * density
                rotationZ = g.tilt
                scaleX = g.wide * x * (1 - .05f * press)
                scaleY = g.tall * y * (1 + .03f * press)
            }.drawBehind {
                dark.hashCode()
                val g = pulled.now()
                val r = Rect(Offset.Zero, size)
                val c = g.corners
                val x = FloatArray(4) { minOf(c[it] * density, size.width / 2) }
                tools.path.rewind()
                tools.path.addRoundRect(corners(r, x, FloatArray(4) { size.height / 2 }))
                if (kind.time) pillGlass(tools, r, DropPal.tint(kind), 1f, g.light) else dropGlass(tools, r, 1f, g.light)
                if (kind.time) {
                    // The light that drifts over a pill.
                    val s = r.deflate(2 * density)
                    glowSpot(s, .2f + .6f * if (reduce) .25f else DropIdle.sheen(kind.ordinal, drops.clock.longValue), .1f, .3f, .14f, DropPal.rim)
                }
            },
        )
        val along = Modifier.graphicsLayer {
            val g = pulled.now()
            translationX = g.x * g.follow * density
            translationY = g.y * g.follow * density
        }
        if (kind.time && value != null) PillWords(kind, value, along) { mark = it }
        else {
            val s = symbolSize(kind, card = false)
            Box(
                along.size(s.width.dp, s.height.dp).graphicsLayer {
                    alpha = if (beating) DropIdle.pulse(kind.ordinal, drops.clock.longValue) else 1f
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }.drawBehind {
                    dark.hashCode()
                    drawSymbol(kind, on, Rect(Offset.Zero, size))
                },
            )
        }
    }
}

/** Runs [DropIdle]'s clock while the dashboard is in front and nothing is open. No frames at all otherwise. */
@Composable
internal fun DropClock() {
    val drops = LocalDrops.current ?: return
    val run = drops.front && drops.kind == null && !rememberReducedMotion()
    LaunchedEffect(run) {
        if (!run) return@LaunchedEffect
        var last = withFrameMillis { it }
        // About 30 times a second is smooth for changes this slow.
        while (true) {
            delay(20)
            withFrameMillis { drops.clock.longValue += (it - last).coerceIn(0, 100); last = it }
        }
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
    /** The time's place in the card's header; the time itself is drawn on its way there and stays. */
    fun words(): Modifier = Modifier.onGloballyPositioned { slot = it }
    val close: () -> Unit = { drops.hide() }
}

/**
 * The open control as a card over the whole screen, dock included. Nothing under it can be touched; a tap outside
 * or Back sends it back into the control from wherever it is. [floor]: room kept free at the bottom. [words]: what a
 * pill shows, which rides into the header as the symbols do.
 */
@Composable
internal fun DropOverlay(drops: DropState, floor: Dp, roof: Dp, on: (DropKind) -> Boolean, words: @Composable (DropKind) -> TextLayoutResult?, content: @Composable DropCardScope.(DropKind) -> Unit) {
    val kind = drops.kind ?: return
    val dark = Look.dark.value
    val d = LocalDensity.current.density
    val reduce = rememberReducedMotion()
    var origin by remember { mutableStateOf(Offset.Zero) }
    var to by remember { mutableStateOf(Rect.Zero) }
    val right = kind.right
    val said = words(kind)
    val card = remember { FocusRequester() }
    LaunchedEffect(kind) { runCatching { card.requestFocus() } }
    fun dp(r: Rect) = Rect(r.left / d, r.top / d, r.right / d, r.bottom / d)
    val morph = { DropMorph(dp(drops.from.translate(-origin)), dp(to), drops.p, right, kind.time) }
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
            // Only looked at: the finger that holds it, or a second one, does nothing here.
            .pointerInput(drops) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        if (drops.peek) e.changes.forEach { it.consume() }
                    }
                }
            }
            .pointerInput(drops) {
                detectTapGestures { p -> if (!to.contains(p)) drops.hide() else drops.again() }
            }
            // A keyboard stays in the card while it is open.
            .focusProperties { onExit = { if (drops.open) cancelFocusChange() } }
            .focusGroup()
            .focusRequester(card)
            .focusable()
            .semantics { paneTitle = kind.title; dismiss { drops.hide(); true } }
            .drawBehind {
                dark.hashCode()
                val m = morph()
                val all = Rect(Offset.Zero, size)
                val (a, b) = DropPal.veil
                // Below Android 12 there is no blur: the tint alone keeps the page quiet.
                val more = if (Build.VERSION.SDK_INT >= 31) 1f else 1.5f
                drawRect(cssLinear(145f, all, 0f to a.copy(alpha = (a.alpha * more).coerceAtMost(1f)), 1f to b.copy(alpha = (b.alpha * more).coerceAtMost(1f))), alpha = m.veil)
                glowSpot(all, if (right) .88f else .08f, if (right) .08f else .1f, .9f, .64f, DropPal.hue(kind).fade(m.veil))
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
            val r = m.symbol(dp(drops.mark.translate(-origin)), dp(Rect(slot.positionInRoot() - origin, slot.size.toSize())))
            val to0 = Offset(r.left * d, r.top * d)
            if (said != null) withTransform({
                rotate(m.turn, Offset(r.center.x * d, r.center.y * d))
                translate(to0.x, to0.y)
                scale(r.width * d / said.size.width, r.width * d / said.size.width, Offset.Zero)
            }) { drawText(said) }
            // It leaves as bright as its pulse had it, and comes back the same.
            else drawSymbol(kind, lit, Rect(to0, Size(r.width * d, r.height * d)), m.turn, if (lit) drops.glow + (1 - drops.glow) * m.travel else 1f)
        })
    }
}

/** The card's glass on [GlassTools.path]: it takes over from the drop's clear glass as it leaves. */
private fun DrawScope.cardGlass(tools: GlassTools, m: DropMorph, kind: DropKind) {
    val d = density
    val r = Rect(m.skin.left * d, m.skin.top * d, m.skin.right * d, m.skin.bottom * d)
    val k = m.body
    if (k < 1f) { if (kind.time) pillGlass(tools, r, DropPal.tint(kind), 1 - k) else dropGlass(tools, r, 1 - k) }
    if (k <= 0f) return
    val shine = DropPal.shine.fade(k)
    val edge = DropPal.edge.fade(k)
    drawLensShadow(tools.path, 36.dp, 18.dp, DropPal.lift.fade(k), tools.paint)
    drawLensShadow(tools.path, 14.dp, 5.dp, DropPal.shade.fade(k), tools.paint)
    drawPath(tools.path, cssLinear(143f, r, 0f to DropPal.surface, 1f to DropPal.base), k)
    clipPath(tools.path) {
        glowSpot(r, if (kind.right) .88f else .08f, if (kind.right) .08f else .1f, .85f, .73f, DropPal.hue(kind).fade(k), .92f)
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
