package com.dedoom.app

import androidx.activity.compose.BackHandler
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The dock and its droplet (Dec 2026), one surface of glass (GlassDock.kt):
 *   running  - a ring that drains around the minutes left ([LiveNow.all]); also the last hour before
 *              something coming up ([Coming]).
 *   next     - further away, up to a day: its icon and time ("6:20").
 *   news     - a message icon, for unread notifications ([Inbox]) while nothing runs. A tap opens the list of
 *              them. The icon alone: nothing runs or comes up.
 *   open     - a tap on the first two swaps the sizes: the drop flows out to a wide pill (name, clock,
 *              messages, pause) while the dock draws in to a circle with the tab's icon, which brings the tabs back.
 *   list     - from any of them an upward pull turns the drop into the list of notifications (InboxPanel.kt).
 * More than one timer: a sideways swipe goes through them ([TimerDeck]). Holding one pauses it or lets it go on
 * ([LiveNow.Hold]); ending one is on its own page.
 * A small glass badge counts what waits for the user ([Need]), nothing else; a tap on it opens the list, also while
 * a timer runs.
 * The first unread notification grows the droplet out of the dock; later ones, and a timer that starts, pulse
 * it. Each does so once ([Inbox.shown]). Touch targets stay where things rest, whatever the glass is doing.
 */

/** What the drop says about a running timer. Plain Kotlin, unit-tested in NowBellTest. */
object DropFace {
    /** "24:13", or "1:02:10" from an hour up; the same second as the Study page. */
    fun clock(leftMs: Long): String {
        val s = (leftMs / 1000).coerceAtLeast(0)
        val mmss = "%02d:%02d".format(java.util.Locale.ROOT, s / 60 % 60, s % 60)
        return if (s >= 3600) "${s / 3600}:$mmss" else mmss
    }

    /** What fits in the ring: minutes left (rounded up), "1h+" from an hour, seconds in the last minute. */
    fun brief(leftMs: Long): String {
        val s = (leftMs / 1000).coerceAtLeast(0)
        return when {
            s < 60 -> "${s}s"
            s > 3600 -> "${s / 3600}h+"
            else -> "${(s + 59) / 60}"
        }
    }

    /** How much of the ring is left: of the whole time when its start is known, else of an hour. */
    fun ring(leftMs: Long, from: Long, endsAt: Long): Float =
        (leftMs.toFloat() / (if (from in 1 until endsAt) endsAt - from else 3_600_000L)).coerceIn(0f, 1f)
}

/** The dot of an unread row in the list. */
internal val UnreadRed = Color(0xFFDF4748)

/**
 * The [dock] and its droplet across the whole width. [icon] is the shown tab's, for the dock drawn in to a
 * circle. [notice]: its list of notifications. [go] opens what is running, [next] all that runs and comes up.
 */
