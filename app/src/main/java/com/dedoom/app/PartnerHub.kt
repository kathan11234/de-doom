package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/*
 * Partner's shared parts: the link card while there is no partner yet, rows, the request forms, reviewing and a
 * request's page. The page itself is PartnerDash.kt, its sections PartnerSections.kt. Requests use the existing
 * rules (Rules.kt); nothing here changes locks, penalties or who approves what.
 */

enum class LinkState { NONE, WAITING, LINKED }

fun linkState(c: Context): LinkState = when {
    !Link.paired(c) -> LinkState.NONE
    Sync.partner(c) == null -> LinkState.WAITING
    else -> LinkState.LINKED
}

/** Which request Page.REQUEST shows. */
object RequestNav {
    val id = mutableStateOf("")
}

internal enum class Ask { EXAM, MORE, SICK }

/** The form for [asking]. Sent, it slides away first, then the request's page comes in. */
@Composable
internal fun AskSheets(asking: Ask?, close: () -> Unit, openRequest: (Request) -> Unit) {
    var toOpen by remember { mutableStateOf<Request?>(null) }
    val closed = {
        close()
        toOpen?.let { toOpen = null; openRequest(it) }
        Unit
    }
    when (asking) {
        Ask.EXAM -> ExamAskSheet(onClose = closed, sent = { toOpen = it })
        Ask.MORE -> MoreAskSheet(onClose = closed, sent = { toOpen = it })
        Ask.SICK -> SickAskSheet(onClose = closed, sent = { toOpen = it })
        null -> {}
    }
}

/**
 * My recent requests to this partner (two weeks), newest first. Emergency unlocks stay on My rules; requests
 * made with an earlier partner stay in Activity and My rules ([Link.scope]).
 */
internal fun myRequests(c: Context): List<Request> {
    val since = Clock.ms() - 14 * Penalties.DAY_MS
    val sc = Link.scope(c)
    return Rules.requests(c).filter { it.at >= since && sc.has(it.at) && !(it.kind == RKind.UNLOCK && it.instant) }.sortedByDescending { it.at }.take(8)
}

// ---------------- the link card ----------------

