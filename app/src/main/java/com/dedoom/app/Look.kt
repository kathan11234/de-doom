package com.dedoom.app

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

// ============================== Liquid glass look (0.3.0) ==============================
// Light: cream liquid glass over a warm wallpaper with soft streaks of light. Dark: warm charcoal glass.
// Cards are translucent so the wallpaper shows through, with a reflective rim brightest along the top
// and a soft shadow lip underneath. Text is dark warm ink in light mode and warm off-white in dark mode.
// No live blur: every layer is a cached gradient, so slow phones scroll as smoothly as before.
// The floating tab pill and the header and Home buttons use the see-through lens finish (LiquidLens.kt).

/** Light or dark, chosen with the sun / moon switch. Before the first choice it follows the phone. */
object Look {
    private const val PREFS = "dedoom_look"
    private const val KEY = "dark"

    val dark = mutableStateOf(false)
    @Volatile private var loaded = false

    fun load(c: Context) {
        if (loaded) return
        loaded = true
        val sp = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        dark.value = if (sp.contains(KEY)) sp.getBoolean(KEY, false)
        else (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    fun set(c: Context, v: Boolean) {
        dark.value = v
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY, v) }
    }
}

/**
 * The palette. Every colour is read from [Look.dark] when used, so switching recomposes and redraws
 * everything that uses it. Contrast (text on a card over the brightest part of the wallpaper):
 * [text] about 14:1, [dim] about 5.5:1, [label] about 4.6:1, [greenInk] about 5:1.
 */
object Pal {
    private val d get() = Look.dark.value

    val text get() = if (d) Color(0xFFF4EEE7) else Color(0xFF1C1916)
    val dim get() = if (d) Color(0xFFBDB2A6) else Color(0xFF675E55)
    val label get() = if (d) Color(0xFFAA9E92) else Color(0xFF766B60)
    val hairline get() = if (d) Color.White.copy(alpha = 0.10f) else Color(0xFF3A2A1C).copy(alpha = 0.10f)

    /** The green of "on": switch tracks, ticked boxes, the selected date. */
    val green get() = if (d) Color(0xFF8BA36D) else Color(0xFF7D9262)
    /** Text and icons on [green]. */
    val onGreen get() = if (d) Color(0xFF15190F) else Color(0xFFFFFFFF)
    /** Green words on glass: "All set", links, primary button text. */
    val greenInk get() = if (d) Color(0xFFB7CE99) else Color(0xFF4D6636)

    val done get() = greenInk
    val attention get() = if (d) Color(0xFFE9B96E) else Color(0xFF8E5B0E)
    val bad get() = if (d) Color(0xFFF29A8A) else Color(0xFFAE3E2E)

    /** Opaque sheets and dialogs. */
    val dialog get() = if (d) Color(0xFF27231F) else Color(0xFFF8F1E9)
    val dialogHigh get() = if (d) Color(0xFF312C27) else Color(0xFFFFFAF4)
    /** Code boxes and other inset wells. */
    val well get() = if (d) Color(0xFF14120F) else Color(0xFFECE1D5)

    // ---- glass
    internal val glassTop get() = if (d) Color.White.copy(alpha = 0.105f) else Color.White.copy(alpha = 0.54f)
    internal val glassBottom get() = if (d) Color.White.copy(alpha = 0.045f) else Color.White.copy(alpha = 0.27f)
    /** Nearly opaque glass, for cards that sit on top of other cards (the task tickets). */
    internal val solidTop get() = if (d) Color(0xFF2E2925).copy(alpha = 0.97f) else Color(0xFFFCF6EF).copy(alpha = 0.95f)
    internal val solidBottom get() = if (d) Color(0xFF27231F).copy(alpha = 0.97f) else Color(0xFFF6EDE3).copy(alpha = 0.95f)
    internal val rimTop get() = if (d) Color.White.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.95f)
    internal val rimBottom get() = if (d) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.30f)
    /** A faint warm line under the white rim, so the card's edge reads on a bright wallpaper. */
    internal val rimShade get() = if (d) Color.Black.copy(alpha = 0.40f) else Color(0xFF6E553E).copy(alpha = 0.13f)
    internal val sheen get() = if (d) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.30f)
    internal val shadow get() = if (d) Color.Black.copy(alpha = 0.22f) else Color(0xFF5C4230).copy(alpha = 0.055f)
}