@Composable
fun DockWithDrop(
    backdrop: Backdrop?,
    tabs: Int,
    icon: NavIcon,
    notice: NoticeState,
    go: (LiveNow.Go) -> Unit,
    next: () -> Unit,
    modifier: Modifier = Modifier,
    dock: @Composable (PillState, pose: () -> DockPose) -> Unit,
) {
    val c = LocalContext.current
    val reduce = rememberReducedMotion()
    val slow = rememberTicker(SLOW_TICK_MS)
    var again by remember { mutableIntStateOf(0) }
    val coming = rememberComing()
    val all = remember(slow, again, coming, LiveNow.beat.intValue, WorkoutService.type, WorkoutService.count) { LiveNow.all(c, coming) }
    val deck = remember { TimerDeck() }
    // [again] too: with nothing ticking, the list is the same after a finished timer's two seconds.
    remember(all, again) { Snapshot.withoutReadObservation { deck.update(all, Clock.ms()) } }
    val top = deck.current?.copy(more = deck.others)
    LaunchedEffect(deck.done) { if (deck.done) { delay(TimerDeck.DONE_MS + 30); again++ } }
    LaunchedEffect(deck.runs, reduce) {
        if (deck.held || deck.offset == 0f) return@LaunchedEffect
        if (reduce) { deck.settle(0f, Clock.ms()); return@LaunchedEffect }
        // It never overshoots its place: past it the other neighbour would show for a moment.
        val way = if (deck.offset < 0) -1f else 1f
        androidx.compose.animation.core.animate(deck.offset, 0f, animationSpec = spring(1f, 260f, .002f)) { v, _ ->
            if (!deck.held) deck.settle(if (v * way <= .002f) 0f else v, Clock.ms())
        }
        deck.settle(0f, Clock.ms())
    }
    val updates = remember(Inbox.version.intValue) { Inbox.items(c) }
    val needs = rememberNeeds()
    val asks = NeedsCore.count(needs)
    val unread = InboxCore.unread(updates) + asks
    val newest = remember(updates) { InboxCore.news(updates, Inbox.shown(c)) }
    var open by remember { mutableStateOf(false) }
    // News goes before something hours away, but not before a running timer (that gets the badge).
    val island = top?.takeIf { it.live || unread == 0 || open }
    val running = island != null
    val live = island?.live == true
    // What ran last, kept while the drop closes over it.
    val last = remember { arrayOfNulls<LiveNow.Island>(1) }
    if (island != null) last[0] = island

    val swap = remember { Animatable(0f) }
    LaunchedEffect(running, notice.open) { if (!running || notice.open) open = false }
    LaunchedEffect(open, reduce) {
        val to = if (open) 1f else 0f
        if (reduce) swap.snapTo(to) else swap.animateTo(to, spring(dampingRatio = 0.86f, stiffness = 210f))
    }
    if (open) BackHandler { open = false }
    // Left alone, the tabs come back by themselves (later for those who need more time, e.g. TalkBack). Never under
    // a finger; every touch starts the wait again.
    var touched by remember { mutableStateOf(false) }
    LaunchedEffect(open, deck.turn, island?.hold, touched) {
        if (!open || touched) return@LaunchedEffect
        val am = c.getSystemService(AccessibilityManager::class.java)
        delay(am.getRecommendedTimeoutMillis(6000, AccessibilityManager.FLAG_CONTENT_CONTROLS).toLong())
        open = false
    }

    // An update not shown yet starts with the drop still in the dock, unless a timer is on it.
    val pill = remember(tabs) {
        PillState(tabs).apply { if (!reduce && newest != null && !live) { motion.birth = 0f; motion.waiting = true } }
    }
    val ran = remember { booleanArrayOf(live) }
    val had = remember { booleanArrayOf(false) }
    androidx.compose.runtime.SideEffect { if (unread == 0) had[0] = false }
    LaunchedEffect(newest, live, reduce) {
        val motion = pill.motion
        // Told once: this runs again when a timer starts.
        val news = newest != null && newest != Inbox.shown(c)
        val first = news && !had[0]
        val started = live && !ran[0]
        ran[0] = live
        had[0] = unread > 0
        if (news) Inbox.setShown(c, newest)
        when {
            reduce || open || notice.shown -> { motion.waiting = false; motion.birth = DockPose.REST }
            // The app just opened and its first screen is still being built: let it settle.
            motion.waiting -> { delay(600); motion.waiting = false }
            // Growing takes the drop away for a moment: not from a running timer or the tick of one just done.
            first && !live && !deck.done -> motion.grow()
            news || started -> motion.pulse()
        }
        pill.kick()
    }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val press = animateFloatAsState(if (pressed && !open && !reduce) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 500f), label = "press")

    var rest by remember { mutableStateOf(DockSize()) }
    val pose: () -> DockPose = remember(pill) {
        {
            pill.tick.intValue
            DockPose(rest, pill.motion.birth, swap.value, pill.motion.glide(), press.value, pill.motion.opening)
        }
    }
    remember(notice, pill) { notice.pill = pill; notice.pose = pose; notice.swap = { swap.value } }
    androidx.compose.runtime.SideEffect { notice.island = island; notice.done = deck.done; notice.needs = needs }
    val hold = rememberHold({ deck.current?.takeIf { !deck.done && !deck.moving } }) { h -> LiveNow.act(c, h); again++ }
    val moving by remember { derivedStateOf { swap.value > 0.002f } }
    val opened by remember { derivedStateOf { swap.value > 0.45f } }
    /** The drop's face goes where the glass is. */
    val follow: GraphicsLayerScope.() -> Unit = {
        val p = pose()
        translationX = (p.dropR - rest.dropX) * density
        translationY = p.dropY * density
        alpha = p.face
        scaleX = p.faceScale
        scaleY = p.faceScale
        rotationZ = p.faceTurn
    }

    Layout(
        content = {
            // The gap beside the droplet and the glass's rim: a near miss never reaches the page behind.
            Box(Modifier.layoutId("under").pointerInput(Unit) {})
            Box(Modifier.layoutId("glass").glassDock(backdrop, pill, { rest }, pose) { 1f - (swap.value / 0.22f).coerceIn(0f, 1f) })
            Box(
                Modifier.layoutId("dock").graphicsLayer { alpha = 1f - (swap.value / 0.22f).coerceIn(0f, 1f) },
                propagateMinConstraints = true,
            ) { dock(pill, pose) }
            Box(Modifier.layoutId("mini")) {
                if (moving) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = ((swap.value - 0.55f) / 0.35f).coerceIn(0f, 1f) }
                            .clip(CircleShape)
                            .clickable(enabled = opened, role = Role.Button, onClickLabel = "Show the tabs") { open = false }
                            .semantics { contentDescription = "Tabs" },
                        contentAlignment = Alignment.Center,
                    ) { FrostNavGlyph(icon, true) }
                }
            }
            Box(
                Modifier.layoutId("drop").pointerInput(Unit) {
                    awaitPointerEventScope { while (true) touched = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed } }
                }.pointerInput(notice) { pullNotice(notice) }
                    .pointerInput(deck, notice) { swipeTimers(deck, { if (swap.value > .5f) size.width * .6f else size.height.toFloat() }) { !notice.shown } },
            ) {
                // The touch target rests in place; only the faces move with the glass, so they are not clipped to it.
                Box(
                    Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .focusRequester(notice.dropFocus)
                        .holdPress(hold)
                        .clickable(
                            interactionSource = source,
                            indication = GlassFocusIndication,
                            role = Role.Button,
                            onClickLabel = when { !running -> "Open notifications"; open -> "Open"; else -> "Show more" },
                        ) {
                            when {
                                island == null -> notice.show(true)
                                deck.done -> { open = false; go(island.go) }
                                !open -> open = true
                                !island.live && all.size > 1 -> { open = false; next() }
                                else -> { open = false; go(island.go) }
                            }
                        }
                        .semantics {
                            contentDescription = if (island == null) noticeLabel(asks, unread - asks) else if (deck.done) finished(island) else spoken(island)
                            if (island != null) customActions = listOfNotNull(
                                CustomAccessibilityAction("Open notifications") { notice.show(true); true },
                                if (deck.others > 0) CustomAccessibilityAction("Next timer") { deck.next(Clock.ms()); true } else null,
                            )
                            island?.hold?.takeIf { !deck.done }?.let { h -> onLongClick(h.title) { hold.fire(h); true } }
                        },
                )
                Hung(
                    modifier = Modifier.graphicsLayer(follow),
                    small = {
                        Box(
                            Modifier
                                .fillMaxSize()
                                // The list draws it on top of its card.
                                .graphicsLayer { alpha = if (notice.shown) 0f else (1f - swap.value / 0.35f).coerceIn(0f, 1f) }
                                .clearAndSetSemantics {},
                            contentAlignment = Alignment.Center,
                        ) {
                            // Two cards on their way past each other; both fade, so neither leaves the glass.
                            Box(Modifier.fillMaxSize().graphicsLayer { card(deck.offset, 38.dp) }) {
                                key(deck.turn) {
                                    Swap(island to deck.done, key = { (i, done) -> listOf(i?.live, i?.paused, i?.icon, done) }) { (i, done) -> PillFace(i, done) { again++ } }
                                }
                            }
                            if (running) deck.side?.let { s ->
                                Box(Modifier.fillMaxSize().graphicsLayer { card(deck.offset.let { if (it < 0) it + 1f else it - 1f }, 38.dp) }) { PillFace(s, deck.sideDone) }
                            }
                            HoldRing(hold, 3.dp, Modifier.fillMaxSize().padding(1.5.dp))
                            Badge(asks, running)
                        }
                    },
                    wide = {
                        val i = last[0]
                        if (moving && i != null) {
                            Wide(
                                i, deck, hold, asks, unread - asks, opened,
                                Modifier.graphicsLayer { alpha = ((swap.value - 0.5f) / 0.4f).coerceIn(0f, 1f) * (1f - DockPose.ease(notice.p / .15f)) },
                                inbox = { notice.show(true) },
                            )
                        }
                    },
                    wideW = { wideWidth(rest) },
                )
            }
            // The badge's own target, up and right of the drop, so it never takes the drop's taps.
            Box(Modifier.layoutId("alert")) {
                // It stays while the list is pulled from it, and a hold or a sideways swipe is the droplet's.
                if (asks > 0 && running && !moving) Box(
                    Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .pointerInput(notice) { pullNotice(notice) }
                        .pointerInput(deck, notice) { swipeTimers(deck, { rest.h.dp.toPx() }) { !notice.shown } }
                        .holdPress(hold)
                        .clickable(interactionSource = null, indication = GlassFocusIndication, role = Role.Button, onClickLabel = "Open notifications") { notice.show(true) }
                        .semantics { contentDescription = noticeLabel(asks, 0) },
                )
            }
        },
        modifier = modifier.fillMaxWidth().onGloballyPositioned { notice.at = it.positionInRoot() + Offset(0f, it.size.height / 2f) },
    ) { parts, constraints ->
        fun part(id: String) = parts.first { it.layoutId == id }
        val avail = constraints.maxWidth
        val screen = avail.toDp().value
        val w = DockSize.width(screen, fontScale)
        val d = part("dock").measure(Constraints.fixedWidth(w.dp.roundToPx()))
        val h = d.height
        val x = DockSize.x(screen, w).dp.roundToPx()
        val r = DockSize(x.toDp().value, d.width.toDp().value, h.toDp().value)
        if (rest != r) { rest = r; notice.rest = r }
        val p = swap.value.coerceIn(0f, 1f)
        val round = h.toFloat()
        val wide = wideWidth(r).dp.toPx()
        val rim = 4.dp.roundToPx()
        val under = part("under").measure(Constraints.fixed(r.dropX.dp.roundToPx() + h / 2, h + 2 * rim))
        val glass = part("glass").measure(Constraints.fixed(avail, h))
        val mini = part("mini").measure(Constraints.fixed(h, h))
        val alert = part("alert").measure(Constraints.fixed(48.dp.roundToPx(), 48.dp.roundToPx()))
        val drop = part("drop").measure(Constraints.fixed((round + (wide - round) * p).roundToInt(), h))
        // Its right end stays put; round, it is centred on the drop.
        val right = x + r.dropX.dp.toPx() + h / 2f
        layout(avail, h) {
            under.place(x, -rim)
            glass.place(0, 0)
            if (swap.value < 0.22f) d.place(x, 0)
            if (swap.value > 0.45f) mini.place(x + 4.dp.roundToPx(), 0)
            drop.place((right - drop.width).roundToInt(), 0)
            val mid = x + r.dropX.dp.roundToPx()
            alert.place(min(mid + 4.dp.roundToPx(), avail - alert.width), h / 2 - 50.dp.roundToPx())
        }
    }
}