/** In the dashboard's place while there is nothing to show yet: not linked, or their phone hasn't connected. */
@Composable
internal fun LinkCard(state: LinkState, open: (Page) -> Unit) = Column(
    Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(horizontal = 24.dp, vertical = 26.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(10.dp),
) {
    FrostIcon(Glyph.PEOPLE, size = 44.dp)
    val waiting = state != LinkState.NONE
    Text(
        if (waiting) "Waiting for partner" else "Not linked yet",
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = Pal.text, textAlign = TextAlign.Center,
    )
    if (waiting) Text(
        "Waiting for their phone to connect.",
        style = MaterialTheme.typography.bodyMedium, color = Pal.dim, textAlign = TextAlign.Center,
    )
    TideButton(if (waiting) "Link details" else "Link partner", style = if (waiting) TideButtonStyle.SECONDARY else TideButtonStyle.PRIMARY) { open(Page.LINK) }
}

// ---------------- rows ----------------

/** Set for the Partner page and everything opened from it: its titles are pure white in the dark, its small text lighter. */
internal val LocalPartnerInk = staticCompositionLocalOf { false }

/** Titles and row names. */
@Composable
internal fun titleInk(): Color = if (!LocalPartnerInk.current) Pal.text else if (Look.dark.value) Color.White else Color(0xFF211F1D)

/** The line under them. */
@Composable
internal fun subInk(): Color = if (!LocalPartnerInk.current) Pal.dim else if (Look.dark.value) Color(0xCDFFFFFF) else Color(0xFF514C46)

/** "Waiting for your answer". */
@Composable
internal fun waitingInk(): Color = if (!LocalPartnerInk.current) Pal.attention else if (Look.dark.value) Color(0xFFFFCE8B) else Color(0xFF905717)

/** Rows inside an opened group of a [SectionList] are a little smaller. */
internal val LocalInGroup = staticCompositionLocalOf { false }

/** One group of a [SectionList]: its name, and the rows under it. */
internal class Group(val title: String, val rows: @Composable ColumnScope.() -> Unit)

/**
 * Groups in one glass list, the first open at first. Opening one closes the other, a tap on the open one closes it, and
 * the open one is kept when a page over it goes. [last]: rows without a group, at the end. [bottom]: room behind the dock.
 */
@Composable
internal fun SectionList(groups: List<Group>, bottom: Dp, last: (@Composable ColumnScope.() -> Unit)? = null) {
    var open by rememberSaveable { mutableIntStateOf(0) }
    val reduce = rememberReducedMotion()
    val floor = with(LocalDensity.current) { bottom.toPx() }
    Column(Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(vertical = 4.dp)) {
        groups.forEachIndexed { i, g ->
            key(g.title) {
                if (i > 0) GroupDivider()
                val on = open == i
                val room = remember { BringIntoViewRequester() }
                var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
                var tapped by remember { mutableIntStateOf(0) }
                // All of it above the dock once it has opened, when the page is long enough to hide some.
                LaunchedEffect(tapped) {
                    if (tapped == 0 || open != i) return@LaunchedEffect
                    kotlinx.coroutines.delay(if (reduce) 50L else Motion.SWAP + 80L)
                    room.bringIntoView(androidx.compose.ui.geometry.Rect(0f, 0f, size.width.toFloat(), size.height + floor))
                }
                Column(Modifier.fillMaxWidth().bringIntoViewRequester(room).onSizeChanged { size = it }) {
                    val turn by animateFloatAsState(if (on) 90f else 0f, tween(if (reduce) 0 else Motion.SWAP), label = "group")
                    val source = remember { MutableInteractionSource() }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .touchGlassPress(source)
                            .clickable(interactionSource = source, indication = null, onClickLabel = if (on) "Close" else "Open", role = Role.Button) { open = if (on) -1 else i; tapped++ }
                            .semantics { heading(); stateDescription = if (on) "Open" else "Closed" }
                            .padding(start = 18.dp, end = 18.dp, top = 9.dp, bottom = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(g.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 21.sp), fontWeight = FontWeight.SemiBold, color = titleInk())
                        Box(Modifier.graphicsLayer { rotationZ = turn }) { TideChevron() }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        on,
                        enter = if (reduce) androidx.compose.animation.EnterTransition.None else androidx.compose.animation.expandVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)) + androidx.compose.animation.fadeIn(tween(Motion.SWAP)),
                        exit = if (reduce) androidx.compose.animation.ExitTransition.None else androidx.compose.animation.shrinkVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)) + androidx.compose.animation.fadeOut(tween(Motion.SWAP * 2 / 3)),
                    ) {
                        CompositionLocalProvider(LocalInGroup provides true) { Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), content = g.rows) }
                    }
                }
            }
        }
        if (last != null) {
            GroupDivider()
            CompositionLocalProvider(LocalInGroup provides true) { last() }
        }
    }
}

@Composable
private fun GroupDivider() = HorizontalDivider(Modifier.padding(horizontal = 18.dp), thickness = Dp.Hairline, color = Pal.hairline)

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
        color = titleInk(),
    )
}

@Composable
internal fun HubCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(vertical = 4.dp), content = content)
}

@Composable
internal fun HubDivider() {
    HorizontalDivider(Modifier.padding(start = if (LocalInGroup.current) 56.dp else 62.dp, end = 20.dp), thickness = Dp.Hairline, color = Pal.hairline)
}

