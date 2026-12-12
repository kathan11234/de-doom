package com.dedoom.app

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.channels.Channel
import kotlin.math.roundToInt

// Glass of the approved prototype: tint rgba(21,19,15,.60) over a 24 px blur at 150 % saturation,
// a faint white sheen, a 1 px rim, a soft drop shadow, a tinted selection lens and a warm pull glow.
private val PillTint = Color(0xFF15130F)
private const val TINT_ALPHA_BLUR = 0.60f
private const val TINT_ALPHA_PLAIN = 0.72f // no blur available: the content shows through directly
private const val BLUR_SIGMA_DP = 24f
private const val SATURATION = 1.5f
private const val SHADOW_SIGMA_DP = 10f
private const val SHADOW_DROP_DP = 6f
private val ShadowColor = Color.Black.copy(alpha = 0.55f)
private val GlowColor = Color(0xFFFFE7C2)
private const val GLOW_RADIUS_DP = 80f
private val FocusRing = Color(0xFFE8B76A)
private const val PANE_MARGIN_DP = 48f
private const val SHADOW_MARGIN_DP = 64f

/** RenderEffect blurs take a radius; Skia turns it into sigma = 0.57735 r + 0.5. */
private fun radiusForSigma(sigma: Float): Float = ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.1f)

/** Closed path through [c] (see [PillSim.curve]), scaled from dp to px. */
private fun Path.setCurve(c: DoubleArray, s: Float) {
    rewind()
    moveTo(c[0].toFloat() * s, c[1].toFloat() * s)
    var o = 2
    while (o + 5 < c.size) {
        cubicTo(
            c[o].toFloat() * s, c[o + 1].toFloat() * s, c[o + 2].toFloat() * s,
            c[o + 3].toFloat() * s, c[o + 4].toFloat() * s, c[o + 5].toFloat() * s,
        )
        o += 6
    }
    close()
}

/**
 * The floating glass tab pill (the approved pill motion lab, native). Its motion is [PillSim]; this
 * draws it with Compose paths and graphics layers and feeds it touches and frame times.
 *
 * Size: 70 % of the prototype's earlier pill (the row width up to 440 dp, so at most 308 dp) and 54 dp
 * tall, centred by the caller. Each tab keeps at least 52 dp (more with enlarged text) and grows taller
 * with enlarged text, so labels stay readable and every tab stays a full-size touch target.
 *
 * Press and drag in any direction: the glass deforms as one continuous field (top and bottom rims,
 * left and right caps), the nearby icons stretch and travel slightly with it, labels barely move.
 * Holding and sliding across tabs switches them live (with hysteresis). Release springs back fast.
 * Deformation is drawn only: tab bounds, touch zones and accessibility targets never move.
 * Reduced motion: no deformation; the lens jumps to the new tab and fades in.
 * TalkBack and keyboards select tabs through normal tab semantics.
 *
 * [actionIndex] (optional) makes one slot an action instead of a tab (the centre "New task"): a tap on
 * it, or a held drag released on it, calls [onAction] with the tab that was selected when the touch
 * began; sliding across it changes nothing. It reads as a button to TalkBack and keyboards.
 */
