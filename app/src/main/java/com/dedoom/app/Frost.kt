package com.dedoom.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.launch
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Liquid glass controls ==============================
// One small set of native controls in the liquid glass material (Look.kt): translucent faces with a
// reflective rim, thin line icons in the text colour, and green for what is on, done or chosen.
// Everything is drawn with paths and gradients, crisp at any density; no bitmaps. Words always carry
// the meaning, colour supports it. The glass tab pill (PillDock.kt) uses the lens finish
// (LiquidLens.kt) and its own frosted glyphs (FrostNavGlyph below, same shapes in both looks).

// ---- the pill's glyph palette on smoked glass
private val FaceIvory = Color(0xFFFFFDF6)
private val FaceMist = Color(0xFFE0EDF5)
private val FaceSteel = Color(0xFF9CB9CF)
private val DepthTop = Color(0xFFA4BDD6)
private val DepthLow = Color(0xFF476783)
private val MintHi = Color(0xFFC0FFE9)
private val MintLo = Color(0xFF63E4B0)
private val MintShelf = Color(0xFF367D69)

/** Default icon colour (the text colour). */
val FrostInk: Color get() = Pal.text
/** Ink on a solid green face. */
val FrostMintInk: Color get() = Pal.onGreen

/** The tones a glass face can take. */
enum class FrostTone {
    /** Clear glass: buttons, tiles, unselected chips, icon badges. */
    ICE,
    /** Glass with a little more body: small secondary toggles such as Add details / Hide details. */
    SLATE,
    /** Solid green: a ticked box, the chosen date, the chosen option. */
    MINT,
    /** Glass with a soft green light: primary buttons, a selected filter among others. */
    MINT_SOFT,
    /** Done / on time. */
    DONE,
    /** Needs attention. */
    WARN,
    /** A broken rule or a destructive action: readable rose, never a solid alarm block. */
    BAD,
    /** Unverified and other neutral states. */
    NEUTRAL,
    /** Input fields and running numbers: brighter, flatter glass. */
    SMOKE,
    ;

    /** Text and glyph colour on this face. */
    val ink: Color
        get() = when (this) {
            ICE, SLATE, SMOKE -> Pal.text
            MINT -> Pal.onGreen
            MINT_SOFT, DONE -> Pal.greenInk
            WARN -> Pal.attention
            BAD -> Pal.bad
            NEUTRAL -> Pal.dim
        }

    /** A colour washed over the glass, or null for clear glass. */
    internal val tint: Color?
        get() = when (this) {
            ICE, SMOKE -> null
            SLATE -> Pal.text.copy(alpha = 0.07f)
            MINT -> null
            MINT_SOFT -> Pal.green.copy(alpha = 0.16f)
            DONE -> Pal.green.copy(alpha = 0.14f)
            WARN -> Pal.attention.copy(alpha = 0.12f)
            BAD -> Pal.bad.copy(alpha = 0.11f)
            NEUTRAL -> Pal.dim.copy(alpha = 0.08f)
        }
}

/**
 * A glass face behind the element: translucent body (solid green for [FrostTone.MINT]), an optional
 * tint, a reflective rim brightest along the top and a small shadow lip. Draws behind the content
 * only; layout and touch are unchanged.
 */
