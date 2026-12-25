package com.dedoom.app

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.floor

// ============================== Smoked Ice (0.3.3) ==============================
// The live wallpaper: frost over a dark base. Dark look: graphite and slate-blue frost over deep
// graphite. Light look: pearl frost over cool slate. The frost flows on its own: two soft cloud layers
// drift in different directions and a warp field, drifting faster still, bends them, so the texture
// itself keeps changing shape, visibly within a few seconds (seamless tiles: no loop, no reset). A swipe
// deforms the frost as one continuous surface along the finger (wiped clear at the finger, pushed aside
// at its edges, refrosting behind it: see FrostField). Buttons and toggles only move the smoke that is
// there: a pressed button pushes it around its edge, a toggle's thumb nudges it along (see BgMotion,
// which owns the reactions and the clock).
//
// Android 13+: one AGSL shader draws it, behind the screen and (as the refraction input) inside every
// lens glass, so the glass always shows exactly the frost behind it. Older phones, reduced motion and
// the other screens (alarm, wake check, lock): the same frost as a still picture (WallCache).
// Nothing in the foreground moves; only the wallpaper does.

internal object SmokedIce {
    /** Noise tiles: [TILE]² texels, seamless, values 0..1. */
    private const val TILE = 128

    /** Layer A spans this many screen widths per tile, layer B a little less: two scales of cloud. */
    private const val SPAN_A = 2.1f
    private const val SPAN_B = 1.3f

    /** The warp field spans this many screen widths per tile; it bends both layers by up to ±WARP/2. */
    private const val SPAN_W = 1.6f
    private const val WARP = 170f // dp

    /**
     * Drift in dp per second (layer A, layer B): slow, but clearly moving within a few seconds, in
     * different directions. (0.3.4 drifted at about half this and read as a still picture.)
     */
    private const val VAX = 26f
    private const val VAY = -10f
    private const val VBX = -20f
    private const val VBY = 15f
    /** The warp field's two components drift faster, so the clouds' shapes keep visibly changing. */
    private const val VW1X = 34f
    private const val VW1Y = 44f
    private const val VW2X = -42f
    private const val VW2Y = 26f

    /** How far a swipe pushes the frost aside at the edges of its path (dp per unit of slope). */
    private const val PUSH = 60f

    /** Pushes on the smoke (buttons, toggles, taps) the shader knows about at once. */
    const val MAX_PUSHES = 4

    /** Pushes fade out this far (dp) from the screen's edges, and never move the smoke more than MAX_MOVE. */
    private const val EDGE = 56f
    private const val MAX_MOVE = 30f

    private class Look(val base0: Color, val base1: Color, val lo: Color, val hi: Color)

    // Dark: graphite with slate-blue frost over a deep graphite base (what a clearing shows).
    private val DARK = Look(Color(0xFF0D1115), Color(0xFF090C0F), Color(0xFF262D34), Color(0xFF5D6D7C))
    // Light: pearl frost over cool slate.
    private val LIGHT = Look(Color(0xFF8C9DB0), Color(0xFF7D8FA3), Color(0xFFCDD5DE), Color(0xFFF1F3F6))

    private fun look(dark: Boolean) = if (dark) DARK else LIGHT

    // ---------------------------------------------------------------- noise

    private val noiseA: FloatArray by lazy { fbm(TILE, 11, 4) }
    private val noiseB: FloatArray by lazy { fbm(TILE, 47, 4) }

