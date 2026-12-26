package com.dedoom.app

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/*
 * The Partner pill opens into the Partner page (Dec 2026, the approved preview's drawPartner()): its glass
 * stretches left across the header, then unfolds down with a slow wave along its lower edge, while the words
 * ride left into the back arrow and title and the page's parts come in one after the other. Everything
 * follows one number, [SlideNav.p], so a finger, a spring and Back all run the same path both ways.
 */

/**
 * The glass at [p] (0 the pill at [from], 1 the whole [w] × [h] page), in px with [d] px to a dp.
 * Plain arithmetic, unit-tested in MorphShapeTest.
 */
class MorphShape(from: Rect, private val w: Float, h: Float, p: Float, private val d: Float) {
    private val p = p.coerceIn(0f, 1f)
    /** How far it has stretched to the left. */
    val spread = ease(this.p / .62f)
    val left = mix(from.left, 0f, spread)
    val right = mix(from.right, w, spread)
    val top = mix(from.top, 0f, ease(this.p / .68f))
    val bottom = mix(from.bottom, h, ease((this.p - .13f) / .87f))
    private val hump = sin(PI.toFloat() * this.p)
    val corner = minOf(
        (right - left) / 2, (bottom - top) / 2,
        mix(from.height / 2, 0f, ease((this.p - .48f) / .52f)) + 20 * d * hump,
    )
    /** The lower edge's swing, 0 at both ends. */
    val wave = hump * min(32 * d, (bottom - top) * .17f)
    /** The tint and the light in the corner: they come as the pill's own glass goes ([pill]), and are gone once it is a page like any other. */
    val wash = ease(this.p / .11f) * (1 - ease((this.p - .18f) / .76f))
    /** The light along the lower edge. */
    val rim = hump * .6f
    /** The pill's own words: their left edge goes to [end] while they fade. */
    fun labelLeft(start: Float, end: Float) = mix(start, end, spread)
    val label = 1 - ease((this.p - .08f) / .36f)

    /** The lower edge's y at [k] of the way from its right corner to its left. */
    fun edge(k: Float): Float = bottom + wave * sin(k * PI.toFloat()) * cos(k * PI.toFloat() * .85f)

    fun path(into: Path): Path = into.apply {
        rewind()
        fun corner(cx: Float, cy: Float, start: Float) = arcTo(Rect(Offset(cx, cy), corner), start, 90f, false)
        moveTo(left + corner, top)
        corner(right - corner, top + corner, -90f)
        corner(right - corner, bottom - corner, 0f)
        if (wave > 0f) for (i in 1 until STEPS) {
            val k = i / STEPS.toFloat()
            lineTo(mix(right - corner, left + corner, k), edge(k))
        }
        corner(left + corner, bottom - corner, 90f)
        corner(left + corner, top + corner, 180f)
        close()
    }

    companion object {
        private const val STEPS = 48
        /** The page takes touches from here on; before that it is still glass on its way. */
        const val LIVE = .84f
        fun ease(v: Float): Float = v.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        fun mix(a: Float, b: Float, v: Float) = a + (b - a) * v
        /** The pill's own glass, over which the page's glass starts. */
        fun pill(p: Float) = 1 - ease(p / .11f)
        /** The screen under it. */
        fun under(p: Float) = 1 - ease((p - .13f) / .52f)
        /** The back arrow and the title. */
        fun title(p: Float) = ease((p - .26f) / .32f)
        /** The page's [i]th part, from the top; everything after the fourth comes with it. */
        fun part(p: Float, i: Int) = ease((p - .32f - min(3, i) * .085f) / .35f)
        /** How far a finger drags for the whole way: the preview's 290 of its 758 px, on this screen. */
        fun range(h: Float, d: Float) = (h * 290 / 758).coerceIn(120 * d, 420 * d)
        /**
         * The same for a drag up on the header, [y] px below the screen's top edge: a finger there has only that
         * much room, too little of [range] ever to close it, so the whole way fits into it.
         */
        fun upRange(y: Float, h: Float, d: Float) = min(range(h, d), (y - 8 * d).coerceAtLeast(32 * d))
    }
}

