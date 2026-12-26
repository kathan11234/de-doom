package com.dedoom.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The droplet's list of notifications (Dec 2026, from the "Dynamic Pill" reference). A tap or an upward pull turns
 * the droplet itself into a glass card above the dock, and back into the same place.
 *   NoticePose  - the card at one moment
 *   NoticeState - open or not, and the finger on it; its spring is DockMotion's
 *   InboxPanel  - the dimmed page, the card and its rows
 * First what waits for the user (Needs.kt), then every notification. Opening the list reads nothing; tapping a row does.
 */

/**
 * The card [p] of the way from the droplet of [dock] (0) to the open list (1), in dp on a screen [screen] wide.
 * [tall] is the screen's height. [left] is the resting pill's left edge, [cy] its centre line; [roof] is as high as the card may reach.
 */
class NoticePose(screen: Float, roof: Float, left: Float, cy: Float, half: Float, dock: DockPose, val p: Float, fontScale: Float = 1f, tall: Float = 0f) {
    val x: Float
    val y: Float
    val w: Float
    val h: Float
    val corner: Float
    /** The message icon's centre, from the card's corner. */
    val iconX: Float
    val iconY: Float
    /** How visible the card's glass, the dimmed page, the heading and the rows are. */
    val surface = ease(p / .15f)
    val shade = ease(p)
    val panel = ease((p - .38f) / .47f)
    val rows = ease((p - .55f) / .42f)
    /** How far right the heading still is. */
    val headShift: Float

    init {
        val lift = ease(p / .82f)
        val spread = ease((p - .14f) / .84f)
        val body = ease((p - .32f) / .68f)
        val r = dock.full
        val w0 = dock.dropR - dock.fullL + 2f * r
        val end = card(screen, roof, cy, half, fontScale, tall)
        w = mix(w0, end.width, spread)
        h = mix(2f * r, end.height, body)
        x = mix(left + dock.fullL - r, end.left, spread)
        y = mix(cy + dock.dropY - r, end.top, lift)
        corner = mix(r, CORNER, body)
        iconX = mix(w0 - r, 34f, spread)
        iconY = mix(r, 36f, body)
        // From the wide pill the icon comes from the right: the heading stays beside it.
        headShift = 12f * (1f - spread) + max(0f, iconX - 34f)
    }

    companion object {
        const val CORNER = 26f
        const val HEAD = 70f

        /** The open card: 17 dp above the dock's glass, 40% of the screen or at least three rows, less where there is no room. */
        fun card(screen: Float, roof: Float, cy: Float, half: Float, fontScale: Float = 1f, tall: Float = 0f): Rect {
            val w = min(screen - 32f, 480f)
            val bottom = cy - half - 17f
            val h = min(max(306f, .4f * tall) * fontScale.coerceIn(1f, 1.6f), max(bottom - roof, 120f))
            return Rect((screen - w) / 2f, bottom - h, (screen + w) / 2f, bottom)
        }

        private fun ease(v: Float) = DockPose.ease(v)
        private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    }
}

/** Shared by the droplet (NowBell.kt), which tells where it is, and the list. */
@Stable
class NoticeState {
    /** Where it is heading: the list, or back to the droplet. */
    var open by mutableStateOf(false)
        private set
    internal var pill by mutableStateOf<PillState?>(null)
    internal var pose: () -> DockPose = { DockPose(DockSize(), DockPose.REST) }
    internal var rest by mutableStateOf(DockSize())
    /** The dock's row on screen, in pixels: its left end and centre line. */
    internal var at by mutableStateOf(Offset.Zero)
    /** What the droplet shows, so its face goes along; [swap] is how far it is drawn out to the wide pill. */
    internal var island by mutableStateOf<LiveNow.Island?>(null)
    /** It has just reached its end. */
    internal var done by mutableStateOf(false)
    internal var swap: () -> Float = { 0f }
    internal var needs by mutableStateOf(emptyList<Need>())
    internal val dropFocus = FocusRequester()
    internal var focused = false