    /** Seamless value-noise fbm, [octaves] octaves from 4 cells per tile, stretched to 0..1. */
    private fun fbm(n: Int, seed: Int, octaves: Int): FloatArray {
        val out = FloatArray(n * n)
        var amp = 1f
        var cells = 4
        for (o in 0 until octaves) {
            val lattice = FloatArray(cells * cells) { i -> hash(i % cells, i / cells, seed * 31 + o) }
            val step = cells.toFloat() / n
            for (y in 0 until n) {
                val fy = y * step
                val y0 = floor(fy).toInt()
                val ty = smooth(fy - y0)
                val r0 = (y0 % cells) * cells
                val r1 = ((y0 + 1) % cells) * cells
                for (x in 0 until n) {
                    val fx = x * step
                    val x0 = floor(fx).toInt()
                    val tx = smooth(fx - x0)
                    val c0 = x0 % cells
                    val c1 = (x0 + 1) % cells
                    val top = lattice[r0 + c0] + (lattice[r0 + c1] - lattice[r0 + c0]) * tx
                    val bot = lattice[r1 + c0] + (lattice[r1 + c1] - lattice[r1 + c0]) * tx
                    out[y * n + x] += (top + (bot - top) * ty) * amp
                }
            }
            amp *= 0.5f
            cells *= 2
        }
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (v in out) { if (v < lo) lo = v; if (v > hi) hi = v }
        val k = if (hi > lo) 1f / (hi - lo) else 1f
        for (i in out.indices) out[i] = (out[i] - lo) * k
        return out
    }

    private fun smooth(t: Float) = t * t * t * (t * (t * 6f - 15f) + 10f)

