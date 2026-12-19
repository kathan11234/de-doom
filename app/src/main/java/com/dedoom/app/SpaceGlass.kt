package com.dedoom.app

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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Density
import kotlin.math.roundToInt

// ============================== Space Glass ==============================
// The approved Space Glass look: the supplied space wallpaper behind every screen, navy
// translucent cards with a thin icy rim, readable labels, and the mint primary action.
//
// The wallpaper is drawn on the content side only. The main screen also records it, with the
// content, for the dock (which shows it through its glass) and tells the lens glass where it is.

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
