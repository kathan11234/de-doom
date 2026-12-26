@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package com.dedoom.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.ui.text.rememberTextMeasurer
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
 * The Partner page (the approved preview, 26 Dec 2026): the partner's phone at a glance, then the four sections
 * (PartnerSections.kt). What each reading may say is worked out in PartnerDashCore.kt; the four controls and the way
 * they open are in PartnerDrop.kt. Not linked, or waiting for the partner: the link card takes the dashboard's place.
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

/** A pill's time or state, on the pill (17 sp) and in its card's header (20 sp): the same letters, so one can turn into the other. */
private fun pillStyle(v: PillValue, size: Float) = (if (v.status) size * .8f else size).let {
    dm(it, it * 1.25f, if (v.status) FontWeight.Medium else FontWeight.SemiBold, -.02f * it, figures = true).copy(fontFamily = Dm.large)
}

private fun pillText(v: PillValue) = if (v.status) AnnotatedString(v.text) else withUnits(v.text, .8f)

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
    val bed: PartnerDash.Bed?,
    /** Whether their phone sends a bedtime at all: Sleep is shared, or I may manage Bedtime. */
    val bedSent: Boolean,
    val slept: PartnerDash.Slept?,
    val alarm: PartnerDash.NextAlarm,
    /** Lock windows that run now, and their ends (sent while I may manage App limits). */
    val windows: List<Pair<LockWindow, java.time.LocalDateTime>>,
) {
    /** Their phone's battery at the last sync, 0 to 100; null: their phone doesn't send it. */
    val battery: Int? = w.battery.takeIf { it in 0..100 }

    val sleepShared get() = RoutineId.SLEEP.key in w.sharing

    fun on(k: DropKind, now: Long) = when (k) { DropKind.MOON -> night.on; DropKind.BOLT -> emergency.on(now); else -> false }

    /** What a pill says; null for the round ones. */
    fun pill(k: DropKind): PillValue? = when (k) {
        DropKind.BED -> when {
            bed != null -> PillValue(clockTime(bed.start))
            !bedSent -> PillValue(PartnerDash.NOT_SHARED, true)
            else -> PillValue("Not set", true)
        }
        DropKind.ALARM -> when (alarm.state) {
            PartnerDash.Ring.SET -> PillValue(clockTime(alarm.at!!))
            PartnerDash.Ring.NOT_SHARED -> PillValue(PartnerDash.NOT_SHARED, true)
            PartnerDash.Ring.OFF -> PillValue("Alarms off", true)
            PartnerDash.Ring.NONE -> PillValue("None set", true)
            PartnerDash.Ring.NONE_SENT -> PillValue("Not known", true)
        }
        else -> null
    }

    /** The next moment something here changes by itself, or 0. */
    fun next(now: Long): Long = (listOf(night.next, emergency.until) + listOfNotNull(alarm.at, bed?.end).map(Night::millis) + windows.map { Night.millis(it.second) }).filter { it > now }.minOrNull() ?: 0L

    companion object {
        fun read(c: Context, w: Wire, now: Long): PartnerStatus {
            val last = Sync.lastSync(c)
            val age = PartnerViewCore.age(last, now) { Rules.activityDay(Night.fromMillis(it)) }
            val today = Rules.activityDay()
            val given = Controls.sentHere(c).filter { it.edit.op == CtlCore.Op.UNLOCK && it.ack?.st == CtlCore.St.OK }
                .map { PartnerDash.Given(it.ack?.at ?: it.edit.at, it.edit.d.minutes, it.edit.reason) }
            val t = Night.fromMillis(now)
            val sleep = if (RoutineId.SLEEP.key in w.sharing) w.routines else emptyList()
            val view = w.ctl?.view
            return PartnerStatus(
                Sync.partnerName(c), w, last, age.current,
                PartnerDash.night(w.nightNow, last, now),
                PartnerDash.emergency(w.ctl?.view?.unlockUntil ?: -1, w.requests, given, age.current, now) { Rules.activityDay(Night.fromMillis(it)) == today },
                PartnerDash.nightAsks(Sync.requestsToJudge(c, w)),
                PartnerDash.approved(w.requests, Db.getList(c, Db.K_DECISIONS, Decision.serializer()), w.nightNow?.morning.orEmpty()),
                PartnerDash.bed(sleep, view?.bed.orEmpty(), t),
                bedSent = RoutineId.SLEEP.key in w.sharing || view?.bed != null,
                PartnerDash.slept(sleep, setOf(t.toLocalDate(), today)) { Night.fromMillis(it).toLocalDate() },
                PartnerDash.alarm(view?.alarms, t),
                view?.limits?.windows.orEmpty().filter { WindowCore.active(it, t) }.map { it to WindowCore.endsAt(t, it) },
            )
        }
    }
}

