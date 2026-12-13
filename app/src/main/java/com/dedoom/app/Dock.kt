package com.dedoom.app

import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.roundToInt

import android.app.ActivityManager
import android.os.Build
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize

/** What the dock blurs. Create with [rememberBackdrop]; mark the content with [backdropSource]. */
@Stable
class Backdrop internal constructor(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberBackdrop(): Backdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { Backdrop(layer) }
}

/** Records this content (draw it with an opaque background) so a dock above it can blur it. */
fun Modifier.backdropSource(b: Backdrop): Modifier = this
    .onGloballyPositioned { b.origin = it.positionInRoot() }
    .drawWithContent {
        b.layer.record { this@drawWithContent.drawContent() }
        drawLayer(b.layer)
    }

/** Real blur needs Android 12+ (RenderEffect); skip it on low-memory phones too. */
@Composable
fun rememberGlassSupported(): Boolean {
    val c = LocalContext.current
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    return remember(c, tablet) {
        !tablet &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            c.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true
    }
}

/** How the glass is drawn. [SMOKY] is the dock; [TEST3] reproduces v0.2.0-test.3 for side-by-side tests. */
enum class GlassLook { SMOKY, TEST3 }

private val GlassTint = Color(0xFF15130F)
/** Smoky glass: a neutral, slightly cool smoke instead of the warm brown of test.3. */
private val SmokeTint = Color(0xFF1B2027)
private const val SMOKE_ALPHA_BLUR = 0.30f // over the blurred, darkened pane
private const val SMOKE_ALPHA_PLAIN = 0.48f // no blur available: the content shows through directly
/** Neutral light for the finger pool (screened, so it brightens whatever colour is behind). */
private val PoolLight = Color(0xFFF3F6FA)
private const val POOL_PEAK = 0.26f
// Compact dock: 85 % of the earlier width (the row width, up to 440 dp) and 60 dp tall instead of 66 dp.
// Each tab stays at least 50 dp tall and about 80 dp wide; glyphs and text keep their size.
private const val DOCK_WIDTH = 0.85f
private val TAB_HEIGHT = 50.dp
/**
 * While a held drag moves sideways (also when it pauses between tabs), the pool widens into a low,
 * soft smear: [SMEAR_WIDTH] times its resting width (0.75 of a tab → 1.6 tabs), a little lower, with
 * less white light so the colour behind the thinned smoke carries it. The profile across stays
 * 0 / 20 / 100 / 20 / 0 %, just stretched. At rest it is the compact pool.
 */
private const val SMEAR_WIDTH = 2.13f
private const val SMEAR_LOWER = 0.08f // height shrinks by this fraction when fully spread
private const val SMEAR_DIM = 0.4f // white light drops by this fraction when fully spread
/** Soft dark bed under each label: invisible on dark glass, keeps small labels readable over bright content. */
private const val LABEL_BED = 0.54f
private const val POOL_DETINT = 0.6f // the smoke thins to 40 % at the pool's centre
internal val LabelOn = Color(0xFFFFF0D6)
internal val LabelOff = Color(0xFFE6DFD5)
private val LabelShadow3 = androidx.compose.ui.graphics.Shadow(Color.Black, blurRadius = 3f)
/** Wider, softer dark halo: invisible on dark glass, keeps labels readable over bright content. */
internal val LabelHalo = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.85f), blurRadius = 8f)

/** Warm light screened onto the glass: it brightens whatever colour is behind instead of painting a block. */
private val Glow = Color(0xFFFFF0D6)
private const val GLOW_PEAK = 0.28f

/** Rubber band: grows with [d] but never past [r]; half of [r] is reached at d = r. */
private fun rubber(d: Float, r: Float): Float = if (d <= 0f) 0f else r * d / (d + r)

/** Raised-cosine hill: 1 at u = 0, falling smoothly to 0 at |u| = 1. */
private fun hill(u: Float): Float =
    if (u <= -1f || u >= 1f) 0f else 0.5f + 0.5f * kotlin.math.cos(PI_F * u)

private fun smooth01(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return c * c * (3f - 2f * c)
}

private const val PI_F = Math.PI.toFloat()

/**
 * Pool profile from the centre (t = 0) to the edge (t = 1) of the ellipse: 1 at the centre, 0.2 at
 * t = 0.4 and 0 at the edge, with flat joins so no ring shows. Across the centre line that is the
 * requested 0 / 20 / 100 / 20 / 0 % at 0 / 30 / 50 / 70 / 100 % of the pool width.
 */