    private fun hash(x: Int, y: Int, s: Int): Float {
        var h = x * 374761393 + y * 668265263 + s * 1274126177
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFFFF) / 16777215f
    }

    private fun bitmapOf(v: FloatArray): Bitmap {
        val px = IntArray(v.size) { i ->
            val g = (v[i] * 255f + 0.5f).toInt().coerceIn(0, 255)
            (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        return Bitmap.createBitmap(px, TILE, TILE, Bitmap.Config.ARGB_8888)
    }

    /** Bilinear, wrapping sample of a tile at texel coordinates. */
    private fun sample(t: FloatArray, u: Float, v: Float): Float {
        val fu = u - floor(u / TILE) * TILE
        val fv = v - floor(v / TILE) * TILE
        val x0 = fu.toInt().coerceIn(0, TILE - 1)
        val y0 = fv.toInt().coerceIn(0, TILE - 1)
        val x1 = (x0 + 1) % TILE
        val y1 = (y0 + 1) % TILE
        val ax = fu - x0
        val ay = fv - y0
        val a = t[y0 * TILE + x0] + (t[y0 * TILE + x1] - t[y0 * TILE + x0]) * ax
        val b = t[y1 * TILE + x0] + (t[y1 * TILE + x1] - t[y1 * TILE + x0]) * ax
        return a + (b - a) * ay
    }

    // ---------------------------------------------------------------- the frost (shared formula)

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * The still frost for a [w]×[h] px wallpaper, at time zero and with no clearings: drawn into a
     * quarter-size bitmap with the shader's own formula, then scaled up (the frost is soft).
     */
    fun drawStill(scope: DrawScope, dark: Boolean) = with(scope) {
        val w = size.width
        val h = size.height
        if (w < 1f || h < 1f) return
        val q = 4
        val bw = (w / q).toInt().coerceAtLeast(1)
        val bh = (h / q).toInt().coerceAtLeast(1)
        val sa = TILE / (SPAN_A * w)
        val sb = TILE / (SPAN_B * w)
        val sw = TILE / (SPAN_W * w)
        val warp = WARP * density
        val lk = look(dark)
        val px = IntArray(bw * bh)
        for (y in 0 until bh) {
            val py = y * q + q / 2f
            val under = lerpColor(lk.base0, lk.base1, (py / h).coerceIn(0f, 1f))
            for (x in 0 until bw) {
                val pxx = x * q + q / 2f
                val qx = pxx + (sample(noiseA, pxx * sw, py * sw) - 0.5f) * warp
                val qy = py + (sample(noiseB, pxx * sw, py * sw) - 0.5f) * warp
                val n = sample(noiseA, qx * sa, qy * sa) * 0.62f + sample(noiseB, qx * sb, qy * sb) * 0.38f
                val d = smoothstep(0.28f, 0.80f, n)
                val frost = lerpColor(lk.lo, lk.hi, d)
                val c = lerpArgb(under, frost, 0.86f + 0.14f * d)
                px[y * bw + x] = c
            }
        }
        val bmp = Bitmap.createBitmap(px, bw, bh, Bitmap.Config.ARGB_8888)
        drawIntoCanvas(scope, bmp)
        bmp.recycle()
    }

    private fun drawIntoCanvas(scope: DrawScope, bmp: Bitmap) {
        val c = scope.drawContext.canvas.nativeCanvas
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(bmp, null, android.graphics.RectF(0f, 0f, scope.size.width, scope.size.height), paint)
    }

    private fun lerpColor(a: Color, b: Color, t: Float): Int =
        lerpArgb(argb(a), argb(b), t)

    private fun argb(c: Color): Int {
        val r = (c.red * 255f + 0.5f).toInt()
        val g = (c.green * 255f + 0.5f).toInt()
        val b = (c.blue * 255f + 0.5f).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun lerpArgb(a: Int, b: Int, t: Float): Int {
        val r = ((a shr 16 and 0xFF) + ((b shr 16 and 0xFF) - (a shr 16 and 0xFF)) * t).toInt()
        val g = ((a shr 8 and 0xFF) + ((b shr 8 and 0xFF) - (a shr 8 and 0xFF)) * t).toInt()
        val bl = ((a and 0xFF) + ((b and 0xFF) - (a and 0xFF)) * t).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }

    /** What a clearing shows on older phones (drawn as soft discs over the still frost). */
    fun underColor(dark: Boolean): Color = look(dark).base0

    // ---------------------------------------------------------------- the live shader

    /** True when the live wallpaper can run here (Android 13+ and the shader compiled). */
    val supported: Boolean by lazy {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runCatching { RuntimeShader(FROST_AGSL) }.isSuccess
    }

    private data class Moment(val frame: Int, val w: Float, val h: Float, val dark: Boolean, val t: Float, val density: Float, val wipe: Int)
    /** What [shader]'s uniforms were last set for. */
    private var at: Moment? = null
    private var shader: RuntimeShader? = null
    private var brush: ShaderBrush? = null
    private val pushA = FloatArray(MAX_PUSHES * 4)
    private val pushB = FloatArray(MAX_PUSHES * 4)
    private val pushC = FloatArray(MAX_PUSHES * 4)
    private val boxBuf = FloatArray(4)
    private var wipeVersion = -1
    private val emptyWipe: BitmapShader by lazy {
        BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLACK) },
            Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    /**
     * The frost shader with this moment's uniforms: [w] is the wallpaper's width in px (the cloud
     * scale), [t] seconds of drift, [density] px per dp. Coordinates are wallpaper pixels. One shared
     * instance: the background and every lens glass read the same state in the same frame.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun shader(w: Float, h: Float, dark: Boolean, t: Float, density: Float): RuntimeShader {
        // Every glass on the screen asks in the same frame: the numbers are worked out for the first one only.
        val frame = androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { BgMotion.frame.intValue }
        val now = Moment(frame, w, h, dark, t, density, BgMotion.wipeVersion)
        shader?.let { if (now == at) return it }
        at = now
        val rs = shader ?: RuntimeShader(FROST_AGSL).also {
            it.setInputShader("noiseA", tileShader(noiseA))
            it.setInputShader("noiseB", tileShader(noiseB))
            it.setInputShader("wipe", emptyWipe)
            wipeVersion = -1
            shader = it
            brush = ShaderBrush(it)
        }
        val ww = w.coerceAtLeast(1f)
        val sa = TILE / (SPAN_A * ww)
        val sb = TILE / (SPAN_B * ww)
        val sw = TILE / (SPAN_W * ww)
        rs.setFloatUniform("scaleA", sa)
        rs.setFloatUniform("scaleB", sb)
        rs.setFloatUniform("scaleW", sw)
        rs.setFloatUniform("warp", WARP * density)
        rs.setFloatUniform("offW1", wrap(-VW1X * density * t * sw), wrap(-VW1Y * density * t * sw))
        rs.setFloatUniform("offW2", wrap(-VW2X * density * t * sw), wrap(-VW2Y * density * t * sw))
        // Offsets in texels, wrapped so they stay small (float precision over long sessions).
        rs.setFloatUniform("offA", wrap(-VAX * density * t * sa), wrap(-VAY * density * t * sa))
        rs.setFloatUniform("offB", wrap(-VBX * density * t * sb), wrap(-VBY * density * t * sb))
        val lk = look(dark)
        rs.setFloatUniform("base0", lk.base0.red, lk.base0.green, lk.base0.blue)
        rs.setFloatUniform("base1", lk.base1.red, lk.base1.green, lk.base1.blue)
        rs.setFloatUniform("frostLo", lk.lo.red, lk.lo.green, lk.lo.blue)
        rs.setFloatUniform("frostHi", lk.hi.red, lk.hi.green, lk.hi.blue)
        rs.setFloatUniform("height", h.coerceAtLeast(1f))
        val gain = BgMotion.fill(pushA, pushB, pushC, boxBuf)
        rs.setFloatUniform("pushA", pushA)
        rs.setFloatUniform("pushB", pushB)
        rs.setFloatUniform("pushC", pushC)
        rs.setFloatUniform("width", ww)
        rs.setFloatUniform("edge", EDGE * density)
        rs.setFloatUniform("maxMove", MAX_MOVE * density)
        rs.setFloatUniform("box", boxBuf)
        rs.setFloatUniform("wipeGain", gain)
        rs.setFloatUniform("wipeScale", 1f / BgMotion.wipeCell)
        rs.setFloatUniform("push", PUSH * density)
        // A new picture of the swipe's field: a new shader over it (a bitmap's picture is fixed when
        // its shader is made). BgMotion rotates three bitmaps, so this one is never being rewritten.
        val v = BgMotion.wipeVersion
        if (v != wipeVersion) {
            wipeVersion = v
            val b = BgMotion.wipeBitmap
            rs.setInputShader(
                "wipe",
                if (b == null) emptyWipe else BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    filterMode = BitmapShader.FILTER_MODE_LINEAR
                },
            )
        }
        return rs
    }

    /** [shader] as a brush for drawing the background. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun brush(w: Float, h: Float, dark: Boolean, t: Float, density: Float): ShaderBrush {
        shader(w, h, dark, t, density)
        return brush!!
    }

    private fun wrap(v: Float) = v - floor(v / TILE) * TILE

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun tileShader(v: FloatArray): BitmapShader =
        BitmapShader(bitmapOf(v), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        }
}

/**
 * Coordinates are wallpaper pixels. The frost: two cloud layers sampled through a drifting warp field
 * (so the shapes flow), covering nearly all of the base, a little thinner in the cloud valleys for
 * depth. Buttons, toggles and taps move it: each push displaces where the frost is read from, around a
 * capsule (segment centre, half segment; peak distance, reach, size, curl; direction, along), so the
 * smoke itself is carried out around a button's edge, curling as it goes, or along a toggle thumb's
 * way, fading to nothing within the control's surroundings and well inside the screen's edges, with no
 * fold (every rise is gentler than the smoke can follow). A swipe is one field ([FrostField], one value per cell, linearly filtered, so it is one
 * smooth surface with no circles or seams in it): it wipes the frost clear where it is strong, and
 * along its slope pushes the frost texture outward, with a faint rim of piled frost at the edge, so the
 * frost itself looks deformed around the finger's path. Overlaps take the stronger, never the sum.
 */
private const val FROST_AGSL = """
uniform shader noiseA;
uniform shader noiseB;
uniform shader wipe;
uniform float scaleA;
uniform float scaleB;
uniform float scaleW;
uniform float warp;
uniform float2 offA;
uniform float2 offB;
uniform float2 offW1;
uniform float2 offW2;
uniform half3 base0;
uniform half3 base1;
uniform half3 frostLo;
uniform half3 frostHi;
uniform float height;
uniform float4 pushA[4];
uniform float4 pushB[4];
uniform float4 pushC[4];
uniform float width;
uniform float edge;
uniform float maxMove;
uniform float4 box;
uniform float wipeGain;
uniform float wipeScale;
uniform float push;

// How the pushes move the smoke at [p]: the smoke shown here comes from p minus this.
float2 pushed(float2 p) {
    float2 disp = float2(0.0);
    for (int i = 0; i < 4; i++) {
        float4 b = pushB[i];
        if (b.z > 0.05) {
            float4 a = pushA[i];
            float4 k = pushC[i];
            float2 rel = p - a.xy;
            float2 h = a.zw;
            float t = clamp(dot(rel, h) / max(dot(h, h), 0.0001), -1.0, 1.0);
            float2 v = rel - h * t;
            float r = length(v);
            float outer = b.x + b.y;
            if (r < outer) {
                float fall = 1.0 - smoothstep(b.x, outer, r);
                float2 n;
                float m;
                if (k.z > 0.5) {
                    // A toggle: the smoke along the thumb's way moves with it.
                    n = k.xy;
                    m = fall;
                } else {
                    // A button: outward from its outline, rising gently from its middle to just past the edge.
                    n = r > 0.001 ? v / r : float2(0.0);
                    m = smoothstep(0.0, b.x, r) * fall;
                }
                float cs = cos(b.w);
                float sn = sin(b.w);
                disp += float2(n.x * cs - n.y * sn, n.x * sn + n.y * cs) * (b.z * m);
            }
        }
    }
    float len = length(disp);
    if (len < 0.01) return float2(0.0);
    disp *= min(1.0, maxMove / len);
    float e = min(min(p.x, width - p.x), min(p.y, height - p.y));
    return disp * smoothstep(0.0, edge, e);
}

half4 main(float2 p) {
    float m = 0.0;
    float2 g = float2(0.0);
    if (wipeGain > 0.0 && p.x > box.x && p.y > box.y && p.x < box.z && p.y < box.w) {
        float2 u = p * wipeScale;
        float m0 = wipe.eval(u).r;
        // The field's slope (central differences over about a cell and a half): the frost is pushed
        // away from where it is wiped most, so its texture bends around the finger's path.
        g = float2(wipe.eval(u + float2(1.5, 0.0)).r - wipe.eval(u - float2(1.5, 0.0)).r,
                   wipe.eval(u + float2(0.0, 1.5)).r - wipe.eval(u - float2(0.0, 1.5)).r) * (0.5 * wipeGain);
        m = m0 * wipeGain;
    }
    // The smoke a button or toggle pushed: read from where it came from.
    float2 s = p - pushed(p);
    float2 w = float2(noiseA.eval(s * scaleW + offW1).r, noiseB.eval(s * scaleW + offW2).r) - 0.5;
    // Show here the frost from nearer the path: it looks pushed outward and piled at the edge.
    float2 q = s + w * warp + g * push;
    half a = noiseA.eval(q * scaleA + offA).r;
    half b = noiseB.eval(q * scaleB + offB).r;
    half n = a * 0.62 + b * 0.38;
    half d = smoothstep(0.28, 0.80, n);
    half3 frost = mix(frostLo, frostHi, d);
    // A faint rim of piled-up frost along the edge of the wiped path.
    half rim = half(smoothstep(0.0, 0.20, m) * (1.0 - smoothstep(0.22, 0.62, m)));
    frost = mix(frost, frostHi, rim * 0.22);
    half cover = 0.86 + 0.14 * d;
    // Wiped where the field is strong, down to a thin veil of frost (it is the same frost, thinned
    // and pushed aside, not a hole): open down to about 0.7, then closing smoothly.
    float c = smoothstep(0.04, 0.70, m) * 0.86;
    half3 under = mix(base0, base1, half(clamp(p.y / height, 0.0, 1.0)));
    return half4(mix(under, frost, cover * (1.0 - half(c))), 1.0);
}
"""
