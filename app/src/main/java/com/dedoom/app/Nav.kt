package com.dedoom.app

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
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
import kotlin.math.abs
import kotlin.math.min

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
 * The Partner page grows out of its pill instead ([SlideNav.grows], PartnerMorph.kt): a tap springs it
 * open, a drag down on the pill pulls it, and Back, the edge swipe or a drag up on its header run the same
 * path in reverse, into the pill. It can be caught and turned round at any point; the stack changes once,
 * when it starts to open or to close. Reduced motion: it appears and leaves at once.
 */

/** Opening: the new page slides in over this long. */
private const val PUSH_MS = 280
/** Back: the top page slides off over this long (less when a swipe already moved it). */
private const val POP_MS = 240
/** The page below starts this fraction of the width to the left and drifts into place. */
private const val UNDER_SHIFT = 0.22f

@Stable
class SlideNav<T : Any>(
    initial: List<T>,
    private val scope: CoroutineScope,
    /** Pages that grow out of [pill] instead of sliding in. */
    private val grows: (T) -> Boolean = { false },
) {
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

    /** The pill a page grows from, in [stage]'s coordinates; [stage] is the area it grows to, at [origin] on screen. */
    var pill by mutableStateOf(Rect.Zero)
    var stage by mutableStateOf(Size.Zero)
    var origin by mutableStateOf(Offset.Zero)

    /** The growing page's spring, on [p]. */
    private val spring = PillSim.Spring(1.0)
    /** A finger holds the growing page; it was [heldAt] when taken, open or not. */
    private var held = false
    private var heldAt = 0f
    private var heldOpen = false
    private var dragFrom = 0f

    /** The top layer grows out of the pill (and shrinks back into it) instead of sliding. */
    val morphTop: Boolean get() = !fading && !pill.isEmpty && shown.lastOrNull()?.let(grows) == true
    /** It is on its way, or held there. */
    val morphing: Boolean get() = t > 0f && morphTop
    /** How far the top page is open: 1 at rest. */
    val p: Float get() = 1f - t
    /** The top page is on its way out: off the stack, still shown. */
    val leaving: Boolean get() = shown.size > stack.size
    /** The growing page is shrinking back. */
    private val shrinking get() = morphTop && leaving
    /** The page below has the touches again: at once beside a page sliding off; under the glass, as soon as it is whole. */
    private val handedOver by derivedStateOf { leaving && !fading && (!morphTop || MorphShape.under(p) >= 1f) }

    /** How much of the base screen could be seen (0..1) when a tab was last picked over open pages: it leaves from there. */
    var baseSeen = 1f
        private set

    val top: T? get() = stack.lastOrNull()
    val isEmpty get() = stack.isEmpty()

    /** Ends any running motion at its end state, at once. */
    private fun settle() {
        job?.cancel()
        job = null
        dragging = false
        fading = false
        held = false
        spring.v = 0.0
        trim()
        t = 0f
        fade = 1f
    }

    /** Drops pages that have finished leaving. */
    private fun trim() {
        while (shown.size > stack.size) shown.removeAt(shown.lastIndex)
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
        val last = stack.last()
        while (stack.size > i + 1) stack.removeAt(stack.lastIndex)
        while (shown.size > i + 1) shown.removeAt(shown.lastIndex)
        shown.add(last)
        slideOff()
        return true
    }

    fun push(p: T) {
        // Its own pill tapped while it was shrinking back: it turns round.
        if (shrinking && shown.last() == p) {
            stack.add(p)
            return run(open = true)
        }
        if (backTo(p)) return
        settle()
        stack.add(p)
        shown.add(p)
        if (reduce) return
        t = 1f
        // A page's first frames are slow to build; started at once, the glass would skip its start and
        // appear already half open. It waits for two frames (drawn as the pill).
        if (morphTop) return run(open = true, wait = 2)
        job = scope.launch {
            // Its first frame is the slow one: the slide starts after it, so its beginning is seen.
            withFrameNanos { }
            animate(1f, 0f, animationSpec = tween(PUSH_MS, easing = Motion.Settle)) { v, _ -> t = v }
        }
    }

    /** Springs the growing page open or shut from wherever it is, at the speed it has. */
    private fun run(open: Boolean, wait: Int = 0) {
        job?.cancel()
        if (reduce) {
            trim()
            t = 0f
            return
        }
        spring.x = p.toDouble()
        spring.set(if (open) 1.0 else 0.0, if (open) 96.0 else 130.0, .86)
        job = scope.launch {
            repeat(wait) { withFrameNanos { } }
            var last = withFrameNanos { it }
            // Shut, it ends as soon as it is the pill again: the screen under it is live from then on.
            while (if (open) abs(spring.v) > .005 || abs(spring.x - 1) > .001 else spring.x > .002) {
                val now = withFrameNanos { it }
                var left = ((now - last) / 1e9).coerceIn(0.0, .08)
                last = now
                while (left > 1e-9) {
                    val dt = min(.004, left)
                    spring.step(dt)
                    left -= dt
                }
                t = (1 - spring.x).toFloat().coerceIn(0f, 1f)
            }
            spring.v = 0.0
            trim()
            t = 0f
        }
    }

    // ---------------- a finger on the growing page ----------------

    /** Takes hold of growing page [page]: from its pill, or wherever it is. False: it is open further down. */
    fun pullStart(page: T): Boolean {
        if (held || dragging || pill.isEmpty || !grows(page)) return false
        if (morphTop && shown.last() == page) {
            job?.cancel()
            heldOpen = !shrinking && spring.t == 1.0
            if (shrinking) stack.add(page)
        } else {
            if (page in stack) return false
            settle()
            heldOpen = false
            stack.add(page)
            shown.add(page)
            t = 1f
        }
        held = true
        heldAt = p
        spring.snap(p.toDouble())
        return true
    }

    /** The finger is [by] of the whole way (+ open) from where it took hold. */
    fun pull(by: Float) {
        if (!held) return
        val to = (heldAt + by).coerceIn(0f, 1f)
        t = 1f - to
        spring.snap(to.toDouble())
    }

    /** Let go: open past [KEEP], else back into the pill; [cancelled]: back to what it was. */
    fun pullEnd(cancelled: Boolean) {
        if (!held) return
        held = false
        val open = if (cancelled) heldOpen else p > KEEP
        if (!open) stack.removeAt(stack.lastIndex)
        run(open)
    }

    /** Before the top page goes back: it turns round where it is, even half open. One already leaving is dropped. */
    private fun halt() {
        if (leaving) settle() else if (!morphTop) job?.cancel()
    }

    /** Back without tracking (the title's arrow, the Back button, older Android). */
    fun pop() {
        if (stack.isEmpty()) return
        halt()
        held = false
        dragging = false
        stack.removeAt(stack.lastIndex)
        slideOff()
    }

    /** Back to the base screen: the pages between leave at once, the top one slides off. */
    fun popAll() {
        if (stack.isEmpty()) return
        halt()
        held = false
        dragging = false
        val last = stack.last()
        stack.clear()
        shown.retainAll(listOf(last))
        while (shown.size > 1) shown.removeAt(0)
        slideOff()
    }

    /** A tab was picked: the open pages fade out as one, at the tab crossfade's pace; Partner goes back into its pill. */
    fun clearByFade() {
        baseSeen = if (shown.size != 1) (if (shown.isEmpty()) 1f else 0f) else if (morphTop) MorphShape.under(p) else t
        if (stack.isEmpty()) return
        if (morphTop) return popAll()
        val at = if (leaving) 0f else t
        settle()
        val last = stack.last()
        stack.clear()
        shown.clear()
        if (reduce) return
        shown.add(last)
        fading = true
        t = at // one still sliding in fades where it is
        // Cleanup only when the fade completes: when the next push or pop cancels it, settle() has done it.
        job = scope.launch {
            animate(1f, 0f, animationSpec = tween(Motion.TAB_FADE, easing = LinearEasing)) { v, _ -> fade = v }
            trim()
            fading = false
            fade = 1f
            t = 0f
        }
    }

    private fun slideOff() {
        if (morphTop) return run(open = false)
        if (reduce) {
            trim()
            t = 0f
            return
        }
        val from = t
        val ms = (POP_MS * (1f - from)).toInt().coerceAtLeast(90)
        // Cleanup only when the slide completes: when the next push or pop cancels it, settle() has done it.
        job = scope.launch {
            animate(from, 1f, animationSpec = tween(ms, easing = Motion.Standard)) { v, _ -> t = v }
            trim()
            t = 0f
        }
    }

    // ---------------- Android's back gesture ----------------

    internal fun dragStart() {
        if (leaving) settle() else {
            // A page still opening is taken where it is.
            job?.cancel()
            held = false
            spring.v = 0.0
        }
        dragFrom = t
        dragging = true
    }

    internal fun drag(progress: Float) {
        if (dragging) t = dragFrom + (1f - dragFrom) * progress.coerceIn(0f, 1f)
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
        if (morphTop) return run(open = true)
        val from = t
        job = scope.launch {
            animate(from, 0f, animationSpec = tween((POP_MS * from).toInt().coerceAtLeast(90), easing = Motion.Settle)) { v, _ -> t = v }
        }
    }

    /**
     * Where the layer at [index] of [shown] sits (index -1 = the base screen). TOP moves with [t];
     * UNDER is revealed beside it while it moves; the rest are covered and not drawn. Once the page above
     * has been sent back, it is LEAVING and the one below BACK: the touches are already that one's.
     */
    fun roleOf(index: Int): SlideRole {
        val last = shown.lastIndex
        // Fading over a newly picked tab: the tab is the page now, the old page fades above it.
        if (fading) return if (index == -1) SlideRole.TOP else if (index == last) SlideRole.FADING else SlideRole.COVERED
        return when (index) {
            last -> if (handedOver) SlideRole.LEAVING else SlideRole.TOP
            last - 1 -> if (handedOver) SlideRole.BACK else SlideRole.UNDER
            else -> SlideRole.COVERED
        }
    }

    // ---------------- the bar the pill is in ----------------

    /** The pill's glass: gone while its page is open, back when another page slides over that one. */
    val pillAlpha: Float get() = when (shown.indexOfLast(grows)) {
        -1 -> 1f
        shown.lastIndex -> MorphShape.pill(p)
        shown.lastIndex - 1 -> p
        else -> 1f
    }

    /** What else is in the bar: goes with the screen under the page. */
    val barAlpha: Float get() = if (shown.lastOrNull()?.let(grows) == true) MorphShape.under(p) else pillAlpha

    /** Home's theme switch in the bar: not back before that page is on its way into the pill. */
    val switchAlpha: Float get() = if (shown.any(grows)) if (shown.last().let(grows)) barAlpha else 0f else 1f

    private companion object {
        /** Let go of further open than this, the page opens. */
        const val KEEP = .4f
    }
}

