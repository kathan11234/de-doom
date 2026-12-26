package com.dedoom.app

import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.unit.DpOffset
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.Canvas
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.min

// ============================== Liquid lens glass (0.3.1) ==============================
// The Live Updates reference: glass you can see through. The wallpaper behind an element stays
// visible and bends at its rounded edge, under a thin reflective rim, with a soft shadow for depth.
// Labels and icons are drawn on top, untouched, so they stay sharp.
//
// The wallpaper never moves (it is drawn once behind the whole screen, see spaceBackdrop), so each
// glass element draws the part of it that lies behind itself. On Android 13+ a small shader pulls
// the wallpaper from just outside the edge into the rim, the way a thick glass edge bends light; on
// older phones a few slightly shrunk rings give the same bend. No live blur, so scrolling stays cheap.

/** Where the wallpaper is on screen (root coordinates) and its size, set by the screen that draws it. */
internal object WallFrame {
    var origin by mutableStateOf(Offset.Zero)
    var size by mutableStateOf(IntSize.Zero)
    /**
     * Where the main screen's root is on the display. A [LensBed.PANEL] lives in a window of its own
     * (a sheet, dialog or menu): its place on the display minus this gives its place in the root
     * coordinates [origin] uses.
     */
    var rootOnScreen = Offset.Zero
        private set

    fun set(c: LayoutCoordinates) {
        val o = c.positionInRoot()
        if (o != origin) origin = o
        if (c.size != size) size = c.size
        rootOnScreen = c.positionOnScreen() - o
    }
}

/**
 * What a lens sits on: the bare wallpaper, a glass card, or another lens (no wallpaper drawn). [samples]:
 * the lens draws the wallpaper behind itself (and so redraws with every live wallpaper frame).
 */
enum class LensBed(internal val samples: Boolean) {
    WALL(true),
    CARD(true),
    INSET(false),
    /**
     * A control (button, toggle, chip) on a glass card or on the wallpaper (0.3.6): the Start button's
     * finish, but the smoke shows through the card instead of being sampled again, so it costs nothing
     * per wallpaper frame. Its lighter veil adds up, over a card, to the Start button's tone.
     */
    CONTROL(false),
    /** A control on a [PANEL] (a sheet, dialog or menu): the same finish, a little fuller than on a card. */
    SHEET(false),
    /**
     * A sheet, dialog or menu (0.4.6): smoked glass over the wallpaper, in a window of its own above the
     * screen's scrim. It draws the wallpaper at its place on the display, so the scrim dims the page
     * around it but not the glass; the veil is denser than a card's, as a panel carries more text.
     */
    PANEL(true),
}

/** Refraction for a rounded rect, sampling [wall] (the wallpaper bitmap) at wallpaper pixels. */
private const val LENS_WALL_AGSL = """
uniform shader wall;
uniform float2 size;
uniform float2 origin;
uniform float radius;
uniform float band;
uniform float strength;

float sdRound(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}

half4 main(float2 xy) {
    float2 h = size * 0.5;
    float2 p = xy - h;
    float d = sdRound(p, h, radius);
    float t = clamp(1.0 + d / band, 0.0, 1.0);
    float k = t * t;
    float2 g = float2(
        sdRound(p + float2(1.0, 0.0), h, radius) - sdRound(p - float2(1.0, 0.0), h, radius),
        sdRound(p + float2(0.0, 1.0), h, radius) - sdRound(p - float2(0.0, 1.0), h, radius));
    float2 n = g / max(length(g), 0.0001);
    return wall.eval(origin + xy + n * (k * strength));
}
"""

/**
 * The same refraction as a RenderEffect on a recorded layer (the dock's backdrop pane): [content] is
 * the layer itself; the rounded rect sits at [center] in layer pixels.
 */