/** How a glass surface sits: [CARD] translucent, [SOLID] nearly opaque (stacked cards), [FLAT] without the shadow lip. */
enum class GlassKind { CARD, SOLID, FLAT }

/**
 * Liquid glass on [shape]: a translucent fill with a soft diagonal sheen, an optional [tint], a
 * reflective rim (white, brightest along the top, over a faint warm line) and a soft shadow lip
 * under the card. The shadow is drawn outside the shape only, so it never darkens the glass itself.
 * The content is clipped to the shape.
 */
fun Modifier.liquidGlass(shape: Shape, kind: GlassKind = GlassKind.CARD, tint: Color? = null): Modifier {
    val solid = kind == GlassKind.SOLID
    val top = if (solid) Pal.solidTop else Pal.glassTop
    val bottom = if (solid) Pal.solidBottom else Pal.glassBottom
    val rimTop = Pal.rimTop
    val rimBottom = Pal.rimBottom
    val shade = Pal.rimShade
    val sheen = Pal.sheen
    val shadow = Pal.shadow
    val lip = kind != GlassKind.FLAT
    return this
        .drawWithCache {
            val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
            val fill = Brush.verticalGradient(listOf(top, bottom))
            val gloss = Brush.linearGradient(
                0f to sheen, 0.42f to Color.Transparent, 1f to Color.Transparent,
                start = Offset.Zero, end = Offset(size.width * 0.75f, size.height),
            )
            val tintBrush = tint?.let {
                Brush.radialGradient(
                    listOf(it.copy(alpha = it.alpha * 0.22f), Color.Transparent),
                    center = Offset(size.width * 0.08f, 0f),
                    radius = maxOf(size.width * 0.9f, 1f),
                )
            }
            val rim = Brush.verticalGradient(listOf(rimTop, rimBottom))
            val sw = 1.dp.toPx()
            val steps = floatArrayOf(1.5f, 3.5f, 6.5f).map { it.dp.toPx() }
            onDrawBehind {
                if (lip) clipPath(path, ClipOp.Difference) {
                    for ((k, dy) in steps.withIndex()) translate(0f, dy) { drawPath(path, shadow.copy(alpha = shadow.alpha * (1f - k * 0.28f))) }
                }
                drawPath(path, fill)
                drawPath(path, gloss)
                if (tintBrush != null) drawPath(path, tintBrush)
                drawPath(path, shade, style = Stroke(sw * 1.6f))
                drawPath(path, rim, style = Stroke(sw * 1.2f))
            }
        }
        .clip(shape)
}

// ============================== wallpaper ==============================

/**
 * Draws the still wallpaper for the current look into this scope: the Smoked Ice frost (0.3.3), the
 * same picture the live wallpaper starts from.
 */
fun DrawScope.drawLookWallpaper(dark: Boolean) = SmokedIce.drawStill(this, dark)