/** A hub row: line icon, title (and a detail line), an optional value and a chevron. Plain at rest, glass while pressed. */
@Composable
internal fun HubRow(
    g: Glyph,
    title: String,
    sub: String? = null,
    value: String? = null,
    valueColor: Color = subInk(),
    subColor: Color = subInk(),
    onClickLabel: String,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val small = LocalInGroup.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (small) 50.dp else 56.dp)
            .touchGlassPress(source)
            .clickable(interactionSource = source, indication = null, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .padding(start = 22.dp, end = 18.dp, top = if (small) 7.dp else 10.dp, bottom = if (small) 7.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (small) 12.dp else 16.dp),
    ) {
        FrostIcon(g, size = if (small) 22.dp else 24.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = rowStyle(small), fontWeight = FontWeight.SemiBold, color = titleInk())
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = subColor)
        }
        if (value != null) Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor, maxLines = 1)
        TideChevron()
    }
}

@Composable
internal fun rowStyle(small: Boolean) = MaterialTheme.typography.titleMedium.copy(fontSize = if (small) 16.sp else 18.sp)

internal fun stateColor(s: ReqState): Color = when (s) {
    ReqState.SENDING -> Pal.dim
    ReqState.PENDING -> Pal.attention
    ReqState.APPROVED, ReqState.TAKEN -> Pal.done
    ReqState.DECLINED -> Pal.bad
    ReqState.EXPIRED -> Pal.dim
}

private fun stateTone(s: ReqState): FrostTone = when (s) {
    ReqState.SENDING -> FrostTone.NEUTRAL
    ReqState.PENDING -> FrostTone.WARN
    ReqState.APPROVED, ReqState.TAKEN -> FrostTone.DONE
    ReqState.DECLINED, ReqState.EXPIRED -> FrostTone.NEUTRAL
}

internal fun glyphOf(r: Request): Glyph = when {
    r.isMoreTime -> Glyph.HOURGLASS
    r.kind == RKind.EXAM -> Glyph.SCHOOL
    r.kind == RKind.SICK -> Glyph.THERMO
    else -> Glyph.SHIELD
}

internal fun titleOf(r: Request): String = when {
    r.isMoreTime -> "More app time"
    else -> r.kind.title
}

private val shortDay = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

/** The night an exam request is for: [morning] is the morning after it. */
internal fun nightLabel(morning: String): String {
    val m = runCatching { LocalDate.parse(morning) }.getOrNull() ?: return morning
    val today = Rules.activityDay()
    return when (m) {
        today.plusDays(1) -> "Tonight"
        today.plusDays(2) -> "Tomorrow night"
        today -> "Last night"
        else -> "Night before ${m.format(shortDay)}"
    }
}

/** An activity day (days turn at 5:00 am). */
internal fun dayText(day: String): String {
    val d = runCatching { LocalDate.parse(day) }.getOrNull() ?: return day
    val today = Rules.activityDay()
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> d.format(shortDay)
    }
}

private fun targetLabel(r: Request) = LockCopy.moreLabel(r)

internal fun detailOf(r: Request): String = when {
    r.isMoreTime -> "${targetLabel(r)} · ${r.minutes} min"
    r.kind == RKind.EXAM -> nightLabel(r.day)
    r.kind == RKind.SICK -> dayText(r.day)
    else -> "${r.minutes} min · ${dayText(r.day)}"
}

/** "12:30 am tomorrow" for a cutoff after midnight, "11:30 pm" before it. */
internal fun cutoffText(min: Int): String = Night.fmtMin(min) + if (min < 12 * 60) " (after midnight)" else ""

// ---------------- asking ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HubSheet(onClose: () -> Unit, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberSheetCloser(sheet, onClose)
    GlassSheet(onDismissRequest = onClose, sheetState = sheet) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) { content(close) }
    }
}

@Composable
internal fun SheetTitle(text: String, sub: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = titleInk())
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodyLarge, color = subInk())
    }
}

@Composable
internal fun ReasonField(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(300)) },
        label = { Text(label) },
        minLines = 2,
        shape = Corners.field,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun SheetNote(text: String, color: Color = Pal.dim) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)