    /** 0 the droplet .. 1 the list. Read while drawing. */
    val p: Float get() = pill?.let { it.tick.intValue; it.motion.opening } ?: 0f
    /** Any of the card is there. */
    val shown by derivedStateOf { open || p > 0f }
    /** It takes touches; closing, it gives them back to the page and the dock before its last bit is gone. */
    val touch by derivedStateOf { open || pill?.let { it.tick.intValue; it.motion.taken } == true }
    /** Far enough open for its buttons and rows. */
    val ready by derivedStateOf { open && p > .8f }

    fun show(on: Boolean) {
        val s = pill ?: return
        open = on
        s.motion.show(on)
        s.tick.intValue++
        s.kick()
        if (!on && focused) runCatching { dropFocus.requestFocus() }
    }

    internal fun scrub(to: Float) {
        val s = pill ?: return
        s.motion.scrub(to)
        s.tick.intValue++
    }

}

/**
 * Pulls the list open (up) or shut (down), 160 dp for all of it; let go past 40% it stays open. [may]: whether a touch
 * starting here counts. [tap]: a touch that did not move; null when something else takes taps. Its node must not move.
 */
internal suspend fun PointerInputScope.pullNotice(notice: NoticeState, may: (Offset) -> Boolean = { true }, tap: ((Offset) -> Unit)? = null) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = tap != null)
    if (!may(down.position)) return@awaitEachGesture
    BgMotion.onGlass()
    val was = notice.open
    val slop = viewConfiguration.touchSlop
    var from = 0f
    var base = Float.NaN // the finger's height when the pull began
    var done = false
    try {
        while (true) {
            val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (ch.isConsumed) break
            if (!ch.pressed) {
                done = true
                if (!base.isNaN()) { ch.consume(); notice.show(notice.p > .4f) } else tap?.invoke(down.position)
                break
            }
            val dy = ch.position.y - down.position.y
            if (base.isNaN() && abs(dy) > slop && abs(dy) > abs(ch.position.x - down.position.x)) {
                base = down.position.y + if (dy > 0) slop else -slop
                from = notice.p
            }
            if (!base.isNaN() && ch.positionChanged()) {
                ch.consume()
                notice.scrub(from + (base - ch.position.y) / 160.dp.toPx())
            }
        }
    } finally {
        if (!done && !base.isNaN()) notice.show(was)
    }
}

/** A rounded rectangle [w] by [h] pixels at the corner of whatever it clips. */
internal data class CardShape(val w: Float, val h: Float, val r: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(RoundRect(0f, 0f, w, h, CornerRadius(min(r, min(w, h) / 2f))))
}

private val CardLight = listOf(Color(0xDFFAFCFF), Color(0xEFE5EBF4))
private val CardDark = listOf(Color(0xF5404B56), Color(0xF529323B))
private const val CARD_BLUR_DP = 14f
/** The page behind the card is blurred at a quarter of its size. */
private const val SMALL = 4f