internal const val LENS_LAYER_AGSL = """
uniform shader content;
uniform float2 center;
uniform float2 halfSize;
uniform float radius;
uniform float band;
uniform float strength;

float sdRound(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}

half4 main(float2 xy) {
    float2 p = xy - center;
    float d = sdRound(p, halfSize, radius);
    float t = clamp(1.0 + d / band, 0.0, 1.0);
    float k = t * t;
    float2 g = float2(
        sdRound(p + float2(1.0, 0.0), halfSize, radius) - sdRound(p - float2(1.0, 0.0), halfSize, radius),
        sdRound(p + float2(0.0, 1.0), halfSize, radius) - sdRound(p - float2(0.0, 1.0), halfSize, radius));
    float2 n = g / max(length(g), 0.0001);
    return content.eval(xy + n * (k * strength));
}
"""

/** True when the refraction shaders can run (Android 13+ and the shader compiled). */
internal val lensShadersSupported: Boolean by lazy {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runCatching { RuntimeShader(LENS_WALL_AGSL) }.isSuccess
}

/** One shared clamp-edged shader over the current wallpaper bitmap. */
private object WallShader {
    private var image: ImageBitmap? = null
    private var shader: BitmapShader? = null

    @Synchronized
    fun of(img: ImageBitmap): BitmapShader {
        if (img !== image || shader == null) {
            shader = BitmapShader(img.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            image = img
        }
        return shader!!
    }
}

/** Draws the wallpaper that lies behind one element, bent at its edge. Keep one per element. */
internal class LensSampler {
    private var shader: RuntimeShader? = null
    private var brush: ShaderBrush? = null

    /**
     * Draws into the current clip the wallpaper under an element whose top-left is at [pos] (root
     * pixels) and whose size is this scope's size; [radius] is its corner radius in pixels and
     * [round] its rounded outline (used by the older-phone fallback). False when there is no
     * wallpaper to show: the caller then leaves its glass translucent.
     */
    fun draw(scope: DrawScope, pos: Offset, radius: Float, round: RoundRect?, dark: Boolean): Boolean = with(scope) {
        val frame = WallFrame.size
        if (frame.width <= 0 || frame.height <= 0) return false
        // The wallpaper's top-left, in this element's coordinates.
        val o = WallFrame.origin - pos
        val w = size.width
        val h = size.height
        val band = min(12.dp.toPx(), min(w, h) * 0.42f)
        val strength = band * 0.95f
        if (BgMotion.live && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && lensShadersSupported) {
            // The live frost itself bends at the rim: the glass shows exactly what drifts behind it.
            val frost = SmokedIce.shader(frame.width.toFloat(), frame.height.toFloat(), dark, BgMotion.time, density)
            drawRect(refracting(frost, o, radius.coerceIn(0f, min(w, h) / 2f), band.coerceAtLeast(1f), strength))
            return true
        }
        val img = WallCache.get(frame.width, frame.height, dark, Density(density, fontScale)) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && lensShadersSupported) {
            drawRect(refracting(WallShader.of(img), o, radius.coerceIn(0f, min(w, h) / 2f), band.coerceAtLeast(1f), strength))
        } else {
            drawImage(img, topLeft = o)
            if (round != null) {
                // Three rings, the outermost shrunk most: the wallpaper just outside bends into the rim.
                for (j in 3 downTo 1) {
                    val inset = band * j / 3f
                    val inner = Path().apply { addRoundRect(round.inset(inset)) }
                    val s = 1f - 0.012f * (4 - j)
                    clipPath(inner, ClipOp.Difference) {
                        scale(s, pivot = Offset(w / 2f, h / 2f)) { drawImage(img, topLeft = o) }
                    }
                }
            }
        }
        // The wallpaper's clearings (a tap, a swipe, a switch) show through this glass too (older phones).
        BgMotion.drawLights(this, pos, dark)
        true
    }