/** The existing request this form would repeat, shown instead of sending a second one. */
@Composable
private fun AlreadyAsked(r: Request, open: () -> Unit) {
    val c = LocalContext.current
    val st = RequestCore.state(r, Sync.deliveredUpTo(c), Rules.activityDay())
    SheetNote("Already asked: ${st.title.lowercase()}.", stateColor(st))
    TideButton("Open request", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { open() }
}

@Composable
private fun ExamAskSheet(onClose: () -> Unit, sent: (Request) -> Unit) {
    val c = LocalContext.current
    var tomorrow by rememberSaveable { mutableStateOf(false) }
    var reason by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    HubSheet(onClose) { close ->
        SheetTitle("Exam night")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TideSelect("Tonight", !tomorrow, { tomorrow = false }, Modifier.weight(1f))
            TideSelect("Tomorrow night", tomorrow, { tomorrow = true }, Modifier.weight(1f))
        }
        val morning = Rules.activityDay().plusDays(if (tomorrow) 2 else 1)
        val existing = Rules.requests(c).lastOrNull { it.kind == RKind.EXAM && it.day == morning.toString() && Rules.blocksNew(c, it) }
        // Just sent: the form stays as it is while the sheet slides away.
        if (existing != null && !busy) {
            AlreadyAsked(existing) { sent(existing); close() }
        } else {
            ReasonField(reason, "Reason") { reason = it }
            SheetNote("Your partner chooses the cutoff.")
            TideButton("Send request", Modifier.fillMaxWidth(), enabled = !busy && reason.trim().length >= 3) {
                busy = true
                sent(Rules.requestExam(c, reason, morning))
                close()
            }
        }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

/** What can get more time now: an app whose daily limit is used up, or the Night Lock while it is on. */
private fun moreTargets(c: Context): List<Pair<String, String>> = buildList {
    if (Night.isNight(c)) add(Request.MORE_NIGHT to "Night Lock")
    else if (DayPlan.windows(c).any { WindowCore.active(it, Night.now()) }) add(Request.MORE_NIGHT to LockCopy.WINDOW_LABEL)
    Limits.rows(c).filter { it.leftSec <= 0 }.forEach { add(it.pkg to it.label) }
}

/** The durations the lock screens already offer for more time. */
private val MORE_MINUTES = listOf(15, 30)

@Composable
private fun MoreAskSheet(onClose: () -> Unit, sent: (Request) -> Unit) {
    val c = LocalContext.current
    val targets = remember { moreTargets(c) }
    var target by rememberSaveable { mutableStateOf(targets.firstOrNull()?.first) }
    var minutes by rememberSaveable { mutableIntStateOf(MORE_MINUTES.first()) }
    var reason by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    HubSheet(onClose) { close ->
        SheetTitle("More app time")
        if (targets.isEmpty()) {
            SheetNote("Nothing needs more time right now. You can ask for an app whose daily limit is used up, or for the Night Lock while it's on.")
        } else {
            Text("App or Night Lock", style = MaterialTheme.typography.labelLarge, color = Pal.dim)
            Column(Modifier.fillMaxWidth().liquidGlass(Corners.group)) {
                targets.forEachIndexed { i, (key, label) ->
                    if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 18.dp), thickness = Dp.Hairline, color = Pal.hairline)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .toggleable(target == key, role = Role.RadioButton) { target = key }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (key == Request.MORE_NIGHT) FrostIcon(Glyph.MOON, size = 28.dp) else AppIcon(key, 32.dp)
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Pal.text)
                            Text(if (key == Request.MORE_NIGHT) "On now" else "Daily limit reached", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                        }
                        FrostRadio(target == key)
                    }
                }
            }
            val pending = target?.let { Limits.pendingMore(c, it) }
            if (pending != null && !busy) {
                AlreadyAsked(pending) { sent(pending); close() }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MORE_MINUTES.forEach { m -> TideSelect("$m min", minutes == m, { minutes = m }, Modifier.weight(1f)) }
                }
                ReasonField(reason, "Reason · optional") { reason = it }
                SheetNote("Stays locked until approved.")
                TideButton("Send request", Modifier.fillMaxWidth(), enabled = !busy && target != null) {
                    val t = target ?: return@TideButton
                    busy = true
                    val label = targets.firstOrNull { it.first == t }?.second.orEmpty()
                    sent(Rules.requestMoreTime(c, t, label, minutes, reason))
                    close()
                }
            }
        }
        TideButton(if (targets.isEmpty()) "Close" else "Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

/** "Fri 25 Dec, from this morning" or "Thu 24 Dec, ends at 5:00 am": the two days one can still mean between midnight and 5 am. */
internal fun excuseDayText(d: LocalDate): String = CtlCore.dayShort(d) + if (d == Clock.today()) ", from this morning" else ", ends at 5:00 am"

/** Between midnight and 5 am: which day it is for, by date ([RulesCore.excuseDays]). */
@Composable
internal fun ExcuseDayPick(days: List<LocalDate>, day: LocalDate, onPick: (LocalDate) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        days.forEach { d -> TideSelect(CtlCore.dayShort(d), d == day, { onPick(d) }, Modifier.weight(1f)) }
    }
}