/** A pill's words: a time ("6:30 am"), or a state in smaller letters. */
internal data class PillValue(val text: String, val status: Boolean = false)

private fun clockTime(t: java.time.LocalDateTime) = SchedCore.fmt(t.hour * 60 + t.minute)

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
            val cap = who.replaceFirstChar { it.uppercase() }
            HubRow(Glyph.SLIDERS, "Manage $who's phone", sub = "App locks, limits and alarms", onClickLabel = "Manage $who's phone") { open(Page.CONTROLS) }
            HubDivider()
            HubRow(
                Glyph.PLUS, "Requests", sub = if (waiting > 0) "$waiting waiting for your answer" else "Ask for time or review past requests",
                subColor = if (waiting > 0) waitingInk() else subInk(), onClickLabel = "Open requests",
            ) { open(Page.REQUESTS) }
            HubDivider()
            HubRow(Glyph.TURN, "$cap's activity", sub = "App usage and daily progress", onClickLabel = "Open $who's activity") { open(Page.PARTNER_RECORD) }
            HubDivider()
            HubRow(Glyph.PEOPLE, "Partner link", sub = "Sharing, permissions and rules", onClickLabel = "Open partner link") { open(Page.PARTNER_LINK) }
        }
    }
}

/** Sizes that follow the card's width, as the approved preview's narrow layouts do ([w] + 32: the screen). */
private class DashSize(w: Dp) {
    val narrow = w <= 338.dp
    val tiny = w <= 303.dp
    val side = if (narrow) 12.dp else 15.dp
    val gap = if (narrow) 9.dp else 12.dp
    val pill = if (tiny) 78.dp else if (w <= 348.dp) 82.dp else 88.dp
    val pane = if (w <= 348.dp) 145.dp else 160.dp
    val pad = if (tiny) 8.dp else if (w <= 348.dp) 10.dp else 13.dp
    val value = if (narrow) 20f else 21f
    val name = if (narrow) 16f else 17f
    /** Room for "today" and "8 min ago" beside the rest. */
    val roomy = w >= 370.dp
}