/** The glass now. Only while [SlideNav.morphing]. */
internal fun SlideNav<*>.glass(d: Float) = MorphShape(pill, stage.width, stage.height, p, d)

/** On the page's layer: clips it to the glass while it opens or closes, with the glass's tint and lights. */
internal fun Modifier.partnerGlass(nav: SlideNav<*>, dark: Boolean): Modifier = composed {
    val path = remember { Path() }
    drawWithContent {
        if (!nav.morphing) return@drawWithContent drawContent()
        val g = nav.glass(density)
        g.path(path)
        val area = Size(g.right - g.left, g.bottom + g.wave - g.top)
        val at = Offset(g.left, g.top)
        clipPath(path) {
            drawRect(
                Brush.verticalGradient(if (dark) WASH_DARK else WASH_LIGHT, 0f, size.height),
                at, area, alpha = g.wash,
            )
            drawRect(
                Brush.linearGradient(0f to Color(0x35FFFFFF), .36f to Color.Transparent, start = at, end = Offset(g.right, g.bottom)),
                at, area, alpha = g.wash,
            )
            this@drawWithContent.drawContent()
            val y = (g.bottom - 65 * density).coerceAtLeast(0f)
            drawRect(
                Brush.verticalGradient(
                    0f to Color.Transparent, .48f to Color(0x0AFFFFFF), .95f to Color(0x40FFFFFF), 1f to Color(0x68FFFFFF),
                    startY = y, endY = y + 100 * density,
                ),
                Offset(g.left, y), Size(area.width, 100 * density), alpha = g.rim,
            )
            // The glass's own edge; half of the line is outside the clip.
            drawPath(path, Color.White.copy(alpha = if (dark) .14f else .5f), alpha = g.wash, style = Stroke(2 * density))
        }
    }
}

private val WASH_LIGHT = listOf(Color(0x80FFFFFF), Color(0x35FFFFFF))
private val WASH_DARK = listOf(Color(0x1AFFFFFF), Color(0x0BFFFFFF))

/** On what lies under the glass: not drawn where the glass is, so only the wallpaper shows through it. */
internal fun Modifier.outsideGlass(nav: SlideNav<*>): Modifier = composed {
    val path = remember { Path() }
    var at by remember { mutableStateOf(Offset.Zero) }
    onGloballyPositioned { at = it.positionInRoot() }.drawWithContent {
        if (!nav.morphing) return@drawWithContent drawContent()
        nav.glass(density).path(path)
        path.translate(nav.origin - at)
        clipPath(path, ClipOp.Difference) { this@drawWithContent.drawContent() }
    }
}

/**
 * Pulls [page] out of its pill: a drag down from anywhere on this. A tap is left to the button. [hold]: what a finger
 * that stays still for [PARTNER_HOLD_MS] does instead; null: nothing.
 */
@Composable
internal fun <T : Any> Modifier.pullOpen(nav: SlideNav<T>, page: T, hold: (() -> Unit)? = null): Modifier {
    val held by rememberUpdatedState(hold)
    return pointerInput(nav, page) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            follow(down, nav, page, down = true, hold = held)
        }
    }
}

/** On the page's header, [above] px below the screen's top edge: a drag up pushes it back into the pill. */
internal fun <T : Any> Modifier.pushShut(nav: SlideNav<T>, page: T, above: Float): Modifier = pointerInput(nav, page, above) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // The back arrow, in the header's first 60 dp, keeps its taps however the finger rolls.
        if (!down.isConsumed && down.position.x >= 60 * density) follow(down, nav, page, down = false, range = MorphShape.upRange(above + down.position.y, nav.stage.height, density))
    }
}

/**
 * On the page's layer: until the glass is nearly open its content takes no touches. One on the pill's own
 * place is the pill's: a tap opens the page again, a drag takes hold of it where it is.
 */