@Composable
private fun SickAskSheet(onClose: () -> Unit, sent: (Request) -> Unit) {
    val c = LocalContext.current
    var reason by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    HubSheet(onClose) { close ->
        val days = RulesCore.excuseDays(Night.now())
        var picked by rememberSaveable { mutableStateOf(days.first().toString()) }
        val day = days.firstOrNull { it.toString() == picked } ?: days.first()
        SheetTitle("Sick day", if (days.size > 1) excuseDayText(day) else "Today")
        if (days.size > 1) ExcuseDayPick(days, day) { picked = it.toString() }
        val existing = Rules.sickFor(c, day)?.takeIf { Rules.blocksNew(c, it) }
        // Just sent: the form stays as it is while the sheet slides away.
        if (existing != null && !busy) {
            AlreadyAsked(existing) { sent(existing); close() }
        } else {
            val used = Rules.sickUsedThisMonth(c, day)
            val free = used < Rules.SICK_FREE_PER_MONTH
            ReasonField(reason, "Reason") { reason = it }
            SheetNote(
                if (free) "Free: $used of ${Rules.SICK_FREE_PER_MONTH} used this month. ${if (days.size > 1) "That day's" else "Today's"} rules won't count" + (if (Link.paired(c)) ", and your partner is told." else ".")
                else "Free sick days are used up this month. Your partner needs to approve this request; penalties wait until then.",
            )
            TideButton(if (free) "Take sick day" else "Send request", Modifier.fillMaxWidth(), enabled = !busy && reason.trim().length >= 3) {
                busy = true
                sent(Rules.requestSick(c, reason, day))
                close()
            }
        }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

// ---------------- reviewing the partner's request ----------------

@Composable
internal fun ReviewSheet(r: Request, onClose: () -> Unit) {
    val c = LocalContext.current
    var cutoff by rememberSaveable(r.id) { mutableIntStateOf(-1) }
    var done by remember(r.id) { mutableStateOf(false) }
    HubSheet(onClose) { close ->
        val decide: (Boolean) -> Unit = { yes ->
            if (!done) {
                done = true
                // Its day ended while the sheet was open: a yes would open nothing.
                if (RequestCore.expired(r, Rules.activityDay())) Toast.makeText(c, "This request has expired.", Toast.LENGTH_LONG).show()
                else Sync.decide(c, r.id, yes, if (r.kind == RKind.EXAM && yes) cutoff else -1)
                close()
            }
        }
        when {
            r.isMoreTime -> {
                SheetTitle("More app time", "${targetLabel(r)} · ${r.minutes} min")
                SheetNote("Asked ${updatedAt(r.at)}")
                if (r.reason.isNotBlank()) ReasonBox(r.reason)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TideButton("Decline", Modifier.weight(1f), style = TideButtonStyle.SECONDARY, enabled = !done) { decide(false) }
                    TideButton("Approve ${r.minutes} min", Modifier.weight(1f), enabled = !done) { decide(true) }
                }
                SheetNote("Stays locked if declined. No penalty.")
            }
            r.kind == RKind.EXAM -> {
                SheetTitle("Approve exam night", nightLabel(r.day))
                if (r.reason.isNotBlank()) ReasonBox(r.reason)
                Column(Modifier.fillMaxWidth().liquidGlass(Corners.group)) {
                    HubRow(Glyph.CLOCK, "Cutoff", sub = if (cutoff < 0) "Choose a time" else cutoffText(cutoff), onClickLabel = "Choose the cutoff") {
                        val start = if (cutoff >= 0) cutoff else 60
                        // A one-night cutoff: from 9:00 pm to 9:00 am only (build 61).
                        showTimePicker(c, start) { if (CutoffWindow.allowed(it)) cutoff = it else Toast.makeText(c, CutoffWindow.TEXT, Toast.LENGTH_SHORT).show() }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TideButton("Decline", Modifier.weight(1f), style = TideButtonStyle.SECONDARY, enabled = !done) { decide(false) }
                    TideButton("Approve", Modifier.weight(1f), enabled = !done && cutoff >= 0, onClickLabel = "Approve exam night") { decide(true) }
                }
                SheetNote("No alarm or college check the next morning. The workout still counts.")
            }
            else -> {
                SheetTitle(r.kind.title, detailOf(r))
                if (r.reason.isNotBlank()) ReasonBox(r.reason)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TideButton("Decline", Modifier.weight(1f), style = TideButtonStyle.SECONDARY, enabled = !done) { decide(false) }
                    TideButton("Approve " + r.kind.title.lowercase(), Modifier.weight(1f), enabled = !done) { decide(true) }
                }
                SheetNote("Approved: that day's rules don't count. Declined: they count as usual.")
            }
        }
        TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

@Composable
internal fun ReasonBox(text: String) {
    Column(Modifier.fillMaxWidth().liquidGlass(Corners.group).padding(16.dp).semantics(mergeDescendants = true) {}) {
        Text("Reason", style = MaterialTheme.typography.labelLarge, color = Pal.dim)
        Text(text, style = MaterialTheme.typography.bodyLarge, color = Pal.text)
    }
}

// ---------------- request details ----------------

@Composable
fun RequestPage(bottom: Dp) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(5_000)
    // Kept with the page: after Android closed the app in the background, [RequestNav] starts empty.
    var kept by rememberSaveable { mutableStateOf(RequestNav.id.value) }
    val id = RequestNav.id.value.ifEmpty { kept }
    SideEffect { kept = id }
    val r = Rules.requests(c).firstOrNull { it.id == id }
    PageColumn(bottom) {
        if (r == null) {
            TideNote("This request is no longer on this phone.")
            return@PageColumn
        }
        val st = RequestCore.state(r, Sync.deliveredUpTo(c), Rules.activityDay())
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(titleOf(r), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = titleInk())
            FrostBadge(st.title, stateTone(st))
        }
        HubCard {
            DetailRow(Glyph.CALENDAR, null, detailOf(r))
            if (r.kind == RKind.EXAM && r.status == RStatus.APPROVED && r.cutoffMin >= 0) {
                HubDivider()
                DetailRow(Glyph.CLOCK, "Cutoff", cutoffText(r.cutoffMin))
            }
            HubDivider()
            DetailRow(Glyph.HISTORY, null, "Asked at ${Night.fmtDayTime(Night.fromMillis(r.at))}")
            if (r.decidedAt > 0) {
                HubDivider()
                DetailRow(Glyph.CHECK, null, "Reviewed at ${Night.fmtDayTime(Night.fromMillis(r.decidedAt))}")
            }
            if (r.reason.isNotBlank()) {
                HubDivider()
                DetailRow(Glyph.BOOK, "Reason", r.reason)
            }
        }
        TideNote(outcome(r, st), if (st == ReqState.SENDING && Sync.lastError.isNotEmpty()) Pal.attention else Pal.dim)
    }
}

@Composable
private fun DetailRow(g: Glyph, label: String?, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 22.dp, vertical = 10.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FrostIcon(g, size = 24.dp)
        Column(Modifier.weight(1f)) {
            if (label != null) Text(label, style = MaterialTheme.typography.labelLarge, color = Pal.dim)
            Text(value, style = MaterialTheme.typography.bodyLarge, color = Pal.text)
        }
    }
}

