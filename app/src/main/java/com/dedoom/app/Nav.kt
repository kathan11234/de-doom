package com.dedoom.app

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/*
 * Back, the same way everywhere a full page opens from a tap (0.3.9).
 *
 * A [SlideNav] is a stack of full pages over a base screen (a tab, or the sign-in screen). Each page is
 * one layer holding its title and its content, so they always move together; the shared chrome around
 * the layers (wallpaper, theme switch, Partner, the pill) never moves. Opening slides the new page in
 * from the right; Back slides it off to the right and reveals the page below in the space it leaves,
 * clipped to that space, so the two pages' words never overlap or crossfade. The page below drifts in
 * a little from the left as it is revealed. Nothing scales and nothing moves vertically.
 *
 * Android's edge swipe (Android 14+) moves the top page with the finger: let go past the system's
 * threshold and it finishes; cancel and it glides back with nothing lost (the page and the one below
 * stay composed the whole time, so edits and scroll positions are kept). The back arrow in a page's
 * title, and the Back button or gesture on older Android, take the same route without the tracking.
 * Back always removes exactly one page. Pages under the top one stay composed (not drawn), so the
 * page you return to is where you left it.
 *
 * Sheets and dialogs are windows of their own: Back closes them as sheets and dialogs, never through here.
 *
 * A page opened from a pill ([SlideNav.pushMorph], the Partner pill) grows out of it instead (container
 * transform): the page is clipped to a rounded box that runs from the pill's bounds to the full layer,
 * its content fades in as it grows and the screen below fades out. Back, and the edge swipe, run the
 * same path in reverse, so the page shrinks back into the pill. Reduced motion: it appears at once.
 */

/** Opening: the new page slides in over this long. */
private const val PUSH_MS = 280
/** Back: the top page slides off over this long (less when a swipe already moved it). */
private const val POP_MS = 240
/** The page below starts this fraction of the width to the left and drifts into place. */
private const val UNDER_SHIFT = 0.22f
/** Opening from a pill: the page grows out of it over this long. */
private const val MORPH_MS = 380

@Stable
class SlideNav<T : Any>(initial: List<T>, private val scope: CoroutineScope) {
    /** The open pages, oldest first. The base screen is under the first one. Back removes the last. */
    val stack = mutableStateListOf<T>().apply { addAll(initial) }

    /** Pages on the layer list: [stack], plus a page that is still sliding or fading away. */
    val shown = mutableStateListOf<T>().apply { addAll(initial) }

    /** 0: the top page at rest. 1: slid fully off to the right (the page below fully shown). Read while drawing. */
    var t by mutableFloatStateOf(0f)
        private set

    /** Above 0 while the pages fade out because a tab was picked (1 = opaque). */
    var fade by mutableFloatStateOf(1f)
        private set

    /** Reduced motion: pages appear and leave at once (a swipe still follows the finger). */
    var reduce = false

    private var job: Job? = null
    private var dragging by mutableStateOf(false)
    /** The pages are fading out over a newly picked tab. */
    private var fading by mutableStateOf(false)

    /** The [shown] index of a page opened from a pill, or -1. Its pill's bounds, in the layers' coordinates. */
    var morphIndex by mutableIntStateOf(-1)
        private set
    var morphFrom: Rect = Rect.Zero
        private set

    /** The top layer grows out of a pill (and shrinks back into it) instead of sliding. */
    val morphTop: Boolean get() = morphIndex >= 0 && morphIndex == shown.lastIndex && !fading

    val top: T? get() = stack.lastOrNull()
    val isEmpty get() = stack.isEmpty()

    /** Ends any running motion at its end state, at once. */
    private fun settle() {
        job?.cancel()
        job = null
        dragging = false
        fading = false
        trim()
        t = 0f
        fade = 1f
    }

    /** Drops pages that have finished leaving, and forgets a pill a page grew from once it has gone. */
    private fun trim() {
        while (shown.size > stack.size) shown.removeAt(shown.lastIndex)
        if (morphIndex > shown.lastIndex) morphIndex = -1
    }