fun Modifier.frostFace(shape: Shape = RoundedCornerShape(14.dp), tone: FrostTone = FrostTone.ICE): Modifier {
    val dark = Look.dark.value
    val (top, bottom) = when (tone) {
        FrostTone.MINT -> lerp(Pal.green, Color.White, 0.16f) to Pal.green
        FrostTone.SMOKE -> if (dark) Color.White.copy(alpha = 0.08f) to Color.White.copy(alpha = 0.05f)
            else Color.White.copy(alpha = 0.60f) to Color.White.copy(alpha = 0.42f)
        else -> if (dark) Color.White.copy(alpha = 0.12f) to Color.White.copy(alpha = 0.06f)
            else Color.White.copy(alpha = 0.66f) to Color.White.copy(alpha = 0.38f)
    }
    val tint = tone.tint
    val rimTop = if (tone == FrostTone.MINT) Color.White.copy(alpha = if (dark) 0.35f else 0.6f) else Pal.rimTop
    val rimBottom = if (tone == FrostTone.MINT) Color.White.copy(alpha = 0.08f) else Pal.rimBottom
    val shade = Pal.rimShade
    val lip = tone != FrostTone.SMOKE
    val shadow = Pal.shadow
    return drawWithCache {
        val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
        val fill = Brush.verticalGradient(listOf(top, bottom))
        val rim = Brush.verticalGradient(listOf(rimTop, rimBottom))
        val sw = 1.dp.toPx()
        val drop = 1.5.dp.toPx()
        onDrawBehind {
            if (lip) clipPath(path, ClipOp.Difference) {
                translate(0f, drop) { drawPath(path, shadow.copy(alpha = (shadow.alpha * 1.6f).coerceAtMost(1f))) }
            }
            drawPath(path, fill)
            if (tint != null) drawPath(path, tint)
            drawPath(path, shade, style = Stroke(sw * 1.4f))
            drawPath(path, rim, style = Stroke(sw))
        }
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

/**
 * The frosted glyph for a pill slot. Same 22 dp slot and shapes as before, so the pill's layout does
 * not change. On the smoked (dark) glass: an ivory face over a steel shelf. On the light glass (0.3.1):
 * a dark warm face over a white shelf, so the icons stay sharp on the light pill.
 */
@Composable
fun FrostNavGlyph(icon: NavIcon, selected: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier.size(22.dp)) {
        val dark = Look.dark.value
        val k = size.minDimension / 24f
        val alpha = if (selected || icon == NavIcon.NEW_TASK) 1f else 0.86f
        val face = if (dark) Brush.verticalGradient(0f to FaceIvory, 0.47f to FaceMist, 1f to FaceSteel, startY = 0f, endY = 23f * k)
            else Brush.verticalGradient(0f to Color(0xFF3E362E), 0.5f to Color(0xFF2C2620), 1f to Color(0xFF1C1814), startY = 0f, endY = 23f * k)
        val depth = if (dark) Brush.verticalGradient(listOf(DepthTop, DepthLow), startY = 0f, endY = 24f * k)
            else Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.95f), Color.White.copy(alpha = 0.70f)), startY = 0f, endY = 24f * k)
        val edge = if (dark) Color(0xFFE8F5FF) else Color(0xFF55493E)
        scale(k, pivot = Offset.Zero) {
            when (icon) {
                NavIcon.TODAY, NavIcon.APPS, NavIcon.SETTINGS -> {
                    val p = when (icon) { NavIcon.TODAY -> NavShapes.sunrise; NavIcon.APPS -> NavShapes.tiles; else -> NavShapes.sliders }
                    translate(0f, 1.25f) { drawPath(p, depth, alpha = alpha) }
                    drawPath(p, face, alpha = alpha)
                    drawPath(p, edge, alpha = alpha * 0.9f, style = Stroke(0.34f))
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

/** Thin line icons for rows, the timeline, Activity, Setup and the header (24-unit grid). */
enum class Glyph(internal val d: String) {
    SUN("M3 17h18M7 17a5 5 0 0 1 10 0M12 4v4M5 8l2 2M19 8l-2 2"),
    SUN_FULL("M12 8a4 4 0 1 0 .01 0M12 2.8v2M12 19.2v2M2.8 12h2M19.2 12h2M5.5 5.5l1.4 1.4M17.1 17.1l1.4 1.4M5.5 18.5l1.4-1.4M17.1 6.9l1.4-1.4"),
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
    SHIELD_PLAIN("M12 3.2 5 6v5.4c0 4.3 2.4 7 7 9.2 4.6-2.2 7-4.9 7-9.2V6z"),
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
    PEOPLE("M9 11.2a3.3 3.3 0 1 0 0-6.6 3.3 3.3 0 0 0 0 6.6zM2.8 19.6c.7-3.4 3.1-5.1 6.2-5.1s5.5 1.7 6.2 5.1M15.6 4.9a3.2 3.2 0 0 1 0 6.1M17.4 14.7c2 .6 3.3 2.1 3.8 4.9"),
    KEY("M15 4.6a4.4 4.4 0 1 0 .01 0M11.9 12.1 4 20M5.6 18.4l2.2 2.2M8.3 15.7l2 2"),
    SYNC("M19 9A7.4 7.4 0 0 0 5.6 7.2M5 15a7.4 7.4 0 0 0 13.4 1.8M5.2 3.6l.4 3.6 3.6-.4M18.8 20.4l-.4-3.6-3.6.4"),
    WIFI("M2.5 9a14 14 0 0 1 19 0M5.8 12.4a9.3 9.3 0 0 1 12.4 0M9.1 15.8a4.6 4.6 0 0 1 5.8 0M12 19.2h.01"),
    EYE("M2.5 12s3.5-6.3 9.5-6.3 9.5 6.3 9.5 6.3-3.5 6.3-9.5 6.3S2.5 12 2.5 12zM12 9.3a2.7 2.7 0 1 0 .01 0"),
    GAMEPAD("M7 8.5h10a4 4 0 0 1 4 4v1a3 3 0 0 1-5.4 1.8L14.5 14h-5l-1.1 1.3A3 3 0 0 1 3 13.5v-1a4 4 0 0 1 4-4zM7.5 11v3M6 12.5h3M15.5 11.6v.1M17.2 13.2v.1"),
    PLUS("M12 5.5v13M5.5 12h13"),
    THERMO("M10 14.5V6a2 2 0 0 1 4 0v8.5a3.6 3.6 0 1 1-4 0zM12 9.5v7"),
    STOP("M7.5 7.5h9v9h-9z"),
    BOLT("M13 3.5 6.5 13h5l-1 7.5L17.5 11h-5z"),
    BED("M3 18.5V6.5M3 14h18v4.5M21 14v-2.5a3 3 0 0 0-3-3h-7.5V14M6.8 11.3a1.6 1.6 0 1 0 .01 0"),
    ALARM("M12 6.5a6.8 6.8 0 1 0 .01 0M12 9.5v3.8l2.4 1.5M4.2 6.2l3-2.6M19.8 6.2l-3-2.6M7.2 19.8 6 21.2M16.8 19.8l1.2 1.4"),
    GRID("M4.5 4.5h6v6h-6zM13.5 4.5h6v6h-6zM4.5 13.5h6v6h-6zM13.5 13.5h6v6h-6z"),
    ;

    internal val path: Path by lazy { PathParser().parsePathString(d).toPath() }
}

/** Draws [g] (24-unit grid) into the current [size] as a thin line. */
private fun DrawScope.drawGlyph(g: Glyph, ink: Color, width: Float = 1.6f) {
    val k = size.minDimension / 24f
    scale(k, pivot = Offset.Zero) {
        drawPath(g.path, ink, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** [drawGlyph] for other files (the lens badges). */
internal fun DrawScope.drawLineGlyph(g: Glyph, ink: Color, width: Float = 1.6f) = drawGlyph(g, ink, width)

/** A line glyph alone (no badge), e.g. inside a button or a search field. Decorative. */
@Composable
fun FrostIcon(g: Glyph, modifier: Modifier = Modifier, size: Dp = 20.dp, ink: Color = FrostInk) {
    Canvas(modifier.size(size).clearAndSetSemantics {}) { drawGlyph(g, ink) }
}

/** A glyph on a small glass tile (or disc, with [circle]): rows, timelines, setup steps. Decorative. */
@Composable
fun FrostGlyph(g: Glyph, modifier: Modifier = Modifier, tone: FrostTone = FrostTone.ICE, size: Dp = 28.dp, circle: Boolean = false) {
    Box(
        modifier
            .size(size)
            .frostFace(if (circle) CircleShape else RoundedCornerShape(size * 0.3f), tone)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        val ink = tone.ink
        Canvas(Modifier.size(size * 0.58f)) { drawGlyph(g, ink, 1.8f) }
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

/** A thin chevron or arrow. Decorative; the button around it carries the label. */
@Composable
fun FrostArrow(dir: FrostArrowDir, modifier: Modifier = Modifier, size: Dp = 20.dp, ink: Color = Pal.dim) {
    Canvas(modifier.size(size).clearAndSetSemantics {}) {
        val k = this.size.minDimension / 20f
        scale(k, pivot = Offset.Zero) {
            drawPath(dir.path, ink, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

// ============================== progress ==============================

/** A ring: a faint track and a green arc for [fraction] done. Decorative. */
@Composable
fun FrostRing(fraction: Float, modifier: Modifier = Modifier, size: Dp = 54.dp, content: @Composable BoxScope.() -> Unit = {}) {
    val p = fraction.coerceIn(0f, 1f)
    val track = Pal.hairline
    val arc = Pal.green
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size).clearAndSetSemantics {}) {
            val u = this.size.minDimension / 54f
            val r = 22f * u
            val tl = Offset(center.x - r, center.y - r)
            val sz = Size(2 * r, 2 * r)
            val w = 4f * u
            drawCircle(track, r, center, style = Stroke(w))
            if (p > 0f) drawArc(arc, -90f, 360f * p, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
        }
        content()
    }
}

/** A bar: a faint inset track and a green fill for [fraction]. Decorative. */
@Composable
fun FrostBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 6.dp) {
    val p = fraction.coerceIn(0f, 1f)
    val track = Pal.hairline
    val fill = Pal.green
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics {}) {
        val h = size.height
        val r = androidx.compose.ui.geometry.CornerRadius(h / 2f)
        drawRoundRect(track, cornerRadius = r)
        if (p > 0f) {
            val w = (size.width * p).coerceAtLeast(h)
            drawRoundRect(Brush.verticalGradient(listOf(lerp(fill, Color.White, 0.2f), fill)), size = Size(w, h), cornerRadius = r)
        }
    }
}

// ============================== toggles ==============================

/** Check box (visual only: put it inside a toggleable row that carries the semantics). */
@Composable
fun FrostCheck(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, size: Dp = 22.dp) {
    val ink = Pal.onGreen
    Box(
        modifier
            .size(size)
            // Glass box; ticked, a solid green face under the same rim.
            .glassFace(RoundedCornerShape(size * 0.28f), LocalGlassBed.current, tint = if (checked) Pal.green else null, edge = 0.9f, depth = 0.5f)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Canvas(Modifier.size(size * 0.78f)) { drawGlyph(Glyph.CHECK, ink, width = 2.4f) }
        else if (!enabled) Canvas(Modifier.size(size)) { drawRect(Pal.text.copy(alpha = 0.10f)) }
    }
}

/**
 * Glass switch (visual only: the row carries Role.Switch): a glass track in the lens finish (soft shadow,
 * refracted edge light, reflective rim) that turns green when on, and a cream knob that slides across.
 * [press]: the row's interactions; while it is pressed the knob stretches toward the middle.
 */
@Composable
fun FrostSwitch(checked: Boolean, modifier: Modifier = Modifier, press: InteractionSource? = null) {
    val reduce = rememberReducedMotion()
    // The track changes colour on the same frame as the tap; the thumb slides there and lands with one
    // light settle (a single small overshoot, then rest). A second tap turns it from where it is.
    val track by animateFloatAsState(
        if (checked) 1f else 0f,
        if (reduce) snap() else tween(Motion.SWITCH, easing = Motion.Settle),
        label = "switchTrack",
    )
    val thumb by animateFloatAsState(
        if (checked) 1f else 0f,
        if (reduce) snap() else spring(dampingRatio = 0.62f, stiffness = 900f),
        label = "switchThumb",
    )
    // Held: the knob widens a little toward the middle, as under a finger (drawn only).
    val squeeze = remember { Animatable(0f) }
    if (press != null) LaunchedEffect(press, reduce) {
        val held = ArrayList<PressInteraction.Press>(1)
        // Wanted state kept here, not read from targetValue: a quick tap's Press and Release arrive
        // together and must still end with the knob at rest (0.3.10).
        if (squeeze.value != 0f) squeeze.snapTo(0f)
        var want = 0f
        var job: kotlinx.coroutines.Job? = null
        press.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> held += i
                is PressInteraction.Release -> held -= i.press
                is PressInteraction.Cancel -> held -= i.press
            }
            val to = if (held.isNotEmpty() && !reduce) 1f else 0f
            if (to != want) {
                want = to
                job?.cancel()
                job = launch { squeeze.animateTo(to, spring(dampingRatio = 0.85f, stiffness = 1100f)) }
            }
        }
    }
    // The rule behind this switch just applied: its track brightens briefly (this switch only).
    val flash = rememberStatusFlash(checked)
    // The smoke behind the glass is nudged along with the thumb (only for a change the user just made).
    val bounds = remember { arrayOf(androidx.compose.ui.geometry.Rect.Zero) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(checked) {
        if (first[0]) { first[0] = false; return@LaunchedEffect }
        val b = bounds[0]
        if (b.isEmpty || !BgMotion.recentPress()) return@LaunchedEffect
        val r = b.height / 2f
        val off = Offset(b.left + r, b.center.y)
        val on = Offset(b.right - r, b.center.y)
        BgMotion.toggle(if (checked) off else on, if (checked) on else off, Motion.SWITCH, r)
    }
    val dark = Look.dark.value
    val green = Pal.green
    val offTop = if (dark) Color.White.copy(alpha = 0.12f) else Color(0xFF5B4A3A).copy(alpha = 0.10f)
    val offBottom = if (dark) Color.White.copy(alpha = 0.06f) else Color(0xFF5B4A3A).copy(alpha = 0.16f)
    val sh = shadowFor(LocalGlassBed.current, dark)
    androidx.compose.foundation.layout.Spacer(
        modifier
            .size(width = 54.dp, height = 32.dp)
            .onGloballyPositioned { bounds[0] = it.boundsInRoot() }
            .clearAndSetSemantics {}
            .drawWithCache {
                val h = size.height
                val r = androidx.compose.ui.geometry.CornerRadius(h / 2f)
                val path = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, h, r)) }
                val ap = path.asAndroidPath()
                val shadow = android.graphics.Paint().apply {
                    isAntiAlias = true
                    color = sh.color.toArgb()
                    maskFilter = android.graphics.BlurMaskFilter(sh.blur.toPx() * 0.7f, android.graphics.BlurMaskFilter.Blur.NORMAL)
                }
                val drop = sh.drop.toPx() * 0.7f
                val off = Brush.verticalGradient(listOf(offTop, offBottom))
                val on = Brush.verticalGradient(listOf(lerp(green, Color.White, 0.12f), lerp(green, Color.Black, 0.06f)))
                val gloss = Brush.verticalGradient(0f to Color.White.copy(alpha = if (dark) 0.08f else 0.22f), 0.5f to Color.White.copy(alpha = 0f))
                val kr = h / 2f - 3.dp.toPx()
                val stretch = 6.dp.toPx()
                // The thumb's settle stays within the track (at most 1.5 dp past its resting place).
                val over = 1.5.dp.toPx() / (size.width - h)
                val knobDrop = 1.5.dp.toPx()
                val knobRim = 0.8.dp.toPx()
                val knobShade = Color.Black.copy(alpha = if (dark) 0.35f else 0.16f)
                onDrawBehind {
                    drawIntoCanvas {
                        val nc = it.nativeCanvas
                        nc.save()
                        nc.clipOutPath(ap)
                        nc.translate(0f, drop)
                        nc.drawPath(ap, shadow)
                        nc.restore()
                    }
                    val t = track
                    drawPath(path, off, alpha = 1f - t)
                    drawPath(path, on, alpha = t)
                    val f = flash()
                    if (f > 0f) drawPath(path, Color.White, alpha = f * if (dark) 0.22f else 0.34f)
                    drawPath(path, gloss)
                    drawLensEdges(path, dark, 0.9f)
                    val p = thumb.coerceIn(-over, 1f + over)
                    val cx = h / 2f + (size.width - h) * p
                    val e = squeeze.value * stretch
                    val k = p.coerceIn(0f, 1f)
                    val left = cx - kr - e * k
                    val right = cx + kr + e * (1f - k)
                    val top = h / 2f - kr
                    val kc = androidx.compose.ui.geometry.CornerRadius(kr)
                    val ks = androidx.compose.ui.geometry.Size(right - left, 2 * kr)
                    drawRoundRect(knobShade, Offset(left, top + knobDrop), ks, kc)
                    drawRoundRect(
                        Brush.radialGradient(
                            0f to Color.White, 0.6f to Color(0xFFF7F2EA), 1f to Color(0xFFE3DACD),
                            center = Offset(cx - kr * 0.3f, h / 2f - kr * 0.5f), radius = kr * 1.5f,
                        ),
                        Offset(left, top), ks, kc,
                    )
                    drawRoundRect(Color.White.copy(alpha = 0.9f), Offset(left, top), ks, kc, style = Stroke(knobRim))
                }
            },
    )
}

/** Radio mark (visual only: the row carries Role.RadioButton). */
@Composable
fun FrostRadio(selected: Boolean, modifier: Modifier = Modifier) {
    val bed = LocalGlassBed.current
    Box(modifier.size(22.dp).glassFace(CircleShape, bed, edge = 0.9f, depth = 0.5f).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        if (selected) Box(Modifier.size(12.dp).glassFace(CircleShape, bed, tint = Pal.green, edge = 0.8f, depth = 0f))
    }
}

/** Setup step indicator: a green tick when done, an empty glass tile when not, neutral when skipped. */
@Composable
fun FrostStepMark(done: Boolean, skipped: Boolean = false, modifier: Modifier = Modifier) {
    when {
        skipped -> FrostGlyph(Glyph.CROSS, modifier, FrostTone.NEUTRAL, 34.dp)
        done -> FrostGlyph(Glyph.CHECK, modifier, FrostTone.DONE, 34.dp)
        else -> Box(modifier.size(34.dp).frostFace(RoundedCornerShape(10.dp), FrostTone.ICE).clearAndSetSemantics {})
    }
}

// ============================== buttons and fields ==============================

/** A glass button around a [FrostArrow] (month arrows, steppers, back). 48 dp target. */
@Composable
fun FrostArrowButton(dir: FrostArrowDir, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(48.dp)
            .pressBounce(source)
            .padding(4.dp)
            .glassFace(CircleShape, LocalGlassBed.current, depth = 0.7f)
            .clip(CircleShape)
            .clickable(interactionSource = source, indication = GlassFocusIndication, onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { FrostArrow(dir, size = 20.dp, ink = Pal.text) }
}

/** A compact glass icon button (a sheet's Close ✕): a 34 dp glass tile on a 48 dp target. */
@Composable
fun GlassIconButton(g: Glyph, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(48.dp)
            .pressBounce(source)
            .clip(RoundedCornerShape(12.dp))
            .clickable(interactionSource = source, indication = GlassFocusIndication, role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(34.dp).glassFace(RoundedCornerShape(10.dp), LocalGlassBed.current, depth = 0.6f), contentAlignment = Alignment.Center) {
            FrostIcon(g, size = 20.dp)
        }
    }
}

/** Search field: a glass pill with a search icon, and Clear once there is text. */
@Composable
fun FrostSearchField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    val shape = CircleShape
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .liquidGlass(shape)
            .padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FrostIcon(Glyph.SEARCH, size = 22.dp, ink = Pal.text)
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
            TideButton("Clear", style = TideButtonStyle.QUIET, onClickLabel = "Clear search") { onValueChange("") }
        }
    }
}

/** A glass badge with an optional glyph: app lock rules and other short states. */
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