/** The partner's phone at a glance: on the Partner page, and alone over Home (PartnerPeek.kt). */
@Composable
internal fun Dashboard(s: PartnerStatus) {
    val c = LocalContext.current
    val drops = LocalDrops.current
    val now = Clock.ms()
    DropClock()
    BoxWithConstraints(Modifier.fillMaxWidth().onGloballyPositioned { drops?.boxAt = it }.liquidGlass(Corners.hero)) {
        val z = DashSize(maxWidth)
        val scale = LocalDensity.current.fontScale
        val big = scale > 1.2f
        val screen = @Composable { m: Modifier -> ReadingPane(Glyph.CHART, "Screen time", screenTime(c, s), z, right = false, wide = z.roomy && !big, m) }
        val unlock = @Composable { m: Modifier ->
            val u = PartnerDash.unlock(s.w.unlock, true, s.w.guardOn, s.lastSync, now, Night::fmtTime, ::unlockAgo, ::atText)
            ReadingPane(Glyph.CLOCK, "Last unlock", u, z, right = true, wide = z.roomy && !big, m)
        }
        val drop = @Composable { k: DropKind, m: Modifier ->
            PartnerDrop(k, s.on(k, now), when (k) { DropKind.MOON -> moonLabel(s); DropKind.BOLT -> boltLabel(s, now); else -> pillLabel(s, k) }, m, s.pill(k))
        }
        Column(Modifier.fillMaxWidth()) {
            Head(s, z, big)
            Column(Modifier.fillMaxWidth().padding(start = z.side, end = z.side, top = 10.dp, bottom = 11.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val row = @Composable { content: @Composable RowScope.() -> Unit ->
                    Row(Modifier.fillMaxWidth().heightIn(min = DROP_SIZE.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(z.gap), content = content)
                }
                if (big) {
                    // Large text: each reading has a line of its own, the pills all the room beside the round ones.
                    screen(Modifier.fillMaxWidth())
                    row { drop(DropKind.ALARM, Modifier.weight(1f)); drop(DropKind.BOLT, Modifier) }
                    row { drop(DropKind.MOON, Modifier); drop(DropKind.BED, Modifier.weight(1f)) }
                    unlock(Modifier.fillMaxWidth())
                } else {
                    row {
                        Box(Modifier.weight(1f)) { screen(Modifier.widthIn(max = z.pane).fillMaxWidth()) }
                        drop(DropKind.ALARM, Modifier.width(z.pill))
                        drop(DropKind.BOLT, Modifier)
                    }
                    row {
                        drop(DropKind.MOON, Modifier)
                        drop(DropKind.BED, Modifier.width(z.pill))
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { unlock(Modifier.widthIn(max = z.pane).fillMaxWidth()) }
                    }
                }
            }
        }
    }
}

private fun pillLabel(s: PartnerStatus, k: DropKind): String = if (k == DropKind.ALARM) when (s.alarm.state) {
    PartnerDash.Ring.SET -> "${s.pill(k)!!.text} ${ringDay(s.alarm.at!!)}"
    PartnerDash.Ring.NONE_SENT -> "not known"
    else -> s.pill(k)!!.text.lowercase()
} else s.pill(k)!!.let { if (it.status) it.text.lowercase() else it.text }

/** The words on a pill; [mark]: where its time is, which its card takes along. */
@Composable
internal fun BoxScope.PillWords(kind: DropKind, v: PillValue, along: Modifier, mark: (androidx.compose.ui.layout.LayoutCoordinates) -> Unit) {
    Column(along.align(Alignment.Center).padding(horizontal = 8.dp).clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(0.dp)) {
        FitLine(AnnotatedString(kind.title), dm(11.5f, 14f, FontWeight.Medium, color = androidx.compose.ui.graphics.lerp(DropPal.tint(kind), Pal.text, .78f)))
        FitLine(pillText(v), pillStyle(v, 17f), Modifier.onGloballyPositioned(mark))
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
            Modifier.size(28.dp).drawBehind {
                val r = Rect(Offset.Zero, size)
                drawCircle(DropPal.shade, radius = size.width / 2, center = center + Offset(0f, 2.dp.toPx()), alpha = .8f)
                drawCircle(cssLinear(145f, r, 0f to DropPal.surface, 1f to DropPal.base))
                drawCircle(cssLinear(180f, r, 0f to DropPal.rim, .5f to DropPal.rim.copy(alpha = 0f), 1f to DropPal.line), radius = size.width / 2 - .5.dp.toPx(), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            },
            contentAlignment = Alignment.Center,
        ) {
            // As large as the circle allows, whatever the text size.
            val d = LocalDensity.current
            Text(s.name.trim().take(1).uppercase(), Modifier.clearAndSetSemantics {}, style = dm(with(d) { 14.dp.toSp() }.value, with(d) { 18.dp.toSp() }.value, FontWeight.SemiBold))
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(s.name, Modifier.weight(1f, fill = false).semantics { heading() }, style = dm(z.name, z.name + 6, FontWeight.SemiBold, -.4f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            s.battery?.let { Charge(it, s.current) }
        }
    }
    val top = Modifier.fillMaxWidth().padding(start = z.side, end = z.side, top = 11.dp)
    if (big) Column(top, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = who)
        SyncPill(s, z)
    } else Row(top, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (z.narrow) 7.dp else 8.dp)) {
        who()
        SyncPill(s, z)
    }
}

/** A small phone battery of glass, [level] of 100 full, with a light that passes over it now and then. Not [current]: grey, as it was at the last sync. */
@Composable
internal fun Charge(level: Int, current: Boolean) {
    val drops = LocalDrops.current
    val reduce = rememberReducedMotion()
    val dark = Look.dark.value
    Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "Battery $level percent" + if (current) "" else " at the last sync" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(26.dp, 13.dp).drawBehind {
            dark.hashCode()
            val u = density
            val cell = androidx.compose.ui.geometry.RoundRect(Rect(0f, 0f, 23 * u, 13 * u), androidx.compose.ui.geometry.CornerRadius(4 * u))
            val path = androidx.compose.ui.graphics.Path().apply { addRoundRect(cell) }
            drawPath(path, cssLinear(150f, Rect(0f, 0f, 23 * u, 13 * u), 0f to DropPal.frost, 1f to DropPal.frost.copy(alpha = 0f)))
            drawRoundRect(Pal.text.copy(alpha = .64f), Offset(.5f * u, .5f * u), androidx.compose.ui.geometry.Size(22 * u, 12 * u), androidx.compose.ui.geometry.CornerRadius(3.5f * u), androidx.compose.ui.graphics.drawscope.Stroke(u))
            drawRoundRect(Pal.text.copy(alpha = .65f), Offset(24 * u, 4 * u), androidx.compose.ui.geometry.Size(2 * u, 5 * u), androidx.compose.ui.geometry.CornerRadius(u))
            val fill = Rect(2 * u, 2 * u, 2 * u + 19 * u * level.coerceIn(0, 100) / 100, 11 * u)
            val ink = if (!current) Pal.dim else if (level <= 15) Pal.bad else Pal.greenInk
            val inner = androidx.compose.ui.graphics.Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(fill, androidx.compose.ui.geometry.CornerRadius(2 * u))) }
            drawPath(inner, cssLinear(160f, fill, 0f to androidx.compose.ui.graphics.lerp(ink, Pal.text, .35f), 1f to ink))
            // 4.8 s: at rest for two thirds of it, then across.
            val v = if (reduce || drops == null || !current) 0f else ((drops.clock.longValue % 4800) / 4800f - .65f) / .25f
            if (v > 0f && v < 1f && fill.width > 0f) drawPath(inner, androidx.compose.ui.graphics.Brush.linearGradient(
                .25f to DropPal.rim.copy(alpha = 0f), .5f to DropPal.rim, .75f to DropPal.rim.copy(alpha = 0f),
                start = Offset(fill.left + fill.width * (2 * v - 1), 0f), end = Offset(fill.left + fill.width * 2 * v, fill.height * .4f),
            ))
        })
        Text("$level%", style = dm(13f, 18f, FontWeight.Medium, color = if (current) Pal.text else Pal.dim, figures = true), maxLines = 1, softWrap = false)
    }
}

