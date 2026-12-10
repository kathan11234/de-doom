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
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

// ============================== Space Glass ==============================
// The approved Space Glass look: the supplied space wallpaper behind every screen, navy
// translucent cards with a thin icy rim, readable labels, and the mint primary action.
//
// The wallpaper is drawn on the content side only. Where the dock blurs what is behind it (real
// glass, Android 12+ phones), the dock is still given the exact backdrop it always had: the old page
// colour and backdrop image under the content. So the dock's sampled look does not change; the
// dock's own files are untouched.

/** Page colour the dock has always sampled (the earlier Charcoal). Not the page colour any more. */
internal val DockBaseColor = Color(0xFF121110)
private const val DOCK_BACKDROP_ALPHA = 0.88f

/** Deep navy under the wallpaper and behind dialogs. */
val SpaceDeep = Color(0xFF070D18)
/** Card fill, navy; drawn translucent so the wallpaper shows faintly through. */
val SpaceNavyTop = Color(0xFF112038)
val SpaceNavyBottom = Color(0xFF0A1424)
const val SPACE_CARD_ALPHA = 0.80f
/** Thin icy rim. */
val SpaceIce = Color(0xFFCFE6FF)
/** Small uppercase labels on cards: about 9:1 on a card even over the brightest wallpaper. */
val SpaceLabel = Color(0xFFA6CDEB)
/** Opaque navy for dialogs and menus (nothing shows through them). */
val SpaceDialog = Color(0xFF101C30)

/** Soft shadow under text that sits straight on the wallpaper (titles), for bright streaks. */
val SpaceTextShadow = Shadow(Color.Black.copy(alpha = 0.55f), Offset(0f, 1f), 8f)

/** The supplied wallpaper, cropped to fill, with a navy scrim that keeps titles readable. */
fun DrawScope.drawSpaceWallpaper(image: ImageBitmap) {
    drawRect(SpaceDeep)
    val (src, srcSize) = cropFor(image.width, image.height, size.width, size.height)
    drawImage(
        image,
        srcOffset = src,
        srcSize = srcSize,
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        filterQuality = FilterQuality.Medium,
    )
    // Light scrim overall, a little more where the title sits.
    drawRect(SpaceDeep.copy(alpha = 0.16f))
    drawRect(
        Brush.verticalGradient(
            0f to SpaceDeep.copy(alpha = 0.40f),
            0.22f to SpaceDeep.copy(alpha = 0f),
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
 * The main screen's backdrop. On screen: the space wallpaper under the content. For the dock, when
 * it blurs ([backdrop] not null): records exactly what the dock sampled before this pass (the old
 * page colour, then the old backdrop image at 88 %, then the content), so the dock looks the same.
 * Uses the dock's own [Backdrop] recording; the dock's files are not changed.
 */
@Composable
fun Modifier.spaceBackdrop(backdrop: Backdrop?): Modifier {
    val wall = ImageBitmap.imageResource(R.drawable.space_wallpaper)
    val old: Painter = painterResource(R.drawable.dedoom_backdrop)
    return this
        .then(if (backdrop != null) Modifier.onGloballyPositioned { backdrop.origin = it.positionInRoot() } else Modifier)
        .drawWithContent {
            if (backdrop != null) {
                backdrop.layer.record {
                    drawRect(DockBaseColor)
                    with(old) { draw(size, alpha = DOCK_BACKDROP_ALPHA) }
                    this@drawWithContent.drawContent()
                }
            }
            drawSpaceWallpaper(wall)
            drawContent()
        }
}

/** Draws the wallpaper behind this element (screens outside the main one: alarm, wake check, PIN). */
@Composable
fun Modifier.spaceWallpaper(): Modifier {
    val wall = ImageBitmap.imageResource(R.drawable.space_wallpaper)
    return drawBehind { drawSpaceWallpaper(wall) }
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