/** The list, over the whole screen. [open] opens a page: of what needs the user, or Now and next. */
@Composable
fun InboxPanel(notice: NoticeState, backdrop: Backdrop?, open: (Page) -> Unit) {
    // Only while open, so it is the last one added and wins over the pages'.
    if (notice.open) BackHandler { notice.show(false) }
    val list = rememberLazyListState()
    // Saved, so what was typed in one review can't come back in the next one's sheet.
    var review by rememberSaveable(
        stateSaver = listSaver<Need.Review?, String>({ r -> r?.let { listOf(it.kind.name, it.id) }.orEmpty() }, { l -> l.takeIf { it.size == 2 }?.let { Need.Review(Need.Kind.valueOf(it[0]), it[1]) } }),
    ) { mutableStateOf(null) }
    review?.let { NeedSheet(it) { review = null; Needs.version.intValue++ } }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    // Built shortly after the first screen, and kept: opening it then only has to draw.
    var built by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(2600); Quiet.wait(); built = true }
    if (!built && !notice.shown) return

    val density = LocalDensity.current
    val roof = WindowInsets.statusBars.getTop(density) / density.density + 12f
    var size by remember { mutableStateOf(IntSize.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val pose: () -> NoticePose = {
        val d = density.density
        val s = notice.rest
        NoticePose(
            size.width / d, roof, (notice.at.x - origin.x) / d + s.x, (notice.at.y - origin.y) / d, s.h / 2f + 4f,
            notice.pose(), notice.p, density.fontScale, size.height / d,
        )
    }
    val currentPose by androidx.compose.runtime.rememberUpdatedState(pose)
    Box(
        Modifier
            .fillMaxSize()
            // Kept but not placed while closed: not drawn, touched or read out.
            .layout { m, c ->
                val a = m.measure(c)
                size = IntSize(a.width, a.height)
                layout(a.width, a.height) { if (notice.shown) a.place(0, 0) }
            }
            .onGloballyPositioned { origin = it.positionInRoot() }
            .then(if (!notice.touch) Modifier else Modifier.pointerInput(notice) {
                pullNotice(notice, may = {
                    val n = currentPose()
                    val x = it.x / this.density
                    val y = it.y / this.density
                    x in n.x..n.x + n.w && y in n.y..n.y + min(n.h, NoticePose.HEAD * fontScale.coerceAtLeast(1f))
                }, tap = {
                    // Its icon, or anywhere on it while it closes.
                    val n = currentPose()
                    if (!notice.open || it.x / this.density < n.x + 57f) notice.show(!notice.open)
                })
            }),
    ) {
        if (size.width == 0) return@Box
        val dark = Look.dark.value
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = pose().shade }
                .background(if (dark) Color(0x45090C10) else Color(0x1F232931))
                .then(if (!notice.touch) Modifier else Modifier.clickable(interactionSource = null, indication = null, onClickLabel = "Close notifications") { notice.show(false) })
                .semantics { contentDescription = "Close notifications" },
        )
        Box(Modifier.fillMaxSize().noticeGlass(backdrop, dark, { origin }, pose))
        val d = density.density
        val card = NoticePose.card(size.width / d, roof, (notice.at.y - origin.y) / d, notice.rest.h / 2f + 4f, density.fontScale, size.height / d)
        Box(
            Modifier
                // Invisible long before it stops taking touches.
                .layout { m, c -> m.measure(c).let { a -> layout(a.width, a.height) { if (notice.touch) a.place(0, 0) } } }
                .graphicsLayer {
                    val n = pose()
                    translationX = n.x * d
                    translationY = n.y * d
                    clip = true
                    shape = CardShape(n.w * d, n.h * d, n.corner * d)
                    alpha = n.panel
                }
                .requiredSizeTopLeft(card.width, card.height)
                // Keeps touches on the card from the dimmed page under it.
                .pointerInput(Unit) {}
                .onFocusChanged { notice.focused = it.hasFocus }
                .focusProperties { onExit = { if (notice.open) cancelFocusChange() } }
                .focusGroup()
                .semantics { paneTitle = "Notifications" },
        ) {
            Notices(notice, list, expanded, { expanded = it }, pose, card.width, { review = it }) { p, id ->
                if (p == Page.REQUEST) RequestNav.id.value = id
                notice.show(false)
                open(p)
            }
        }
        // The droplet's face, on top: it rides from the droplet to the card's corner.
        val h = notice.rest.h
        Box(
            Modifier
                .requiredSize(h.dp)
                .graphicsLayer {
                    val n = pose()
                    val q = notice.pose()
                    translationX = (n.x + n.iconX - h / 2f) * d
                    translationY = (n.y + n.iconY - h / 2f) * d
                    scaleX = q.faceScale
                    scaleY = q.faceScale
                    rotationZ = q.faceTurn
                    alpha = q.face
                },
            contentAlignment = Alignment.Center,
        ) {
            val i = notice.island
            if (i != null) Box(
                Modifier.fillMaxSize().graphicsLayer {
                    alpha = (1f - DockPose.ease(notice.p / .3f)) * (1f - notice.swap() / .35f).coerceIn(0f, 1f)
                },
            ) { PillFace(i, notice.done) }
            FrostIcon(Glyph.CHAT, Modifier.graphicsLayer { alpha = if (i == null) 1f else DockPose.ease((notice.p - .1f) / .3f) }, 23.dp)
            if (!notice.open) Badge(NeedsCore.count(notice.needs), i != null)
        }
    }
}