internal fun <T : Any> Modifier.glassTouches(nav: SlideNav<T>, page: T): Modifier = pointerInput(nav, page) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!nav.morphing || nav.p >= MorphShape.LIVE) return@awaitEachGesture
        down.consume()
        if (nav.pill.contains(down.position)) follow(down, nav, page, down = null) { nav.push(page) }
        else do {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            e.changes.forEach { it.consume() }
        } while (e.changes.any { it.pressed })
    }
}

/**
 * Follows one finger: past the touch slop, more up or down than sideways ([down]: only that way; null: either), the page is
 * where the finger is. [hold]: it stayed where it is for [PARTNER_HOLD_MS]; the rest of its way then does nothing more.
 */
private suspend fun <T : Any> AwaitPointerEventScope.follow(
    first: PointerInputChange, nav: SlideNav<T>, page: T, down: Boolean?,
    range: Float = MorphShape.range(nav.stage.height, density), hold: (() -> Unit)? = null, tap: () -> Unit = {},
) {
    BgMotion.onGlass()
    val slop = viewConfiguration.touchSlop
    var held = false
    var still = hold != null
    try {
        while (true) {
            val left = first.uptimeMillis + PARTNER_HOLD_MS - android.os.SystemClock.uptimeMillis()
            val e = if (still) withTimeoutOrNull(left.coerceAtLeast(1)) { awaitPointerEvent(PointerEventPass.Initial) } else awaitPointerEvent(PointerEventPass.Initial)
            if (e == null) {
                hold?.invoke()
                // The same finger is spent, however it moves: letting go neither opens the page nor touches what came.
                do {
                    val more = awaitPointerEvent(PointerEventPass.Initial)
                    more.changes.forEach { it.consume() }
                } while (more.changes.any { it.pressed })
                return
            }
            val ch = e.changes.firstOrNull { it.id == first.id } ?: return
            // Moved, or a second finger: it is no hold any more.
            if ((ch.position - first.position).getDistance() > slop || e.changes.size > 1) still = false
            val dy = ch.position.y - first.position.y
            val dx = kotlin.math.abs(ch.position.x - first.position.x)
            if (!ch.pressed) {
                // The system took the touch away: such an "up" arrives already used.
                val cancelled = ch.isConsumed
                if (held) {
                    held = false
                    ch.consume()
                    nav.pullEnd(cancelled)
                } else if (!cancelled) tap()
                return
            }
            if (!held) {
                if (kotlin.math.abs(dy) > dx && (dy > slop && down != false || dy < -slop && down != true)) {
                    if (!nav.pullStart(page)) return
                    held = true
                } else if (dx > slop) return
            }
            if (held) {
                ch.consume()
                nav.pull(dy / range)
            }
        }
    } finally {
        if (held) nav.pullEnd(cancelled = true)
    }
}

/** How far open the page around this is; 1 on every page that slides. Read it while drawing. */
internal val LocalOpened = staticCompositionLocalOf<() -> Float> { { 1f } }

/** A page's parts under each other, each coming in after the one above it as the page opens. */
@Composable
internal fun PartsColumn(gap: Dp, content: @Composable () -> Unit) {
    val opened = LocalOpened.current
    Layout(content) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val parts = measurables.map { it.measure(loose) }
        val space = gap.roundToPx()
        val height = parts.sumOf { it.height } + space * (parts.size - 1).coerceAtLeast(0)
        layout(constraints.maxWidth, height.coerceAtLeast(constraints.minHeight)) {
            var y = 0
            parts.forEachIndexed { i, part ->
                part.placeRelativeWithLayer(0, y) {
                    val show = MorphShape.part(opened(), i)
                    alpha = show
                    translationY = (1 - show) * -16 * density
                    // No offscreen copy: that would cut the cards' shadows.
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                y += part.height + space
            }
        }
    }
}

/** The Partner pill's icon and word: in the pill, and riding on the glass as it opens. */
@Composable
internal fun PartnerWords(modifier: Modifier = Modifier) {
    Row(
        modifier.padding(start = 14.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FrostIcon(Glyph.PEOPLE, size = 20.dp)
        Text("Partner", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = Pal.text, maxLines = 1)
    }
}
