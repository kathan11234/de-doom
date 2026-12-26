@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package com.dedoom.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/*
 * The Partner page (the approved preview, Dec 2026): the partner's phone at a glance, then the four sections
 * (PartnerSections.kt). What each reading may say is worked out in PartnerDashCore.kt; the drops and the way they
 * open are in PartnerDrop.kt. Not linked, or waiting for the partner: the link card takes the dashboard's place.
 */

// ============================== type ==============================

/** DM Sans, the dashboard's own type (SIL Open Font License; docs/licenses/DMSans-OFL.txt). */
private object Dm {
    private fun family(size: Float) = FontFamily(
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold).map { w ->
            Font(R.font.dm_sans, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight), FontVariation.Setting("opsz", size)))
        },
    )
    val small = family(14f)
    val large = family(26f)
}

private fun dm(size: Float, line: Float, weight: FontWeight = FontWeight.Normal, spacing: Float = 0f, color: Color = Pal.text, figures: Boolean = false) = TextStyle(
    fontFamily = if (size >= 19) Dm.large else Dm.small, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight,
    letterSpacing = (spacing / size).em, color = color, fontFeatureSettings = if (figures) "tnum" else null,
)

/** One line that gets smaller rather than cut off (large text, narrow phones). */
@Composable
private fun FitLine(text: AnnotatedString, style: TextStyle, modifier: Modifier = Modifier) = BasicText(
    text, modifier, style = style, maxLines = 1, softWrap = false,
    // The smallest is a size on the glass, so doubled text can still shrink to fit.
    autoSize = TextAutoSize.StepBased(minFontSize = with(LocalDensity.current) { minOf(11.dp.toSp().value, style.fontSize.value).sp }, maxFontSize = style.fontSize, stepSize = .5.sp),
)

/** "3h 18m" and "9:42 pm": the figures large, their units smaller. */
private fun withUnits(value: String, unit: Float): AnnotatedString = buildAnnotatedString {
    val small = SpanStyle(fontSize = unit.em, fontWeight = FontWeight.Medium, letterSpacing = (-.015).em)
    value.forEach { ch -> if (ch.isDigit() || ch == ':') append(ch) else withStyle(small) { append(ch) } }
}

// ============================== what is known ==============================

/** Everything the dashboard and its cards show about the partner's phone, worked out in one place. */
internal class PartnerStatus(
    val name: String,
    val w: Wire,
    val lastSync: Long,
    val current: Boolean,
    val night: PartnerDash.NightState,
    val emergency: PartnerDash.Emergency,
    /** What the Night Lock card can answer. */
    val asks: List<Request>,
    /** An exam night's cutoff I approved that their phone hasn't applied yet, or -1. */
    val approved: Int,
) {
    fun on(k: DropKind, now: Long) = if (k == DropKind.MOON) night.on else emergency.on(now)

    /** The next moment something here changes by itself, or 0. */
    fun next(now: Long): Long = listOf(night.next, emergency.until).filter { it > now }.minOrNull() ?: 0L

    companion object {
        fun read(c: Context, w: Wire, now: Long): PartnerStatus {
            val last = Sync.lastSync(c)
            val age = PartnerViewCore.age(last, now) { Rules.activityDay(Night.fromMillis(it)) }
            val today = Rules.activityDay()
            val given = Controls.sentHere(c).filter { it.edit.op == CtlCore.Op.UNLOCK && it.ack?.st == CtlCore.St.OK }
                .map { PartnerDash.Given(it.ack?.at ?: it.edit.at, it.edit.d.minutes, it.edit.reason) }
            return PartnerStatus(
                Sync.partnerName(c), w, last, age.current,
                PartnerDash.night(w.nightNow, last, now),
                PartnerDash.emergency(w.ctl?.view?.unlockUntil ?: -1, w.requests, given, age.current, now) { Rules.activityDay(Night.fromMillis(it)) == today },
                PartnerDash.nightAsks(Sync.requestsToJudge(c, w)),
                PartnerDash.approved(w.requests, Db.getList(c, Db.K_DECISIONS, Decision.serializer()), w.nightNow?.morning.orEmpty()),
            )
        }
    }
}