/** The open drop's width in dp, beside the dock drawn in to a circle. */
private fun wideWidth(s: DockSize): Float = s.dropX + s.h / 2f - (s.h + 8f + DockPose.SWAP_GAP)

/**
 * The drop's two faces, both hanging from its right end: [small] is a square moved by [modifier] with the
 * glass, [wide] is [wideW] dp wide and shows only what the drop has room for.
 */
@Composable
private fun Hung(modifier: Modifier, small: @Composable () -> Unit, wide: @Composable () -> Unit, wideW: () -> Float) {
    Layout(content = { Box(modifier) { small() }; Hang(wide, wideW) }) { parts, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val a = parts[0].measure(Constraints.fixed(h, h))
        val b = parts[1].measure(Constraints.fixed(w, h))
        layout(w, h) {
            a.place(w - h, 0)
            b.place(0, 0)
        }
    }
}

@Composable
private fun Hang(content: @Composable () -> Unit, width: () -> Float) {
    Layout(content = { Box { content() } }, modifier = Modifier.clip(CircleShape)) { parts, constraints ->
        val w = constraints.maxWidth
        val p = parts[0].measure(Constraints.fixed(max(width().dp.roundToPx(), w), constraints.maxHeight))
        layout(w, constraints.maxHeight) { p.place(w - p.width, 0) }
    }
}