    /** The refraction brush for this element, with this frame's uniforms. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun DrawScope.refracting(wall: Shader, o: Offset, radius: Float, band: Float, strength: Float): ShaderBrush {
        val rs = shader ?: RuntimeShader(LENS_WALL_AGSL).also { shader = it; brush = ShaderBrush(it) }
        // Set every draw: the frost shader's uniforms are taken as they are at this moment.
        rs.setInputShader("wall", wall)
        rs.setFloatUniform("size", size.width, size.height)
        rs.setFloatUniform("origin", -o.x, -o.y)
        rs.setFloatUniform("radius", radius)
        rs.setFloatUniform("band", band)
        rs.setFloatUniform("strength", strength)
        return brush!!
    }
}

private fun RoundRect.inset(d: Float): RoundRect {
    val r = (topLeftCornerRadius.x - d).coerceAtLeast(0f)
    return RoundRect(left + d, top + d, (right - d).coerceAtLeast(left + d), (bottom - d).coerceAtLeast(top + d), r, r)
}

// ---------------------------------------------------------------- the face

/** The glass body over the wallpaper sample: light and translucent, or smoked in the dark look. */
private fun veil(bed: LensBed, dark: Boolean): Pair<Color, Color> = when (bed) {
    LensBed.WALL -> if (dark) Color(0xFF0E0C0A).copy(alpha = 0.18f) to Color(0xFF0E0C0A).copy(alpha = 0.32f)
        else Color.White.copy(alpha = 0.34f) to Color(0xFFFFF4E6).copy(alpha = 0.20f)
    LensBed.CARD -> if (dark) Color.White.copy(alpha = 0.13f) to Color.White.copy(alpha = 0.07f)
        else Color.White.copy(alpha = 0.60f) to Color.White.copy(alpha = 0.40f)
    LensBed.INSET -> if (dark) Color.White.copy(alpha = 0.17f) to Color.White.copy(alpha = 0.08f)
        else Color.White.copy(alpha = 0.66f) to Color.White.copy(alpha = 0.44f)
    LensBed.CONTROL -> if (dark) Color.White.copy(alpha = 0.075f) to Color.White.copy(alpha = 0.025f)
        else Color.White.copy(alpha = 0.34f) to Color.White.copy(alpha = 0.14f)
    LensBed.SHEET -> if (dark) Color.White.copy(alpha = 0.085f) to Color.White.copy(alpha = 0.03f)
        else Color.White.copy(alpha = 0.40f) to Color.White.copy(alpha = 0.18f)
    // Text sits right on a panel, so the smoke is thicker than on a card: dark warm smoke in the dark
    // look, warm milk glass in the light one. The wallpaper's shapes still show through.
    LensBed.PANEL -> if (dark) Color(0xFF15120F).copy(alpha = 0.50f) to Color(0xFF15120F).copy(alpha = 0.62f)
        else Color(0xFFFFFBF6).copy(alpha = 0.62f) to Color(0xFFFFF8F0).copy(alpha = 0.50f)
}

/** Soft shadow under a lens: blur radius, drop and colour. */
internal class LensShadow(val blur: Dp, val drop: Dp, val color: Color)

internal fun shadowFor(bed: LensBed, dark: Boolean) = when (bed) {
    LensBed.WALL -> LensShadow(9.dp, 4.dp, if (dark) Color.Black.copy(alpha = 0.50f) else Color(0xFF5C4230).copy(alpha = 0.20f))
    LensBed.PANEL -> LensShadow(16.dp, 4.dp, if (dark) Color.Black.copy(alpha = 0.45f) else Color(0xFF3A2A1C).copy(alpha = 0.22f))
    LensBed.CARD, LensBed.CONTROL, LensBed.SHEET ->
        LensShadow(6.dp, 2.5.dp, if (dark) Color.Black.copy(alpha = 0.40f) else Color(0xFF5C4230).copy(alpha = 0.15f))
    LensBed.INSET -> LensShadow(3.dp, 1.5.dp, if (dark) Color.Black.copy(alpha = 0.35f) else Color(0xFF5C4230).copy(alpha = 0.16f))
}

private object Blurs {
    private val made = HashMap<Float, BlurMaskFilter>()

    /** One filter per radius, shared: it never changes. */
    @Synchronized
    fun of(radius: Float): BlurMaskFilter {
        if (made.size >= 32) made.clear()
        return made.getOrPut(radius) { BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL) }
    }
}

/** The shared blur of [radius] px, for other files' glass. */
internal fun lensBlur(radius: Float): BlurMaskFilter = Blurs.of(radius)