private val PoolStops = floatArrayOf(0f, 0.1f, 0.2f, 0.3f, 0.4f, 0.55f, 0.7f, 0.85f, 1f)
private fun poolProfile(t: Float): Float =
    if (t < 0.4f) 0.2f + 0.8f * (1f - smooth01(t / 0.4f)) else 0.2f * (1f - smooth01((t - 0.4f) / 0.6f))

/**
 * Whole-pill stretch. Writes a capsule whose bottom edge (the baseline) stays where the resting
 * dock's is, but which is [s] taller, with round ends of half the new height, so the whole outline,
 * both ends included, grows as one shape. It narrows a little as it grows, leans a little toward the
 * finger at [fx] (the far side rises less) and, for [endPull] ≠ 0, lengthens toward that side.
 * Reuses its fields; no allocation per call.
 */
private class PillStretch {
    private var h = 0f
    private var height = 0f
    private var fx = 0f
    private var lean = 0f
    private var leanW = 1f
    private var started = false

    private fun put(out: Path, x: Float, y: Float) {
        val up = ((h - y) / height).coerceIn(0f, 1f) // 1 on the top edge, 0 on the baseline
        val py = y + lean * (1f - hill((x - fx) / leanW)) * up
        if (started) out.lineTo(x, py) else out.moveTo(x, py)
        started = true
    }

    fun build(out: Path, w: Float, h: Float, s: Float, fx: Float, endPull: Float) {
        out.rewind()
        started = false
        val sp = if (s > 0f) s else 0f
        this.h = h
        height = maxOf(h + s, h * 0.9f)
        this.fx = fx
        lean = 0.22f * sp
        leanW = 0.6f * w
        val squeeze = 0.12f * sp
        val l = squeeze + minOf(endPull, 0f)
        val r = w - squeeze + maxOf(endPull, 0f)
        val rad = minOf(height / 2f, (r - l) / 2f)
        val top = h - height
        val cy = h - rad
        val topSteps = 48
        val capSteps = 24
        val bottomSteps = 12
        for (i in 0..topSteps) put(out, l + rad + (r - l - 2f * rad) * i / topSteps, top)
        for (i in 1 until capSteps) {
            val a = -PI_F / 2f + PI_F * i / capSteps
            put(out, r - rad + rad * kotlin.math.cos(a), cy + rad * kotlin.math.sin(a))
        }
        for (i in 0..bottomSteps) put(out, r - rad - (r - l - 2f * rad) * i / bottomSteps, h)
        for (i in 1 until capSteps) {
            val a = PI_F / 2f + PI_F * i / capSteps
            put(out, l + rad + rad * kotlin.math.cos(a), cy + rad * kotlin.math.sin(a))
        }
        out.close()
    }
}

/**
 * Writes the dock outline into [out]: a w×h capsule whose bottom edge (the baseline) never moves.
 * [lift] raises the top edge in a soft hill centred on [hillX] (half-width [hillW]); the rise fades to
 * nothing toward the baseline. [endPull] pushes the left (< 0) or right (> 0) cap outward.
 */
private fun deformedCapsule(out: Path, w: Float, h: Float, lift: Float, hillX: Float, hillW: Float, endPull: Float) {
    out.rewind()
    val r = h / 2f
    val reach = 2f * h
    var first = true
    fun put(x: Float, y: Float) {
        val up = 1f - y / h // 1 on the top edge, 0 on the baseline
        val px = when {
            endPull > 0f -> x + endPull * smooth01((x - (w - reach)) / reach)
            endPull < 0f -> x + endPull * smooth01((reach - x) / reach)
            else -> x
        }
        val py = y - lift * hill((x - hillX) / hillW) * up
        if (first) out.moveTo(px, py) else out.lineTo(px, py)
        first = false
    }
    val topSteps = 64
    val capSteps = 20
    val bottomSteps = 16
    for (i in 0..topSteps) put(r + (w - 2f * r) * i / topSteps, 0f)
    for (i in 1 until capSteps) {
        val a = -PI_F / 2f + PI_F * i / capSteps
        put(w - r + r * kotlin.math.cos(a), r + r * kotlin.math.sin(a))
    }
    for (i in 0..bottomSteps) put(w - r - (w - 2f * r) * i / bottomSteps, h)
    for (i in 1 until capSteps) {
        val a = PI_F / 2f + PI_F * i / capSteps
        put(r + r * kotlin.math.cos(a), r + r * kotlin.math.sin(a))
    }
    out.close()
}