private fun noticeLabel(asks: Int, unread: Int) = listOfNotNull(
    "Notifications", if (asks > 0) "$asks need${if (asks == 1) "s" else ""} you" else null, if (unread > 0) "$unread new" else null,
).joinToString(", ")

private fun finished(i: LiveNow.Island) = if (i.starts) "${i.title}, now" else "${i.title}, done"

/** One card [at] card widths from its place, [by] apart: it fades and shrinks a little on the way. */
private fun GraphicsLayerScope.card(at: Float, by: Dp) {
    val a = abs(at).coerceAtMost(1f)
    translationX = at * by.toPx()
    alpha = (1f - 1.5f * a).coerceIn(0f, 1f)
    scaleX = 1f - .18f * a
    scaleY = scaleX
}

/** A sideways swipe on the drop goes through the timers; up and down stays with [pullNotice]. */
private suspend fun PointerInputScope.swipeTimers(deck: TimerDeck, width: () -> Float, may: () -> Boolean) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    if (!may()) return@awaitEachGesture
    val speed = VelocityTracker()
    var on = false
    var alone = false // nothing to swipe to: the finger moves nothing, and is no tap either
    var last = 0f
    var v = 0f
    try {
        while (true) {
            val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (ch.isConsumed) break // a tap, a hold or the pull took it
            speed.addPosition(ch.uptimeMillis, ch.position)
            val dx = ch.position.x - down.position.x
            val dy = ch.position.y - down.position.y
            if (!ch.pressed) {
                if (alone) ch.consume()
                if (on) { ch.consume(); v = speed.calculateVelocity().x / width() }
                break
            }
            if (alone) { ch.consume(); continue }
            if (!on) {
                val slop = viewConfiguration.touchSlop
                if (abs(dy) > slop && abs(dy) >= abs(dx)) break
                if (abs(dx) <= slop) continue
                if (!deck.grab()) {
                    if (deck.current == null) break
                    alone = true
                    ch.consume()
                    continue
                }
                on = true
                last = down.position.x + if (dx > 0) slop else -slop
            }
            ch.consume()
            deck.drag((ch.position.x - last) / width())
            last = ch.position.x
        }
    } finally {
        if (on) deck.release(v)
    }
}