/** [PartnerStatus] now: again with every update and answer, every few seconds, and at the very moment a lock starts or ends. */
@Composable
internal fun rememberPartnerStatus(): PartnerStatus? {
    val c = LocalContext.current
    val sync = Sync.version.intValue
    val ctl = Controls.version.intValue
    val tick = rememberTicker(15_000)
    var turn by remember { mutableIntStateOf(0) }
    val s = remember(sync, ctl, tick, turn) {
        if (linkState(c) != LinkState.LINKED) null else Sync.partner(c)?.let { PartnerStatus.read(c, it, Clock.ms()) }
    }
    val next = s?.next(Clock.ms()) ?: 0L
    LaunchedEffect(next, turn) {
        if (next <= 0) return@LaunchedEffect
        delay((next - Clock.ms()).coerceIn(0, 3_600_000L) + 20)
        turn++
    }
    return s
}

/** "Just now", "8 min ago", "3 h ago", "Yesterday". */
private fun unlockAgo(at: Long): String {
    val now = Clock.ms()
    val days = Clock.today().toEpochDay() - Night.fromMillis(at).toLocalDate().toEpochDay()
    val m = (now - at) / 60_000
    return when {
        m < 1 -> "Just now"
        m < 60 -> "$m min ago"
        m < 12 * 60 || days == 0L -> "${m / 60} h ago"
        days == 1L -> "Yesterday"
        else -> "$days days ago"
    }
}

// ============================== the page ==============================

@Composable
fun PartnerPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    val state = linkState(c)
    val s = rememberPartnerStatus()
    val who = PartnerDash.owner(Sync.partnerName(c), Roles.PARTNER)
    PageColumn(bottom, parts = true) {
        if (s == null) LinkCard(state, open) else Dashboard(s)
        HubCard {
            val waiting = remember(Sync.version.intValue, Controls.version.intValue, Needs.version.intValue) { answers(c).size }
            HubRow(Glyph.SLIDERS, "Manage $who's phone", onClickLabel = "Manage $who's phone") { open(Page.CONTROLS) }
            HubDivider()
            HubRow(Glyph.PLUS, "Requests", value = if (waiting > 0) "$waiting" else null, valueColor = Pal.attention, onClickLabel = "Open requests") { open(Page.REQUESTS) }
            HubDivider()
            HubRow(Glyph.TURN, "${who.replaceFirstChar { it.uppercase() }}'s activity", onClickLabel = "Open $who's activity") { open(Page.PARTNER_RECORD) }
            HubDivider()
            HubRow(Glyph.PEOPLE, "Partner link", onClickLabel = "Open partner link") { open(Page.PARTNER_LINK) }
        }
    }
}

/** Sizes that follow the card's width, as the approved preview's narrow layouts do. */
private class DashSize(w: Dp) {
    val narrow = w < 338.dp
    val tiny = w < 303.dp
    val side = if (narrow) 13.dp else 18.dp
    val head = if (narrow) 15.dp else 20.dp
    val gap = if (narrow) 8.dp else 12.dp
    val value = if (narrow) 23f else 27f
    val label = if (narrow) 12f else 14f
    val pad = if (tiny) 9.dp else if (narrow) 10.dp else 13.dp
    val avatar = if (narrow) 32.dp else 36.dp
    val name = if (narrow) 18f else 20f
    val sync = if (narrow) 11.5f else 13f
}

@Composable
private fun Dashboard(s: PartnerStatus) {
    val c = LocalContext.current
    val drops = LocalDrops.current
    val now = Clock.ms()
    BoxWithConstraints(Modifier.fillMaxWidth().onGloballyPositioned { drops?.boxAt = it }.liquidGlass(Corners.hero)) {
        val z = DashSize(maxWidth)
        val big = LocalDensity.current.fontScale > 1.3f
        Column(Modifier.fillMaxWidth()) {
            Head(s, z, big)
            Column(Modifier.fillMaxWidth().padding(start = z.side, end = z.side, top = 14.dp, bottom = 19.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 92.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(z.gap)) {
                    ReadingPane(Glyph.CHART, "Screen time", screenTime(c, s), z, right = false, unit = 19f / 27, Modifier.weight(1f))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { PartnerDrop(DropKind.BOLT, s.emergency.on(now), boltLabel(s, now)) }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 92.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(z.gap)) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { PartnerDrop(DropKind.MOON, s.night.on, moonLabel(s)) }
                    val u = PartnerDash.unlock(s.w.unlock, true, s.w.guardOn, s.lastSync, now, Night::fmtTime, ::unlockAgo, ::atText)
                    ReadingPane(Glyph.CLOCK, "Last unlock", u, z, right = true, unit = 17f / 27, Modifier.weight(1f))
                }
            }
        }
    }
}

