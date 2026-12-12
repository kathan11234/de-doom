package com.dedoom.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Frosted glass controls ==============================
// One small set of native controls with the same material: iced edges (a bright rim along the top,
// a cool hairline all round), smoky depth (a darker shelf drawn just below each glyph and a shaded
// bottom inside each face) and mint for what is on, done or chosen. Everything is drawn with paths
// and gradients, crisp at any density; no bitmaps. Words always carry the meaning, colour supports it.
// The glass tab pill keeps its own look (PillDock.kt); only its glyphs come from here.

// ---- palette
private val FaceIvory = Color(0xFFFFFDF6)
private val FaceMist = Color(0xFFE0EDF5)
private val FaceSteel = Color(0xFF9CB9CF)
private val DepthTop = Color(0xFFA4BDD6)
private val DepthLow = Color(0xFF476783)
private val GlyphShelf = Color(0xFF456882)
private val ArrowShelf = Color(0xFF496C86)
private val ArrowFace = Color(0xFFD7EBF5)
val FrostInk = Color(0xFFDEF4FF)
val FrostMintInk = Color(0xFF071E1A)
private val MintHi = Color(0xFFC0FFE9)
private val MintLo = Color(0xFF63E4B0)
private val MintShelf = Color(0xFF367D69)

/** The tones a frosted face can take. */
enum class FrostTone(
    internal val fill: List<Pair<Float, Color>>,
    internal val edge: Color,
    internal val hi: Color,
    internal val lo: Color,
    /** Text and glyph colour on this face. */
    val ink: Color,
) {
    /** Clear iced glass: buttons, tiles, unselected chips, glyph badges. */
    ICE(
        listOf(0f to Color(0x37A4D2EB), 0.49f to Color(0x39446C87), 1f to Color(0xA2162E42)),
        Color(0x84A2C3D5), Color(0x56EAFAFF), Color(0x267BA2BD), TideText,
    ),
    /** Filled slate blue: small secondary toggles such as Add details / Hide details. */
    SLATE(
        listOf(0f to Color(0xFF5A7590), 0.5f to Color(0xFF465F78), 1f to Color(0xFF3A5068)),
        Color(0x7FB4CDE0), Color(0x40EAFAFF), Color(0x30101E2C), Color(0xFFEAF3FA),
    ),
    /** Glossy mint: the one primary action, the chosen date, a ticked box. */
    MINT(
        listOf(0f to Color(0xFFD6FFF3), 0.30f to Color(0xFF93F4D9), 0.78f to Color(0xFF61D3AE), 1f to Color(0xFF81EFC9)),
        Color(0xC4D9FFF0), Color(0x88FFFFFF), Color(0x74BCFCE4), FrostMintInk,
    ),
    /** Mint-lit smoky glass: a selected filter or choice that sits among others. */
    MINT_SOFT(
        listOf(0f to Color(0x607DE5C8), 0.58f to Color(0xBD2D685C), 1f to Color(0xFF1C463F)),
        Color(0xB7A8ECDA), Color(0xA0D6FFF5), Color(0x4099EED4), Color(0xFFE2FFF6),
    ),
    /** Done / on time. */
    DONE(
        listOf(0f to Color(0x6482E7B8), 1f to Color(0xB0254B46)),
        Color(0x9CA0EDCD), Color(0x70D6FFF5), Color(0x30254B46), Color(0xFFCEFFEE),
    ),
    /** Needs attention. */
    WARN(
        listOf(0f to Color(0x4FFFC775), 1f to Color(0xA04B3126)),
        Color(0xB0ECB369), Color(0x60FFE7C2), Color(0x304B3126), Color(0xFFFFDAA3),
    ),
    /** A broken rule or a destructive action: readable rose, never a solid alarm block. */
    BAD(
        listOf(0f to Color(0x45FF968A), 1f to Color(0xA04A2227)),
        Color(0x8AF3A0A4), Color(0x50FFD7D2), Color(0x304A2227), Color(0xFFFFD1CC),
    ),
    /** Unverified and other neutral states: slate, deliberately not red and not mint. */
    NEUTRAL(
        listOf(0f to Color(0x30B7C2D8), 1f to Color(0xA02A3445)),
        Color(0x70B7C2D8), Color(0x40E9EEF7), Color(0x202A3445), TideUnverified,
    ),
    /** Shallow smoked glass behind running numbers (timers, gauges) and input fields. */
    SMOKE(
        listOf(0f to Color(0x664E7089), 1f to Color(0xD40E2031)),
        Color(0x9194BACB), Color(0x3DA8D1E2), Color(0x00000000), TideText,
    ),
}

