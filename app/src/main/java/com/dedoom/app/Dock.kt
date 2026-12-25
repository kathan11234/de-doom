package com.dedoom.app

import android.app.ActivityManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// The pill dock's shared pieces (the dock itself is PillDock.kt): what it blurs, whether real blur is
// available, and the label colours and bed. The earlier FlowDock and its test scenes (DockLab) were
// removed after 0.4.9; the dock looks exactly as before.

/** What the pill dock blurs (recorded by [spaceBackdrop]). Create with [rememberBackdrop]. */
@Stable
class Backdrop internal constructor(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberBackdrop(): Backdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { Backdrop(layer) }
}

/** Real blur needs Android 12+ (RenderEffect); skip it on low-memory phones too. */
@Composable
fun rememberGlassSupported(): Boolean {
    val c = LocalContext.current
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    return remember(c, tablet) {
        !tablet &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            c.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true
    }
}

/** Soft dark bed under each label: invisible on dark glass, keeps small labels readable over bright content. */
private const val LABEL_BED = 0.28f
internal val LabelOn = Color(0xFFFFF0D6)
internal val LabelOff = Color(0xFFE6DFD5)
/** Wider, softer dark halo: invisible on dark glass, keeps labels readable over bright content. */
internal val LabelHalo = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.85f), blurRadius = 8f)

/**
 * Drawn inside the labels' cached layer, so it costs nothing while the glass animates. [color] is dark
 * under light labels and light under dark labels (the pill's light look).
 */
internal fun Modifier.labelBed(color: Color = Color.Black): Modifier = drawWithCache {
    val rx = size.width / 2f + 10.dp.toPx()
    val ry = size.height / 2f + 5.dp.toPx()
    val bed = Brush.radialGradient(
        0f to color.copy(alpha = LABEL_BED),
        0.6f to color.copy(alpha = LABEL_BED * 0.55f),
        1f to color.copy(alpha = 0f),
        center = Offset.Zero, radius = rx,
    )
    onDrawBehind {
        translate(size.width / 2f, size.height / 2f) {
            scale(1f, ry / rx, pivot = Offset.Zero) { drawCircle(bed, rx, Offset.Zero) }
        }
    }
}
