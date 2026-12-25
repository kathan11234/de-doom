package com.dedoom.app

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * The dock's glass (Dec 2026, from the "Original refraction" preview): the pill and its droplet are one
 * surface. A lens travels inside the pill with the finger ([Glide]); near the right end the droplet leans in and
 * joins it through a narrow bridge. When something arrives the pill stretches, narrows and lifts, a drop swells
 * out of its right side, the neck pinches off, the pill recoils and the drop bounces once and rests.
 *   DockSize  - where they rest on this screen
 *   DockPose  - their shape at one moment (the droplet's timeline, the motion, and the swap with an open timer)
 *   glassDock - draws them: a shader over the blurred page (Android 13+), or paths on older phones
 * Lengths are in dp from the resting pill's left edge and centre line.
 */

/** The resting sizes: the pill is [w] wide over a [h] high row, starting [x] from the screen's left edge. */
data class DockSize(val x: Float = 0f, val w: Float = 0f, val h: Float = 0f) {
    /** The preview's unit: distances to the drop grow with the pill, up to its usual width. */
    val unit: Float get() = min(w, WIDTH) / 246f
    val r: Float get() = DROP_R * min(1f, unit)
    val dropX: Float get() = w + 41f * unit
    val right: Float get() = dropX + r

    companion object {
        const val WIDTH = 254f
        const val DROP_R = 28.3f

        /** The pill's width on a screen [avail] wide; larger text widens it as far as the drop allows. */
        fun width(avail: Float, fontScale: Float): Float =
            min(max(WIDTH, (4 * PillSim.MIN_TAB * fontScale + 2 * PillSim.PAD).toFloat()), avail - 90f)

        fun x(avail: Float, w: Float): Float = ((avail - w - 86f * min(w, WIDTH) / 246f) / 2f).coerceAtLeast(8f)
    }
}

/**
 * The shape at [t] seconds of the droplet's timeline: from [ABSORB] to 0 a resting drop is drawn back in, from
 * 0 a new one grows and parts, from [REST] on it rests. [swap] 0..1 trades the sizes of pill and drop (an
 * open timer). [g] is the motion under a finger; [press] 0..1 a finger on the drop. [opening] 0..1: the drop turning
 * into the list of notifications ([NoticePose]), whose card takes over from its glass.
 */
class DockPose(s: DockSize, t: Float, swap: Float = 0f, val g: Glide = Glide(), press: Float = 0f, opening: Float = 0f) {
    /** The pill: its two end centres, radius and centre line. */
    val start: Float
    val end: Float
    val rad: Float
    val lift: Float
    /** The drop: its two end centres (the same while round), centre line and radius. */
    val dropL: Float
    val dropR: Float
    val dropY: Float
    val r: Float
    /** Its radius had the list not taken over. */
    val full: Float
    /** Its left end centre, likewise. */
    val fullL: Float
    /** How far apart the two still flow into each other. */
    val blend: Float
    /** How visible the drop's icon is. */
    val face: Float
    /** The drop's icon rides its glass: how large and how far turned (degrees). */
    val faceScale: Float
    val faceTurn: Float
    private val pull: Float
    private val stretch: Float
    private val w = max(s.w, 1f)

    init {
        val u = s.unit
        val round = s.h / 2f + 4f
        var tension = 0f
        var x = s.dropX
        var y = 0f
        var size = s.r
        var join = 0f
        var icon = 1f
        // How much of the leaning in there is: none while the drop is still part of the pill.
        var near = 1f
        var lean = 1f
        if (t < 0f) {
            val q = ease((t - ABSORB) / -ABSORB)
            near = 1f - q
            lean = 1f - q
            x += (s.dropX - 117f * u - x) * q
            size *= 1f - q
            join = 46f * u * sin(PI.toFloat() * q)
            icon = (1f - 2.2f * q).coerceAtLeast(0f)
        } else if (t < REST) {
            val grow = ease((t - .12f) / .59f)
            val release = ease((t - .61f) / .48f)
            val rested = max(0f, t - 1.08f)
            val bounce = sin(rested * 16f) * exp(-rested * 6f)
            val recoil = max(0f, t - .84f)
            tension = ease((t - .08f) / .59f) * (1f - ease((t - .68f) / .32f)) - .66f * sin(recoil * 17f) * exp(-recoil * 6f)
            x += (53f * (grow - 1f) + 64f * (release - 1f) + 8f * bounce) * u
            y = (-7f * grow * (1f - release) + 5f * bounce) * .91f
            size *= ease((t - .1f) / .45f)
            join = 54f * u * (1f - ease((t - .72f) / .25f))
            icon = ease((t - .69f) / .23f)
            near = ease((t - .9f) / .25f)
            lean = ease((t - .85f) / .25f)
        }
        pull = 12f * tension * u
        stretch = 14f * tension * u
        lift = -4f * tension * u
        rad = round - 5.47f * tension
        val link = g.link.coerceIn(0f, 1f) * near * (1f - swap.coerceIn(0f, 1f))
        val relay = g.relay.coerceIn(0f, 1f) * lean * (1f - swap.coerceIn(0f, 1f))
        val swell = g.pulse.coerceIn(-.035f, .2f)
        x -= (10f * link + 2.5f * relay) * u
        y += g.tilt * (4f * relay + 9f * link)
        faceScale = 1f + .5f * swell + .065f * link
        faceTurn = g.drift * relay * 5f
        // Swapped: the pill is a circle on the left, the drop fills the rest.
        val mid = sin(PI.toFloat() * swap.coerceIn(0f, 1f))
        start = rad + pull
        end = max(start, (w - rad + pull + stretch) * (1f - swap) + round * swap)
        dropR = x
        fullL = min(x, x + (2f * round + SWAP_GAP + s.r - x) * swap)
        // Taken over by the list, a wide drop shortens as it thins, so it leaves no line behind.
        dropL = fullL + (x - fullL) * ease(opening / .18f)
        dropY = y
        full = size * (1f + swell + .055f * link) * (1f - .05f * press)
        r = full * (1f - ease(opening / .18f))
        blend = max(join + 9f * u * link, 46f * mid)
        face = icon
    }

    /** How far the pill's own stretch carries a point resting at [x]. */
    fun carry(x: Float): Float = pull + stretch * x / w

    /** How much of the surface at (x, y) is the pill's (1) or the drop's (0), and its signed distance. */
    private fun part(d1: Float, d2: Float) = (.5f + .5f * (d2 - d1) / max(blend, .01f)).coerceIn(0f, 1f)
    fun distance(x: Float, y: Float): Float {
        val b = g.at(x)
        val edge = (min(x + 2f, w + 2f - x) / 22f).coerceIn(0f, 1f)
        val d1 = hypot(x - x.coerceIn(start, end), y - lift - b.y) - rad - b.thickness * (.4f + .6f * edge)
        val d2 = if (r > .01f) hypot(x - x.coerceIn(dropL, dropR), y - dropY) - r else 1000f
        val f = part(d1, d2)
        return d1 * f + d2 * (1f - f) - blend * f * (1f - f)
    }

    /** True while glass joins the two. */
    val joined: Boolean get() {
        if (r <= .01f) return true
        val a = end + rad
        val b = dropL - r
        if (b <= a) return true
        return (0..8).all { distance(a + (b - a) * it / 8f, lift + (dropY - lift) * it / 8f) < 0f }
    }

    /**
     * The outline for phones without the shader: one closed ring of x, y pairs per separate piece. Every
     * column of the shape is one solid run, so its top and bottom are found by halving.
     */
    fun outlines(): List<FloatArray> {
        fun inner(x: Float) = (lift + g.at(x).y).let { if (distance(x, it) <= distance(x, dropY)) it else dropY }
        fun solid(x: Float) = distance(x, inner(x)) < 0f
        fun edge(a: Float, b: Float): Float { // a solid, b not
            var i = a
            var o = b
            repeat(14) { val m = (i + o) / 2f; if (solid(m)) i = m else o = m }
            return i
        }
        fun side(x: Float, dir: Float): Float {
            val c = inner(x)
            var i = 0f
            var o = 60f + rad
            repeat(14) { val m = (i + o) / 2f; if (distance(x, c + dir * m) < 0f) i = m else o = m }
            return c + dir * i
        }
        val out = ArrayList<FloatArray>(2)
        val last = max(end + rad, dropR + r) + 4f + blend / 2f // a joined shape bulges past both
        var x = start - rad - 4f
        var from = Float.NaN
        while (x <= last) {
            val on = solid(x)
            if (on && from.isNaN()) from = edge(x, x - 1.5f)
            if (!on && !from.isNaN()) {
                val to = edge(x - 1.5f, x)
                val cap = min(32f, (to - from) / 2f)
                val flat = ((to - from - 2 * cap) / 4f).roundToInt().coerceAtLeast(1)
                // Close together at the round ends, wide apart along the straight part.
                val xs = (0..10).map { from + cap * (1f - cos(it / 20f * PI.toFloat())) } +
                    (1 until flat).map { from + cap + (to - from - 2 * cap) * it / flat } +
                    (10 downTo 0).map { to - cap * (1f - cos(it / 20f * PI.toFloat())) }
                val ring = FloatArray(xs.size * 4)
                xs.forEachIndexed { i, at ->
                    ring[2 * i] = at; ring[2 * i + 1] = side(at, -1f)
                    val j = 2 * xs.size - 1 - i
                    ring[2 * j] = at; ring[2 * j + 1] = side(at, 1f)
                }
                out += ring
                from = Float.NaN
            }
            x += 1.5f
        }
        return out
    }

    companion object {
        /** From here on the timeline is at rest. */
        const val REST = 2f
        /** A resting drop is drawn back in this long before the next one grows. */
        const val ABSORB = -.26f
        /** Between the pill drawn in to a circle and the open drop. */
        const val SWAP_GAP = 10f

        fun ease(v: Float): Float = v.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
    }
}

/**
 * The preview's draw() for 'prism', on the blurred page. The pill: a lens at [lens].x bends the page behind it,
 * brightens its ring and darkens just outside it. The drop: the page unbent under the same tint, whatever the
 * dock does ([keep], the preview's dropWeight), also while they are joined.
 */
private const val DOCK_AGSL = """
uniform shader content;
uniform float3 org;
uniform float2 size;
uniform float4 pill;
uniform float4 drop;
uniform float4 lens;
uniform float4 focus;
uniform float blend;
uniform float dark;

float bell(float x) { return exp(-x * x); }
float ease(float x) { float v = clamp(x, 0.0, 1.0); return v * v * (3.0 - 2.0 * v); }

half4 main(float2 xy) {
    float2 p = (xy - org.xy) / org.z;
    // The lens's profile at this column (Glide.at).
    float wave = (p.x - lens.x) / lens.y;
    float press = clamp(lens.z, 0.0, 1.12);
    float local = bell(wave * 0.9);
    float hoop = bell((abs(wave) - 0.68) * 4.0);
    float edge = clamp(min(p.x + 2.0, focus.y + 2.0 - p.x) / 22.0, 0.0, 1.0);
    float rad = pill.z + press * (2.0 * local - 1.5 * hoop) * (0.4 + 0.6 * edge);
    float mid = pill.w + clamp(lens.w, -1.0, 1.0) * press * 3.0 * local;
    float slope = 0.12 * press * wave * local;
    float warp = press * (1.25 * local - 0.7 * hoop) * 1.7;

    float2 a = float2(p.x - clamp(p.x, pill.x, pill.y), p.y - mid);
    float2 b = float2(p.x - clamp(p.x, drop.x, drop.y), p.y - drop.z);
    float la = max(length(a), 0.001);
    float lb = max(length(b), 0.001);
    float d1 = la - rad;
    float d2 = drop.w > 0.01 ? lb - drop.w : 1000.0;
    float f = clamp(0.5 + 0.5 * (d2 - d1) / max(blend, 0.01), 0.0, 1.0);
    float dist = mix(d2, d1, f) - blend * f * (1.0 - f);
    if (dist > 18.0) return half4(0.0);
    float shade = mix(0.085, 0.15, dark) * exp(-max(0.0, dist - p.y * 0.11) / 6.0) * (1.0 - smoothstep(12.0, 18.0, dist));
    float cover = clamp(0.5 - dist * org.z, 0.0, 1.0);
    if (cover <= 0.0) return half4(0.0, 0.0, 0.0, half(shade));
    float inside = min(dist, 0.0);
    float rim = exp(inside / 5.0);
    float3 here = float3(content.eval(xy).rgb);

    float keep = drop.w > 0.01 ? max(1.0 - f, ease((drop.w - lb) / 5.0)) : 0.0;
    float low = clamp(0.5 + 0.5 * b.y / max(drop.w, 1.0), 0.0, 1.0);
    float dropVeil = mix(mix(0.54, 0.27, low), mix(0.105, 0.045, low), dark) + 0.075 * rim * (1.0 - low);
    float3 color = mix(here, float3(1.0), dropVeil);

    if (keep < 1.0) {
        float2 n = float2(a.x / la - slope * a.y / la, a.y / la);
        float offset = p.x - focus.x;
        float on = clamp(press, 0.0, 1.0);
        float light = bell(offset / (lens.y * 0.52)) * (1.0 - on) * focus.z;
        float2 bend = float2(clamp(offset, -80.0, 80.0), a.y) * f * (0.1 * light + 0.25 * warp);
        float away = length(float2(wave, a.y * 31.0 / (44.0 * pill.z)));
        float ring = on * bell((away - 0.84) * 7.0);
        float ripple = on * bell((away - 1.17) * 7.0);
        float turn = f * (ring - 0.7 * ripple);
        bend += float2(wave * 22.0, a.y * 0.45) * turn;
        float caustic = f * (0.29 * ring - 0.12 * ripple) * clamp(0.65 - 0.35 * a.y / pill.z, 0.0, 1.0);
        float dim = 1.0 - f * (0.14 * ring + 0.055 * ripple);
        // Eased along the centre line, where the edge's direction flips.
        float2 from = xy - (n * smoothstep(0.0, 7.0, la) * (3.0 + 16.0 * rim) + bend) * org.z;
        float3 glass = mix(here, float3(content.eval(clamp(from, float2(1.0), size - 1.0)).rgb), 0.9);
        float high = clamp(0.5 + 0.5 * a.y / rad, 0.0, 1.0);
        float veil = mix(mix(0.54, 0.27, high), mix(0.105, 0.045, high), dark);
        float lit = clamp(0.32 - 0.65 * n.y + 0.14 * n.x, 0.0, 1.0) * rim * mix(0.19, 0.15, dark);
        float line = inside + 1.5;
        float gloss = clamp(0.32 - 0.68 * n.y + 0.14 * n.x, 0.0, 1.0) * exp(-line * line / 3.0) * mix(0.13, 0.09, dark);
        float white = clamp(veil + lit + gloss + f * (0.11 * light + 0.055 * warp), 0.0, 1.0);
        color = mix(clamp(mix(glass, float3(1.0), white + caustic) * dim, 0.0, 1.0), color, keep);
    }
    return half4(half3(color * cover), half(cover + shade * (1.0 - cover)));
}
"""

/** Blur of the page under the glass: enough to keep the labels readable over text. */
private const val PAGE_BLUR_DP = 4f
private const val MARGIN_DP = 48f

/** Skia turns a RenderEffect's blur radius into sigma = 0.57735 r + 0.5. */
private fun blurRadius(sigma: Float): Float = ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.1f)

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun refraction(rs: RuntimeShader, u: FloatArray, blur: Float): androidx.compose.ui.graphics.RenderEffect {
    rs.setFloatUniform("org", u[0], u[1], u[2])
    rs.setFloatUniform("size", u[3], u[4])
    rs.setFloatUniform("pill", u[5], u[6], u[7], u[8])
    rs.setFloatUniform("drop", u[9], u[10], u[11], u[12])
    rs.setFloatUniform("lens", u[13], u[14], u[15], u[16])
    rs.setFloatUniform("focus", u[17], u[18], u[19], 0f)
    rs.setFloatUniform("blend", u[20])
    rs.setFloatUniform("dark", u[21])
    return android.graphics.RenderEffect.createChainEffect(
        android.graphics.RenderEffect.createRuntimeShaderEffect(rs, "content"),
        android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP),
    ).asComposeRenderEffect()
}