/** What the state means for the person, in one line. Pending never grants anything. */
private fun outcome(r: Request, st: ReqState): String = when (st) {
    ReqState.SENDING -> "Not sent yet. It goes out as soon as your phone reaches the server." +
        if (Sync.lastError.isNotEmpty()) " " + Sync.lastError else ""
    ReqState.TAKEN -> "Free sick day: that day's rules don't count. Your partner is told."
    ReqState.PENDING -> when {
        r.isMoreTime -> "Sent. Stays locked until approved."
        r.kind == RKind.EXAM -> "Sent. Your usual cutoff stays in place until approved."
        else -> "Sent. Penalties for that day wait for your partner's answer."
    }
    ReqState.APPROVED -> when {
        r.late -> "Approved too late: that ${if (r.more == Request.MORE_NIGHT) "night" else "day"} was over, so nothing opened."
        r.isMoreTime -> "Approved: ${r.minutes} more min for ${targetLabel(r)}, from when it was approved."
        r.kind == RKind.EXAM -> RulesCore.examText(!r.begun, Night.fmtMin(r.cutoffMin))
        else -> "Approved: that day's rules don't count."
    }
    ReqState.DECLINED -> when {
        r.isMoreTime -> "Declined: it stayed locked. No penalty."
        r.kind == RKind.EXAM -> "Declined: a normal night."
        else -> "Declined: that day's rules count as usual."
    }
    ReqState.EXPIRED -> when (r.kind) {
        RKind.EXAM -> "Not answered in time: a normal night."
        else -> "Not answered before ${Limits.resetText()}: it stayed locked. No penalty. You can ask again."
    }
}

