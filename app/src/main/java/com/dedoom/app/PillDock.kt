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
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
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

// 0.3.1: the Live Updates lens finish (LiquidLens.kt). The pill shows what is really behind it (the
// wallpaper and the page) through a light blur, bent at its rounded ends, under a light veil (smoked in
// the dark look), with a thin reflective rim and a soft shadow. The sliding selection lens is a clearer,
// slightly magnifying piece of the same glass. Shape, size, position and motion are unchanged.
private const val BLUR_SIGMA_DP = 4f
private const val SATURATION = 1.2f
private const val SHADOW_SIGMA_DP = 10f
private const val SHADOW_DROP_DP = 6f
private val GlowColor = Color(0xFFFFE7C2)
private const val GLOW_RADIUS_DP = 80f
private val FocusRing = Color(0xFFE8B76A)
private const val PANE_MARGIN_DP = 48f
private const val SHADOW_MARGIN_DP = 64f
/** How much the selection lens magnifies what is under it. */
private const val LENS_MAG = 1.08f

/** Pill veil, top and bottom: light glass, or smoked glass in the dark look. */
private fun pillVeil(dark: Boolean) =
    if (dark) Color(0xFF15130F).copy(alpha = 0.40f) to Color(0xFF15130F).copy(alpha = 0.52f)
    else Color(0xFFFFFAF3).copy(alpha = 0.40f) to Color(0xFFFBF1E4).copy(alpha = 0.30f)

/** The selection lens body, top and bottom. */
private fun lensBody(dark: Boolean) =
    if (dark) Color.White.copy(alpha = 0.15f) to Color.White.copy(alpha = 0.05f)
    else Color.White.copy(alpha = 0.50f) to Color.White.copy(alpha = 0.24f)

/** Tab labels: dark ink on light glass, warm off-white on smoked glass, each over a soft bed. */
private fun labelOn(dark: Boolean) = if (dark) LabelOn else Color(0xFF1C1916)
private fun labelOff(dark: Boolean) = if (dark) LabelOff else Color(0xFF3B332C)
private val LightHalo = androidx.compose.ui.graphics.Shadow(Color.White.copy(alpha = 0.9f), blurRadius = 8f)