/**
 * A frosted face behind the element: gradient body, iced rim brightest along the top, a shaded inner
 * bottom and a cool hairline. Draws behind the content only; layout and touch are unchanged.
 */
fun Modifier.frostFace(shape: Shape = RoundedCornerShape(14.dp), tone: FrostTone = FrostTone.ICE): Modifier =
    drawWithCache {
        val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
        val fill = Brush.linearGradient(
            *tone.fill.toTypedArray(),
            start = Offset(size.width * 0.37f, 0f),
            end = Offset(size.width * 0.63f, size.height),
        )
        val h = size.height.coerceAtLeast(1f)
        val hi = Brush.verticalGradient(0f to tone.hi, (10.dp.toPx() / h).coerceIn(0.05f, 0.6f) to Color.Transparent, startY = 0f, endY = h)
        val lo = Brush.verticalGradient((1f - 8.dp.toPx() / h).coerceIn(0.4f, 0.95f) to Color.Transparent, 1f to tone.lo, startY = 0f, endY = h)
        val edge = Brush.verticalGradient(listOf(tone.edge, tone.edge.copy(alpha = tone.edge.alpha * 0.6f)))
        val sw = 1.dp.toPx()
        onDrawBehind {
            drawPath(path, fill)
            clipPath(path) {
                drawPath(path, hi, style = Stroke(sw * 2.6f))
                drawPath(path, lo, style = Stroke(sw * 4f))
            }
            drawPath(path, edge, style = Stroke(sw))
        }
    }

// ============================== nav glyphs (inside the pill) ==============================

/** Solid frosted glyphs on a 24-unit grid: an ivory-blue face over a darker shelf 1.25 units below. */
private object NavShapes {
    private fun rr(l: Float, t: Float, r: Float, b: Float, rad: Float) =
        android.graphics.Path().apply { addRoundRect(l, t, r, b, rad, rad, android.graphics.Path.Direction.CW) }

    private fun union(vararg p: android.graphics.Path): Path {
        val out = android.graphics.Path(p[0])
        for (i in 1 until p.size) out.op(p[i], android.graphics.Path.Op.UNION)
        return out.asComposePath()
    }

    private fun rotated(p: android.graphics.Path, deg: Float, px: Float, py: Float) =
        android.graphics.Path(p).apply { transform(android.graphics.Matrix().apply { setRotate(deg, px, py) }) }

    /** Sunrise: half sun on a horizon bar, three short rays. */
    val sunrise: Path by lazy {
        val sun = android.graphics.Path().apply {
            moveTo(5f, 16.4f)
            arcTo(5f, 9f, 19f, 23f, 180f, 180f, false)
            lineTo(19f, 16.4f); close()
        }
        val ray = rr(11f, 2.6f, 13f, 7f, 1f)
        union(
            sun, rr(2.1f, 17.4f, 21.9f, 19.9f, 1.25f), ray,
            rotated(rr(4.75f, 5.1f, 6.7f, 9.2f, 0.98f), -47f, 5.7f, 7.15f),
            rotated(rr(17.3f, 5.1f, 19.25f, 9.2f, 0.98f), 47f, 18.3f, 7.15f),
        )
    }

    /** App grid: four rounded tiles. */
    val tiles: Path by lazy {
        union(
            rr(3f, 2.9f, 11.25f, 11.1f, 2.1f), rr(12.75f, 2.9f, 21f, 11.1f, 2.1f),
            rr(3f, 12.6f, 11.25f, 20.8f, 2.1f), rr(12.75f, 12.6f, 21f, 20.8f, 2.1f),
        )
    }

    /** Sliders: two bars, two round knobs. */
    val sliders: Path by lazy {
        val k1 = android.graphics.Path().apply { addCircle(15.6f, 7.15f, 3.15f, android.graphics.Path.Direction.CW) }
        val k2 = android.graphics.Path().apply { addCircle(8.1f, 16.15f, 3.15f, android.graphics.Path.Direction.CW) }
        union(rr(2f, 5.7f, 22f, 8.6f, 1.45f), rr(2f, 14.7f, 22f, 17.6f, 1.45f), k1, k2)
    }