// ---------------- app time ----------------

/** The chosen-day chip (as on Activity): opens the date picker. */
@Composable
internal fun DayChip(day: LocalDate, today: LocalDate, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .pressBounce(source)
                .lensGlass(CircleShape, LensBed.CARD)
                .clickable(interactionSource = source, indication = GlassFocusIndication, role = Role.Button, onClickLabel = "Pick a day", onClick = onClick)
                .padding(start = 14.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FrostIcon(Glyph.CALENDAR, size = 20.dp)
            Text(
                (if (day == today) "Today" else if (day == today.minusDays(1)) "Yesterday" else day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)) +
                    " · " + day.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp),
                fontWeight = FontWeight.SemiBold,
                color = Pal.text,
            )
            FrostArrow(FrostArrowDir.DOWN, size = 16.dp)
        }
    }
}

@Composable
internal fun CenterMessage(g: Glyph, title: String, text: String?, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(horizontal = 24.dp, vertical = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FrostIcon(g, size = 40.dp)
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = Pal.text, textAlign = TextAlign.Center)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = Pal.dim, textAlign = TextAlign.Center)
        action?.invoke()
    }
}

@Composable
internal fun AppLineRow(pkg: String, label: String, value: String, sub: String? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppIcon(pkg, 36.dp, label = label)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = Pal.text)
    }
}

internal fun labelOf(c: Context, pkg: String) = Limits.appLabel(c, pkg)

/** "at 9:42 pm" today, "yesterday at 11:05 pm", or the date further back. */
internal fun updatedAt(ms: Long): String {
    val t = Night.fromMillis(ms)
    val d = t.toLocalDate()
    val today = Clock.today()
    return when (d) {
        today -> "at ${Night.fmtTime(ms)}"
        today.minusDays(1) -> "yesterday at ${Night.fmtTime(ms)}"
        else -> Night.fmtDayTime(t)
    }
}