private fun moonLabel(s: PartnerStatus): String = when (s.night.state) {
    PartnerDash.Lamp.ACTIVE -> "on, ends by ${Night.fmtTime(s.night.ends)}"
    PartnerDash.Lamp.SCHEDULED -> "off, starts ${friendlyDayTime(Night.fromMillis(s.night.start), Night.now())}"
    PartnerDash.Lamp.OFF -> "off for tonight"
    PartnerDash.Lamp.UNKNOWN -> "waiting for sync"
} + if (s.asks.isNotEmpty()) ", approval requested" else ""

private fun boltLabel(s: PartnerStatus, now: Long): String = when {
    s.emergency.on(now) -> "active until ${Night.fmtTime(s.emergency.until)}"
    s.emergency.known -> "not active"
    else -> "waiting for sync"
}

@Composable
private fun screenTime(c: Context, s: PartnerStatus): PartnerDash.Reading {
    val page = s.w.hist
    val share = s.w.appTime?.takeIf { it.apps.isNotEmpty() || it.allSince > 0 }
    val today = Clock.today()
    // The day comes with the numbers it belongs to; the history is read off the main thread.
    val kept by produceState<Pair<java.time.LocalDate, HistView.Day>?>(null, today, Sync.version.intValue, AppHistory.version.intValue) {
        value = withContext(Dispatchers.IO) {
            val rows = if (page == null) emptyList() else runCatching { AppHistory.theirs(c, today) }.getOrDefault(emptyList())
            today to HistView.of(today, today, rows, page, share, AppUsage::usageDayStart)
        }
    }
    val day = kept?.takeIf { it.first == today }?.second
    return PartnerDash.screen(
        shared = page != null || share != null, noAccess = page?.noAccess == true, day = day,
        asOf = maxOf(page?.asOf ?: 0, share?.asOf ?: 0), dayStart = AppUsage.usageDayStart(today), now = Clock.ms(),
        picked = if (share != null && share.allSince == 0L) share.apps.size else 0,
        left = if (page == null) share?.more ?: 0 else 0, time = Night::fmtTime,
    )
}