/** The 0.3.0-0.3.2 wallpaper (cream with warm light, or charcoal): kept for the test scenes only. */
@Suppress("unused")
internal fun DrawScope.drawWarmWallpaper(dark: Boolean) {
    val w = size.width
    val h = size.height
    val big = maxOf(w, h, 1f)
    if (dark) {
        drawRect(Brush.linearGradient(listOf(Color(0xFF221E1A), Color(0xFF1A1714), Color(0xFF13110F)), start = Offset.Zero, end = Offset(w, h)))
        drawRect(Brush.radialGradient(listOf(Color(0xFF4A3727).copy(alpha = 0.55f), Color.Transparent), center = Offset(w * 0.9f, h * 0.08f), radius = big * 0.55f))
        drawRect(Brush.radialGradient(listOf(Color(0xFF3A2E35).copy(alpha = 0.45f), Color.Transparent), center = Offset(w * 0.05f, h * 0.58f), radius = big * 0.5f))
        drawRect(Brush.radialGradient(listOf(Color(0xFF45331F).copy(alpha = 0.40f), Color.Transparent), center = Offset(w * 0.75f, h * 0.98f), radius = big * 0.45f))
    } else {
        drawRect(Brush.linearGradient(listOf(Color(0xFFF7ECE1), Color(0xFFF2E3D7), Color(0xFFEEDFD5)), start = Offset.Zero, end = Offset(w, h)))
        drawRect(Brush.radialGradient(listOf(Color(0xFFF6D3BC).copy(alpha = 0.75f), Color.Transparent), center = Offset(w * 0.92f, h * 0.10f), radius = big * 0.55f))
        drawRect(Brush.radialGradient(listOf(Color(0xFFE4DCE3).copy(alpha = 0.85f), Color.Transparent), center = Offset(w * 0.02f, h * 0.55f), radius = big * 0.5f))
        drawRect(Brush.radialGradient(listOf(Color(0xFFF5D6C2).copy(alpha = 0.70f), Color.Transparent), center = Offset(w * 0.8f, h * 0.96f), radius = big * 0.5f))
    }
    // Soft streaks of light running diagonally, each with a fine bright core: the "liquid" reflections.
    val light = if (dark) Color(0xFFFFE2C2) else Color.White
    val streaks = listOf(
        floatArrayOf(-0.1f, 0.30f, 0.35f, 0.05f, 0.55f, 0.48f, 1.1f, 0.22f),
        floatArrayOf(-0.1f, 0.92f, 0.30f, 0.70f, 0.70f, 0.84f, 1.1f, 0.52f),
    )
    for ((i, s) in streaks.withIndex()) {
        val p = Path().apply {
            moveTo(s[0] * w, s[1] * h)
            cubicTo(s[2] * w, s[3] * h, s[4] * w, s[5] * h, s[6] * w, s[7] * h)
        }
        val a = if (dark) 0.045f else 0.20f
        for ((width, alpha) in listOf(140f to a * 0.5f, 70f to a * 0.6f, 26f to a * 0.8f)) {
            drawPath(p, light.copy(alpha = alpha), style = Stroke(width * density * (if (i == 0) 1f else 0.8f), cap = StrokeCap.Round))
        }
        drawPath(p, light.copy(alpha = if (dark) 0.10f else 0.55f), style = Stroke(1.4f * density, cap = StrokeCap.Round))
    }
}

/**
 * The wallpaper, rendered once per size and look and reused (it is the same on every screen, and the
 * lens glass samples it). One image per look is kept, so switching light / dark (0.3.2: a crossfade)
 * never has to draw a full-screen wallpaper in the middle of the fade.
 */
internal object WallCache {
    private val keys = arrayOfNulls<Pair<Int, Int>>(2)
    private val images = arrayOfNulls<ImageBitmap>(2)

    @Synchronized
    fun get(w: Int, h: Int, dark: Boolean, density: Density): ImageBitmap? {
        if (w <= 0 || h <= 0) return null
        val i = if (dark) 1 else 0
        val k = w to h
        if (k == keys[i]) return images[i]
        val img = ImageBitmap(w, h)
        CanvasDrawScope().draw(density, LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(img), Size(w.toFloat(), h.toFloat())) {
            drawLookWallpaper(dark)
        }
        // Frozen (immutable): the GPU keeps one texture of it. A mutable bitmap is uploaded again for
        // every glass that samples it, on every frame something moves.
        val src = img.asAndroidBitmap()
        val frozen = src.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            ?.also { it.prepareToDraw(); src.recycle() }?.asImageBitmap() ?: img
        keys[i] = k
        images[i] = frozen
        return frozen
    }
}