    /**
     * A page that is already open is never opened twice (Dec 2026: tapping the Partner pill again and
     * again stacked a Partner page per tap). On top: nothing happens. Further down: back to it, the pages
     * above it leave at once and the top one slides off, as Back would. True when [p] was already open.
     */
    private fun backTo(p: T): Boolean {
        val i = stack.lastIndexOf(p)
        if (i < 0) return false
        if (i == stack.lastIndex) return true
        settle()
        val topWasMorph = morphIndex == stack.lastIndex
        val last = stack.last()
        while (stack.size > i + 1) stack.removeAt(stack.lastIndex)
        while (shown.size > i + 1) shown.removeAt(shown.lastIndex)
        shown.add(last)
        // A page grown from a pill keeps shrinking back into it; one that has gone forgets it.
        morphIndex = when {
            morphIndex <= i -> morphIndex
            topWasMorph -> shown.lastIndex
            else -> -1
        }
        slideOff()
        return true
    }

    fun push(p: T) {
        if (backTo(p)) return
        settle()
        stack.add(p)
        shown.add(p)
        if (reduce) return
        t = 1f
        job = scope.launch { animate(1f, 0f, animationSpec = tween(PUSH_MS, easing = Motion.Settle)) { v, _ -> t = v } }
    }

    /** Opens [p] growing out of a pill at [from] (in the layers' coordinates); null: a plain [push]. */
    fun pushMorph(p: T, from: Rect?) {
        if (from == null || from.isEmpty || reduce) return push(p)
        if (backTo(p)) return
        settle()
        stack.add(p)
        shown.add(p)
        morphFrom = from
        morphIndex = shown.lastIndex
        t = 1f
        job = scope.launch {
            // The new page's first frame is slow to build; started at once, the morph would skip its
            // start and appear already half grown. It waits for two frames (the page drawn as the pill).
            repeat(2) { withFrameNanos { } }
            animate(1f, 0f, animationSpec = tween(MORPH_MS, easing = Motion.Settle)) { v, _ -> t = v }
        }
    }

    /** Back without tracking (the title's arrow, the Back button, older Android). */
    fun pop() {
        if (stack.isEmpty()) return
        settle()
        stack.removeAt(stack.lastIndex)
        slideOff()
    }

    /** Back to the base screen: the pages between leave at once, the top one slides off. */
    fun popAll() {
        if (stack.isEmpty()) return
        settle()
        val last = stack.last()
        stack.clear()
        shown.clear()
        shown.add(last)
        slideOff()
    }

    /** A tab was picked: the open pages fade out as one, at the tab crossfade's pace. */
    fun clearByFade() {
        if (stack.isEmpty()) return
        settle()
        val last = stack.last()
        stack.clear()
        shown.clear()
        if (reduce) return
        shown.add(last)
        fading = true
        // Cleanup only when the fade completes: when the next push or pop cancels it, settle() has done it.
        job = scope.launch {
            animate(1f, 0f, animationSpec = tween(Motion.TAB_FADE, easing = LinearEasing)) { v, _ -> fade = v }
            trim()
            fading = false
            fade = 1f
        }
    }

    private fun slideOff() {
        if (reduce) {
            trim()
            t = 0f
            return
        }
        val from = t
        val ms = ((if (morphTop) MORPH_MS else POP_MS) * (1f - from)).toInt().coerceAtLeast(90)
        // Cleanup only when the slide completes: when the next push or pop cancels it, settle() has done it.
        job = scope.launch {
            animate(from, 1f, animationSpec = tween(ms, easing = Motion.Standard)) { v, _ -> t = v }
            trim()
            t = 0f
        }
    }

    // ---------------- Android's back gesture ----------------

    internal fun dragStart() {
        settle()
        dragging = true
    }

    internal fun drag(progress: Float) {
        if (dragging) t = progress.coerceIn(0f, 1f)
    }

    internal fun dragCommit() {
        if (!dragging || stack.isEmpty()) return
        dragging = false
        stack.removeAt(stack.lastIndex)
        slideOff()
    }

    internal fun dragCancel() {
        if (!dragging) return
        dragging = false
        val from = t
        job = scope.launch {
            animate(from, 0f, animationSpec = tween((POP_MS * from).toInt().coerceAtLeast(90), easing = Motion.Settle)) { v, _ -> t = v }
        }
    }

    /**
     * Where the layer at [index] of [shown] sits (index -1 = the base screen). TOP moves with [t];
     * UNDER is revealed beside it while it moves; the rest are covered and not drawn.
     */
    fun roleOf(index: Int): SlideRole {
        val last = shown.lastIndex
        // Fading over a newly picked tab: the tab is the page now, the old page fades above it.
        if (fading) return if (index == -1) SlideRole.TOP else if (index == last) SlideRole.FADING else SlideRole.COVERED
        return when (index) {
            last -> SlideRole.TOP
            last - 1 -> SlideRole.UNDER
            else -> SlideRole.COVERED
        }
    }
}