/** How old all of this is. An old time stays old, and is never "synced" while this phone can't reach the server. */
@Composable
private fun SyncPill(s: PartnerStatus, z: DashSize) {
    val c = LocalContext.current
    val offline = Sync.offlineSince(c) > 0
    // The name needs the room on a narrow phone; the symbol says it, and a screen reader the word.
    val short = z.narrow && s.battery != null && LocalDensity.current.fontScale <= 1.2f
    val ink = if (s.current && !offline) Pal.greenInk else Pal.attention
    Row(
        Modifier.clearPane(22.dp, 22.dp, 22.dp, 22.dp).padding(horizontal = if (z.narrow) 8.dp else 10.dp, vertical = 5.dp).semantics(mergeDescendants = true) { if (short && !offline) contentDescription = "Synced" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        FrostIcon(Glyph.SYNCED, size = 16.dp, ink = ink)
        Text(
            buildAnnotatedString {
                append(if (offline) "Offline · " else if (short) "" else "Synced ")
                withStyle(SpanStyle(color = Pal.text, fontWeight = FontWeight.Medium)) { append(ago(s.lastSync)) }
            },
            style = dm(if (z.tiny) 11.5f else 12f, 18f, color = Pal.dim), maxLines = 1, softWrap = false,
        )
    }
}

/**
 * One reading in 54 dp: what it is over its value. "Today" goes behind the name and "8 min ago" before the time where
 * there is room; on a narrow phone the name becomes "Unlocked 8 min ago". A longer note ("Until 8:10 pm") gets a line.
 */
@Composable
private fun ReadingPane(g: Glyph, label: String, r: PartnerDash.Reading, z: DashSize, right: Boolean, wide: Boolean, modifier: Modifier) {
    val near = 15.dp
    val far = 22.dp
    val ago = right && !r.status && (r.note.endsWith("ago") || r.note == "Just now" || r.note == "Yesterday")
    val said = r.note == "Today" || ago || r.value == PartnerDash.NOT_SHARED || r.value == PartnerDash.WAITING
    val name = when {
        r.note == "Today" && wide -> "$label today"
        // On the narrowest phones each letter counts.
        ago && !wide -> (if (z.tiny) "Unlock " else "Unlocked ") + r.note.replaceFirstChar { it.lowercase() }
        else -> label
    }
    Column(
        modifier
            .heightIn(min = DROP_SIZE.dp)
            .then(if (right) Modifier.clearPane(far, near, near, far) else Modifier.clearPane(near, far, far, near))
            .padding(horizontal = z.pad, vertical = 5.dp)
            .semantics(mergeDescendants = true) {},
        horizontalAlignment = if (right) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            val icon = @Composable { if (!z.tiny && name.length < 17) FrostIcon(g, size = if (z.narrow) 14.dp else 16.dp, ink = Pal.dim) }
            if (!right) icon()
            FitLine(AnnotatedString(name), dm(12f, 15f, FontWeight.Medium, -.15f, Pal.dim), Modifier.weight(1f, fill = false))
            if (right) icon()
        }
        val value = @Composable {
            if (r.status) FitLine(AnnotatedString(r.value), dm(15f, 23f, FontWeight.SemiBold, -.3f))
            else FitLine(withUnits(r.value, .72f), dm(z.value, 23f, FontWeight.SemiBold, -.8f, figures = true))
        }
        if (ago && wide) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            FitLine(AnnotatedString(r.note), dm(12f, 14f, color = Pal.dim), Modifier.weight(1f, fill = false).padding(top = 4.dp))
            value()
        } else value()
        if (r.note.isNotEmpty() && !said) FitLine(AnnotatedString(r.note), dm(12f, 14f, color = Pal.dim))
    }
}