// ---------------- press and hold ----------------

/** A press held on the drop or on its key: [fill] is how full the ring around it is. */
@Stable
internal class HoldState(private val scope: CoroutineScope, val target: () -> LiveNow.Island?, private val buzz: () -> Unit, private val act: (LiveNow.Hold) -> Unit) {
    val fill = Animatable(0f)
    private var job: Job? = null

    fun begin() {
        job?.cancel()
        job = scope.launch {
            fill.snapTo(0f)
            delay(HoldPress.WAIT_MS)
            fill.animateTo(1f, tween((HoldPress.MS - HoldPress.WAIT_MS).toInt(), easing = LinearEasing))
        }
    }

    fun end() {
        job?.cancel()
        job = scope.launch { fill.animateTo(0f, tween(180)) }
    }

    fun fire(h: LiveNow.Hold) { buzz(); act(h) }
}

@Composable
private fun rememberHold(target: () -> LiveNow.Island?, act: (LiveNow.Hold) -> Unit): HoldState {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val now by rememberUpdatedState(act)
    return remember { HoldState(scope, target, { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }) { now(it) } }
}

/** Held long enough, the timer it began on does its [LiveNow.Hold]; the tap under it is then off. A move lets go. */
private fun Modifier.holdPress(s: HoldState) = pointerInput(s) {
    awaitEachGesture {
        // First in line, so a completed hold can take the lift away from the tap.
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val i = s.target() ?: return@awaitEachGesture
        val h = i.hold ?: return@awaitEachGesture
        s.begin()
        try {
            val let = withTimeoutOrNull(HoldPress.MS) {
                while (true) {
                    val all = awaitPointerEvent(PointerEventPass.Initial).changes
                    val ch = all.firstOrNull { it.id == down.id }
                    if (ch == null || !ch.pressed || all.size > 1 || (ch.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                }
                true
            }
            if (let == null) {
                val still = s.target()
                if (still?.id == i.id && still.hold == h) s.fire(h)
                s.end()
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    e.changes.forEach { it.consume() }
                    if (e.changes.none { it.pressed }) break
                }
            }
        } finally {
            s.end()
        }
    }
}

@Composable
private fun HoldRing(s: HoldState, line: Dp, modifier: Modifier) {
    val ink = Pal.greenInk
    Canvas(modifier) {
        val p = s.fill.value
        if (p <= 0f) return@Canvas
        val l = line.toPx()
        drawArc(ink, -90f, 360f * p, false, Offset(l / 2, l / 2), Size(size.width - l, size.height - l), style = Stroke(l, cap = StrokeCap.Round))
    }
}

/** "Studying, 24 minutes left, and 1 more", or "Next: Wake alarm, 6:20 am". */
private fun spoken(i: LiveNow.Island): String {
    if (!i.live) return "Next: ${i.title}, ${i.text}"
    val left = i.count?.let { "$it ${i.unit}" + if (i.paused) ", paused" else "" } ?: if (i.paused) DropFace.clock(i.still) + " left" else run {
        val m = ((i.endsAt - Clock.ms() + 59_999) / 60_000).coerceAtLeast(0)
        if (m == 1L) "1 minute left" else "$m minutes left"
    }
    return "${i.title}, $left" + if (i.more > 0) ", and ${i.more} more" else ""
}

/** The round droplet's face: a timer's ring, what comes next, or the message icon. */
@Composable
internal fun PillFace(i: LiveNow.Island?, done: Boolean = false, onEnd: () -> Unit = {}) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    when {
        i == null -> FrostIcon(Glyph.CHAT, size = 23.dp)
        done -> FrostIcon(if (i.starts) i.icon else Glyph.CHECK, size = 25.dp, ink = Pal.greenInk)
        i.paused -> Small(Glyph.PAUSE, i.count?.toString() ?: DropFace.brief(i.still))
        i.live -> Ring(i, onEnd)
        else -> Small(i.icon, ComingCore.small(Night.fmtTime(i.endsAt)))
    }
}