    /** Log clock (stroked): a face that loops clockwise into an arrow at the top right, and two hands. */
    val history: Path by lazy {
        PathParser().parsePathString("M19.5 15.3A8 8 0 1 1 18.1 7.5M14.9 7.2 18.1 7.5 18.4 4.3M12 8.2v4.4l3 2.4").toPath()
    }

    val plus: Path by lazy { PathParser().parsePathString("M6.6 12h10.8M12 6.6v10.8").toPath() }
}

/** The frosted glyph for a pill slot. Same 22 dp slot as before, so the pill's layout does not change. */
@Composable
fun FrostNavGlyph(icon: NavIcon, selected: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier.size(22.dp)) {
        val k = size.minDimension / 24f
        val alpha = if (selected || icon == NavIcon.NEW_TASK) 1f else 0.86f
        val face = Brush.verticalGradient(0f to FaceIvory, 0.47f to FaceMist, 1f to FaceSteel, startY = 0f, endY = 23f * k)
        val depth = Brush.verticalGradient(listOf(DepthTop, DepthLow), startY = 0f, endY = 24f * k)
        scale(k, pivot = Offset.Zero) {
            when (icon) {
                NavIcon.TODAY, NavIcon.APPS, NavIcon.SETTINGS -> {
                    val p = when (icon) { NavIcon.TODAY -> NavShapes.sunrise; NavIcon.APPS -> NavShapes.tiles; else -> NavShapes.sliders }
                    translate(0f, 1.25f) { drawPath(p, depth, alpha = alpha) }
                    drawPath(p, face, alpha = alpha)
                    drawPath(p, Color(0xFFE8F5FF), alpha = alpha * 0.9f, style = Stroke(0.34f))
                }
                NavIcon.LOG -> {
                    val p = NavShapes.history
                    translate(0f, 1.25f) { drawPath(p, depth, alpha = alpha, style = Stroke(2.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
                    drawPath(p, face, alpha = alpha, style = Stroke(2.35f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                NavIcon.NEW_TASK -> {
                    // A frosted disc a little larger than the slot (drawn only, the slot stays 22 dp) with a mint plus.
                    val c = Offset(12f, 12f)
                    val r = 13.4f
                    drawCircle(Brush.linearGradient(listOf(Color(0xC9526E7D), Color(0xDB253B4E)), start = Offset(2f, 0f), end = Offset(22f, 24f)), r, c)
                    drawCircle(Brush.radialGradient(listOf(Color(0x72D9F4FF), Color.Transparent), center = Offset(8f, 2f), radius = 14f), r, c)
                    drawCircle(Color(0xA2A2D2E4), r, c, style = Stroke(0.75f))
                    drawArc(Color(0x60E1F6FF), 200f, 140f, false, Offset(c.x - r + 0.6f, c.y - r + 0.6f), Size(2 * r - 1.2f, 2 * r - 1.2f), style = Stroke(0.7f))
                    val p = NavShapes.plus
                    translate(0f, 1.25f) { drawPath(p, MintShelf, style = Stroke(3.1f, cap = StrokeCap.Round)) }
                    drawPath(p, Brush.linearGradient(listOf(MintHi, MintLo), start = Offset(10f, 6f), end = Offset(14f, 18f)), style = Stroke(2.9f, cap = StrokeCap.Round))
                }
            }
        }
    }
}

// ============================== line glyphs ==============================

/** Small line icons for rows, the timeline, the Log and Setup (24-unit grid). */
enum class Glyph(internal val d: String) {
    SUN("M3 17h18M7 17a5 5 0 0 1 10 0M12 4v4M5 8l2 2M19 8l-2 2"),
    MOON("M19.5 15A8 8 0 0 1 9 4.5a8 8 0 1 0 10.5 10.5z"),
    CLOCK("M12 4a8 8 0 1 0 0.01 0M12 8v4.2l3 1.9"),
    HISTORY("M5.2 8.1A8 8 0 1 1 4.1 15.1M4.9 4v4.3h4.4M12 7.7v4.7l3.1 2.1"),
    BOOK("M12 6.5v13M3.5 5.5c3.8-.8 5.8.1 8.5 1.9 2.7-1.8 4.7-2.7 8.5-1.9v12.5c-3.8-.8-5.8.1-8.5 1.9-2.7-1.8-4.7-2.7-8.5-1.9z"),
    BARBELL("M3 9.5v5M6 7.5v9M18 7.5v9M21 9.5v5M6 12h12"),
    LEAVE("M13 4.5H6v15h7M10 12h10.5M17 8.5l3.5 3.5-3.5 3.5"),
    SHOE("M3 16.5c0-3 .5-6.5 1.5-9h3.2c.4 1.6 1.6 2.4 3.1 2.4l1.9 2.3 6.3 1.4c1.4.3 2 1.2 2 2.9v1.5H3zM3 19.5h18"),
    ROPE("M6 4v6M18 4v6M6 10c0 6 2.5 9.5 6 9.5s6-3.5 6-9.5"),
    LOCK("M6 11h12v9H6zM8.2 11V8.2a3.8 3.8 0 0 1 7.6 0V11"),
    UNLOCK("M6 11h12v9H6zM8.2 11V8.2a3.8 3.8 0 0 1 7.3-1.5"),
    SHIELD("M12 3.2 5 6v5.4c0 4.3 2.4 7 7 9.2 4.6-2.2 7-4.9 7-9.2V6zM12 8v4.8M12 15.8v.1"),
    SHIELD_OK("M12 3.2 5 6v5.4c0 4.3 2.4 7 7 9.2 4.6-2.2 7-4.9 7-9.2V6zM9 12l2.1 2.1 4-4.1"),
    CHECK("M5.5 12.2l4.3 4.3 8.7-8.8"),
    CROSS("M7.5 7.5l9 9M16.5 7.5l-9 9"),
    BELL("M6 17h12l-1.5-2.6V10a4.5 4.5 0 0 0-9 0v4.4zM10 20h4"),
    HOURGLASS("M6.5 4h11M6.5 20h11M7.5 4.5c0 3.8 2.3 5.3 4.5 7.5-2.2 2.2-4.5 3.7-4.5 7.5M16.5 4.5c0 3.8-2.3 5.3-4.5 7.5 2.2 2.2 4.5 3.7 4.5 7.5"),
    CHART("M5 19v-5M12 19V9M19 19V5"),
    CALENDAR("M4 6h16v14H4zM8 4v4M16 4v4M4 10.5h16"),
    CLOUD("M7 18.5a4 4 0 0 1-.4-8A6 6 0 0 1 17.9 9.2 4.2 4.2 0 0 1 17.5 18.5zM12 16.5v-5M9.6 13.8 12 11.4l2.4 2.4"),
    QUESTION("M9.2 9.2a2.9 2.9 0 1 1 4.2 2.6c-.9.6-1.4 1.2-1.4 2.4M12 17.2v.1"),
    LINK("M9.5 14.5l5-5M10.4 6.6 11.9 5a3.8 3.8 0 0 1 5.4 5.4l-1.6 1.6M13.6 17.4 12.1 19a3.8 3.8 0 0 1-5.4-5.4l1.6-1.6"),
    PHONE("M6.3 4h2.9l1.5 3.9-1.9 1.4a10.6 10.6 0 0 0 5.9 5.9l1.4-1.9 3.9 1.5v2.9a2 2 0 0 1-2.2 2A15.5 15.5 0 0 1 4.3 6.2 2 2 0 0 1 6.3 4z"),
    STAR("M12 4.2l2.3 4.9 5.3.7-3.9 3.7 1 5.3-4.7-2.6-4.7 2.6 1-5.3-3.9-3.7 5.3-.7z"),
    SCHOOL("M3 9.5 12 5.5l9 4-9 4zM7 11.5v3.7c3 1.9 7 1.9 10 0v-3.7"),
    PIN("M12 20.5s-6-5.4-6-10a6 6 0 0 1 12 0c0 4.6-6 10-6 10zM12 8.6a1.9 1.9 0 1 0 .01 0"),
    SCALE("M12 4.5v15M6 19.5h12M5 8h14M7 8.5 4.5 13.5h5zM17 8.5 14.5 13.5h5z"),
    SEARCH("M15.6 15.6 20.5 20.5M17 10.8a6.2 6.2 0 1 1-12.4 0 6.2 6.2 0 0 1 12.4 0z"),
    BATTERY("M4 7.5h14.5v9H4zM20.5 10.5v3M11.5 9.3 9.8 12.4h2.8l-1.7 3"),
    PERSON("M12 11.5a3.6 3.6 0 1 0 0-7.2 3.6 3.6 0 0 0 0 7.2zM5 20c.8-3.8 3.6-5.6 7-5.6s6.2 1.8 7 5.6"),
    THERMO("M10 14.5V6a2 2 0 0 1 4 0v8.5a3.6 3.6 0 1 1-4 0zM12 9.5v7"),
    STOP("M7.5 7.5h9v9h-9z"),
    BOLT("M13 3.5 6.5 13h5l-1 7.5L17.5 11h-5z"),
    ;

    internal val path: Path by lazy { PathParser().parsePathString(d).toPath() }
}

/** Draws [g] (24-unit grid) into the current [size], over a shelf 1.25 units below. */
private fun DrawScope.drawGlyph(g: Glyph, ink: Color, shelf: Color = GlyphShelf, width: Float = 1.9f) {
    val k = size.minDimension / 24f
    scale(k, pivot = Offset.Zero) {
        translate(0f, 1.25f) { drawPath(g.path, shelf, style = Stroke(width + 0.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
        drawPath(g.path, ink, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** A line glyph alone (no badge), e.g. inside a button or a search field. Decorative. */
@Composable
fun FrostIcon(g: Glyph, modifier: Modifier = Modifier, size: Dp = 20.dp, ink: Color = FrostInk) {
    Canvas(modifier.size(size).clearAndSetSemantics {}) { drawGlyph(g, ink) }
}

/** A glyph on a small frosted tile: rows, the routine timeline, Log entries, setup steps. Decorative. */
@Composable
fun FrostGlyph(g: Glyph, modifier: Modifier = Modifier, tone: FrostTone = FrostTone.ICE, size: Dp = 28.dp) {
    Box(
        modifier
            .size(size)
            .frostFace(RoundedCornerShape(size * 0.3f), tone)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.63f)) { drawGlyph(g, if (tone == FrostTone.ICE) FrostInk else tone.ink) }
    }
}

// ============================== arrows ==============================

enum class FrostArrowDir(internal val d: String) {
    BACK("M10.5 4.6 5.2 10l5.3 5.4M5.2 10h10.3"),
    LEFT("M12.6 4.3 7 10l5.6 5.7"),
    RIGHT("M7.4 4.3 13 10l-5.6 5.7"),
    DOWN("M4.3 7.4 10 13l5.7-5.6"),
    UP("M4.3 12.6 10 7l5.7 5.6"),
    ;

    internal val path: Path by lazy { PathParser().parsePathString(d).toPath() }
}

/** Iced arrow: a pale face over a slate shelf. Decorative; the button around it carries the label. */
@Composable
fun FrostArrow(dir: FrostArrowDir, modifier: Modifier = Modifier, size: Dp = 20.dp, ink: Color = ArrowFace) {
    Canvas(modifier.size(size).clearAndSetSemantics {}) {
        val k = this.size.minDimension / 20f
        scale(k, pivot = Offset.Zero) {
            translate(0f, 0.8f) { drawPath(dir.path, ArrowShelf, style = Stroke(2.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
            drawPath(dir.path, ink, style = Stroke(2.15f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

// ============================== progress ==============================

/** Frosted ring: a smoky track with an iced glint, and a mint arc for [fraction] done. Decorative. */
@Composable
fun FrostRing(fraction: Float, modifier: Modifier = Modifier, size: Dp = 54.dp, content: @Composable BoxScope.() -> Unit = {}) {
    val p = fraction.coerceIn(0f, 1f)
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size).clearAndSetSemantics {}) {
            val u = this.size.minDimension / 54f
            val r = 22f * u
            val tl = Offset(center.x - r, center.y - r)
            val sz = Size(2 * r, 2 * r)
            val w = 4f * u
            translate(0f, 1.4f * u) { drawCircle(Color(0xFF081622), r, center, style = Stroke(w)) }
            drawCircle(Color(0xFF557692), r, center, style = Stroke(w))
            drawArc(Color(0xFFA4C9DE).copy(alpha = 0.58f), -145f, 172f, false, tl, sz, style = Stroke(1f * u, cap = StrokeCap.Round))
            if (p > 0f) {
                val sweep = 360f * p
                translate(0f, 1.6f * u) { drawArc(Color(0xFF268263), -90f, sweep, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round)) }
                drawArc(TideMint, -90f, sweep, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
                drawArc(Color(0xFFD9FFF2).copy(alpha = 0.78f), -90f, sweep, false, tl, sz, style = Stroke(0.7f * u, cap = StrokeCap.Round))
            }
        }
        content()
    }
}

/** Frosted bar: a smoky inset track and a glossy mint fill for [fraction]. Decorative. */
@Composable
fun FrostBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 6.dp) {
    val p = fraction.coerceIn(0f, 1f)
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics {}) {
        val h = size.height
        val r = androidx.compose.ui.geometry.CornerRadius(h / 2f)
        drawRoundRect(Brush.verticalGradient(listOf(Color(0xFF335270), Color(0xFF7593AD))), cornerRadius = r)
        drawRoundRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.44f), 0.45f to Color.Transparent), cornerRadius = r)
        if (p > 0f) {
            val w = (size.width * p).coerceAtLeast(h)
            drawRoundRect(
                Brush.verticalGradient(0f to Color(0xFFC7FFF0), 0.65f to Color(0xFF6BDBB8), 1f to Color(0xFF93F4D1)),
                size = Size(w, h), cornerRadius = r,
            )
            drawRoundRect(Color(0xFFE9FFF4).copy(alpha = 0.7f), topLeft = Offset(h * 0.3f, 0f), size = Size((w - h * 0.6f).coerceAtLeast(0f), h * 0.22f), cornerRadius = r)
        }
    }
}

// ============================== toggles ==============================

/** Frosted check box (visual only: put it inside a toggleable row that carries the semantics). */
@Composable
fun FrostCheck(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, size: Dp = 22.dp) {
    Box(
        modifier
            .size(size)
            .frostFace(RoundedCornerShape(size * 0.24f), if (checked) FrostTone.MINT else FrostTone.ICE)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Canvas(Modifier.size(size * 0.78f)) { drawGlyph(Glyph.CHECK, Color(0xFF0A2920), shelf = Color(0x55FFFFFF), width = 2.6f) }
        else if (!enabled) Canvas(Modifier.size(size)) { drawRect(Color.Black.copy(alpha = 0.25f)) }
    }
}

/** Frosted switch (visual only: put it inside a toggleable row with Role.Switch). */
@Composable
fun FrostSwitch(checked: Boolean, modifier: Modifier = Modifier) {
    val reduce = rememberReducedMotion()
    val t by animateFloatAsState(if (checked) 1f else 0f, if (reduce) snap() else tween(160), label = "switch")
    Canvas(modifier.size(width = 50.dp, height = 30.dp).clearAndSetSemantics {}) {
        val h = size.height
        val r = androidx.compose.ui.geometry.CornerRadius(h / 2f)
        val off = Brush.linearGradient(listOf(Color(0x4D7099B3), Color(0xFF152E45)), start = Offset.Zero, end = Offset(size.width * 0.4f, h))
        val on = Brush.linearGradient(listOf(Color(0xA68FE8C9), Color(0xFF204E47)), start = Offset.Zero, end = Offset(size.width * 0.4f, h))
        drawRoundRect(off, cornerRadius = r, alpha = 1f - t)
        drawRoundRect(on, cornerRadius = r, alpha = t)
        drawRoundRect(Brush.verticalGradient(0f to Color(0x6DD3EDFF), 0.3f to Color.Transparent), cornerRadius = r)
        drawRoundRect(Brush.verticalGradient(0.7f to Color.Transparent, 1f to Color(0x90070D19)), cornerRadius = r)
        drawRoundRect(if (checked) Color(0xB7A8ECDA) else Color(0x8C9DBEDB), cornerRadius = r, style = Stroke(1.dp.toPx()))
        val kr = h / 2f - 3.dp.toPx()
        val cx = h / 2f + (size.width - h) * t
        val c = Offset(cx, h / 2f)
        translate(0f, 1.5.dp.toPx()) { drawCircle(Color.Black.copy(alpha = 0.35f), kr, c) }
        val knobOff = Brush.radialGradient(0f to Color(0xFFFFFEFA), 0.53f to Color(0xFFC6DCEC), 1f to Color(0xFF759DB9), center = Offset(cx - kr * 0.34f, h / 2f - kr * 0.6f), radius = kr * 1.5f)
        val knobOn = Brush.radialGradient(0f to Color(0xFFE4FFF6), 0.55f to Color(0xFF8EEFD2), 1f to Color(0xFF49AE96), center = Offset(cx - kr * 0.34f, h / 2f - kr * 0.6f), radius = kr * 1.5f)
        drawCircle(knobOff, kr, c, alpha = 1f - t)
        drawCircle(knobOn, kr, c, alpha = t)
        drawCircle(if (checked) Color(0xFFD0FFF1) else Color(0xFFD4EEFF), kr, c, style = Stroke(1.dp.toPx()))
    }
}

/** Frosted radio mark (visual only: the row carries Role.RadioButton). */
@Composable
fun FrostRadio(selected: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.size(22.dp).frostFace(CircleShape, FrostTone.ICE).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        if (selected) Box(Modifier.size(12.dp).frostFace(CircleShape, FrostTone.MINT))
    }
}

/** Setup step indicator: a mint tick when done, a quiet iced ring when not, slate when skipped. */
@Composable
fun FrostStepMark(done: Boolean, skipped: Boolean = false, modifier: Modifier = Modifier) {
    when {
        skipped -> FrostGlyph(Glyph.CROSS, modifier, FrostTone.NEUTRAL, 34.dp)
        done -> FrostGlyph(Glyph.CHECK, modifier, FrostTone.DONE, 34.dp)
        else -> Box(modifier.size(34.dp).frostFace(RoundedCornerShape(10.dp), FrostTone.ICE).clearAndSetSemantics {})
    }
}

// ============================== buttons and fields ==============================

/** An iced square-ish button around a [FrostArrow] (month arrows, steppers). 48 dp target. */
@Composable
fun FrostArrowButton(dir: FrostArrowDir, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .size(48.dp)
            .padding(4.dp)
            .frostFace(RoundedCornerShape(12.dp), FrostTone.ICE)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { FrostArrow(dir, size = 20.dp) }
}

/** Search field on smoked glass with a frosted glass lens, and Clear once there is text. */
@Composable
fun FrostSearchField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .frostFace(shape, FrostTone.SMOKE)
            .padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FrostGlyph(Glyph.SEARCH, size = 28.dp)
        Box(Modifier.weight(1f).padding(vertical = 14.dp)) {
            val style: TextStyle = MaterialTheme.typography.bodyLarge.copy(color = TideText)
            if (value.isEmpty()) Text(placeholder, style = style, color = TideDim, modifier = Modifier.clearAndSetSemantics {})
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(TideMint),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
            )
        }
        if (value.isNotEmpty()) {
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    .clickable(onClickLabel = "Clear search", role = Role.Button) { onValueChange("") }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) { Text("Clear", style = MaterialTheme.typography.labelLarge, color = TideAccent, fontWeight = FontWeight.SemiBold) }
        }
    }
}

/** A frosted badge with an optional glyph: app lock rules and other short states. */
@Composable
fun FrostBadge(text: String, tone: FrostTone, modifier: Modifier = Modifier, glyph: Glyph? = null, trailing: String? = null) {
    Row(
        modifier
            .frostFace(CircleShape, tone)
            .padding(start = if (glyph != null) 8.dp else 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (glyph != null) FrostIcon(glyph, size = 16.dp, ink = tone.ink)
        Text(text, style = MaterialTheme.typography.labelLarge, color = tone.ink, fontWeight = FontWeight.Medium)
        if (trailing != null) Text(trailing, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge, color = tone.ink)
    }
}

/** Clear glass for outlined actions. Only the face is painted; text, press feedback and hit
 * targets are supplied by the control. Do not sample the page's layer from inside its recording. */
internal fun Modifier.liquidActionFace(shape: Shape = CircleShape): Modifier = drawWithCache {
    val outline = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
    val surface = Brush.verticalGradient(
        0f to Color(0x80537493),
        0.34f to Color(0x552C4D6B),
        0.67f to Color(0x6A113047),
        1f to Color(0xAB19344D),
    )
    val rim = Brush.linearGradient(
        0f to Color(0xB8E2F5FF),
        0.32f to Color(0x556EA7C6),
        0.68f to Color(0x338FBEDB),
        1f to Color(0x88ADD4EC),
        start = Offset.Zero,
        end = Offset(size.width * 0.75f, size.height),
    )
    val bevel = Brush.verticalGradient(
        0f to Color(0x3595D9FF),
        0.15f to Color.Transparent,
        0.78f to Color.Transparent,
        1f to Color(0x257DC0ED),
    )
    val edge = 1.dp.toPx()
    onDrawBehind {
        drawPath(outline, surface)
        clipPath(outline) { drawPath(outline, bevel, style = Stroke(edge * 6f)) }
        drawPath(outline, rim, style = Stroke(edge * 1.5f))
    }
}