// ============================== the cards ==============================

/** The open control's card, over the app's shell. */
@Composable
internal fun PartnerDropCard(drops: DropState, floor: Dp, roof: Dp) {
    if (drops.kind == null) return
    val s = rememberPartnerStatus()
    val measure = rememberTextMeasurer()
    DropOverlay(
        drops, floor, roof, on = { s?.on(it, Clock.ms()) == true },
        words = { k -> s?.pill(k)?.let { measure.measure(pillText(it), pillStyle(it, 20f), maxLines = 1, softWrap = false) } },
    ) { PartnerCard(it) }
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
        CardHead(kind, s?.pill(kind), narrow)
        if (s != null) Column(
            // Large text on a small phone: the words scroll, the header stays.
            Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(if (narrow) 12.dp else 15.dp),
        ) {
            when (kind) {
                DropKind.MOON -> NightCard(s, narrow)
                DropKind.BOLT -> EmergencyCard(s, narrow)
                DropKind.BED -> BedCard(s, narrow)
                DropKind.ALARM -> AlarmCard(s, narrow)
            }
        }
    }
}

/** The symbol or time on its side of the title: left for Night Lock and Bedtime, right for the two at the right. No ×. */
@Composable
private fun DropCardScope.CardHead(kind: DropKind, v: PillValue?, narrow: Boolean) {
    val slot = @Composable {
        // The time takes this room; [DropOverlay] draws it.
        if (v != null) Text(pillText(v), words().alpha(0f).clearAndSetSemantics {}, style = pillStyle(v, 20f), maxLines = 1, softWrap = false)
        else Box(Modifier.size(36.dp, 44.dp), contentAlignment = Alignment.Center) { Box(symbol(kind)) }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        if (!kind.right) slot()
        Text(
            kind.title, Modifier.weight(1f).then(part(if (v != null) 3 else 0)).semantics { heading(); if (v != null) contentDescription = "${kind.title}, ${v.text}" },
            style = dm(if (narrow) 17f else 20f, 25f, FontWeight.SemiBold, -.5f), textAlign = if (kind.right) TextAlign.End else TextAlign.Start,
        )
        if (kind.right) slot()
    }
}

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