/** Draws a soft blurred shadow of [path] outside it only (the glass itself is never darkened). */
internal fun DrawScope.drawLensShadow(path: Path, blur: Dp, drop: Dp, color: Color, paint: android.graphics.Paint) {
    val b = blur.toPx()
    if (b <= 0f || color.alpha <= 0f) return
    paint.isAntiAlias = true
    paint.color = color.toArgb()
    paint.maskFilter = Blurs.of(b)
    val ap = path.asAndroidPath()
    drawIntoCanvas {
        val nc = it.nativeCanvas
        nc.save()
        nc.clipOutPath(ap)
        nc.translate(0f, drop.toPx())
        nc.drawPath(ap, paint)
        nc.restore()
    }
}

/** The gradients of [drawLensEdges] for one size and look; a glass redrawn every frame keeps them. */
internal class EdgeBrushes(val dark: Boolean, val strength: Float, val topLeft: Offset, val extent: Size, val alpha: Float) {
    private val end = Offset(topLeft.x + extent.width, topLeft.y + extent.height)
    // Fade to transparent *white*: Android blends gradient stops unpremultiplied, so fading to
    // Color.Transparent (transparent black) would leave a grey band along the edge.
    private val clear = Color.White.copy(alpha = 0f)
    val band = Brush.linearGradient(
        0f to Color.White.copy(alpha = (if (dark) 0.22f else 0.60f) * strength * alpha), 0.42f to clear, 0.72f to clear,
        1f to Color.White.copy(alpha = (if (dark) 0.12f else 0.34f) * strength * alpha),
        start = topLeft, end = end,
    )
    val shade = (if (dark) Color.Black.copy(alpha = 0.22f * alpha) else Color(0xFF6E553E).copy(alpha = 0.05f * alpha)).let {
        Brush.verticalGradient(0.55f to it.copy(alpha = 0f), 1f to it, startY = topLeft.y, endY = end.y)
    }
    val edge: Brush = SolidColor(if (dark) Color.Black.copy(alpha = 0.40f * alpha) else Color(0xFF6E553E).copy(alpha = 0.09f * alpha))
    // The rim catches light along the top and again along the lower lip (as in the reference), so a
    // wide pill never shows a dull line along its bottom; a diagonal glint brightens the top-left.
    val rim = Brush.verticalGradient(
        0f to Color.White.copy(alpha = (if (dark) 0.50f else 0.95f) * alpha),
        0.5f to Color.White.copy(alpha = (if (dark) 0.14f else 0.40f) * alpha),
        1f to Color.White.copy(alpha = (if (dark) 0.30f else 0.80f) * alpha),
        startY = topLeft.y, endY = end.y,
    )
    val glint = Brush.linearGradient(
        0f to Color.White.copy(alpha = (if (dark) 0.35f else 0.6f) * alpha), 0.3f to clear, 1f to clear,
        start = topLeft, end = end,
    )
}

/**
 * A [CutShape]'s box and circles as paths of their own: the GPU clips and strokes each of them directly, where the
 * one concave outline would be drawn on the CPU and uploaded as a picture every frame.
 */
internal class LensCut(shape: CutShape, size: Size, density: Density) {
    private val round = shape.box(size, density)
    val box = Path().apply { addRoundRect(round) }
    private val bites = shape.cuts(size, density)
    val ovals = bites.map { Path().apply { addOval(it) } }
    private val wider = HashMap<Float, List<Path>>()
    private val around = HashMap<Float, Path>()

    /** The circles, and the box, [by] px larger all round. */
    private fun wider(by: Float) = wider.getOrPut(by) { bites.map { Path().apply { addOval(it.inflate(by)) } } }
    private fun around(by: Float) = around.getOrPut(by) { Path().apply { addRoundRect(round.inset(-by)) } }

    /** Draws inside the shape. */
    fun clip(scope: DrawScope, block: DrawScope.() -> Unit) = scope.clipPath(box) { without(ovals, 0, block) }

    /** The whole outline as one line [width] px wide: the box's, up to where the circles' begins, then theirs. Nothing is drawn twice. */
    fun stroke(scope: DrawScope, brush: Brush, alpha: Float, width: Float) = with(scope) {
        val line = Stroke(width)
        without(wider(width / 2f), 0) { drawPath(box, brush, alpha, line) }
        // Half the line lies outside the box: with it the corners between the two are whole.
        clipPath(around(width / 2f)) { ovals.forEach { drawPath(it, brush, alpha, line) } }
    }