@Composable
private fun Head(s: PartnerStatus, z: DashSize, big: Boolean) {
    val who: @Composable RowScope.() -> Unit = {
        Box(
            Modifier.size(z.avatar).drawBehind {
                val r = Rect(Offset.Zero, size)
                drawCircle(DropPal.shade, radius = size.width / 2, center = center + Offset(0f, 2.dp.toPx()), alpha = .8f)
                drawCircle(cssLinear(145f, r, 0f to DropPal.surface, 1f to DropPal.base))
                drawCircle(cssLinear(180f, r, 0f to DropPal.rim, .5f to DropPal.rim.copy(alpha = 0f), 1f to DropPal.line), radius = size.width / 2 - .5.dp.toPx(), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            },
            contentAlignment = Alignment.Center,
        ) {
            // As large as the circle allows, whatever the text size.
            val d = LocalDensity.current
            Text(s.name.trim().take(1).uppercase(), Modifier.clearAndSetSemantics {}, style = dm(with(d) { 16.dp.toSp() }.value, with(d) { 20.dp.toSp() }.value, FontWeight.SemiBold))
        }
        Text(s.name, Modifier.weight(1f).semantics { heading() }, style = dm(z.name, z.name + 6, FontWeight.SemiBold, -.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (big) Column(Modifier.fillMaxWidth().padding(start = z.head, end = z.head, top = 17.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), content = who)
        SyncPill(s, z)
    } else Row(
        Modifier.fillMaxWidth().padding(start = z.head, end = z.head, top = 17.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (z.narrow) 7.dp else 10.dp),
    ) {
        who()
        SyncPill(s, z)
    }
}

/** How old all of this is. An old time stays old, and is never "synced" while this phone can't reach the server. */
@Composable
private fun SyncPill(s: PartnerStatus, z: DashSize) {
    val c = LocalContext.current
    val offline = Sync.offlineSince(c) > 0
    val ink = if (s.current && !offline) Pal.greenInk else Pal.attention
    Row(
        Modifier.clearPane(22.dp, 22.dp, 22.dp, 22.dp).padding(horizontal = if (z.narrow) 8.dp else 13.dp, vertical = if (z.narrow) 8.dp else 9.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (z.narrow) 5.dp else 7.dp),
    ) {
        FrostIcon(Glyph.SYNCED, size = 16.dp, ink = ink)
        Text(
            buildAnnotatedString {
                append(if (offline) "Offline · " else "Synced ")
                withStyle(SpanStyle(color = Pal.text, fontWeight = FontWeight.Medium)) { append(ago(s.lastSync)) }
            },
            style = dm(z.sync, 18f, color = Pal.dim), maxLines = 1, softWrap = false,
        )
    }
}

@Composable
private fun ReadingPane(g: Glyph, label: String, r: PartnerDash.Reading, z: DashSize, right: Boolean, unit: Float, modifier: Modifier) {
    val near = 22.dp
    val far = 34.dp
    Column(
        modifier
            .heightIn(min = 86.dp)
            .then(if (right) Modifier.clearPane(far, near, near, far) else Modifier.clearPane(near, far, far, near))
            .padding(horizontal = z.pad, vertical = 9.dp)
            .semantics(mergeDescendants = true) {},
        horizontalAlignment = if (right) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val icon = @Composable { if (!z.tiny) FrostIcon(g, size = if (z.narrow) 14.dp else 16.dp, ink = Pal.dim) }
            if (!right) icon()
            FitLine(AnnotatedString(label), dm(z.label, z.label * 1.4f, FontWeight.Medium, -.15f, Pal.dim), Modifier.weight(1f, fill = false))
            if (right) icon()
        }
        if (r.status) FitLine(AnnotatedString(r.value), dm(18f, 30f, FontWeight.SemiBold, -.4f))
        else FitLine(withUnits(r.value, unit), dm(z.value, 30f, FontWeight.SemiBold, -.8f, figures = true))
        if (r.note.isNotEmpty()) FitLine(AnnotatedString(r.note), dm(13f, 16f, color = Pal.dim))
    }
}

// ============================== the cards ==============================

/** The held drop's card, over the app's shell. */
@Composable
internal fun PartnerDropCard(drops: DropState, floor: Dp, roof: Dp) {
    if (drops.kind == null) return
    val s = rememberPartnerStatus()
    DropOverlay(drops, floor, roof, on = { s?.on(it, Clock.ms()) == true }) { PartnerCard(it) }
}

/** What a drop's card says. The glass, the way in and out and the symbol's ride are [DropOverlay]'s. */
@Composable
internal fun DropCardScope.PartnerCard(kind: DropKind) {
    val s = rememberPartnerStatus()
    // Unlinked meanwhile: nothing left to show.
    LaunchedEffect(s == null) { if (s == null) close() }
    val narrow = LocalDensity.current.run { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp() } < 370.dp
    val pad = if (narrow) 15.dp else 19.dp
    Column(
        Modifier.fillMaxWidth().padding(start = pad, end = pad, top = if (narrow) 15.dp else 18.dp, bottom = if (narrow) 15.dp else 20.dp),
        verticalArrangement = Arrangement.spacedBy(if (narrow) 12.dp else 15.dp),
    ) {
        CardHead(kind, narrow)
        if (s != null) Column(
            // Large text on a small phone: the words scroll, the header stays.
            Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(if (narrow) 12.dp else 15.dp),
        ) { if (kind == DropKind.MOON) NightCard(s, narrow) else EmergencyCard(s, narrow) }
    }
}

@Composable
private fun DropCardScope.CardHead(kind: DropKind, narrow: Boolean) {
    val slot = @Composable {
        Box(Modifier.size(36.dp, 44.dp), contentAlignment = Alignment.Center) { Box(symbol(kind)) }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val source = remember { MutableInteractionSource() }
    val x = @Composable {
        Box(
            part(1)
                .size(44.dp)
                .focusRequester(focus)
                .pressBounce(source)
                .clearPane(22.dp, 22.dp, 22.dp, 22.dp)
                .clip(CircleShape)
                .background(cssLinearFace())
                .clickable(source, GlassFocusIndication, role = Role.Button, onClick = close)
                .semantics { contentDescription = "Close details" },
            contentAlignment = Alignment.Center,
        ) { FrostIcon(Glyph.CROSS, size = 20.dp) }
    }
    val title = @Composable { m: Modifier, end: Boolean ->
        Text(kind.title, m.then(part(0)).semantics { heading() }, style = dm(if (narrow) 17f else 20f, 25f, FontWeight.SemiBold, -.5f), textAlign = if (end) TextAlign.End else TextAlign.Start)
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        if (kind == DropKind.MOON) { slot(); title(Modifier.weight(1f), false); x() } else { x(); title(Modifier.weight(1f), true); slot() }
    }
}

private fun cssLinearFace() = androidx.compose.ui.graphics.Brush.linearGradient(listOf(DropPal.surface, DropPal.base))

/** Two times side by side, one under the other when the text is very large. */
@Composable
private fun DropCardScope.Times(a: Triple<String, String, Color>, b: Triple<String, String, Color>, narrow: Boolean) {
    val one = @Composable { t: Triple<String, String, Color>, m: Modifier ->
        Column(m.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(t.first, style = dm(13f, 18f, color = Pal.dim))
            FitLine(AnnotatedString(t.second), dm(if (narrow) 22f else 26f, 32f, FontWeight.SemiBold, -.65f, t.third, figures = true))
        }
    }
    if (LocalDensity.current.fontScale > 1.5f) Column(part(2).fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { one(a, Modifier); one(b, Modifier) }
    else Row(part(2).fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { one(a, Modifier.weight(1f)); one(b, Modifier.weight(1f)) }
}

@Composable
private fun DropCardScope.StatusLine(text: String, i: Int = 3) =
    Text(text, part(i).fillMaxWidth().padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = dm(14f, 20f, color = Pal.dim))

@Composable
private fun DropCardScope.Panel(label: String, content: @Composable ColumnScope.() -> Unit) = Column(
    part(3)
        .fillMaxWidth()
        .clip(RoundedCornerShape(18.dp))
        .drawBehind {
            drawRect(DropPal.face, alpha = .85f)
            drawRect(cssLinear(150f, Rect(Offset.Zero, size), 0f to DropPal.frost, 1f to DropPal.frost.copy(alpha = 0f)))
            drawRoundRect(
                cssLinear(180f, Rect(Offset.Zero, size), 0f to DropPal.shine, .3f to DropPal.shine.copy(alpha = 0f), .7f to DropPal.edge.copy(alpha = 0f), 1f to DropPal.edge),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(18.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()),
            )
        }
        .padding(horizontal = 14.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(3.dp),
) {
    Text(label, style = dm(13f, 18f, color = Pal.dim))
    content()
}

@Composable
private fun RowScope.Answer(text: String, ink: Color, face: () -> Color, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .weight(1f)
            .heightIn(min = 44.dp)
            .pressBounce(source)
            .clearPane(14.dp, 14.dp, 14.dp, 14.dp)
            .clip(RoundedCornerShape(14.dp))
            .drawBehind { drawRect(face()) }
            .clickable(source, GlassFocusIndication, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = dm(14f, 20f, FontWeight.SemiBold, color = ink), textAlign = TextAlign.Center) }
}

/** "Last known at 8:10 pm": under anything an old update says. */
private fun known(s: PartnerStatus) = if (s.lastSync > 0) "Last known ${updatedAt(s.lastSync)}" else "Not synced yet"

@Composable
private fun DropCardScope.EmergencyCard(s: PartnerStatus, narrow: Boolean) {
    val e = s.emergency
    var now by remember { mutableLongStateOf(Clock.ms()) }
    LaunchedEffect(e.until) {
        while (e.until > Clock.ms()) {
            now = Clock.ms()
            // On the second, so none is skipped and the last one is on time.
            delay(((e.until - now - 1) % 1000 + 1).coerceIn(1, 1000))
        }
        now = Clock.ms()
    }
    if (e.on(now)) {
        Times(Triple("Time left", PartnerDash.clock(e.until - now), DropPal.red), Triple("Locks again", Night.fmtTime(e.until), Pal.text), narrow)
        if (e.reason.isNotBlank()) Panel(if (e.mine) "Your reason" else "Reason from ${mid(s.name)}") { Text(e.reason, style = dm(15f, 21f)) }
        if (s.night.on) StatusLine("Night Lock stays on until ${Night.fmtTime(s.night.ends)}.", 4)
        return
    }
    // Ran out while the card is open: at once, before the page has read it again.
    val ended = if (e.until > 0) e.until else e.ended
    StatusLine(
        when {
            ended > 0 -> "Ended at ${Night.fmtTime(ended)}"
            e.known -> "Not used tonight"
            else -> "Waiting for sync. None as of ${if (s.lastSync > 0) atText(s.lastSync) else "now"}."
        },
        2,
    )
}

@Composable
private fun DropCardScope.NightCard(s: PartnerStatus, narrow: Boolean) {
    val c = LocalContext.current
    val n = s.night
    val now = Clock.ms()
    val lines = ArrayList<String>()
    when (n.state) {
        PartnerDash.Lamp.UNKNOWN -> {
            StatusLine(if (n.ends > 0) "Waiting for sync. The last known night ended by ${atText(n.ends)}." else "Waiting for sync", 2)
        }
        PartnerDash.Lamp.OFF -> {
            StatusLine(if (n.off > 0) "Off for tonight, since ${Night.fmtTime(n.off)}" else "Off for tonight", 2)
        }
        else -> {
            val start = Night.fromMillis(n.start)
            val far = Rules.activityDay(start) != Rules.activityDay()
            Times(
                Triple(if (n.on && n.start <= now) "Started at" else if (far) "Starts ${dayWord(start.toLocalDate())}" else "Starts at", Night.fmtTime(n.start), Pal.text),
                Triple("Ends by", Night.fmtTime(n.ends), Pal.text), narrow,
            )
            val by = s.w.nightNow
            if (s.w.examTonight >= 0 && by?.changed != true) lines += "Exam night"
            else if (by?.changed == true) lines += if (by.by == NightShareCore.By.SELF) "Changed by ${mid(s.name)} for this night" else "Changed by you for this night"
        }
    }
    if (s.approved >= 0 && n.state != PartnerDash.Lamp.UNKNOWN) lines += "Exam night approved: starts at ${Night.fmtMin(s.approved)} once ${mid(s.name)}'s phone has it"
    if (s.emergency.on(now)) lines += "Emergency unlock until ${Night.fmtTime(s.emergency.until)}. Night Lock goes on after it."
    if (!s.current && n.state != PartnerDash.Lamp.UNKNOWN) lines += known(s)
    if (lines.isNotEmpty()) StatusLine(lines.joinToString("\n"))
    val r = s.asks.firstOrNull() ?: return
    key(r.id) { AskPanel(c, s, r) }
}

/** "tomorrow", "Fri 1 Jan". */
private fun dayWord(d: java.time.LocalDate) = if (d == Clock.today().plusDays(1)) "tomorrow" else CtlCore.dayShort(d)

@Composable
private fun DropCardScope.AskPanel(c: Context, s: PartnerStatus, r: Request) = Panel("Approval requested") {
    val bold = SpanStyle(fontWeight = FontWeight.SemiBold)
    var done by remember { mutableStateOf(false) }
    Text(
        buildAnnotatedString {
            if (r.kind == RKind.EXAM) {
                append("${s.name} asks for an exam night ")
                withStyle(bold) { append(nightLabel(r.day).replaceFirstChar { it.lowercase() }) }
                append(". You choose when Night Lock starts.")
            } else {
                append("${s.name} asks for ")
                withStyle(bold) { append("${r.minutes} more min") }
                append(" tonight: ${LockCopy.moreLabel(r)}. It opens when you approve.")
            }
        },
        style = dm(15f, 21f),
    )
    if (r.reason.isNotBlank()) Text("“${r.reason.trim()}”", Modifier.semantics { contentDescription = "Reason: ${r.reason.trim()}" }, style = dm(15f, 21f, color = Pal.dim))
    if (s.asks.size > 1) Text("${s.asks.size - 1} more after this one", style = dm(13f, 18f, color = Pal.dim))
    Row(Modifier.fillMaxWidth().padding(top = 7.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // The same answer as everywhere else ([Sync.decide]); their phone's own rules apply it.
        fun answer(yes: Boolean, cutoff: Int = -1) {
            if (done) return
            done = true
            if (RequestCore.expired(r, Rules.activityDay())) toast(c, "This request has expired.") else Sync.decide(c, r.id, yes, cutoff)
            Needs.version.intValue++
        }
        Answer("Decline", DropPal.red, { DropPal.surface }) { answer(false) }
        Answer("Approve", Pal.greenInk, { DropPal.approve }) {
            if (r.kind != RKind.EXAM) answer(true)
            else pickTime(c, 60) { m -> if (CutoffWindow.allowed(m)) answer(true, m) else toast(c, CutoffWindow.TEXT) }
        }
    }
}
