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

private val GlassTint = Color(0xFF15130F)
private val LabelOn = Color(0xFFFFF0D6)
private val LabelOff = Color(0xFFE6DFD5)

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
 * Floating tab dock (one reusable glass capsule).
 *
 * The capsule stays where it is. Tap a tab to open it. Press and drag:
 *  - up: the top edge nearest the finger rises toward it in a soft hill with capped exponential
 *    resistance (also far outside the dock); past either end, that end cap bulges toward the finger.
 *    The baseline, icons and labels never move. Everything springs back on release or cancel.
 *  - anywhere: a soft glow follows the finger continuously (drawing only, no recomposition).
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
) {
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
            .fillMaxWidth()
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
                    val offset = backdrop.origin - origin + Offset(margin.toFloat(), margin.toFloat())
                    pane.record(this, layoutDirection, IntSize(size.width.roundToInt() + 2 * margin, size.height.roundToInt() + 2 * margin)) {
                        translate(offset.x, offset.y) { drawLayer(backdrop.layer) }
                    }
                }
                val w = size.width
                val h = size.height
                val pad = 5.dp.toPx()
                val itemW = (w - 2f * pad) / n
                // Glow: a band as tall as the inner pill and as wide as the narrow pill (0.75 of a tab).
                // Across it, relative intensity 0 / 20 / 100 / 20 / 0 % at 0 / 30 / 50 / 70 / 100 % of the
                // width; its top and bottom feather out so it never shows an outline.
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
                val sw = 1.dp.toPx()
                val hillW = itemW * 0.95f
                val outline = Path()
                val rimPath = Path()
                val restOutline = Path().apply { addRoundRect(RoundRect(0f, 0f, w, h, CornerRadius(h / 2f))) }
                val rimRest = Path().apply { addRoundRect(RoundRect(sw / 2f, sw / 2f, w - sw / 2f, h - sw / 2f, CornerRadius(h / 2f - sw / 2f))) }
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
                    // Thin directional rim: brightest at the top left, a faint return at the bottom right.
                    // Drawn half a stroke inside the outline whether at rest or deformed, so the baseline
                    // rim never shifts when a pull starts.
                    if (shape === restOutline) drawPath(rimRest, rim, style = Stroke(sw))
                    else {
                        deformedCapsule(rimPath, w - sw, h - sw, a, hillX.coerceIn(h / 2f, w - h / 2f) - sw / 2f, hillW, s)
                        translate(sw / 2f, sw / 2f) { drawPath(rimPath, rim, style = Stroke(sw)) }
                    }
                }
            },
    ) {
        // Icons and labels never move: the glass deforms around them.
        Row(Modifier.fillMaxWidth().padding(5.dp).selectableGroup(), horizontalArrangement = Arrangement.Start) {
            labels.forEachIndexed { i, label ->
                val sel = i == selected
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 56.dp)
                        .clip(CircleShape)
                        // Touch is handled by the dock above; this keeps tab semantics, focus and keyboard.
                        .selectable(
                            selected = sel,
                            interactionSource = null,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(i, false) },
                        )
                        .padding(horizontal = 4.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    NavGlyph(icons[i], if (sel) LabelOn else LabelOff)
                    Spacer(Modifier.size(3.dp))
                    val base = MaterialTheme.typography.labelMedium
                    BasicText(
                        label,
                        style = base.copy(shadow = androidx.compose.ui.graphics.Shadow(Color.Black, blurRadius = 3f), color = if (sel) LabelOn else LabelOff, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = base.fontSize),
                    )
                }
            }
        }
    }
}