    private fun DrawScope.without(cut: List<Path>, i: Int, block: DrawScope.() -> Unit) {
        if (i >= cut.size) block() else clipPath(cut[i], ClipOp.Difference) { without(cut, i + 1, block) }
    }
}

/**
 * The bright refracted band inside the edge (strongest top-left, a second catch-light bottom-right),
 * a soft shade toward the bottom for depth, then the thin reflective rim. [topLeft] and [extent] are
 * the shape's bounds when they are not this scope's (the dock's moving lens); [alpha] fades it all. [cut]: the
 * same outline in parts, for a shape with bites out of it.
 */
internal fun DrawScope.drawLensEdges(
    path: Path,
    dark: Boolean,
    strength: Float = 1f,
    topLeft: Offset = Offset.Zero,
    extent: Size = size,
    alpha: Float = 1f,
    cut: LensCut? = null,
    brushes: EdgeBrushes = EdgeBrushes(dark, strength, topLeft, extent, alpha),
) {
    fun DrawScope.line(brush: Brush, alpha: Float, width: Float) =
        if (cut == null) drawPath(path, brush, alpha, Stroke(width)) else cut.stroke(this, brush, alpha, width)
    val inside: DrawScope.() -> Unit = {
        line(brushes.band, 0.30f, 10.dp.toPx())
        line(brushes.band, 0.55f, 4.dp.toPx())
        line(brushes.band, 1f, 1.6.dp.toPx())
        drawPath(cut?.box ?: path, brushes.shade)
    }
    if (cut == null) clipPath(path, block = inside) else cut.clip(this, inside)
    line(brushes.edge, 1f, 1.5.dp.toPx())
    line(brushes.glint, 1f, 1.2.dp.toPx())
    line(brushes.rim, 1f, 1.dp.toPx())
}

/**
 * Liquid lens glass on [shape] (the Live Updates finish): the wallpaper behind shows through and bends
 * at the edge, under a light (or smoked, in the dark look) veil, an optional [tint], a thin reflective
 * rim and a soft shadow. [bed] says what the element sits on. For a shape whose outline is not a
 * rounded rectangle (the ticket) give its [corner] radius. The content is clipped to the shape; layout
 * and touch are unchanged. [seen] (read while drawing): false while a layer above hides all of it, so it needs no redraw.
 */
fun Modifier.lensGlass(shape: Shape, bed: LensBed = LensBed.WALL, tint: Color? = null, corner: Dp? = null, seen: (() -> Boolean)? = null): Modifier =
    // A layer of its own (0.3.3): the live wallpaper redraws the glass every frame, never the page around it.
    this.graphicsLayer().then(LensGlassElement(shape, bed, tint, corner, seen))

private data class LensGlassElement(val shape: Shape, val bed: LensBed, val tint: Color?, val corner: Dp?, val seen: (() -> Boolean)?) :
    ModifierNodeElement<LensGlassNode>() {
    override fun create() = LensGlassNode(shape, bed, tint, corner, seen)
    override fun update(node: LensGlassNode) {
        node.shape = shape
        node.bed = bed
        node.tint = tint
        node.corner = corner
        node.seen = seen
        node.reset()
    }
    override fun InspectorInfo.inspectableProperties() { name = "lensGlass" }
}