/** Decline and Approve: equal glass pills, the second with a little of the moon's gold. */
@Composable
private fun RowScope.Answer(text: String, yes: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val dark = Look.dark.value
    Row(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .heightIn(min = 44.dp)
            .pressBounce(source)
            .clip(RoundedCornerShape(24.dp))
            .drawBehind {
                dark.hashCode()
                val r = Rect(Offset.Zero, size)
                if (yes) drawRect(DropPal.approve) else drawRect(cssLinear(145f, r, 0f to DropPal.surface, 1f to DropPal.base))
                drawRect(cssLinear(155f, r, 0f to DropPal.frost, 1f to if (yes) DropPal.frost.copy(alpha = 0f) else DropPal.edge))
                drawRoundRect(
                    cssLinear(180f, r, 0f to DropPal.shine, .35f to DropPal.shine.copy(alpha = 0f), 1f to DropPal.edge),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(minOf(24.dp.toPx(), size.height / 2)), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()),
                )
            }
            .clickable(source, GlassFocusIndication, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(16.dp).drawBehind {
            val u = size.width / 24
            val p = androidx.compose.ui.graphics.Path().apply {
                if (yes) { moveTo(4 * u, 12 * u); lineTo(9 * u, 17 * u); lineTo(20 * u, 6 * u) } else { moveTo(5 * u, 12 * u); lineTo(19 * u, 12 * u) }
            }
            drawPath(p, if (yes) DropPal.gold else Pal.dim, style = androidx.compose.ui.graphics.drawscope.Stroke(1.6.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        })
        Text(text, Modifier.weight(1f, fill = false), style = dm(14f, 20f, FontWeight.SemiBold, -.2f), textAlign = TextAlign.Center)
    }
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
        val rest = listOfNotNull(if (s.night.on) "Night Lock goes on until ${Night.fmtTime(s.night.ends)}." else null) + windowLines(s)
        if (rest.isNotEmpty()) StatusLine(rest.joinToString("\n"), 4)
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
    lines += windowLines(s)
    if (!s.current && n.state != PartnerDash.Lamp.UNKNOWN) lines += known(s)
    if (lines.isNotEmpty()) StatusLine(lines.joinToString("\n"))
    val r = s.asks.firstOrNull() ?: return
    key(r.id) { AskPanel(c, s, r) }
}

/** The lock windows that run now, each with its own end: they don't end with Night Lock. */
private fun windowLines(s: PartnerStatus) = s.windows.map { (w, end) -> "${WindowCore.appsText(w)} locked until ${clockTime(end)} (lock window)." }

private fun ringDay(t: java.time.LocalDateTime): String = when (t.toLocalDate()) {
    Clock.today() -> "today"
    Clock.today().plusDays(1) -> "tomorrow"
    else -> CtlCore.dayShort(t.toLocalDate())
}

@Composable
private fun DropCardScope.AlarmCard(s: PartnerStatus, narrow: Boolean) {
    val a = s.alarm
    val name = mid(s.name)
    val v = s.w.ctl?.view?.alarms
    val wake = "${s.name}'s wake alarm isn't sent to this phone"
    val lines = ArrayList<String>()
    when (a.state) {
        PartnerDash.Ring.NOT_SHARED -> lines += "Alarms show here while ${name}'s phone lets you manage them."
        PartnerDash.Ring.OFF -> lines += "Alarms are off on ${name}'s phone, so none of them rings."
        PartnerDash.Ring.NONE -> lines += "No alarm is set to ring."
        PartnerDash.Ring.NONE_SENT -> lines += "No other alarm is set. $wake, so it may still ring."
        PartnerDash.Ring.SET -> {
            Times(
                Triple("Next ring", ringDay(a.at!!).replaceFirstChar { it.uppercase() }, Pal.text),
                Triple("Repeats", a.alarm!!.days.let { if (it.isEmpty()) "Once" else SchedCore.daysText(it) }, Pal.text), narrow,
            )
            if (a.alarm.label.isNotBlank()) lines += a.alarm.label
            a.other?.let { (o, t) -> lines += "Then ${o.label.ifBlank { "another alarm" }}: ${clockTime(t)} ${ringDay(t)}" }
            if (v != null) UserAlarms.blocker(v.on, v.exact, v.notify, v.fullScreen, "their")?.let { lines += it }
            if (v != null && v.wakeMin < 0) lines += "$wake; it may ring before this."
        }
    }
    if (s.night.on || s.night.state == PartnerDash.Lamp.SCHEDULED) lines += "Night Lock ends by ${Night.fmtTime(s.night.ends)}."
    if (!s.current) lines += known(s)
    StatusLine(lines.joinToString("\n"))
}

@Composable
private fun DropCardScope.BedCard(s: PartnerStatus, narrow: Boolean) {
    val rest = s.slept
    if (rest != null) FlowRow(
        part(1).fillMaxWidth().padding(horizontal = 4.dp).drawBehind { drawLine(DropPal.line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }.padding(top = 3.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text("Last night's sleep", style = dm(13f, 18f, color = Pal.dim))
            Text(PartnerDash.hours(rest.min), style = dm(if (narrow) 23f else 26f, 34f, FontWeight.SemiBold, -.55f, DropPal.sleep, figures = true))
        }
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text("Sleep window", style = dm(13f, 18f, color = Pal.dim))
            Text("${Night.fmtTime(rest.asleep)} – ${Night.fmtTime(rest.woke)}", style = dm(if (narrow) 13f else 14f, 20f, FontWeight.Medium, figures = true))
        }
    }
    val lock = when (s.night.state) {
        PartnerDash.Lamp.ACTIVE -> "Active"
        PartnerDash.Lamp.SCHEDULED -> Night.fmtTime(s.night.start)
        PartnerDash.Lamp.OFF -> "Off"
        PartnerDash.Lamp.UNKNOWN -> "Waiting"
    }
    // The wake alarm of the morning this bedtime ends on, while Alarms is allowed; else the wake time of their schedule.
    val alarms = s.w.ctl?.view?.alarms?.takeIf { it.wakeMin >= 0 }
    val wake = if (alarms != null) {
        val morning = s.bed?.end?.toLocalDate() ?: Night.morningOf(Night.now())
        "Wake alarm" to if (!alarms.on) "Off" else PartnerDash.wakeOn(alarms, morning)?.let(Night::fmtMin) ?: "None"
    } else "Wake time" to (s.bed?.let { b -> b.end?.let(::clockTime) ?: "Not set" } ?: if (s.bedSent) "Not set" else PartnerDash.NOT_SHARED)
    Times(Triple("Night Lock", lock, Pal.text), Triple(wake.first, wake.second, Pal.text), narrow)
    val lines = ArrayList<String>()
    val today = Rules.activityDay()
    lines += when {
        rest != null -> "Sleep is an estimate from phone use."
        !s.sleepShared -> "Last night's sleep isn't shared."
        Night.fromMillis(s.lastSync).toLocalDate().isBefore(today) -> "Last night's sleep: waiting for sync."
        else -> "Last night's sleep: nothing recorded."
    }
    if (!s.bedSent) lines += "Bedtime shows while ${s.name} shares Sleep or lets you manage Bedtime & wake."
    if (!s.current) lines += known(s)
    StatusLine(lines.joinToString("\n"))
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
        Answer("Decline", yes = false) { answer(false) }
        Answer("Approve", yes = true) {
            if (r.kind != RKind.EXAM) answer(true)
            else pickTime(c, 60) { m -> if (CutoffWindow.allowed(m)) answer(true, m) else toast(c, CutoffWindow.TEXT) }
        }
    }
}