/**
 * Draws the glass of [pose], resting where [rest] says; [lens] 0..1 is how much of the light on the chosen tab
 * shows. The centre line is this node's. All of it is read while drawing, so moving never recomposes.
 */
@Composable
internal fun Modifier.glassDock(
    backdrop: Backdrop?,
    pill: PillState,
    rest: () -> DockSize,
    pose: () -> DockPose,
    lens: () -> Float,
): Modifier {
    val pane = rememberGraphicsLayer()
    val sampler = remember { LensSampler() }
    val paint = remember { android.graphics.Paint() }
    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && lensShadersSupported) runCatching { RuntimeShader(DOCK_AGSL) }.getOrNull() else null
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    return this
        .onGloballyPositioned { origin = it.positionInRoot() }
        .drawWithCache {
            val d = density
            val m = MARGIN_DP.dp.toPx()
            val dark = Look.dark.value
            val blur = blurRadius(PAGE_BLUR_DP * d)
            if (backdrop != null) {
                if (shader == null) pane.renderEffect = BlurEffect(blur, blur, TileMode.Clamp)
                pane.clip = true
                val at = backdrop.origin - origin + Offset(m, m)
                pane.record(this, layoutDirection, IntSize((size.width + 2 * m).roundToInt(), (size.height + 2 * m).roundToInt())) {
                    translate(at.x, at.y) { drawLayer(backdrop.layer) }
                }
            }
            val path = Path()
            var u = FloatArray(0)
            val veil = if (dark) listOf(Color.White.copy(alpha = .105f), Color.White.copy(alpha = .045f))
            else listOf(Color.White.copy(alpha = .54f), Color.White.copy(alpha = .27f))
            val shade = Color.Black.copy(alpha = if (dark) .3f else .17f)
            onDrawBehind {
                pill.tick.intValue // redraw every animation frame
                val s = rest()
                if (s.w <= 0f) return@onDrawBehind
                val p = pose()
                val cy = size.height / 2f
                val x0 = s.x * d
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backdrop != null && shader != null) {
                    val now = floatArrayOf(
                        m + x0, m + cy, d, size.width + 2 * m, size.height + 2 * m,
                        p.start, p.end, p.rad, p.lift, p.dropL, p.dropR, p.dropY, p.r,
                        p.g.finger, p.g.cell, p.g.pressure * lens(), p.g.tilt,
                        p.g.focus + p.carry(p.g.focus), s.w, lens(), p.blend, if (dark) 1f else 0f,
                    )
                    if (!now.contentEquals(u)) {
                        u = now
                        pane.renderEffect = refraction(shader, now, blur)
                    }
                    translate(-m, -m) { drawLayer(pane) }
                } else {
                    if (backdrop == null && BgMotion.live) BgMotion.frame.intValue
                    path.rewind()
                    for (ring in p.outlines()) {
                        for (i in ring.indices step 2) {
                            val px = x0 + ring[i] * d
                            val py = cy + ring[i + 1] * d
                            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                        }
                        path.close()
                    }
                    drawLensShadow(path, 9.dp, 4.dp, shade, paint)
                    clipPath(path) {
                        if (backdrop != null) translate(-m, -m) { drawLayer(pane) }
                        else inset(-m, -m, -m, -m) { sampler.draw(this, origin - Offset(m, m), 0f, null, dark) }
                        drawPath(path, Brush.verticalGradient(veil, cy - p.rad * d, cy + p.rad * d))
                        paintLens(p, lens(), x0, cy)
                    }
                    val b = path.getBounds()
                    drawLensEdges(path, dark, topLeft = b.topLeft, extent = b.size)
                }
            }
        }
}