/** At this size and the parent's corner, whatever room there is. */
private fun Modifier.requiredSizeTopLeft(w: Float, h: Float) = layout { m, _ ->
    val a = m.measure(androidx.compose.ui.unit.Constraints.fixed(w.dp.roundToPx(), h.dp.roundToPx()))
    layout(a.width, a.height) { a.place(0, 0) }
}

/** The card: its shadow, the page softly blurred behind it (never bent), its tint and rim. */
@Composable
private fun Modifier.noticeGlass(backdrop: Backdrop?, dark: Boolean, origin: () -> Offset, pose: () -> NoticePose): Modifier {
    val pane = rememberGraphicsLayer()
    val paint = remember { android.graphics.Paint() }
    return drawWithCache {
        if (backdrop != null) {
            val blur = ((CARD_BLUR_DP * density / SMALL - .5f) / .57735f).coerceAtLeast(.1f)
            pane.renderEffect = BlurEffect(blur, blur, TileMode.Clamp)
            pane.clip = true
            val at = backdrop.origin - origin()
            pane.record(this, layoutDirection, IntSize((size.width / SMALL).roundToInt(), (size.height / SMALL).roundToInt())) {
                scale(1f / SMALL, Offset.Zero) { translate(at.x, at.y) { drawLayer(backdrop.layer) } }
            }
        }
        val path = Path()
        // Without the blur the tint alone keeps the page's words out.
        val tint = (if (dark) CardDark else CardLight).map { if (backdrop == null) it.copy(alpha = .97f) else it }
        val rim = Color.White.copy(alpha = if (dark) .07f else .2f)
        val top = Color.White.copy(alpha = if (dark) .15f else .6f)
        val dim = if (dark) Color(0x45090C10) else Color(0x1F232931)
        onDrawBehind {
            val n = pose()
            if (n.surface <= 0f) return@onDrawBehind
            val r = Rect(Offset(n.x, n.y) * density, Size(n.w, n.h) * density)
            path.rewind()
            path.addRoundRect(RoundRect(r, CornerRadius(min(n.corner, min(n.w, n.h) / 2f) * density)))
            drawLensShadow(path, (20f * n.p).dp, (9f * n.p).dp, Color.Black.copy(alpha = n.p * if (dark) .32f else .13f), paint)
            clipPath(path) {
                if (backdrop != null) {
                    pane.alpha = n.surface
                    scale(SMALL, Offset.Zero) { drawLayer(pane) }
                    drawRect(dim.copy(alpha = dim.alpha * n.shade * n.surface), r.topLeft, r.size)
                }
                drawRect(Brush.verticalGradient(tint, r.top, r.bottom), r.topLeft, r.size, alpha = n.surface)
                // Half of each line is outside the clip: 1 dp stays.
                drawPath(path, rim, alpha = n.surface, style = Stroke(2.dp.toPx()))
                drawPath(path, Brush.verticalGradient(listOf(top, top.copy(alpha = 0f)), r.top, r.top + 14.dp.toPx()), alpha = n.surface, style = Stroke(2.dp.toPx()))
            }
        }
    }
}