/** Blur, then refraction at the rim of the w×h rounded box at ([x], [y]) inside a pane with margin [m]. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun paneEffect(rs: RuntimeShader, blur: Float, m: Float, x: Float, y: Float, w: Float, h: Float, band: Float): RenderEffect {
    rs.setFloatUniform("center", m + x + w / 2f, m + y + h / 2f)
    rs.setFloatUniform("halfSize", w / 2f, h / 2f)
    rs.setFloatUniform("radius", minOf(w, h) / 2f)
    rs.setFloatUniform("band", band)
    rs.setFloatUniform("strength", band * 0.95f)
    val refract = android.graphics.RenderEffect.createRuntimeShaderEffect(rs, "content")
    val soft = android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP)
    return android.graphics.RenderEffect.createChainEffect(refract, soft).asComposeRenderEffect()
}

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
 * Holding and sliding: the selection lens stays exactly under the finger, and each tab it crosses (past
 * a small boundary buffer) opens at once, before release; the app fades straight to the latest one,
 * interrupting any fade still running. Release springs the glass and the lens back with one quick settle.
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
    // The label shown as chosen: the selected tab, or the one under the finger during a held drag.
    val hover = remember { mutableIntStateOf(selected) }
    val sim = remember(n, actionIndex) {
        PillSim(n, actionIndex = actionIndex).also { s ->
            s.onSelect = { i, dragging -> currentOnSelect(i, dragging) }
            s.onAction = { origin -> currentOnAction(origin) }
            s.onHover = { i -> hover.intValue = i }
        }
    }
    // Bumped once per animation frame; read only while drawing, so frames never recompose.
    val tick = remember { mutableIntStateOf(0) }
    val kicks = remember { Channel<Unit>(Channel.CONFLATED) }
    val kick: () -> Unit = remember { { kicks.trySend(Unit) } }
    val pane = rememberGraphicsLayer()
    val shadow = rememberGraphicsLayer()
    val sampler = remember { LensSampler() }
    val lensPaint = remember { android.graphics.Paint() }
    val paneBox = remember { FloatArray(4) }
    val paneShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && lensShadersSupported) RuntimeShader(LENS_LAYER_AGSL) else null
    }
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
                    var upX = Double.NaN
                    var upY = Double.NaN
                    try {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) {
                                ch.consume(); clean = true
                                upX = ch.position.x / s; upY = ch.position.y / s
                                break
                            }
                            if (ch.isConsumed) break // someone else took it (cancel)
                            val moved = ch.positionChanged()
                            ch.consume()
                            if (moved) { sim.move(ch.position.x / s, ch.position.y / s); kick() }
                        }
                    } finally {
                        sim.up(cancelled = !clean, upX, upY)
                        kick()
                    }
                }
            }
            .drawWithCache {
                val d = density
                val w = size.width
                val h = size.height
                val m = PANE_MARGIN_DP.dp.toPx()
                val dark = Look.dark.value
                val blurR = radiusForSigma(BLUR_SIGMA_DP * d)
                val band = minOf(12.dp.toPx(), h * 0.42f)
                val refract = backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && lensShadersSupported
                if (backdrop != null) {
                    pane.renderEffect = if (refract) paneEffect(paneShader!!, blurR, m, 0f, 0f, w, h, band) else BlurEffect(blurR, blurR, TileMode.Clamp)
                    paneBox[0] = 0f; paneBox[1] = 0f; paneBox[2] = w; paneBox[3] = h
                    pane.clip = true
                    pane.colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(SATURATION) })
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
                val shadowColor = if (dark) Color.Black.copy(alpha = 0.55f) else Color(0xFF5C4230).copy(alpha = 0.26f)
                val drop = SHADOW_DROP_DP.dp.toPx()
                val restRound = RoundRect(0f, 0f, w, h, CornerRadius(h / 2f))
                val restPath = Path().apply { addRoundRect(restRound) }
                val outline = Path()
                val lensPath = Path()
                val (veilTop, veilBottom) = pillVeil(dark)
                val veil = Brush.verticalGradient(listOf(veilTop, veilBottom), startY = 0f, endY = h)
                val (bodyTop, bodyBottom) = lensBody(dark)
                val lensShadowColor = if (dark) Color.Black.copy(alpha = 0.30f) else Color(0xFF5C4230).copy(alpha = 0.16f)
                val glowR = GLOW_RADIUS_DP.dp.toPx()
                val glow = Brush.radialGradient(
                    0f to GlowColor.copy(alpha = if (dark) 0.55f else 0.45f), 1f to GlowColor.copy(alpha = 0f),
                    center = Offset.Zero, radius = glowR,
                )
                // What shows through the glass: the blurred backdrop, or (no blur on this phone) the wallpaper.
                val through: DrawScope.() -> Unit = {
                    if (backdrop != null) translate(-m, -m) { drawLayer(pane) }
                    else sampler.draw(this, origin, h / 2f, restRound, dark)
                }
                onDrawBehind {
                    tick.intValue // redraw every animation frame
                    // Without blur the pill samples the wallpaper itself: follow the live frost too.
                    if (backdrop == null && BgMotion.live) BgMotion.frame.intValue
                    val path = if (sim.active) outline.also { it.setCurve(sim.outlineCurve, d) } else restPath
                    if (refract) {
                        // Keep the rim's bend on the pill's outline while it stretches.
                        val b = sim.outlineBox
                        val bx = if (sim.active) (b[0] * d).toFloat() else 0f
                        val by = if (sim.active) (b[1] * d).toFloat() else 0f
                        val bw = if (sim.active) ((b[2] - b[0]) * d).toFloat().coerceAtLeast(1f) else w
                        val bh = if (sim.active) ((b[3] - b[1]) * d).toFloat().coerceAtLeast(1f) else h
                        if (kotlin.math.abs(bx - paneBox[0]) + kotlin.math.abs(by - paneBox[1]) +
                            kotlin.math.abs(bw - paneBox[2]) + kotlin.math.abs(bh - paneBox[3]) > 0.5f
                        ) {
                            pane.renderEffect = paneEffect(paneShader!!, blurR, m, bx, by, bw, bh, band)
                            paneBox[0] = bx; paneBox[1] = by; paneBox[2] = bw; paneBox[3] = bh
                        }
                    }
                    if (withShadow) {
                        shadow.record(this, layoutDirection, shadowSize) {
                            translate(sm, sm + drop) { drawPath(path, shadowColor) }
                        }
                        translate(-sm, -sm) { drawLayer(shadow) }
                    }
                    clipPath(path) {
                        through()
                        drawRect(veil, topLeft = Offset(-m, -m), size = Size(w + 2 * m, h + 2 * m))
                        val la = sim.lensA.toFloat()
                        if (la > 0f) {
                            lensPath.setCurve(sim.lensCurve, d)
                            val b = sim.lensBox
                            val lx = (b[0] * d).toFloat()
                            val ly = (b[1] * d).toFloat()
                            val lw = ((b[2] - b[0]) * d).toFloat().coerceAtLeast(1f)
                            val lh = ((b[3] - b[1]) * d).toFloat().coerceAtLeast(1f)
                            drawLensShadow(lensPath, 3.dp, 1.5.dp, lensShadowColor.copy(alpha = lensShadowColor.alpha * la), lensPaint)
                            // A clearer, slightly magnifying piece of the same glass.
                            if (la > 0.99f) clipPath(lensPath) {
                                scale(LENS_MAG, pivot = Offset(lx + lw / 2f, ly + lh / 2f)) { through() }
                                drawRect(veil, topLeft = Offset(lx, ly), size = Size(lw, lh), alpha = 0.55f)
                            }
                            drawPath(
                                lensPath,
                                Brush.verticalGradient(listOf(bodyTop, bodyBottom), startY = ly, endY = ly + lh),
                                alpha = la,
                            )
                            drawLensEdges(lensPath, dark, 0.9f, Offset(lx, ly), Size(lw, lh), la)
                        }
                        val ga = sim.glowAlpha.toFloat()
                        if (ga > 0.001f) {
                            translate((sim.glowX * d).toFloat(), (sim.glowY * d).toFloat()) {
                                drawCircle(glow, radius = glowR, center = Offset.Zero, alpha = ga)
                            }
                        }
                    }
                    if (path === restPath) drawLensEdges(path, dark)
                    else {
                        val b = sim.outlineBox
                        drawLensEdges(
                            path, dark, 1f,
                            Offset((b[0] * d).toFloat(), (b[1] * d).toFloat()),
                            Size(((b[2] - b[0]) * d).toFloat().coerceAtLeast(1f), ((b[3] - b[1]) * d).toFloat().coerceAtLeast(1f)),
                        )
                    }
                }
            },
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp).selectableGroup(), horizontalArrangement = Arrangement.Start) {
            labels.forEachIndexed { i, label ->
                val sel = i == hover.intValue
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
                                selected = i == selected,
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
                    val dark = Look.dark.value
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
                                .labelBed(if (dark) Color.Black else Color.White),
                            style = base.copy(
                                shadow = if (dark) LabelHalo else LightHalo,
                                color = if (sel) labelOn(dark) else labelOff(dark),
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                            ),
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