enum class SlideRole { TOP, UNDER, COVERED, FADING }

/**
 * Back for a [SlideNav]: follows Android's edge swipe where the phone reports it (Android 14+), and
 * otherwise runs the same slide when Back is pressed. Only while a page is open.
 */
@Composable
fun <T : Any> SlideBackHandler(nav: SlideNav<T>, enabled: Boolean = true) {
    PredictiveBackHandler(enabled = enabled && !nav.isEmpty) { progress ->
        nav.dragStart()
        try {
            progress.collect { nav.drag(it.progress) }
            nav.dragCommit()
        } catch (e: CancellationException) {
            nav.dragCancel()
            throw e
        }
    }
}

/**
 * The slide for one layer of [nav] in [role] ([SlideNav.roleOf]). The top layer moves right by
 * t × its width; the one under it is drawn only while t > 0, clipped to the space the top layer has
 * left, and drifts in from [UNDER_SHIFT] of the width to the left. Covered layers stay composed but
 * are not placed (not drawn, not touchable, not read out). Only the top layer takes touches; nothing
 * here recomposes the layer's content (it all runs while placing and drawing).
 */
fun Modifier.slideLayer(nav: SlideNav<*>, role: SlideRole): Modifier {
    val passive = role != SlideRole.TOP
    return this
        .zIndex(
            when (role) {
                SlideRole.FADING -> 3f
                SlideRole.TOP -> 2f
                SlideRole.UNDER -> 1f
                SlideRole.COVERED -> 0f
            },
        )
        .then(
            if (!passive) Modifier
            else Modifier
                .clearAndSetSemantics {}
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
        )
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) {
                when (role) {
                    SlideRole.TOP -> if (nav.morphTop) placeable.placeWithLayer(0, 0) {
                        clip = true
                        shape = MorphShape(nav.morphFrom, 1f - nav.t)
                    } else placeable.placeWithLayer(0, 0) { translationX = nav.t * size.width }
                    SlideRole.FADING -> placeable.placeWithLayer(0, 0) { alpha = nav.fade }
                    // Under a page growing out of a pill: in place, fading out as the page grows.
                    SlideRole.UNDER -> if (nav.morphTop) {
                        if (nav.t > 0f) placeable.placeWithLayer(0, 0) { alpha = ((nav.t - 0.35f) / 0.65f).coerceIn(0f, 1f) }
                    } else if (nav.t > 0f) placeable.placeWithLayer(0, 0) {
                        val w = size.width
                        val shift = -(1f - nav.t) * UNDER_SHIFT * w
                        translationX = shift
                        // Only the strip the top page has uncovered (in this layer's own coordinates).
                        clip = true
                        shape = RevealShape(nav.t * w - shift)
                    }
                    SlideRole.COVERED -> {}
                }
            }
        }
}

/**
 * How far a page growing out of a pill is ([p] 0: the pill, 1: the full layer), for its own drawing: the
 * container's tint (strongest as the pill, gone when full) and its content's alpha (in from a fifth of
 * the way to four fifths, while the screen below fades out).
 */
fun SlideNav<*>.morphTint(index: Int): Float = if (morphTop && index == morphIndex) t else 0f
fun SlideNav<*>.morphAlpha(index: Int): Float = if (morphTop && index == morphIndex) ((0.8f - t) / 0.6f).coerceIn(0f, 1f) else 1f

/** The rounded box between [from] (at 0) and the whole layer (at 1); a pill's full rounding shrinks to square corners. */
private class MorphShape(private val from: Rect, private val p: Float) : Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: LayoutDirection, density: Density): Outline {
        fun lerp(a: Float, b: Float) = a + (b - a) * p
        val r = Rect(lerp(from.left, 0f), lerp(from.top, 0f), lerp(from.right, size.width), lerp(from.bottom, size.height))
        val radius = lerp(from.height / 2f, 0f)
        return Outline.Rounded(androidx.compose.ui.geometry.RoundRect(r, androidx.compose.ui.geometry.CornerRadius(radius)))
    }
}

/** A rectangle from the left edge to [right] (px), full height. */
private class RevealShape(private val right: Float) : Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rectangle(Rect(0f, -size.height, right.coerceIn(0f, size.width), size.height * 2f))
}
