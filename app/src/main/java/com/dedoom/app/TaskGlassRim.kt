package com.dedoom.app

import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// A decorative pass only. It samples the space wallpaper asset, never app text or modal contents.
// The opaque Material sheet remains underneath on older devices and software canvases.
@Composable
internal fun TaskGlassRim(modifier: Modifier) {
    if (Build.VERSION.SDK_INT >= 33) TaskGlassRim33(modifier)
}

@RequiresApi(33)
@Composable
private fun TaskGlassRim33(modifier: Modifier) {
    val resources = LocalContext.current.resources
    val bitmap = remember(resources) { BitmapFactory.decodeResource(resources, R.drawable.space_wallpaper) }
        ?: return
    Box(modifier.drawWithCache {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@drawWithCache onDrawBehind {}
        val radius = minOf(28.dp.toPx(), w / 2f, h / 2f)
        val scale = maxOf(w / bitmap.width, h / bitmap.height)
        val texture = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        texture.setLocalMatrix(Matrix().apply {
            setScale(scale, scale)
            postTranslate((w - bitmap.width * scale) / 2f, (h - bitmap.height * scale) * 0.67f)
        })
        val paint = runCatching {
            val lens = RuntimeShader(TASK_GLASS_RIM)
            lens.setInputShader("wallpaper", texture)
            lens.setFloatUniform("panel", w, h)
            lens.setFloatUniform("radius", radius)
            lens.setFloatUniform("band", 24.dp.toPx())
            lens.setFloatUniform("strength", 16.dp.toPx())
            Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = lens }
        }.getOrNull()
        onDrawBehind {
            val canvas = drawContext.canvas.nativeCanvas
            if (paint != null && canvas.isHardwareAccelerated) {
                canvas.drawRect(0f, 0f, w, h, paint)
            }
        }
    })
}

// Rounded-corner distance supplies a rim normal; a tight falloff leaves the middle quiet.
private const val TASK_GLASS_RIM = """
    uniform shader wallpaper;
    uniform float2 panel;
    uniform float radius;
    uniform float band;
    uniform float strength;

    half4 main(float2 p) {
        float2 a = float2(clamp(p.x, radius, panel.x - radius), max(p.y, radius));
        float2 v = p - a;
        float l = length(v);
        float depth = radius - l;
        if (depth < 0.0) return half4(0.0);
        float rim = 1.0 - smoothstep(0.0, band, depth);
        float2 normal = v / max(l, 1.0);
        half3 sky = wallpaper.eval(p - normal * (strength * rim * rim)).rgb;
        float specular = (1.0 - smoothstep(0.0, 3.5, depth)) * (0.5 + 0.5 * max(-normal.y, 0.0));
        float alpha = rim * 0.62;
        half3 color = mix(sky, half3(0.62, 0.78, 0.95), half(specular * 0.30));
        return half4(color * half(alpha), half(alpha));
    }
"""