/** My app usage: this phone's per-app time on a day. Private: computed here, never stored or sent. */
@Composable
fun MyAppUsagePage(bottom: Dp, resume: Int) {
    val c = LocalContext.current
    // Midnight to midnight, as Digital Wellbeing (0.4.1).
    val today = Clock.today()
    var dayEpoch by rememberSaveable { mutableStateOf<Long?>(null) }
    val day = dayEpoch?.let { LocalDate.ofEpochDay(it) } ?: today
    var picking by rememberSaveable { mutableStateOf(false) }
    val tick = rememberTicker(60_000)
    val access = remember(resume, tick) { AppUsage.hasAccess(c) }
    // The day the rows belong to comes with them: another day's numbers never show under this date.
    val read by produceState<Pair<LocalDate, List<Pair<String, Long>>?>?>(null, day, access, resume, tick) {
        value = if (!access) null else day to withContext(Dispatchers.IO) { AppUsage.day(c, day) }
    }
    val rows = read?.takeIf { it.first == day }?.second
    AppShare.version.intValue
    val share = AppShare.active(c)
    PageColumn(bottom) {
        DayChip(day, today) { picking = true }
        when {
            !access -> CenterMessage(
                Glyph.CHART, "Usage access is off",
                "Android's Usage access lets de-doom read how long each app was open. It stays on this phone.",
            ) { TideButton("Open Usage access") { AppUsage.openSettings(c) } }
            day.isAfter(today) -> CenterMessage(Glyph.CALENDAR, "This day hasn't happened yet", null)
            day.isBefore(today.minusDays(AppUsage.KEEP_DAYS - 1)) -> CenterMessage(Glyph.HISTORY, "Not kept by Android", 
                "Android keeps about a week of app usage. Pick a more recent day." +
                    if (share != null) " Days you shared are kept for your partner, who may still see this one." else "",
            )
            rows == null -> TideNote("Loading…")
            rows.isEmpty() -> CenterMessage(Glyph.CHART, "No app time this day", null)
            else -> {
                val list = rows
                HubCard {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                        Text("Total", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
                        Text(fmtSecs(list.sumOf { it.second }), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Pal.text)
                    }
                    list.forEach { (pkg, s) ->
                        HubDivider()
                        AppLineRow(pkg, labelOf(c, pkg), fmtSecs(s))
                    }
                }
            }
        }
        val before = remember(share) { share != null && share.all && AppHistory.sharedBefore(c, share.allSince) }
        TideNote(
            "Days run midnight to midnight, as in Digital Wellbeing. " + when {
                share == null -> "Nothing here is shared unless you turn on Share my app time."
                share.all -> "Your partner sees what is counted since ${Night.fmtDayTime(Night.fromMillis(share.allSince))}" +
                    if (before) ", and the days you shared before." else "."
                else -> "Your partner sees only the ${share.apps.size} app${if (share.apps.size == 1) "" else "s"} you picked earlier (Share my app time)."
            },
        )
    }
    if (picking) DatePickerSheet(day, today, onDone = { d -> dayEpoch = if (d == today) null else d.toEpochDay() }, onClose = { picking = false })
}

/**
 * Apps with a launcher icon, except de-doom. Loaded off the main thread, again each time the page comes
 * back to the front ([resume]) and when an app is installed, updated or removed.
 */
@Composable
internal fun rememberLauncherApps(resume: Int): List<Pair<String, String>>? {
    val c = LocalContext.current
    var last by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    val apps by produceState(last, resume, InstalledApps.version.intValue) {
        value = withContext(Dispatchers.IO) {
            val pm = c.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName }.distinct().filter { it != c.packageName }
                .map { it to labelOf(c, it) }.sortedBy { it.second.lowercase() }
        }.also { last = it }
    }
    return apps
}