@Composable
private fun Notices(
    notice: NoticeState,
    list: LazyListState,
    expandedId: String?,
    expand: (String?) -> Unit,
    pose: () -> NoticePose,
    width: Float,
    review: (Need.Review) -> Unit,
    open: (Page, id: String) -> Unit,
) {
    val c = LocalContext.current
    val reduce = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    val items = remember(Inbox.version.intValue) { Inbox.items(c) }
    val unread = InboxCore.unread(items)
    val expanded = expandedId?.takeIf { id -> items.any { it.id == id } }
    val needs = notice.needs
    // New ones: at the top with nothing unfolded they slide in; otherwise what is being read stays where it is.
    val keys = buildList {
        if (needs.isNotEmpty()) { add(NEEDS); needs.forEach { add(it.key) }; if (items.isNotEmpty()) add(RECEIVED) }
        items.forEach { add(it.id) }
    }
    val before = remember { arrayOf(keys) }
    val fresh = remember { HashSet<String>() }
    // One that waits for an answer came while the list is open: it is brought into view, wherever the list stands.
    var reveal by remember { mutableStateOf<String?>(null) }
    val keysNow by rememberUpdatedState(keys)
    LaunchedEffect(reveal) {
        val key = reveal ?: return@LaunchedEffect
        // Never under a finger, and not before the rows have made their room.
        snapshotFlow { list.isScrollInProgress }.first { !it }
        delay(ARRIVE_MS + 40L)
        // Answered already, by the other phone or here: nothing moves.
        if (key in keysNow) list.bringIn(key, { keysNow }, reduce)
        reveal = null
    }
    SideEffect {
        val old = before[0]
        if (keys == old) return@SideEffect
        before[0] = keys
        val added = keys - old.toSet()
        if (notice.shown) needs.firstOrNull { it.counts && it.key in added }?.let { reveal = it.key }
        if (notice.shown && list.isScrollInProgress) return@SideEffect
        // Closed, and something new came: it opens at the top, not where the last row was read.
        if (!notice.shown && added.any { it != NEEDS && it != RECEIVED }) {
            expand(null)
            list.requestScrollToItem(0)
            return@SideEffect
        }
        if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 && expanded == null) {
            if (added.isEmpty()) return@SideEffect
            if (notice.shown && !reduce) fresh += added.take(8)
            list.requestScrollToItem(0)
        } else {
            // The unfolded row, else the first notification in view, else whatever is on top.
            val seen = list.layoutInfo.visibleItemsInfo.filter { it.key in keys }
            val anchor = seen.firstOrNull { it.key == expanded } ?: seen.firstOrNull { v -> items.any { it.id == v.key } } ?: seen.firstOrNull()
            if (anchor != null) list.requestScrollToItem(keys.indexOf(anchor.key), -anchor.offset)
        }
    }
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(notice.ready) { if (notice.ready) runCatching { closeFocus.requestFocus() } }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = NoticePose.HEAD.dp).padding(start = 57.dp, end = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).graphicsLayer { translationX = pose().headShift * density }) {
                Text(
                    "Notifications", Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold),
                    color = Pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    NeedsCore.line(NeedsCore.count(needs), unread, items.isEmpty() && needs.isEmpty()),
                    Modifier.padding(top = 2.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp), color = Pal.dim, maxLines = 1,
                )
            }
            Box(
                Modifier
                    // Stays in the card's own corner while that is still narrower.
                    .graphicsLayer { translationX = (pose().w - width) * density }
                    .size(44.dp)
                    .clip(CircleShape)
                    .focusRequester(closeFocus)
                    .clickable(enabled = notice.ready, role = Role.Button) { notice.show(false) }
                    .semantics { contentDescription = "Close notifications" },
                contentAlignment = Alignment.Center,
            ) { FrostIcon(Glyph.CROSS, size = 21.dp, ink = Pal.dim) }
        }
        rememberTicker(15_000) // the ages
        val now = Clock.ms()
        LazyColumn(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
                .graphicsLayer { alpha = pose().rows },
            state = list,
            userScrollEnabled = notice.ready,
        ) {
            if (needs.isNotEmpty()) item(key = NEEDS) { Label("Needs you") }
            itemsIndexed(needs, key = { _, it -> it.key }) { i, it ->
                NeedRow(it, i > 0, notice.ready, arrive = { fresh.remove(it.key) }) {
                    if (it.review != null) review(it.review) else it.page?.let { p -> open(p, it.id.substringAfter(':')) }
                }
            }
            if (needs.isNotEmpty() && items.isNotEmpty()) item(key = RECEIVED) { Label("Received") }
            itemsIndexed(items, key = { _, it -> it.id }) { i, it ->
                val unfolded = it.id == expanded
                NoticeRow(
                    it, unfolded, now, line = (i > 0 || needs.isEmpty()) && (expanded == null || !unfolded && items.getOrNull(i - 1)?.id != expanded),
                    enabled = notice.ready, arrive = { fresh.remove(it.id) }, reduce = reduce,
                ) {
                    expand(if (unfolded) null else it.id)
                    Inbox.markSeen(c, it.id)
                    if (!unfolded) scope.launch { list.keepInView(it.id, reduce) }
                }
            }
            item(key = "next") {
                Column {
                    if (items.isEmpty()) Text(
                        "Every notification from de-doom will show here.", Modifier.padding(horizontal = 6.dp, vertical = 14.dp),
                        style = MaterialTheme.typography.bodyMedium, color = Pal.dim,
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .topLine()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = notice.ready, role = Role.Button) { open(Page.NEXT, "") }
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FrostIcon(Glyph.CLOCK, size = 20.dp)
                        Text("Now and next", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
                    }
                    if (items.isNotEmpty()) Text(
                        "Notifications stay here for 14 days.", Modifier.padding(start = 8.dp, end = 8.dp, bottom = 10.dp),
                        style = MaterialTheme.typography.labelMedium, color = Pal.dim,
                    )
                }
            }
        }
    }
}