private class LensGlassNode(var shape: Shape, var bed: LensBed, var tint: Color?, var corner: Dp?, var seen: (() -> Boolean)?) :
    Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var pos = Offset.Zero
    private val sampler = LensSampler()
    private val shadowPaint = android.graphics.Paint()
    private var cachedSize = Size.Unspecified
    private var cachedDir: LayoutDirection? = null
    private var path = Path()
    /** A notched shape's shadow comes from its rounded box: Skia blurs that on the GPU, not per frame on the CPU. */
    private var shadowPath: Path? = null
    /** A [CutShape]'s parts, in place of its concave [path]. */
    private var cut: LensCut? = null
    private var edges: EdgeBrushes? = null
    private var veil: Brush? = null
    private var round: RoundRect? = null
    private var radius = 0f

    fun reset() {
        cachedSize = Size.Unspecified
        invalidateDraw()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        // A panel's window is not the main screen's: map its place on the display into the main root.
        val p = if (bed == LensBed.PANEL) coordinates.positionOnScreen() - WallFrame.rootOnScreen else coordinates.positionInRoot()
        if (p != pos) {
            pos = p
            if (bed.samples) invalidateDraw()
        }
    }

    /** Scrolled more than its own shadow out of the top or bottom of the screen: moving back, it is drawn again. */
    private fun DrawScope.away(): Boolean {
        val m = 48.dp.toPx()
        val top = pos.y - WallFrame.origin.y
        return bed != LensBed.PANEL && WallFrame.size.height > 0 && (top > WallFrame.size.height + m || top + size.height < -m)
    }

    override fun ContentDrawScope.draw() {
        val dark = Look.dark.value
        // The live frost moves behind every glass: redraw each wallpaper frame (this glass is a layer of
        // its own, so that redraws only the glass). Still wallpaper: only while a clearing reaches it.
        // Out of sight it isn't: a long page's glass costs nothing until it is scrolled in.
        if (bed.samples && seen?.invoke() != false && !away()) {
            BgMotion.epoch.intValue
            if (BgMotion.live || BgMotion.reaches(pos.x, pos.y, size.width, size.height)) BgMotion.frame.intValue
        }
        if (size != cachedSize || layoutDirection != cachedDir) {
            val outline = shape.createOutline(size, layoutDirection, this)
            path = Path().apply { addOutline(outline) }
            round = (outline as? Outline.Rounded)?.roundRect
            radius = when (outline) {
                is Outline.Rounded -> outline.roundRect.topLeftCornerRadius.x
                is Outline.Rectangle -> 0f
                is Outline.Generic -> corner?.toPx() ?: (min(size.width, size.height) / 2f)
            }
            cut = (shape as? CutShape)?.let { LensCut(it, size, this) }
            shadowPath = cut?.box ?: if (outline is Outline.Generic && corner != null) Path().apply {
                addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radius)))
            } else null
            cachedSize = size
            cachedDir = layoutDirection
            edges = null
        }
        if (edges?.dark != dark) {
            edges = EdgeBrushes(dark, if (bed == LensBed.INSET) 0.8f else 1f, Offset.Zero, size, 1f)
            val (top, bottom) = veil(bed, dark)
            veil = Brush.verticalGradient(listOf(top, bottom))
        }
        val sh = shadowFor(bed, dark)
        drawLensShadow(shadowPath ?: path, sh.blur, sh.drop, sh.color, shadowPaint)
        clipShape {
            if (bed.samples) {
                // The sampler reads WallFrame here, so a resize of the screen redraws the sample.
                sampler.draw(this, pos, radius, round, dark)
            }
            drawRect(veil!!)
            tint?.let { drawRect(it) }
        }
        drawLensEdges(path, dark, cut = cut, brushes = edges!!)
        clipShape { this@draw.drawContent() }
    }

    private fun DrawScope.clipShape(block: DrawScope.() -> Unit) = cut?.clip(this, block) ?: clipPath(path, block = block)
}

// ---------------------------------------------------------------- controls (0.3.6)

/**
 * What the controls inside sit on: [LensBed.CONTROL] on cards and the wallpaper (the default), or
 * [LensBed.SHEET] on a glass panel: a sheet, dialog or menu (see [OnSheet], [glassPanel]).
 */
val LocalGlassBed = staticCompositionLocalOf { LensBed.CONTROL }

/** Controls inside [content] sit on a glass panel (sheet or dialog). Dialogs opened from it inherit this. */
@Composable
fun OnSheet(content: @Composable () -> Unit) = CompositionLocalProvider(LocalGlassBed provides LensBed.SHEET, content = content)

/**
 * The surface of every sheet, dialog and menu (0.4.6): smoked glass over the wallpaper ([LensBed.PANEL]),
 * with the lens rim and a soft shadow. Use it on a transparent container; the content is clipped to [shape].
 */
fun Modifier.glassPanel(shape: Shape): Modifier = lensGlass(shape, LensBed.PANEL)