/**
 * Draws the cached wallpaper for the current look over this whole scope. Inside a layer recording,
 * pass [d] read outside it: a recording scope's own density can't be handed on as a Density.
 */
fun DrawScope.drawLookBackground(dark: Boolean, d: Density = Density(density, fontScale)) {
    val img = WallCache.get(size.width.roundToInt(), size.height.roundToInt(), dark, d)
    if (img != null) drawImage(img)
}

// ============================== shapes ==============================

/**
 * A ticket: a rounded card with two half-circle notches cut at [stub] from the left edge, top and
 * bottom, where the perforation runs.
 */
class TicketShape(private val stub: Dp, private val corner: Dp = 22.dp, private val notch: Dp = 9.dp) : Shape, CutShape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val body = Path().apply { addRoundRect(box(size, density)) }
        val cuts = Path().apply { cuts(size, density).forEach { addOval(it) } }
        return Outline.Generic(Path.combine(PathOperation.Difference, body, cuts))
    }

    override fun box(size: Size, density: Density) =
        RoundRect(Rect(Offset.Zero, size), CornerRadius(with(density) { corner.toPx() }))

    override fun cuts(size: Size, density: Density): List<Rect> {
        val n = with(density) { notch.toPx() }
        val x = with(density) { stub.toPx() }
        return listOf(Rect(Offset(x, 0f), n), Rect(Offset(x, size.height), n))
    }
}

/**
 * A rounded box with round bites out of it. Glass clips to it as the box less each circle: the GPU
 * clips those directly, where one concave path would be masked on the CPU every frame.
 */
interface CutShape {
    fun box(size: Size, density: Density): RoundRect
    fun cuts(size: Size, density: Density): List<Rect>
}

// ============================== launcher icons ==============================

private val NO_ICON = Any()
private val iconCache = ConcurrentHashMap<String, Any>()

/**
 * An app's own launcher icon (as the launcher draws it), or a plain glass disc while it loads. With
 * [label] (0.4.1): an app not installed on this phone (one of the partner's) shows its first letter on a
 * colored disc instead of an empty, dark one.
 */
@Composable
fun AppIcon(pkg: String, size: Dp = 40.dp, modifier: Modifier = Modifier, label: String? = null) {
    val c = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)
    // Keyed by package: a row reused for another app (a filtered list) must never keep the old icon.
    val state = remember(pkg) { mutableStateOf(iconCache[pkg] as? ImageBitmap) }
    LaunchedEffect(pkg) {
        if (iconCache[pkg] == null) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { c.packageManager.getApplicationIcon(pkg).toBitmap(px, px).asImageBitmap() }.getOrNull()
            }
            iconCache[pkg] = loaded ?: NO_ICON
            state.value = loaded
        }
    }
    val img by state
    val m = modifier.size(size).clearAndSetSemantics {}
    val i = img
    val letter = label?.trim()?.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()
    when {
        i != null -> Image(i, null, m)
        letter != null -> Box(m.clip(CircleShape).background(letterColor(pkg)), contentAlignment = Alignment.Center) {
            Text(
                letter.toString(),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.44f).sp,
            )
        }
        else -> Box(m.clip(CircleShape).liquidGlass(CircleShape, GlassKind.FLAT))
    }
}

/** A steady, muted color per app, so the same app keeps its color on every screen. */
private fun letterColor(pkg: String): Color {
    val hues = floatArrayOf(8f, 28f, 145f, 175f, 200f, 222f, 262f, 300f, 330f)
    val h = hues[(pkg.hashCode() and 0x7fffffff) % hues.size]
    return Color.hsl(h, 0.42f, 0.42f)
}