/** Scrolls until the row [key] is all in view: the top of the list if that shows it, else the row itself. */
private suspend fun LazyListState.bringIn(key: String, keys: () -> List<String>, reduce: Boolean) {
    fun whole() = layoutInfo.visibleItemsInfo.any { it.key == key && it.offset >= 0 && it.offset + it.size <= layoutInfo.viewportEndOffset }
    suspend fun to(i: Int) { if (reduce) scrollToItem(i) else animateScrollToItem(i) }
    if (whole()) return
    to(0)
    val i = keys().indexOf(key)
    if (i >= 0 && !whole()) to(i)
}

/** Follows the row [id] while it unfolds, so all of it that fits is in view. */
private suspend fun LazyListState.keepInView(id: String, reduce: Boolean) {
    fun row() = layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
    withFrameNanos {}
    row()?.let { if (it.offset < 0) if (reduce) scrollBy(it.offset.toFloat()) else animateScrollBy(it.offset.toFloat()) }
    val until = System.nanoTime() + 320_000_000L
    do {
        withFrameNanos {}
        val r = row() ?: return
        val over = min(r.offset + r.size - layoutInfo.viewportEndOffset, r.offset)
        if (over > 0) scrollBy(over.toFloat())
    } while (System.nanoTime() < until)
}

private const val NEEDS = "needs"
private const val RECEIVED = "received"
private val Need.key: String get() = "need:$id"

@Composable
private fun Label(text: String) = Text(
    text, Modifier.padding(start = 6.dp, top = 6.dp, bottom = 4.dp).semantics { heading() },
    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = Pal.dim,
)

/** The sheet where the user answers: the same cards and rules as ever (PartnerCards.kt, PartnerHub.kt, CtlPermissions.kt). */
@Composable
internal fun NeedSheet(r: Need.Review, onClose: () -> Unit) {
    val c = LocalContext.current
    // What was opened stays while the sheet slides away after the answer.
    val w = remember(r) { Sync.partner(c) }
    when (r.kind) {
        Need.Kind.REQUEST -> {
            val x = remember(r) { Sync.requestsToJudge(c, w).firstOrNull { it.id == r.id } }
            when {
                x == null -> LaunchedEffect(r) { onClose() }
                x.kind == RKind.UNLOCK && x.instant -> HubSheet(onClose) { close -> RequestCard(x) { Needs.version.intValue++; close() } }
                else -> ReviewSheet(x, onClose)
            }
        }
        Need.Kind.APPEAL -> {
            val x = remember(r) { Sync.appealsToJudge(c, w).firstOrNull { it.id == r.id } }
            if (x == null) LaunchedEffect(r) { onClose() } else HubSheet(onClose) { close -> SheetTitle("Appeal"); AppealCard(x) { Needs.version.intValue++; close() } }
        }
        Need.Kind.PICK -> {
            val x = remember(r) { Sync.breaksToPick(c, w).firstOrNull { it.id == r.id } }
            if (x == null || w == null) LaunchedEffect(r) { onClose() } else HubSheet(onClose) { close -> SheetTitle("Pick penalties"); PickCard(w, x) { Needs.version.intValue++; close() } }
        }
        Need.Kind.CHANGE -> {
            val x = remember(r) { Controls.pending(c).firstOrNull { it.edit.id == r.id } }
            if (x == null) LaunchedEffect(r) { onClose() } else HubSheet(onClose) { close -> SheetTitle("Change to your phone"); PendingCard(x, Sync.partnerName(c)) { Needs.version.intValue++; close() } }
        }
    }
}

