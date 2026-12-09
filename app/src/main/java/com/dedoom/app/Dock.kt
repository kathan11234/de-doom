package com.dedoom.app

import android.app.ActivityManager
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

/*
 * The floating dock: one reusable glass capsule.
 *
 * Real backdrop blur: the screen content behind the dock is recorded once into a graphics layer
 * ([backdropSource]); the dock draws that same layer again, offset to its own position, blurred
 * and clipped to the capsule. Then a light tint, a thin edge highlight lit from the top left, and
 * a soft shadow. Android 11 and older, and low-memory phones, get an opaque body instead.
 */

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
    return remember {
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
 *    they stay crisp; the blurred backdrop, rim and shadow follow the deformed shape. It springs
 *    back on release or cancel.
 *  - sideways: the tab under the finger becomes active right away (content switches before
 *    release). Tab zones are fixed thirds/quarters with a small threshold past each border, so a
 *    straight pull up over one tab never flips to a neighbour.
 * The selection lens stretches toward a new tab (leading edge first, trailing edge catches up,
 * then both settle). Reduced motion: no deformation and the lens snaps. TalkBack and keyboards
 * select tabs through normal tab semantics.
 */
@Composable
fun FlowDock(
    labels: List<String>,
    icons: List<NavIcon>,
    selected: Int,
    onSelect: (Int) -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
) {
    val reduce = rememberReducedMotion()
    val glass = rememberGlassSupported() && backdrop != null
    val blurLayer = rememberGraphicsLayer()
    var dockOrigin by remember { mutableStateOf(Offset.Zero) }
    val scope = rememberCoroutineScope()
    val pullUp = remember { Animatable(0f) } // px, + = toward the top of the screen
    val pullSide = remember { Animatable(0f) } // px, + = right
    val currentSelected by rememberUpdatedState(selected)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentReduce by rememberUpdatedState(reduce)
    val shadowPaint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val n = labels.size

    // How far the surface moves for a given pull (shared by drawing and the foreground offset).
    fun lift(p: Float) = p * 0.55f // whole body moves up
    fun reach(p: Float) = if (p > 0f) p * 0.45f else 0f // the top edge reaches further toward the finger

    Box(
        modifier
            .widthIn(max = 440.dp)
            .fillMaxWidth()
            .onGloballyPositioned { dockOrigin = it.positionInRoot() }
            .pointerInput(n) {
                val threshold = 10.dp.toPx()
                val upRange = 64.dp.toPx()
                val downRange = 6.dp.toPx()
                val sideRange = 10.dp.toPx()
                awaitEachGesture {
                    // Initial pass: the dock owns touches; the tab items keep their semantics for TalkBack/keyboard.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    val zoneW = size.width.toFloat() / n
                    fun zoneAt(x: Float) = (x / zoneW).toInt().coerceIn(0, n - 1)
                    var zone = zoneAt(down.position.x)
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
                            if (zone != currentSelected) currentOnSelect(zone)
                        }
                        if (!dragging) continue
                        // Sideways: switch once the finger is clearly inside another tab's zone (works outside the dock too).
                        val x = ch.position.x
                        val cand = zoneAt(x)
                        if ((cand > zone && x >= cand * zoneW + threshold) || (cand < zone && x <= (cand + 1) * zoneW - threshold)) {
                            zone = cand
                            currentOnSelect(zone)
                        }
                        if (!currentReduce) {
                            val up = if (d.y < 0f) rubber(-d.y, upRange) else -rubber(d.y, downRange)
                            val side = rubberSigned(d.x, sideRange)
                            scope.launch { pullUp.snapTo(up) }
                            scope.launch { pullSide.snapTo(side) }
                        }
                    }
                    if (released && !dragging && zone != currentSelected) currentOnSelect(zone)
                    scope.launch { pullUp.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 420f)) }
                    scope.launch { pullSide.animateTo(0f, spring(dampingRatio = 0.6f, stiffness = 420f)) }
                }
            }
            .drawBehind {
                val p = pullUp.value
                val sx = pullSide.value
                val inset = if (p > 0f) p * 0.08f else 0f // a stretched capsule gets a little narrower
                val l = sx + inset
                val rgt = size.width + sx - inset
                val t = -lift(p) - reach(p)
                val b = size.height - lift(p)
                val w = rgt - l
                val h = b - t
                val r = minOf(w, h) / 2
                // Soft shadow under the deformed shape.
                shadowPaint.color = android.graphics.Color.argb(255, 0x15, 0x13, 0x0F)
                shadowPaint.setShadowLayer(16.dp.toPx(), 0f, 5.dp.toPx(), android.graphics.Color.argb(150, 0, 0, 0))
                drawIntoCanvas { it.nativeCanvas.drawRoundRect(l, t, rgt, b, r, r, shadowPaint) }

                val capsule = Path().apply { addRoundRect(RoundRect(l, t, rgt, b, CornerRadius(r))) }
                clipPath(capsule) {
                    if (glass && backdrop != null) {
                        val blur = 26.dp.toPx()
                        val m = ceil(blur * 2)
                        blurLayer.renderEffect = BlurEffect(blur, blur, TileMode.Clamp)
                        blurLayer.clip = true
                        blurLayer.record(IntSize((w + 2 * m).toInt(), (h + 2 * m).toInt())) {
                            translate(backdrop.origin.x - dockOrigin.x - l + m, backdrop.origin.y - dockOrigin.y - t + m) {
                                drawLayer(backdrop.layer)
                            }
                        }
                        translate(l - m, t - m) { drawLayer(blurLayer) }
                        // Tint: labels stay >= 4.5:1 even with solid amber behind the glass.
                        drawRect(GlassTint.copy(alpha = 0.60f), topLeft = Offset(l, t), size = Size(w, h))
                        drawRect(
                            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.08f), Color.White.copy(alpha = 0.02f)), startY = t, endY = b),
                            topLeft = Offset(l, t), size = Size(w, h),
                        )
                    } else {
                        drawRect(CardHigh.copy(alpha = 0.97f), topLeft = Offset(l, t), size = Size(w, h))
                    }
                }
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
            },
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                // Icons and labels travel a little with the surface; whole pixels keep them crisp.
                .offset {
                    val p = pullUp.value
                    IntOffset((pullSide.value * 0.6f).roundToInt(), (-(lift(p) + reach(p) * 0.35f)).roundToInt())
                }
                .padding(5.dp),
        ) {
            val itemW = maxWidth / n
            fun leftOf(i: Int) = (itemW * i).value
            fun rightOf(i: Int) = leftOf(i) + itemW.value

            val left = remember { Animatable(leftOf(selected)) }
            val right = remember { Animatable(rightOf(selected)) }
            val fade = remember { Animatable(1f) }
            LaunchedEffect(selected, maxWidth) {
                val tl = leftOf(selected)
                val tr = rightOf(selected)
                if (reduce) {
                    fade.animateTo(0f, tween(70))
                    left.snapTo(tl)
                    right.snapTo(tr)
                    fade.animateTo(1f, tween(110))
                    return@LaunchedEffect
                }
                val toRight = tr > right.value
                val lead = if (toRight) right else left
                val trail = if (toRight) left else right
                coroutineScope {
                    // Leading edge reaches first, with a small overshoot; the trailing edge follows.
                    launch { lead.animateTo(if (toRight) tr else tl, spring(dampingRatio = 0.62f, stiffness = 520f)) }
                    launch {
                        delay(90)
                        trail.animateTo(if (toRight) tl else tr, spring(dampingRatio = 0.74f, stiffness = 340f))
                    }
                }
            }

            // The selection lens: a brighter pane of the same glass, one continuous shape.
            Box(Modifier.matchParentSize()) {
                Box(
                    Modifier
                        .offset(x = left.value.dp)
                        .width((right.value - left.value).coerceAtLeast(0f).dp)
                        .fillMaxHeight()
                        .graphicsLayer { alpha = fade.value }
                        .clip(CircleShape)
                        .drawBehind {
                            drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.13f), Color.White.copy(alpha = 0.07f))))
                            drawRect(Accent.copy(alpha = 0.06f))
                            val sw = 1.dp.toPx()
                            drawRoundRect(
                                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.04f))),
                                topLeft = Offset(sw / 2, sw / 2),
                                size = Size(size.width - sw, size.height - sw),
                                cornerRadius = CornerRadius(size.height / 2),
                                style = Stroke(sw),
                            )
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
                                onClick = { onSelect(i) },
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
                            style = base.copy(color = if (sel) LabelOn else LabelOff, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium),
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
