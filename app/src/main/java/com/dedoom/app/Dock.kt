package com.dedoom.app

import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.unit.IntOffset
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

/** Rubber band: grows with [d] but never past [r]; half of [r] is reached at d = r. */
private fun rubber(d: Float, r: Float): Float = if (d <= 0f) 0f else r * d / (d + r)
private fun rubberSigned(d: Float, r: Float): Float = if (d < 0f) -rubber(-d, r) else rubber(d, r)

/**
 * Floating tab dock (one reusable glass capsule).
 *
 * Tap a tab to open it. Press and drag:
 *  - up: the whole capsule lifts and stretches toward the finger with rubber-band resistance
 *    (even far outside the dock); icons and labels ride along a little, moved by whole pixels so
 *    they stay crisp; the tint and rim follow the deformed shape. It springs
 *    back on release or cancel.
 *  - sideways: the tab under the finger becomes active right away (content switches before
 *    release). Tab zones are fixed thirds/quarters with a small threshold past each border, so a
 *    straight pull up over one tab never flips to a neighbour.
 * The highlight follows the horizontal pointer and springs to the selected center on release.
 * Reduced motion snaps selection directly to the active tab. TalkBack and keyboards
 * select tabs through normal tab semantics.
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
    var pullUp by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var pullSide by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val currentSelected by rememberUpdatedState(selected)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentReduce by rememberUpdatedState(reduce)

    val n = labels.size
    var tracking by remember { mutableStateOf(false) }
    // Tab units keep the pointer and the layer aligned across display sizes.
    var center by remember { androidx.compose.runtime.mutableFloatStateOf(selected + 0.5f) }
    LaunchedEffect(tracking, selected, reduce) {
        if (!tracking) {
            val target = selected + 0.5f
            if (reduce) center = target
            else if (center != target) {
                androidx.compose.animation.core.animate(center, target, animationSpec = spring(dampingRatio = 0.86f, stiffness = 620f)) { value, _ ->
                    center = value
                }
            }
        }
    }

    // How far the surface moves for a given pull (shared by drawing and the foreground offset).
    fun lift(p: Float) = p * 0.55f // whole body moves up
    fun reach(p: Float) = if (p > 0f) p * 0.45f else 0f // the top edge reaches further toward the finger

    Box(
        modifier
            .widthIn(max = 440.dp)
            .fillMaxWidth()

            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(n) {
                val threshold = 10.dp.toPx()
                // At the nominal Android density, 160 dp approximates one inch.
                val decayDistance = (160.dp.toPx() / 2.54f) * 2f / kotlin.math.ln(2.5f)
                val maxLift = 18.dp.toPx()
                var releaseJob: kotlinx.coroutines.Job? = null
                val downRange = 6.dp.toPx()
                val sideRange = 10.dp.toPx()
                awaitEachGesture {
                    // Initial pass: the dock owns touches; the tab items keep their semantics for TalkBack/keyboard.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    releaseJob?.cancel()
                    val startUp = pullUp
                    val startSide = pullSide
                    down.consume()
                    val padding = 5.dp.roundToPx()
                    val zoneW = (size.width - 2 * padding).toFloat() / n
                    fun zoneAt(x: Float) = (x / zoneW).toInt().coerceIn(0, n - 1)
                    var zone = zoneAt(down.position.x - padding)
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
                        val d = ch.position - down.position
                        if (!dragging && d.getDistance() > slop) {
                            dragging = true
                            horizontal = kotlin.math.abs(d.x) > kotlin.math.abs(d.y)
                            if (horizontal && zone != currentSelected) currentOnSelect(zone, true)
                        }
                        if (!dragging) continue
                        // Sideways: switch once the finger is clearly inside another tab's zone (works outside the dock too).
                        val x = ch.position.x - padding
                        if (horizontal && !currentReduce) {
                            tracking = true
                            center = (x / zoneW).coerceIn(0f, n.toFloat())
                        }
                        val cand = zoneAt(x)
                        if (horizontal && ((cand > zone && x >= cand * zoneW + threshold) || (cand < zone && x <= (cand + 1) * zoneW - threshold))) {
                            zone = cand
                            currentOnSelect(zone, true)
                        }
                        if (!currentReduce) {
                            val up = if (d.y < 0f) -maxLift * kotlin.math.expm1(d.y / decayDistance) else -rubber(d.y, downRange)
                            val side = if (horizontal) 0f else rubberSigned(d.x, sideRange)
                            pullUp = (startUp + up).coerceIn(-downRange, maxLift)
                            pullSide = (startSide + side).coerceIn(-sideRange, sideRange)
                        }
                    }
                    tracking = false
                    if (released && !dragging && zone != currentSelected) currentOnSelect(zone, false)
                    if (pullUp != 0f || pullSide != 0f) {
                        val up = pullUp
                        val side = pullSide
                        releaseJob = scope.launch {
                            androidx.compose.animation.core.animate(1f, 0f, animationSpec = spring(dampingRatio = 0.75f, stiffness = 420f)) { fraction, _ ->
                                pullUp = up * fraction
                                pullSide = side * fraction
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
                val outline = Path()
                onDrawBehind {
                    val p = pullUp
                    val sx = pullSide
                    val inset = if (p > 0f) p * 0.08f else 0f // a stretched capsule gets a little narrower
                    val l = sx + inset
                    val rgt = size.width + sx - inset
                    val t = -lift(p) - reach(p)
                    val b = size.height - lift(p)
                    val w = rgt - l
                    val h = b - t
                    val r = minOf(w, h) / 2
                    if (backdrop != null) {
                        outline.reset()
                        outline.addRoundRect(RoundRect(l, t, rgt, b, CornerRadius(r)))
                        clipPath(outline) {
                            translate(-margin.toFloat(), -margin.toFloat()) { drawLayer(pane) }
                        }
                    }
                    drawRoundRect(GlassTint.copy(alpha = 0.48f), Offset(l, t), Size(w, h), CornerRadius(r))
                    // Thin directional rim: brightest at the top left, a faint return at the bottom right.
                    val sw = 1.dp.toPx()
                    drawRoundRect(
                        Brush.linearGradient(
                            0f to Color.White.copy(alpha = 0.36f),
                            0.35f to Color.White.copy(alpha = 0.10f),
                            0.75f to Color.White.copy(alpha = 0.03f),
                            1f to Color.White.copy(alpha = 0.12f),
                            start = Offset(l, t), end = Offset(l + w * 0.6f, t + h * 2.2f),
                        ),
                        topLeft = Offset(l + sw / 2, t + sw / 2),
                        size = Size(w - sw, h - sw),
                        cornerRadius = CornerRadius(r - sw / 2),
                        style = Stroke(sw),
                    )
                }
            },
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                // Icons and labels travel a little with the surface; whole pixels keep them crisp.
                .offset {
                    val p = pullUp
                    IntOffset((pullSide * 0.6f).roundToInt(), (-(lift(p) + reach(p) * 0.35f)).roundToInt())
                }
                .padding(5.dp),
        ) {
            val itemW = maxWidth / n
            val lensWidth = itemW * 0.75f
            Box(Modifier.matchParentSize().clip(CircleShape)) {
                Box(
                    Modifier
                        .width(lensWidth)
                        .fillMaxHeight()
                        .graphicsLayer {
                            translationX = center * itemW.toPx() - size.width / 2f
                        }
                        .drawWithCache {
                            val peak = LabelOn.copy(alpha = 0.22f)
                            val shoulder = peak.copy(alpha = peak.alpha * 0.20f)
                            val clear = peak.copy(alpha = 0f)
                            val brush = Brush.horizontalGradient(
                                0f to clear, 0.30f to shoulder, 0.50f to peak,
                                0.70f to shoulder, 1f to clear,
                            )
                            onDrawBehind { drawRoundRect(brush, cornerRadius = CornerRadius(size.height / 2f)) }
                        },
                )
            }
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.Start) {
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
}
