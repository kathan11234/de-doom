package com.dedoom.app

import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

// ============================== Space Glass ==============================
// The approved Space Glass look: the supplied space wallpaper behind every screen, navy
// translucent cards with a thin icy rim, readable labels, and the mint primary action.
//
// The wallpaper is drawn on the content side only. The main screen also records it, with the
// content, for the dock (which shows it through its glass) and tells the lens glass where it is.

/** The earlier Charcoal page colour: still the base of the test-build scenes (DockLab). */
internal val DockBaseColor = Color(0xFF121110)

/** The old navy, kept for the lock overlay (plain Android views), which keeps the space wallpaper. */
private val SpaceNavy = Color(0xFF070D18)
/** Page base behind everything (the liquid glass wallpaper covers it). */
val SpaceDeep: Color get() = Pal.dialog
/** Small labels on cards (liquid glass look: see Pal). */
val SpaceLabel: Color get() = Pal.label
/** Opaque surface for dialogs, sheets and menus (nothing shows through them). */
val SpaceDialog: Color get() = Pal.dialog

/** Text on the liquid glass wallpaper needs no shadow: kept as a no-op so callers stay unchanged. */
val SpaceTextShadow = Shadow(Color.Transparent, Offset.Zero, 0f)

/** The supplied space wallpaper, cropped to fill, with a navy scrim (the lock overlay only). */
fun DrawScope.drawSpaceWallpaper(image: ImageBitmap) {
    drawRect(SpaceNavy)
    val (src, srcSize) = cropFor(image.width, image.height, size.width, size.height)
    drawImage(
        image,
        srcOffset = src,
        srcSize = srcSize,
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        filterQuality = FilterQuality.Medium,
    )
    // Light scrim overall, a little more where the title sits.
    drawRect(SpaceNavy.copy(alpha = 0.16f))
    drawRect(
        Brush.verticalGradient(
            0f to SpaceNavy.copy(alpha = 0.40f),
            0.22f to SpaceNavy.copy(alpha = 0f),
            endY = size.height,
        )
    )
}

/** Centre crop of an image of [w]×[h] for a [dw]×[dh] box: (top-left, size) in image pixels. */
private fun cropFor(w: Int, h: Int, dw: Float, dh: Float): Pair<IntOffset, IntSize> {
    if (dw <= 0f || dh <= 0f) return IntOffset.Zero to IntSize(w, h)
    val scale = maxOf(dw / w, dh / h)
    val cw = (dw / scale).roundToInt().coerceIn(1, w)
    val ch = (dh / scale).roundToInt().coerceIn(1, h)
    return IntOffset((w - cw) / 2, (h - ch) / 2) to IntSize(cw, ch)
}

/**
 * The main screen's backdrop: the liquid glass wallpaper under the content. It also tells the lens
 * glass where the wallpaper is ([WallFrame]), and, when the dock blurs ([backdrop] not null), records
 * the wallpaper and the content once into the dock's [Backdrop], then draws that recording, so the
 * dock shows exactly what is behind it (0.3.1: the real wallpaper, no longer the old dark page).
 */
@Composable
fun Modifier.spaceBackdrop(backdrop: Backdrop?): Modifier {
    val dark = Look.dark.value
    return this
        .onGloballyPositioned {
            WallFrame.set(it)
            if (backdrop != null) backdrop.origin = it.positionInRoot()
        }
        .drawWithContent {
            // 0.3.3: the Smoked Ice wallpaper (BgMotion, SmokedIce): live frost while the app is visible,
            // a still picture with reduced motion or on older phones. Read here, so each wallpaper frame
            // redraws only this backdrop (the tabs are layers of their own).
            BgMotion.frame.intValue
            val d = Density(density, fontScale)
            val origin = WallFrame.origin
            val wall: DrawScope.() -> Unit = {
                val img = if (BgMotion.live) null else WallCache.get(size.width.roundToInt(), size.height.roundToInt(), dark, d)
                BgMotion.drawWall(this, img, dark, origin, d.density)
            }
            if (backdrop != null) {
                backdrop.layer.record {
                    wall()
                    this@drawWithContent.drawContent()
                }
                drawLayer(backdrop.layer)
            } else {
                wall()
                drawContent()
            }
        }
}

/** Draws the liquid glass wallpaper behind this element (alarm, wake check, PIN, update screen). */
@Composable
fun Modifier.spaceWallpaper(): Modifier {
    val dark = Look.dark.value
    return drawBehind { drawLookBackground(dark) }
}

/** Full-screen wallpaper behind [content]. */
@Composable
fun SpaceBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxSize().spaceWallpaper(), content = content)
}

/**
 * A centred navy hero card for a one-thing screen (alarm, wake check): fills the width up to 560 dp
 * and sits in the middle of the space left by [padding].
 */
@Composable
fun Modifier.spaceHeroScreen(): Modifier = this
    .fillMaxSize()
    .padding(20.dp)
    .wrapContentSize(Alignment.Center)
    .widthIn(max = 560.dp)
    .fillMaxWidth()
    .tideHero(0.3f)
    .padding(horizontal = 24.dp, vertical = 28.dp)

/**
 * The wallpaper for the lock overlay (plain Android views): cropped to fill, with the same scrim
 * plus a darker veil so the lock text stays readable. Decoded once and shared.
 */
class SpaceWallDrawable(res: Resources) : Drawable() {
    private val bitmap: Bitmap = cached ?: BitmapFactory.decodeResource(res, R.drawable.space_wallpaper).also { cached = it }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val veil = Paint()
    private val src = Rect()

    override fun onBoundsChange(bounds: Rect) {
        val (o, s) = cropFor(bitmap.width, bitmap.height, bounds.width().toFloat(), bounds.height().toFloat())
        src.set(o.x, o.y, o.x + s.width, o.y + s.height)
        veil.shader = LinearGradient(
            0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(),
            intArrayOf(0xA6070D18.toInt(), 0x66070D18, 0x8C070D18.toInt()), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas) {
        canvas.drawColor(0xFF070D18.toInt())
        canvas.drawBitmap(bitmap, src, bounds, paint)
        canvas.drawRect(bounds, veil)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE

    private companion object {
        var cached: Bitmap? = null
    }
}

/**
 * Test builds only (BuildConfig.TEST_HOOKS): QA switches for the Space Glass pass.
 *   --ez force_glass true   draw the dock with real blur on a phone or tablet that normally skips it
 *                           (Android 12+ only), so the dock's blurred backdrop can be checked there.
 */
object SpaceQa {
    var forceGlass = false
        private set

    fun read(intent: Intent?) {
        if (!BuildConfig.TEST_HOOKS) return
        forceGlass = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
            intent?.getBooleanExtra("force_glass", false) == true
    }
}
