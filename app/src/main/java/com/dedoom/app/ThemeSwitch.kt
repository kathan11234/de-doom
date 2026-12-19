package com.dedoom.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.mutableFloatStateOf
import kotlin.math.abs
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Light or dark: a lens glass pill with two segments and one raised lens (the thumb) that slides to the
 * chosen one at once; the colours then crossfade (ThemeCrossfadeHost). The smoke behind the glass moves
 * with the thumb. Reduced motion: the thumb and the look change at once.
 *
 * Press and slide (0.4.3): after a sideways move the thumb follows the finger, and the look changes as
 * soon as the finger crosses the middle, while it is still held; letting go keeps the side it was on
 * (left of the middle is light). Once pressed, the finger may leave the switch: only left/right counts.
 * A move that starts up or down is left to the page; a tap works as before.
 */
@Composable
internal fun ThemeSwitch() {
    val dark = Look.dark.value
    val switchLook = LocalThemeSwitch.current
    val reduce = rememberReducedMotion()
    val density = LocalDensity.current
    // The thumb follows the tap immediately; the look itself follows a frame later.
    var chosen by remember { mutableStateOf(dark) }
    LaunchedEffect(dark) { chosen = dark }
    val t = remember { Animatable(if (dark) 1f else 0f) }
    // While a finger slides it: where the thumb is (0 = light, 1 = dark), drawn instead of [t].
    var dragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableFloatStateOf(if (dark) 1f else 0f) }
    // Where a slide was let go: the lens settles from there (once).
    var settleFrom by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(chosen, reduce, dragging) {
        if (dragging) return@LaunchedEffect
        val to = if (chosen) 1f else 0f
        // Let go after a slide: the lens settles from under the finger.
        settleFrom?.let { t.snapTo(it); settleFrom = null }
        // The lens glides across and lands with one small settle (a single soft overshoot); a second tap
        // mid-glide turns it around from where it is.
        // 0.4.4: a softer spring, so the glide reads as one smooth move with a barely-there settle.
        if (reduce) t.snapTo(to) else t.animateTo(to, spring(dampingRatio = 0.82f, stiffness = 460f))
    }
    val bounds = remember { arrayOf(androidx.compose.ui.geometry.Rect.Zero) }
    val step = 54.dp // one segment (52 dp) and the 2 dp gap
    val pick: (Boolean) -> Unit = { v ->
        if (v != chosen) {
            chosen = v
            val b = bounds[0]
            with(density) {
                val y = b.center.y
                val x0 = b.left + 3.dp.toPx() + 26.dp.toPx()
                val from = Offset(x0 + if (v) 0f else step.toPx(), y)
                val to = Offset(x0 + if (v) step.toPx() else 0f, y)
                BgMotion.toggle(from, to, Motion.THEME, 26.dp.toPx())
            }
            switchLook(v)
        }
    }
    val pickNow by rememberUpdatedState(pick)
    val chosenNow by rememberUpdatedState(chosen)
    // Where the lens is now (0 = light, 1 = dark): the icons' brightness and the lens's stretch follow it.
    val pos = (if (dragging) dragPos else t.value).coerceIn(0f, 1f)
    Box(
        Modifier
            .themeHole()
            .onGloballyPositioned { bounds[0] = it.boundsInRoot() }
            .pointerInput(reduce) {
                awaitEachGesture {
                    // Seen first (Initial pass): once the finger slides sideways, its moves are taken here,
                    // so the segment under it doesn't also count a tap.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val slop = viewConfiguration.touchSlop
                    val x0 = (3.dp + 26.dp).toPx() // the light segment's centre
                    val span = step.toPx()
                    var sliding = false
                    try {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) {
                                if (sliding) ch.consume()
                                break
                            }
                            val dx = ch.position.x - down.position.x
                            val dy = ch.position.y - down.position.y
                            if (!sliding) {
                                if (abs(dy) > slop && abs(dy) > abs(dx)) break // the page scrolls
                                if (abs(dx) <= slop) continue
                                sliding = true
                                dragPos = t.value
                                dragging = true
                            }
                            ch.consume()
                            val p = ((ch.position.x - x0) / span).coerceIn(0f, 1f)
                            val darkSide = p >= 0.5f
                            dragPos = if (reduce) (if (darkSide) 1f else 0f) else p
                            if (darkSide != chosenNow) pickNow(darkSide)
                        }
                    } finally {
                        if (sliding) {
                            settleFrom = dragPos
                            dragging = false
                        }
                    }
                }
            }
            .lensGlass(CircleShape)
            .padding(3.dp)
            .selectableGroup(),
    ) {
        Box(
            Modifier
                // The settle may pass the end by at most 2.7 dp, inside the 3 dp rim.
                .offset { IntOffset(((if (dragging) dragPos else t.value).coerceIn(-0.05f, 1.05f) * step.toPx()).roundToInt(), 0) }
                .size(width = 52.dp, height = 44.dp)
                // 0.4.4: stretches a little mid-way, like a drop of liquid, and is round again where it lands.
                // Drawn only (the 3 dp rim leaves room); none with reduced motion.
                .graphicsLayer {
                    val st = if (reduce) 0f else kotlin.math.sin(Math.PI.toFloat() * (if (dragging) dragPos else t.value).coerceIn(0f, 1f))
                    scaleX = 1f + 0.10f * st
                    scaleY = 1f - 0.04f * st
                }
                .lensGlass(CircleShape, LensBed.INSET, tint = Pal.green.copy(alpha = 0.14f)),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            ThemeOption(Glyph.SUN_FULL, "Light look", selected = !chosen, lit = 1f - pos) { pick(false) }
            ThemeOption(Glyph.MOON, "Dark look", selected = chosen, lit = pos) { pick(true) }
        }
    }
}

@Composable
private fun ThemeOption(g: Glyph, label: String, selected: Boolean, lit: Float, onClick: () -> Unit) {
    Box(
        Modifier
            .size(width = 52.dp, height = 44.dp)
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
        // 0.4.4: brightens and dims with the lens passing over it, instead of switching at once.
    ) { FrostIcon(g, size = 22.dp, ink = androidx.compose.ui.graphics.lerp(Pal.dim, Pal.text, lit.coerceIn(0f, 1f))) }
}