enum class SlideRole { TOP, UNDER, COVERED, FADING, LEAVING, BACK }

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
 * are not placed (not drawn, not touchable, not read out). Only the top layer takes touches (the one coming
 * back, as soon as the top one is leaving: it then lies above it, and neither draws where the other does); nothing
 * here recomposes the layer's content (it all runs while placing and drawing).
 */
fun Modifier.slideLayer(nav: SlideNav<*>, role: SlideRole): Modifier {
    val passive = role != SlideRole.TOP && role != SlideRole.BACK
    val under = role == SlideRole.UNDER || role == SlideRole.BACK
    return this
        .zIndex(
            when (role) {
                SlideRole.FADING -> 3f
                SlideRole.TOP, SlideRole.BACK -> 2f
                SlideRole.UNDER, SlideRole.LEAVING -> 1f
                SlideRole.COVERED -> 0f
            },
        )
        .then(
            if (!passive) Modifier
            // Going back into its pill it sees to its own touches: one on the pill opens it again ([glassTouches]).
            else if (role == SlideRole.LEAVING && nav.morphTop) Modifier.clearAndSetSemantics {}
            else Modifier
                .clearAndSetSemantics {}
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
        )
        .then(if (under) Modifier.outsideGlass(nav) else Modifier)
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) {
                when (role) {
                    // Growing out of the pill: in place ([partnerGlass] clips it).
                    SlideRole.TOP, SlideRole.LEAVING -> if (nav.morphTop) placeable.place(0, 0) else placeable.placeWithLayer(0, 0) { translationX = nav.t * size.width }
                    SlideRole.FADING -> placeable.placeWithLayer(0, 0) {
                        alpha = nav.fade
                        translationX = nav.t * size.width
                    }
                    // Under a page growing out of the pill: in place, fading out as the page grows.
                    SlideRole.UNDER, SlideRole.BACK -> if (nav.morphTop) {
                        if (nav.t > 0f) placeable.placeWithLayer(0, 0) { alpha = MorphShape.under(nav.p) }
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

/** A rectangle from the left edge to [right] (px), full height. */
private class RevealShape(private val right: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rectangle(Rect(0f, -size.height, right.coerceIn(0f, size.width), size.height * 2f))
}