/**
 * The Start button's glass finish (veil, refracted edge band, reflective rim, glint and soft shadow, as
 * [lensGlass] draws them) for a control on a bed that isn't sampled ([LensBed.CONTROL], [LensBed.SHEET],
 * [LensBed.INSET]). No layer and no wallpaper sample of its own, so it is never redrawn by the live
 * wallpaper: what lies behind shows through its veil. [tint] washes the glass (an opaque tint makes a
 * solid face, as for a chosen date); [edge] scales the edge light, [depth] the shadow; [inset] draws
 * the face smaller than the element (a compact face on a 48 dp target). Draws behind the content only;
 * layout and touch are unchanged.
 */
fun Modifier.glassFace(
    shape: Shape,
    bed: LensBed = LensBed.CONTROL,
    tint: Color? = null,
    edge: Float = 1f,
    depth: Float = 1f,
    inset: DpOffset = DpOffset.Zero,
): Modifier {
    val dark = Look.dark.value
    val (top, bottom) = veil(if (bed.samples) LensBed.CONTROL else bed, dark)
    val sh = shadowFor(bed, dark)
    return drawWithCache {
        val ix = inset.x.toPx()
        val iy = inset.y.toPx()
        val inner = Size((size.width - 2 * ix).coerceAtLeast(0f), (size.height - 2 * iy).coerceAtLeast(0f))
        val path = Path().apply {
            addOutline(shape.createOutline(inner, layoutDirection, this@drawWithCache))
            if (ix != 0f || iy != 0f) translate(Offset(ix, iy))
        }
        val fill = Brush.verticalGradient(listOf(top, bottom), startY = iy, endY = iy + inner.height)
        // One shadow paint per size (the blur is set once, not on every draw).
        val blur = sh.blur.toPx() * depth
        val drop = sh.drop.toPx() * depth
        val shadow = android.graphics.Paint().apply {
            isAntiAlias = true
            color = sh.color.toArgb()
            if (blur > 0f) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        }
        val ap = path.asAndroidPath()
        val origin = Offset(ix, iy)
        onDrawBehind {
            if (depth > 0f && inner.width > 0f) drawIntoCanvas {
                val nc = it.nativeCanvas
                nc.save()
                nc.clipOutPath(ap)
                nc.translate(0f, drop)
                nc.drawPath(ap, shadow)
                nc.restore()
            }
            clipPath(path) {
                drawRect(fill)
                tint?.let { drawRect(it) }
            }
            drawLensEdges(path, dark, edge, topLeft = origin, extent = inner)
        }
    }
}

/** A compact face inside a 48 dp target (quiet actions, small toggles): 5 dp in from the top and bottom. */
val QuietInset = DpOffset(0.dp, 5.dp)

// ---------------------------------------------------------------- small pieces in the lens finish

/**
 * An ordinary button in the lens material (Start, Wake check): words on see-through glass, at least
 * 48 dp tall. [bed] is what it sits on.
 */
@Composable
fun LensButton(
    text: String,
    modifier: Modifier = Modifier,
    bed: LensBed = LensBed.WALL,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .pressBounce(source, enabled)
            .alpha(if (enabled) 1f else 0.45f)
            .heightIn(min = 48.dp)
            .lensGlass(CircleShape, bed)
            .clip(CircleShape)
            .clickable(
                interactionSource = source,
                indication = GlassFocusIndication, // the bounce is the press; no ripple on top
                enabled = enabled,
                onClickLabel = onClickLabel,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 22.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = Pal.greenInk)
    }
}

/**
 * A glyph on a small round lens (the Activity timeline badges): the glyph and its colour keep their
 * meaning; the disc is see-through glass with the tone's tint. Decorative.
 */
@Composable
fun LensGlyph(g: Glyph, tone: FrostTone, modifier: Modifier = Modifier, size: Dp = 34.dp, bed: LensBed = LensBed.CARD) {
    Box(
        modifier
            .size(size)
            .lensGlass(CircleShape, bed, tint = tone.tint)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        val ink = tone.ink
        Canvas(Modifier.size(size * 0.58f)) { drawLineGlyph(g, ink, 1.8f) }
    }
}