private const val ARRIVE_MS = 360

/**
 * Arriving ([arrive]): makes its own room from nothing, coming down a little as it fades in. Never from no height at
 * all: the list takes a first row of 0 for one above its top, and what comes next then stays out of sight.
 */
@Composable
private fun Modifier.arriving(arrive: () -> Boolean): Modifier {
    val come = remember { Animatable(if (arrive()) 0f else 1f) }
    LaunchedEffect(Unit) { if (come.value < 1f) come.animateTo(1f, tween(ARRIVE_MS, easing = EaseOut)) }
    return layout { m, c ->
        val a = m.measure(c)
        val v = come.value
        layout(a.width, (a.height * v).roundToInt().coerceAtLeast(min(1, a.height))) {
            a.placeWithLayer(0, (-10.dp.toPx() * (1f - v)).roundToInt()) { alpha = v }
        }
    }
}

@Composable
private fun NeedRow(n: Need, line: Boolean, enabled: Boolean, arrive: () -> Boolean, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .arriving(arrive)
        .topLine(line)
        .clip(RoundedCornerShape(14.dp))
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = if (n.review != null) "Review" else "Open", onClick = onClick)
        .padding(start = 6.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val ink = when (n.level) {
        Need.Level.BAD -> Pal.bad
        Need.Level.SOON -> Pal.attention
        Need.Level.REVIEW -> Pal.greenInk
        Need.Level.WAITING -> Pal.dim
    }
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { FrostIcon(n.icon, size = 20.dp, ink = ink) }
    Column(Modifier.weight(1f)) {
        Text(
            n.title, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
            color = Pal.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(
            n.text, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
            color = Pal.dim, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
    TideChevron()
}

private fun Modifier.topLine(on: Boolean = true) = drawBehind {
    if (on) drawRect(Pal.hairline, size = Size(size.width, 1.dp.toPx()))
}

@Composable
private fun NoticeRow(
    it: InboxItem,
    open: Boolean,
    now: Long,
    line: Boolean,
    enabled: Boolean,
    arrive: () -> Boolean,
    reduce: Boolean,
    onClick: () -> Unit,
) {
    val title = remember(it.title) { ComingCore.words(it.title) }
    val glyph = remember(it.icon) { Glyph.entries.firstOrNull { g -> g.name == it.icon } ?: Glyph.BELL }
    val full = if (open) Int.MAX_VALUE else 1
    Row(
        Modifier
            .fillMaxWidth()
            .arriving(arrive)
            .topLine(line)
            .clip(RoundedCornerShape(14.dp))
            .background(if (open) Color.White.copy(alpha = if (Look.dark.value) .094f else .45f) else Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = if (open) "Fold" else "Read", onClick = onClick)
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
            .animateContentSize(if (reduce) snap() else tween(220))
            .clipToBounds()
            .padding(start = 6.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { FrostIcon(glyph, size = 20.dp) }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(
                    title, Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
                    color = Pal.text, maxLines = if (it.text.isEmpty() && !open) 2 else full, overflow = TextOverflow.Ellipsis,
                )
                if (!it.seen) Box(Modifier.size(6.dp).clip(CircleShape).background(UnreadRed).semantics { contentDescription = "Unread" })
            }
            if (it.text.isNotEmpty()) Text(
                it.text, Modifier.padding(top = 5.dp),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
                color = if (open) Pal.text else Pal.dim, maxLines = full, overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            InboxCore.ago(it.at, now), Modifier.padding(top = 2.dp),
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.Normal), color = Pal.dim, maxLines = 1, softWrap = false,
        )
    }
}