/**
 * The lens where there is no shader: the light on the chosen tab, and while a finger holds it a bright ring with a
 * dark one just outside. Only on the pill: it stops where the drop begins.
 */
private fun DrawScope.paintLens(p: DockPose, on: Float, x0: Float, cy: Float) {
    val g = p.g
    val press = g.pressure.coerceIn(0f, 1f) * on
    val until = if (p.r > .01f) min(p.end + p.rad, (p.end + p.rad + p.dropL - p.r) / 2f) else p.end + p.rad
    val right = x0 + until * density
    val c = cy + p.lift * density
    // The glass is taller than this node: clip sideways only (the caller clips to its outline).
    val m = MARGIN_DP * density
    clipRect(-m, -m, right, size.height + m) {
        val rest = (1f - press) * on
        if (rest > 0f) {
            val x = x0 + (g.focus + p.carry(g.focus)) * density
            val half = g.cell * density
            val glow = (0..8).map { i -> i / 8f to Color.White.copy(alpha = .11f * rest * Glide.bell((i / 4f - 1f) / .52f)) }
            drawRect(Brush.horizontalGradient(*glow.toTypedArray(), startX = x - half, endX = x + half), Offset(-m, -m), Size(size.width + 2 * m, size.height + 2 * m))
        }
        if (press > 0f) {
            val x = x0 + g.finger * density
            val reach = 1.6f * g.cell * density
            // Out to 1.6 tabs: light around .84, shade around 1.17 (the shader's ring and ripple).
            val stops = (0..16).map { i ->
                val r = i / 10f
                val light = .29f * Glide.bell((r - .84f) * 5f) + .09f * Glide.bell(r * .9f)
                val dim = .16f * Glide.bell((r - 1.17f) * 6f)
                i / 16f to if (light >= dim) Color.White.copy(alpha = (light - dim) * .6f * press) else Color.Black.copy(alpha = (dim - light) * press)
            }
            // As flat as the shader's: one tab across is 44 of 31 dp down.
            withTransform({ scale(1f, 44f * p.rad / 31f / g.cell, Offset(x, c)) }) {
                drawCircle(Brush.radialGradient(*stops.toTypedArray(), center = Offset(x, c), radius = reach), reach, Offset(x, c))
            }
        }
    }
}