/**
 * Drawn inside the labels' cached layer, so it costs nothing while the glass animates. [color] is dark
 * under light labels and light under dark labels (the pill's light look).
 */
internal fun Modifier.labelBed(color: Color = Color.Black): Modifier = drawWithCache {
    val rx = size.width / 2f + 10.dp.toPx()
    val ry = size.height / 2f + 5.dp.toPx()
    val bed = Brush.radialGradient(
        0f to color.copy(alpha = LABEL_BED),
        0.6f to color.copy(alpha = LABEL_BED * 0.55f),
        1f to color.copy(alpha = 0f),
        center = Offset.Zero, radius = rx,
    )
    onDrawBehind {
        translate(size.width / 2f, size.height / 2f) {
            scale(1f, ry / rx, pivot = Offset.Zero) { drawCircle(bed, rx, Offset.Zero) }
        }
    }
}

/**
 * Floating tab dock (one reusable glass capsule of smoky, blurred glass).
 *
 * The capsule stays where it is. Tap a tab to open it. Press and drag:
 *  - up: the whole pill stretches upward as one shape (both round ends included) with capped
 *    exponential resistance (also far outside the dock), leaning slightly toward the finger; past
 *    either end it lengthens toward that side. Its baseline stays put, and icons and labels never
 *    move. It springs back on release or cancel.
 *  - anywhere: a soft, compact pool of light follows the finger continuously (drawing only, no
 *    recomposition); once the drag moves sideways it widens into a low, soft smear until release.
 *    Separately, the tab whose zone the finger is clearly inside becomes active at once, so the
 *    content switches while the finger is still down. Zones are fixed with a threshold past each
 *    border (larger for a mostly vertical pull), so a straight pull over one tab never flips to a
 *    neighbour. On release the glow settles on the active tab's centre.
 * Reduced motion: no deformation, the glow sits on the active tab and moves without animation;
 * switching works the same. TalkBack and keyboards select tabs through normal tab semantics.
 */