/**
 * How many wait for the user, up and right of the icon it sits on; further out ([aside]) where the droplet shows a time.
 * One size whatever the text size, so it never covers what it sits on; TalkBack reads the droplet's own label.
 */
@Composable
internal fun BoxScope.Badge(asks: Int, aside: Boolean) {
    val text = InboxCore.badge(asks)
    if (text.isEmpty()) return
    val out = if (aside) 7.dp else 0.dp
    val size = with(LocalDensity.current) { 11.dp.toSp() }
    val line = with(LocalDensity.current) { 14.dp.toSp() }
    // Its right end stays in place as the number grows.
    Layout(
        content = {
            Box(
                Modifier
                    .clearAndSetSemantics {}
                    .drawBehind {
                        // A drop of the same glass: soft shadow, a tint dense enough to read on, light from above, a bright rim.
                        val dark = Look.dark.value
                        val s = this.size
                        val round = CornerRadius(s.height / 2f)
                        for (i in 3 downTo 1) {
                            val o = i.dp.toPx()
                            drawRoundRect(Color.Black.copy(alpha = if (dark) .10f else .05f), Offset(-o, -o + 1.dp.toPx()), Size(s.width + 2 * o, s.height + 2 * o), CornerRadius(s.height / 2f + o))
                        }
                        drawRoundRect(if (dark) Color(0xEB5D6B79) else Color(0xF2F4F8FC), cornerRadius = round)
                        drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = if (dark) .34f else .9f), Color.White.copy(alpha = if (dark) .04f else .2f))), cornerRadius = round)
                        val l = 1.dp.toPx()
                        drawRoundRect(
                            Brush.verticalGradient(listOf(Color.White.copy(alpha = if (dark) .75f else 1f), Color.White.copy(alpha = if (dark) .18f else .55f))),
                            Offset(l / 2, l / 2), Size(s.width - l, s.height - l), CornerRadius((s.height - l) / 2f), style = Stroke(l),
                        )
                    }
                    .widthIn(min = 18.dp)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text,
                    style = MaterialTheme.typography.labelSmall.copy(color = if (Look.dark.value) Color.White else Color(0xFF1C1916), fontWeight = FontWeight.Bold, fontSize = size, lineHeight = line, letterSpacing = 0.sp),
                    maxLines = 1, softWrap = false,
                )
            }
        },
        modifier = Modifier.align(Alignment.Center),
    ) { parts, _ ->
        val p = parts[0].measure(Constraints())
        layout(0, 0) { p.place((21.dp + out).roundToPx() - p.width, -(20.dp + out).roundToPx()) }
    }
}

/** The time left, every second; [onEnd] once at zero. */
@Composable
private fun left(i: LiveNow.Island, onEnd: () -> Unit): Long {
    rememberTicker(1000)
    val ms = i.endsAt - Clock.ms()
    LaunchedEffect(i.endsAt, ms <= 0) { if (i.count == null && ms <= 0) onEnd() }
    return ms
}