@Composable
fun PillDock(
    labels: List<String>,
    icons: List<NavIcon>,
    selected: Int,
    onSelect: (Int, Boolean) -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    actionIndex: Int = -1,
    onAction: (origin: Int) -> Unit = {},
) {
    val n = labels.size
    val reduce = rememberReducedMotion()
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentOnAction by rememberUpdatedState(onAction)
    val sim = remember(n, actionIndex) {
        PillSim(n, actionIndex = actionIndex).also { s ->
            s.onSelect = { i, dragging -> currentOnSelect(i, dragging) }
            s.onAction = { origin -> currentOnAction(origin) }
        }
    }
    // Bumped once per animation frame; read only while drawing, so frames never recompose.
    val tick = remember { mutableIntStateOf(0) }
    val kicks = remember { Channel<Unit>(Channel.CONFLATED) }
    val kick: () -> Unit = remember { { kicks.trySend(Unit) } }
    val pane = rememberGraphicsLayer()
    val shadow = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }

    // Layout bookkeeping (plain fields: only used to place the glyph centres in the simulation).
    val coords = remember(n) { arrayOfNulls<LayoutCoordinates>(2 * n + 1) }
    val currentDensity by rememberUpdatedState(LocalDensity.current.density)
    val relayout: () -> Unit = remember(sim) {
        {
            val dock = coords[2 * n]
            if (dock != null && dock.isAttached) {
                val ds = dock.size
                val d = currentDensity
                val w = ds.width / d.toDouble()
                val h = ds.height / d.toDouble()
                if (w != sim.w || h != sim.h) sim.layout(w, h)
                var ok = true
                for (i in 0 until n) {
                    val ic = coords[2 * i]
                    val lc = coords[2 * i + 1]
                    if (ic == null || lc == null || !ic.isAttached || !lc.isAttached) { ok = false; break }
                    val ip = dock.localPositionOf(ic, Offset(ic.size.width / 2f, ic.size.height / 2f))
                    val lp = dock.localPositionOf(lc, Offset(lc.size.width / 2f, lc.size.height / 2f))
                    sim.setGlyphCentres(i, ip.x / d.toDouble(), ip.y / d.toDouble(), lp.x / d.toDouble(), lp.y / d.toDouble())
                }
                if (ok) { sim.render(); tick.intValue++ }
            }
        }
    }

    // The frame loop: runs only while something moves or a finger is down, then stops.
    LaunchedEffect(sim) {
        for (k in kicks) {
            var last = System.nanoTime()
            while (true) {
                val t = withFrameNanos { it }
                sim.advance(((t - last) / 1e9).coerceIn(0.0, 0.05))
                last = t
                val done = sim.settled()
                sim.render()
                tick.intValue++
                if (done) break
            }
        }
    }
    LaunchedEffect(sim, selected) { sim.syncSelected(selected); kick() }
    LaunchedEffect(sim, reduce) { sim.setReduce(reduce); sim.render(); tick.intValue++; kick() }

    Box(
        modifier
            .layout { measurable, constraints ->
                val avail = constraints.maxWidth.toDp().value.toDouble()
                val target = PillSim.dockWidth(avail, fontScale.toDouble()).dp.roundToPx()
                    .coerceIn(constraints.minWidth, constraints.maxWidth)
                val p = measurable.measure(constraints.copy(minWidth = target, maxWidth = target))
                layout(p.width, p.height) { p.place(0, 0) }
            }
            .onGloballyPositioned {
                origin = it.positionInRoot()
                coords[2 * n] = it
                relayout()
            }
            .pointerInput(sim) {
                awaitEachGesture {
                    // Initial pass: the dock owns touches; the tab items keep their semantics for TalkBack/keyboard.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    val s = density.toDouble()
                    sim.slop = viewConfiguration.touchSlop / s
                    sim.down(down.position.x / s, down.position.y / s)
                    kick()
                    var clean = false
                    try {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) { ch.consume(); clean = true; break }
                            if (ch.isConsumed) break // someone else took it (cancel)
                            val moved = ch.positionChanged()
                            ch.consume()
                            if (moved) { sim.move(ch.position.x / s, ch.position.y / s); kick() }
                        }
                    } finally {
                        sim.up(cancelled = !clean)
                        kick()
                    }
                }
            }
            .drawWithCache {
                val d = density
                val w = size.width
                val h = size.height
                val m = PANE_MARGIN_DP.dp.toPx()
                val liquid = backdrop != null && Build.VERSION.SDK_INT >= 33 && w > h && h > 0f
                if (backdrop != null) {
                    val r = radiusForSigma(BLUR_SIGMA_DP * d)
                    pane.renderEffect = if (liquid && Build.VERSION.SDK_INT >= 33) {
                        liquidPillEffect(w, h, m, d)
                    } else BlurEffect(r, r, TileMode.Clamp)
                    pane.clip = true
                    pane.colorFilter = if (liquid) null else ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(SATURATION) })
                    val offset = backdrop.origin - origin + Offset(m, m)
                    pane.record(this, layoutDirection, IntSize((w + 2 * m).roundToInt(), (h + 2 * m).roundToInt())) {
                        translate(offset.x, offset.y) { drawLayer(backdrop.layer) }
                    }
                }
                val withShadow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                val sm = SHADOW_MARGIN_DP.dp.toPx()
                val shadowSize = IntSize((w + 2 * sm).roundToInt(), (h + 2 * sm).roundToInt())
                if (withShadow) {
                    val r = radiusForSigma(SHADOW_SIGMA_DP * d)
                    shadow.renderEffect = BlurEffect(r, r, TileMode.Decal)
                }
                val drop = SHADOW_DROP_DP.dp.toPx()
                val sw = 1.dp.toPx()
                val rimStroke = Stroke(sw)
                val restPath = Path().apply { addRoundRect(RoundRect(0f, 0f, w, h, CornerRadius(h / 2f))) }
                val outline = Path()
                val lensPath = Path()
                val tint = if (liquid) SpaceDeep.copy(alpha = 0.32f) else
                    PillTint.copy(alpha = if (backdrop != null) TINT_ALPHA_BLUR else TINT_ALPHA_PLAIN)
                val sheen = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.08f), 1f to Color.White.copy(alpha = 0.02f),
                    startY = -100.dp.toPx(), endY = h + 100.dp.toPx(),
                )
                val rimStops = arrayOf(
                    0f to Color.White.copy(alpha = if (liquid) 0.68f else 0.36f),
                    0.35f to (if (liquid) SpaceIce else Color.White).copy(alpha = if (liquid) 0.26f else 0.10f),
                    0.75f to Color.White.copy(alpha = 0.03f),
                    1f to (if (liquid) SpaceIce else Color.White).copy(alpha = if (liquid) 0.28f else 0.12f),
                )
                val restRim = Brush.linearGradient(*rimStops, start = Offset.Zero, end = Offset(w * 0.6f, h * 2.2f))
                // Lens: a tinted pane, faded at both sides. Built on a unit square and stretched onto the lens.
                val fade = android.graphics.LinearGradient(
                    0f, 0f, 1f, 0f,
                    intArrayOf(0x00FFFFFF, -1, -1, 0x00FFFFFF), floatArrayOf(0f, 0.24f, 0.76f, 1f),
                    android.graphics.Shader.TileMode.CLAMP,
                )
                val body = android.graphics.LinearGradient(
                    0f, 0f, 0f, 1f,
                    Color(0xFFFFF3DF).copy(alpha = 0.19f).toArgb(), Color(0xFFE8B76A).copy(alpha = 0.13f).toArgb(),
                    android.graphics.Shader.TileMode.CLAMP,
                )
                val edge = android.graphics.LinearGradient(
                    0f, 0f, 0f, 1f,
                    Color.White.copy(alpha = 0.34f).toArgb(), Color.White.copy(alpha = 0.05f).toArgb(),
                    android.graphics.Shader.TileMode.CLAMP,
                )
                val lensFill = android.graphics.ComposeShader(body, fade, android.graphics.PorterDuff.Mode.DST_IN)
                val lensEdge = android.graphics.ComposeShader(edge, fade, android.graphics.PorterDuff.Mode.DST_IN)
                val lensFillBrush = ShaderBrush(lensFill)
                val lensEdgeBrush = ShaderBrush(lensEdge)
                val lensMatrix = android.graphics.Matrix()
                val glowR = GLOW_RADIUS_DP.dp.toPx()
                val glow = Brush.radialGradient(
                    0f to GlowColor.copy(alpha = 0.55f), 1f to GlowColor.copy(alpha = 0f),
                    center = Offset.Zero, radius = glowR,
                )
                onDrawBehind {
                    tick.intValue // redraw every animation frame
                    val path = if (sim.active) outline.also { it.setCurve(sim.outlineCurve, d) } else restPath
                    if (withShadow) {
                        shadow.record(this, layoutDirection, shadowSize) {
                            translate(sm, sm + drop) { drawPath(path, ShadowColor) }
                        }
                        translate(-sm, -sm) { drawLayer(shadow) }
                    }
                    clipPath(path) {
                        if (backdrop != null) translate(-m, -m) { drawLayer(pane) }
                        drawRect(tint, topLeft = Offset(-m, -m), size = Size(w + 2 * m, h + 2 * m))
                        drawRect(sheen, topLeft = Offset(-m, -m), size = Size(w + 2 * m, h + 2 * m))
                        val la = sim.lensA.toFloat()
                        if (la > 0f) {
                            lensPath.setCurve(sim.lensCurve, d)
                            val b = sim.lensBox
                            lensMatrix.setScale(((b[2] - b[0]) * d).toFloat().coerceAtLeast(1f), ((b[3] - b[1]) * d).toFloat().coerceAtLeast(1f))
                            lensMatrix.postTranslate((b[0] * d).toFloat(), (b[1] * d).toFloat())
                            lensFill.setLocalMatrix(lensMatrix)
                            lensEdge.setLocalMatrix(lensMatrix)
                            drawPath(lensPath, lensFillBrush, alpha = la)
                            drawPath(lensPath, lensEdgeBrush, alpha = la, style = rimStroke)
                        }
                        val ga = sim.glowAlpha.toFloat()
                        if (ga > 0.001f) {
                            translate((sim.glowX * d).toFloat(), (sim.glowY * d).toFloat()) {
                                drawCircle(glow, radius = glowR, center = Offset.Zero, alpha = ga)
                            }
                        }
                    }
                    val rim = if (path === restPath) restRim else {
                        val b = sim.outlineBox
                        val x0 = (b[0] * d).toFloat()
                        val y0 = (b[1] * d).toFloat()
                        val bw = ((b[2] - b[0]) * d).toFloat()
                        val bh = ((b[3] - b[1]) * d).toFloat()
                        Brush.linearGradient(*rimStops, start = Offset(x0, y0), end = Offset(x0 + bw * 0.6f, y0 + bh * 2.2f))
                    }
                    drawPath(path, rim, style = rimStroke)
                }
            },
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp).selectableGroup(), horizontalArrangement = Arrangement.Start) {
            labels.forEachIndexed { i, label ->
                val sel = i == selected
                var focused by remember { mutableStateOf(false) }
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 50.dp)
                        // Keyboard focus ring (the dock draws no ripple).
                        .drawBehind {
                            if (focused) {
                                val inset = 3.dp.toPx()
                                drawRoundRect(
                                    FocusRing, topLeft = Offset(inset, inset), size = Size(size.width - 2 * inset, size.height - 2 * inset),
                                    cornerRadius = CornerRadius((size.height - 2 * inset) / 2f), style = Stroke(2.dp.toPx()),
                                )
                            }
                        }
                        .onFocusChanged { focused = it.isFocused }
                        // Touch is handled by the dock above; this keeps tab semantics, focus and keyboard.
                        .then(
                            if (i == actionIndex) Modifier.clickable(
                                interactionSource = null,
                                indication = null,
                                role = Role.Button,
                                onClickLabel = label,
                                onClick = {
                                    currentOnAction(if (sim.selected == actionIndex) sim.lastTab else sim.selected)
                                    kick()
                                },
                            ) else Modifier.selectable(
                                selected = sel,
                                interactionSource = null,
                                indication = null,
                                role = Role.Tab,
                                onClick = {
                                    if (i != sim.selected) sim.select(i, PillSim.Source.KEY) else onSelect(i, false)
                                    kick()
                                },
                            )
                        )
                        .padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    val glyph = remember { Matrix() }
                    FrostNavGlyph(
                        icons[i], sel,
                        Modifier
                            .onGloballyPositioned { coords[2 * i] = it; relayout() }
                            .drawWithContent {
                                tick.intValue
                                if (!sim.active) drawContent()
                                else {
                                    val g = sim.iconM[i]
                                    val cx = size.width / 2f
                                    val cy = size.height / 2f
                                    glyph.reset()
                                    glyph.values[Matrix.ScaleX] = g[0].toFloat()
                                    glyph.values[Matrix.SkewY] = g[1].toFloat()
                                    glyph.values[Matrix.SkewX] = g[2].toFloat()
                                    glyph.values[Matrix.ScaleY] = g[3].toFloat()
                                    withTransform({
                                        translate(cx + (g[4] * this@drawWithContent.density).toFloat(), cy + (g[5] * this@drawWithContent.density).toFloat())
                                        transform(glyph)
                                        translate(-cx, -cy)
                                    }) { this@drawWithContent.drawContent() }
                                }
                            },
                    )
                    Spacer(Modifier.size(3.dp))
                    val base = MaterialTheme.typography.labelMedium
                    // The wrapper reports the label's resting centre; the label itself rides a cheap layer
                    // (travel and a slight stretch only, clamped so it stays readable).
                    Box(
                        Modifier
                            // Five words in a pill sized for four: the label may use its slot's own 4 dp side
                            // padding plus a little of the gap to its neighbours, staying centred on the slot.
                            .layout { m, c ->
                                val room = if (c.hasBoundedWidth) c.maxWidth + LABEL_SPILL.roundToPx() else c.maxWidth
                                val p = m.measure(c.copy(minWidth = 0, maxWidth = room))
                                val w = p.width.coerceAtMost(c.maxWidth)
                                layout(w, p.height) { p.place((w - p.width) / 2, 0) }
                            }
                            .onGloballyPositioned { coords[2 * i + 1] = it; relayout() },
                    ) {
                        BasicText(
                            label,
                            modifier = Modifier
                                .graphicsLayer {
                                    tick.intValue
                                    val g = sim.labelM[i]
                                    translationX = (g[4] * density).toFloat()
                                    translationY = (g[5] * density).toFloat()
                                    scaleX = g[0].toFloat()
                                    scaleY = g[3].toFloat()
                                }
                                .labelBed(),
                            style = base.copy(shadow = LabelHalo, color = if (sel) LabelOn else LabelOff, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium),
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

/** How far a pill label may reach past its slot's padded width (shared with neighbours' gaps). */
private val LABEL_SPILL = 6.dp

/** The animated outline still clips the captured scene. The tab labels, selection lens and icons
 * are drawn afterward, so the glass does not bend them. */
@RequiresApi(33)
private fun liquidPillEffect(w: Float, h: Float, margin: Float, density: Float): androidx.compose.ui.graphics.RenderEffect {
    val shader = RuntimeShader(LIQUID_PILL_SHADER).apply {
        setFloatUniform("panel", w, h)
        setFloatUniform("margin", margin)
        setFloatUniform("density", density)
    }
    return android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "scene").asComposeRenderEffect()
}

private const val LIQUID_PILL_SHADER = """
    uniform shader scene;
    uniform float2 panel;
    uniform float margin;
    uniform float density;

    half4 main(float2 pos) {
        float2 p = pos - float2(margin);
        float radius = panel.y * 0.5;
        float2 axis = float2(clamp(p.x, radius, panel.x - radius), radius);
        float2 delta = p - axis;
        float dist = length(delta);
        float2 normal = delta / max(dist, 0.001);
        float depth = (radius - dist) / density;

        // Broad bevel, with a little filtering along its tangent to avoid jagged scene text.
        float bevel = 1.0 - smoothstep(0.0, 17.0, abs(depth));
        float2 sampleAt = pos - normal * (bevel * 24.0 * density);
        float2 tangent = float2(-normal.y, normal.x) * (1.35 * density);
        half4 glass = scene.eval(sampleAt) * half(0.50)
                    + scene.eval(sampleAt + tangent) * half(0.25)
                    + scene.eval(sampleAt - tangent) * half(0.25);

        // Keep bright scene pixels from competing with the labels. Put the glint on the bevel.
        float peak = float(max(glass.r, max(glass.g, glass.b)));
        half3 color = glass.rgb / half(1.0 + peak * 1.25);
        float keyLight = clamp(dot(normal, float2(-0.45, -0.89)), 0.0, 1.0);
        float fillLight = clamp(dot(normal, float2(0.55, 0.83)), 0.0, 1.0);
        float lip = 1.0 - smoothstep(0.3, 3.3, abs(depth));
        float line = 1.0 - smoothstep(0.8, 2.5, abs(depth - 4.0));
        color = mix(color, half3(0.51, 0.72, 0.94), half(lip * (0.26 * keyLight + 0.15 * fillLight)));
        color += half3(0.05, 0.10, 0.16) * half(line * keyLight);
        return half4(color, glass.a);
    }
"""