@Composable
fun FlowDock(
    labels: List<String>,
    icons: List<NavIcon>,
    selected: Int,
    onSelect: (Int, Boolean) -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    look: GlassLook = GlassLook.SMOKY,
) {
    val smoky = look == GlassLook.SMOKY
    val reduce = rememberReducedMotion()
    val pane = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }

    val scope = rememberCoroutineScope()
    // Pointer-driven drawing state. Written by the gesture, read only while drawing.
    var lift by remember { androidx.compose.runtime.mutableFloatStateOf(0f) } // top-edge rise, px
    var endPull by remember { androidx.compose.runtime.mutableFloatStateOf(0f) } // cap bulge, px (signed)
    var hillX by remember { androidx.compose.runtime.mutableFloatStateOf(0f) } // where the edge rises, px
    var center by remember { androidx.compose.runtime.mutableFloatStateOf(selected + 0.5f) } // glow, tab units
    var catchUp by remember { androidx.compose.runtime.mutableFloatStateOf(0f) } // glow lag at press, tab units
    var tracking by remember { mutableStateOf(false) }
    var spread by remember { androidx.compose.runtime.mutableFloatStateOf(0f) } // 0 = pool, 1 = sideways smear

    val currentSelected by rememberUpdatedState(selected)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentReduce by rememberUpdatedState(reduce)
    val n = labels.size

    // Settle: when the finger is up, the glow travels to the active tab's centre.
    LaunchedEffect(tracking, selected, reduce) {
        if (tracking) return@LaunchedEffect
        val target = selected + 0.5f
        center += catchUp
        catchUp = 0f
        if (reduce || center == target) center = target
        else androidx.compose.animation.core.animate(center, target, animationSpec = spring(dampingRatio = 0.86f, stiffness = 560f)) { v, _ -> center = v }
    }

    Box(
        modifier
            .widthIn(max = 440.dp)
            .fillMaxWidth(DOCK_WIDTH)
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(n) {
                val sideTh = 10.dp.toPx()
                val pullTh = 22.dp.toPx()
                // Capped exponential resistance (test.2): 18 dp at most; at the nominal density 160 dp is an inch.
                val decayDistance = (160.dp.toPx() / 2.54f) * 2f / kotlin.math.ln(2.5f)
                val maxLift = 18.dp.toPx()
                val sideRange = 10.dp.toPx()
                val pad = 5.dp.toPx()
                var releaseJob: kotlinx.coroutines.Job? = null
                var catchJob: kotlinx.coroutines.Job? = null
                var spreadJob: kotlinx.coroutines.Job? = null
                val spreadAfter = 12.dp.toPx()
                awaitEachGesture {
                    // Initial pass: the dock owns touches; the tab items keep their semantics for TalkBack/keyboard.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    releaseJob?.cancel()
                    down.consume()
                    val startLift = lift
                    val w = size.width.toFloat()
                    val zoneW = (w - 2f * pad) / n
                    fun units(x: Float) = (x - pad) / zoneW
                    fun zoneAt(x: Float) = units(x).toInt().coerceIn(0, n - 1)
                    var zone = zoneAt(down.position.x)
                    var horizontal = false
                    var spreading = false
                    var dragging = false
                    var released = false
                    val slop = viewConfiguration.touchSlop
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) {
                            ch.consume()
                            released = true
                            break
                        }
                        if (ch.isConsumed) break // someone else took it (cancel)
                        ch.consume()
                        val pos = ch.position
                        val d = pos - down.position
                        if (!dragging) {
                            if (d.getDistance() <= slop) continue
                            dragging = true
                            horizontal = kotlin.math.abs(d.x) > kotlin.math.abs(d.y)
                            if (!currentReduce) {
                                // The glow starts from where it is and catches up with the finger quickly.
                                val u = units(pos.x).coerceIn(0f, n.toFloat())
                                catchJob?.cancel()
                                catchUp = (center + catchUp) - u
                                center = u
                                val from = catchUp
                                catchJob = scope.launch {
                                    androidx.compose.animation.core.animate(from, 0f, animationSpec = spring(dampingRatio = 1f, stiffness = 900f)) { v, _ -> catchUp = v }
                                }
                                tracking = true
                            }
                            if (zone != currentSelected) currentOnSelect(zone, true)
                        }

                        // 1) Drawing follows the pointer on every event.
                        if (!currentReduce) {
                            val u = units(pos.x)
                            center = when {
                                u < 0.5f -> 0.5f - rubber(0.5f - u, 0.3f)
                                u > n - 0.5f -> n - 0.5f + rubber(u - (n - 0.5f), 0.3f)
                                else -> u
                            }
                            hillX = pos.x
                            if (!spreading && kotlin.math.abs(d.x) > spreadAfter) {
                                spreading = true
                                spreadJob?.cancel()
                                val from = spread
                                spreadJob = scope.launch {
                                    androidx.compose.animation.core.animate(from, 1f, animationSpec = spring(dampingRatio = 1f, stiffness = 300f)) { v, _ -> spread = v }
                                }
                            }
                            val up = if (d.y < 0f) -maxLift * kotlin.math.expm1(d.y / decayDistance) else 0f
                            lift = (startLift + up).coerceIn(0f, maxLift)
                            val beyond = when {
                                pos.x < 0f -> -rubber(-pos.x, sideRange)
                                pos.x > w -> rubber(pos.x - w, sideRange)
                                else -> 0f
                            }
                            endPull = beyond
                        }

                        // 2) Real tab switching: only once the finger is clearly inside another zone.
                        val th = if (horizontal) sideTh else pullTh
                        val x = pos.x - pad
                        val cand = zoneAt(pos.x)
                        if ((cand > zone && x >= cand * zoneW + th) || (cand < zone && x <= (cand + 1) * zoneW - th)) {
                            zone = cand
                            currentOnSelect(zone, true)
                        }
                    }
                    if (released && !dragging && zone != currentSelected) currentOnSelect(zone, false)
                    catchJob?.cancel()
                    tracking = false
                    if (spread != 0f) {
                        spreadJob?.cancel()
                        val from = spread
                        spreadJob = scope.launch {
                            androidx.compose.animation.core.animate(from, 0f, animationSpec = spring(dampingRatio = 1f, stiffness = 420f)) { v, _ -> spread = v }
                        }
                    }
                    if (lift != 0f || endPull != 0f) {
                        val l0 = lift
                        val p0 = endPull
                        releaseJob = scope.launch {
                            androidx.compose.animation.core.animate(1f, 0f, animationSpec = spring(dampingRatio = 0.6f, stiffness = 420f)) { f, _ ->
                                lift = l0 * f
                                endPull = p0 * f
                            }
                        }
                    }
                }
            }
            .drawWithCache {
                val margin = 36.dp.roundToPx()
                if (backdrop != null) {
                    val radius = 8.dp.toPx()
                    pane.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
                    pane.clip = true
                    // Smoky glass: colours behind come through a little richer and darker (set once, not per frame).
                    pane.colorFilter = if (smoky) ColorFilter.colorMatrix(
                        ColorMatrix().apply { setToSaturation(1.3f); timesAssign(ColorMatrix().apply { setToScale(0.76f, 0.76f, 0.76f, 1f) }) }
                    ) else null
                    val offset = backdrop.origin - origin + Offset(margin.toFloat(), margin.toFloat())
                    pane.record(this, layoutDirection, IntSize(size.width.roundToInt() + 2 * margin, size.height.roundToInt() + 2 * margin)) {
                        translate(offset.x, offset.y) { drawLayer(backdrop.layer) }
                    }
                }
                val w = size.width
                val h = size.height
                val pad = 5.dp.toPx()
                val itemW = (w - 2f * pad) / n
                val sw = 1.dp.toPx()
                val outline = Path()
                val rimPath = Path()
                val restOutline = Path().apply { addRoundRect(RoundRect(0f, 0f, w, h, CornerRadius(h / 2f))) }
                val rimRest = Path().apply { addRoundRect(RoundRect(sw / 2f, sw / 2f, w - sw / 2f, h - sw / 2f, CornerRadius(h / 2f - sw / 2f))) }
                if (!smoky) {
                    // ---- v0.2.0-test.3, unchanged ----
                    val bandW = itemW * 0.75f
                    val bandH = h - 2f * pad
                    val across = android.graphics.LinearGradient(
                        -bandW / 2f, 0f, bandW / 2f, 0f,
                        floatArrayOf(0f, 0.2f, 1f, 0.2f, 0f).map { Glow.copy(alpha = GLOW_PEAK * it).toArgb() }.toIntArray(),
                        floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f),
                        android.graphics.Shader.TileMode.CLAMP,
                    )
                    val feather = android.graphics.LinearGradient(
                        0f, pad, 0f, pad + bandH,
                        intArrayOf(0, -1, -1, 0), floatArrayOf(0f, 0.28f, 0.72f, 1f),
                        android.graphics.Shader.TileMode.CLAMP,
                    )
                    val glow = ShaderBrush(android.graphics.ComposeShader(across, feather, android.graphics.PorterDuff.Mode.DST_IN))
                    val rim = Brush.linearGradient(
                        0f to Color.White.copy(alpha = 0.36f),
                        0.35f to Color.White.copy(alpha = 0.10f),
                        0.75f to Color.White.copy(alpha = 0.03f),
                        1f to Color.White.copy(alpha = 0.12f),
                        start = Offset.Zero, end = Offset(w * 0.6f, h * 2.2f),
                    )
                    val hillW = itemW * 0.95f
                    onDrawBehind {
                        val a = lift
                        val s = endPull
                        val shape = if (a == 0f && s == 0f) restOutline else outline.also {
                            deformedCapsule(it, w, h, a, hillX.coerceIn(h / 2f, w - h / 2f), hillW, s)
                        }
                        clipPath(shape) {
                            if (backdrop != null) translate(-margin.toFloat(), -margin.toFloat()) { drawLayer(pane) }
                            drawRect(GlassTint.copy(alpha = 0.48f), topLeft = Offset(-margin.toFloat(), -margin.toFloat()), size = Size(w + 2 * margin, h + 2 * margin))
                            val cx = pad + (center + catchUp) * itemW
                            translate(cx, 0f) {
                                drawRect(glow, topLeft = Offset(-bandW / 2f, pad), size = Size(bandW, bandH), blendMode = BlendMode.Screen)
                            }
                        }
                        if (shape === restOutline) drawPath(rimRest, rim, style = Stroke(sw))
                        else {
                            deformedCapsule(rimPath, w - sw, h - sw, a, hillX.coerceIn(h / 2f, w - h / 2f) - sw / 2f, hillW, s)
                            translate(sw / 2f, sw / 2f) { drawPath(rimPath, rim, style = Stroke(sw)) }
                        }
                    }
                } else {
                    // Pool: an ellipse as wide as the narrow pill (0.75 of a tab) and a little shorter
                    // than the dock. Drawn as a unit circle of radius R0, scaled into the ellipse.
                    val r0 = 100f
                    val poolRx = itemW * 0.75f / 2f
                    val poolRy = h * 0.5f
                    val smokeA = if (backdrop != null) SMOKE_ALPHA_BLUR else SMOKE_ALPHA_PLAIN
                    // Smoke everywhere, thinning toward the pool's centre so the colour behind shows there.
                    val detint = ShaderBrush(android.graphics.RadialGradient(
                        0f, 0f, r0,
                        PoolStops.map { SmokeTint.copy(alpha = smokeA * (1f - POOL_DETINT * poolProfile(it))).toArgb() }.toIntArray(),
                        PoolStops,
                        android.graphics.Shader.TileMode.CLAMP,
                    ))
                    val light = ShaderBrush(android.graphics.RadialGradient(
                        0f, 0f, r0,
                        PoolStops.map { PoolLight.copy(alpha = POOL_PEAK * poolProfile(it)).toArgb() }.toIntArray(),
                        PoolStops,
                        android.graphics.Shader.TileMode.CLAMP,
                    ))
                    val rim = Brush.linearGradient(
                        0f to Color.White.copy(alpha = 0.18f),
                        0.35f to Color.White.copy(alpha = 0.06f),
                        0.75f to Color.White.copy(alpha = 0.02f),
                        1f to Color.White.copy(alpha = 0.07f),
                        start = Offset.Zero, end = Offset(w * 0.6f, h * 2.2f),
                    )
                    val stretch = PillStretch()
                    val rimStroke = Stroke(sw)
                    val m = margin.toFloat()
                    val maxUp = 40.dp.toPx()
                    onDrawBehind {
                        val a = lift
                        val e = endPull
                        val fx = hillX.coerceIn(0f, w)
                        val shape = if (a == 0f && e == 0f) restOutline else outline.also { stretch.build(it, w, h, a, fx, e) }
                        clipPath(shape) {
                            if (backdrop != null) translate(-m, -m) { drawLayer(pane) }
                            val cx = pad + (center + catchUp) * itemW
                            val cy = h / 2f - (if (a > 0f) a else 0f) / 2f
                            val k = spread
                            val sx = poolRx * (1f + (SMEAR_WIDTH - 1f) * k) / r0
                            val sy = poolRy * (1f - SMEAR_LOWER * k) / r0
                            translate(cx, cy) {
                                scale(sx, sy, pivot = Offset.Zero) {
                                    // Cover the whole (stretched) pill in the pool's scaled space.
                                    drawRect(
                                        detint,
                                        topLeft = Offset((-m - cx) / sx, (-m - maxUp - cy) / sy),
                                        size = Size((w + 2f * m) / sx, (h + 2f * m + maxUp) / sy),
                                    )
                                    drawRect(light, topLeft = Offset(-r0, -r0), size = Size(2f * r0, 2f * r0), alpha = 1f - SMEAR_DIM * k, blendMode = BlendMode.Screen)
                                }
                            }
                        }
                        if (shape === restOutline) drawPath(rimRest, rim, style = rimStroke)
                        else {
                            stretch.build(rimPath, w - sw, h - sw, a, fx - sw / 2f, e)
                            translate(sw / 2f, sw / 2f) { drawPath(rimPath, rim, style = rimStroke) }
                        }
                    }
                }
            },
    ) {
        // Icons and labels never move: the glass deforms around them.
        // Own cached layer: redrawing the glass every frame of a drag does not redraw the labels' shadows.
        val labelLayer = if (smoky) Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen) else Modifier
        Row(labelLayer.fillMaxWidth().padding(5.dp).selectableGroup(), horizontalArrangement = Arrangement.Start) {
            labels.forEachIndexed { i, label ->
                val sel = i == selected
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = TAB_HEIGHT)
                        .clip(CircleShape)
                        // Touch is handled by the dock above; this keeps tab semantics, focus and keyboard.
                        .selectable(
                            selected = sel,
                            interactionSource = null,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(i, false) },
                        )
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    NavGlyph(icons[i], if (sel) LabelOn else LabelOff)
                    Spacer(Modifier.size(3.dp))
                    val base = MaterialTheme.typography.labelMedium
                    BasicText(
                        label,
                        modifier = if (smoky) Modifier.labelBed() else Modifier,
                        style = base.copy(shadow = if (smoky) LabelHalo else LabelShadow3, color = if (sel) LabelOn else LabelOff, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = base.fontSize),
                    )
                }
            }
        }
    }
}