@Composable
private fun Ring(i: LiveNow.Island, onEnd: () -> Unit) {
    val ms = left(i, onEnd)
    val part = if (i.count != null) 1f else DropFace.ring(ms, i.from, i.endsAt)
    val track = Pal.text.copy(alpha = 0.16f)
    val ink = Pal.greenInk
    Canvas(Modifier.fillMaxSize().padding(6.dp)) {
        val s = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
        val at = Offset(s.width / 2f, s.width / 2f)
        val box = Size(size.width - s.width, size.height - s.width)
        drawArc(track, 0f, 360f, false, at, box, style = s)
        if (part > 0f) drawArc(ink, -90f, 360f * part, false, at, box, style = s)
    }
    BasicText(
        i.count?.toString() ?: DropFace.brief(ms),
        Modifier.width(30.dp),
        style = MaterialTheme.typography.labelLarge.copy(
            color = Pal.text, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum",
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        ),
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 15.sp),
    )
}

/** An icon over a few characters: something further away and its time, or a paused timer and where it stands. */
@Composable
private fun Small(icon: Glyph, text: String) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    FrostIcon(icon, size = 18.dp)
    BasicText(
        text,
        Modifier.width(36.dp),
        style = MaterialTheme.typography.labelMedium.copy(
            color = Pal.text, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum",
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        ),
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp),
    )
}

/** The open drop: what runs and its clock, then the messages and, where holding does something, its key. */
@Composable
private fun Wide(i: LiveNow.Island, deck: TimerDeck, hold: HoldState, asks: Int, unread: Int, enabled: Boolean, modifier: Modifier, inbox: () -> Unit) {
    var hint by remember { mutableStateOf(false) }
    LaunchedEffect(hint) { if (hint) { delay(1800); hint = false } }
    LaunchedEffect(deck.turn, i.hold) { hint = false }
    Row(modifier.fillMaxSize().padding(start = 18.dp, end = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).clipToBounds()) {
            Box(Modifier.graphicsLayer { card(deck.offset, 110.dp) }) { WideFace(i, deck.done, if (hint) i.hold?.hint else null) }
            deck.side?.let { s -> Box(Modifier.graphicsLayer { card(deck.offset.let { if (it < 0) it + 1f else it - 1f }, 110.dp) }) { WideFace(s, deck.sideDone, null) } }
        }
        RoundKey(Glyph.CHAT, noticeLabel(asks, unread), enabled, asks, Pal.text, inbox)
        i.hold?.takeIf { !deck.done }?.let { h ->
            Box(contentAlignment = Alignment.Center) {
                // A tap only says what holding does.
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .holdPress(hold)
                        .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Show how") { hint = true }
                        .semantics {
                            contentDescription = "${h.title}. Press and hold"
                            onLongClick(h.title) { hold.fire(h); true }
                        },
                )
                Swap(h, key = { it.icon }) { FrostIcon(it.icon, size = 22.dp, ink = Pal.text) }
                HoldRing(hold, 2.5.dp, Modifier.size(38.dp))
            }
        }
    }
}

@Composable
private fun WideFace(i: LiveNow.Island, done: Boolean, hint: String?) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    FrostIcon(if (done && !i.starts) Glyph.CHECK else i.icon, size = 22.dp, ink = Pal.greenInk)
    Column(Modifier.weight(1f).padding(start = 11.dp, end = 4.dp).clearAndSetSemantics {}) {
        Text(
            hint ?: ((if (done && i.starts) i.title else i.short) + if (i.more > 0) "  +${i.more}" else ""),
            style = MaterialTheme.typography.labelMedium, color = Pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        val text = when {
            done -> if (i.starts) "Now" else "Done"
            i.count != null -> "${i.count} ${i.unit}"
            i.paused -> DropFace.clock(i.still)
            i.live -> DropFace.clock(left(i) {})
            else -> Night.fmtTime(i.endsAt) + " · " + UserAlarmCore.ringsIn(Night.now(), Night.fromMillis(i.endsAt))
        }
        BasicText(
            text,
            style = MaterialTheme.typography.titleMedium.copy(color = Pal.text, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 17.sp),
        )
    }
}

@Composable
private fun RoundKey(g: Glyph, label: String, enabled: Boolean, asks: Int, ink: Color, onClick: () -> Unit) {
    Box(Modifier.fillMaxHeight().width(44.dp), contentAlignment = Alignment.Center) {
        // Only the touch is clipped to the circle, not the badge's shadow.
        Box(
            Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
        )
        FrostIcon(g, size = 22.dp, ink = ink)
        Badge(asks, false)
    }
}
