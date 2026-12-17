package com.dedoom.app

import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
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
 * Partner (0.3.11): one hub, opened by the Partner pill at the top right of every tab. At the top, the
 * link: Not linked yet, Waiting for partner (a code is entered, their phone hasn't connected), or the
 * partner's name, Linked and the last sync (an old time stays old: an offline partner is never shown as
 * freshly synced). Then New request, Needs your review and Your requests together, App time, and the
 * partner's details as before. Requests use the existing rules (Rules.kt); nothing here changes locks,
 * penalties or who approves what.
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

private enum class Ask { EXAM, MORE, SICK }

@Composable
fun PartnerPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    AppShare.version.intValue
    rememberTicker(15_000)
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed: () -> Unit = { v++ }
    var asking by rememberSaveable { mutableStateOf<Ask?>(null) }
    var reviewing by rememberSaveable { mutableStateOf<String?>(null) }
    val state = linkState(c)
    val w = if (state == LinkState.LINKED) Sync.partner(c) else null
    val openRequest: (Request) -> Unit = { RequestNav.id.value = it.id; open(Page.REQUEST) }

    PageColumn(bottom) {
        LinkCard(state, open)

        // New request, Needs your review and Your requests stay together.
        SectionTitle("New request")
        HubCard {
            if (state != LinkState.NONE) {
                HubRow(Glyph.SCHOOL, "Exam night", onClickLabel = "Ask for an exam night") { asking = Ask.EXAM }
                HubDivider()
                HubRow(Glyph.HOURGLASS, "More app time", onClickLabel = "Ask for more app time") { asking = Ask.MORE }
                HubDivider()
            }
            HubRow(Glyph.THERMO, "Sick day", onClickLabel = "Ask for a sick day") { asking = Ask.SICK }
        }

        if (w != null) {
            val toJudge = Sync.requestsToJudge(c, w)
            val appeals = Sync.appealsToJudge(c, w)
            val picks = Sync.breaksToPick(c, w)
            if (toJudge.isNotEmpty() || appeals.isNotEmpty() || picks.isNotEmpty()) {
                SectionTitle("Needs your review")
                val asks = toJudge.filter { !(it.kind == RKind.UNLOCK && it.instant) }
                if (asks.isNotEmpty()) HubCard {
                    asks.forEachIndexed { i, r ->
                        if (i > 0) HubDivider()
                        HubRow(glyphOf(r), titleOf(r), sub = detailOf(r), onClickLabel = "Review ${titleOf(r).lowercase()}") { reviewing = r.id }
                    }
                }
                // Emergency unlocks are judged as before, on their own card.
                toJudge.filter { it.kind == RKind.UNLOCK && it.instant }.forEach { RequestCard(it, changed) }
                appeals.forEach { AppealCard(it, changed) }
                picks.forEach { PickCard(w, it, changed) }
            }
        }

        val mine = myRequests(c)
        if (mine.isNotEmpty()) {
            SectionTitle("Your requests")
            HubCard {
                val delivered = Sync.deliveredUpTo(c)
                mine.forEachIndexed { i, r ->
                    if (i > 0) HubDivider()
                    val st = RequestCore.state(r.status, r.at, delivered)
                    HubRow(glyphOf(r), titleOf(r), sub = detailOf(r), value = st.title, valueColor = stateColor(st), onClickLabel = "Open request details") { openRequest(r) }
                }
            }
        }

        SectionTitle("App time")
        HubCard {
            HubRow(Glyph.CHART, "View my app usage", sub = if (AppUsage.hasAccess(c)) null else "Usage access off", onClickLabel = "View my app usage") { open(Page.MY_APP_USAGE) }
            if (state == LinkState.LINKED) {
                HubDivider()
                val share = AppShare.active(c)
                HubRow(
                    Glyph.SYNC, "Share my app time",
                    sub = when {
                        share == null -> "Off"
                        share.all -> "On · All apps"
                        else -> "On · ${share.apps.size} app${if (share.apps.size == 1) "" else "s"}"
                    },
                    onClickLabel = "Open share my app time",
                ) { open(Page.SHARE_APP_TIME) }
                HubDivider()
                val n = w?.appTime?.apps?.size ?: 0
                val sub = when {
                    (w?.appTime?.allSince ?: 0L) > 0 -> "All apps shared"
                    n == 0 -> "No app time shared"
                    else -> "$n app${if (n == 1) "" else "s"} shared"
                }
                HubRow(Glyph.PEOPLE, "View partner's app usage", sub = sub, onClickLabel = "View partner's app usage") { open(Page.PARTNER_APP_TIME) }
            }
        }

        // Partner app locks (LockShareCore.kt): one opt-in on each phone, for usage and Night Lock rules together.
        if (state == LinkState.LINKED) {
            SectionTitle("App locks")
            HubCard {
                val share = AppShare.active(c)
                HubRow(
                    Glyph.LOCK, "Share usage and allow app locks",
                    sub = when {
                        share == null || !share.allowsLocks -> "Off"
                        share.all -> "On · All apps"
                        else -> "On · ${share.apps.size} app${if (share.apps.size == 1) "" else "s"}"
                    },
                    onClickLabel = "Open share usage and allow app locks",
                ) { open(Page.SHARE_APP_LOCKS) }
                val g = w?.locks
                PartnerLocks.version.intValue
                val mySent = PartnerLocks.sentHere(c)
                // Also once access has ended, while there are changes of mine to look back on.
                if (g != null || mySent.isNotEmpty()) {
                    HubDivider()
                    val waiting = mySent.count { it.open }
                    HubRow(
                        Glyph.SHIELD, "Manage app locks",
                        sub = when {
                            g == null -> "Not shared with you now"
                            g.all -> "All of ${Sync.partnerName(c)}'s apps"
                            else -> "${g.apps.size} app${if (g.apps.size == 1) "" else "s"} shared"
                        },
                        value = if (waiting > 0) "$waiting pending" else null,
                        valueColor = TideAttention,
                        onClickLabel = "Manage partner's app locks",
                    ) { open(Page.MANAGE_APP_LOCKS) }
                }
            }
        }

        // Partner Night Lock control (NightShareCore.kt): linked is enough, both ways.
        if (state == LinkState.LINKED) {
            SectionTitle("Night Lock")
            PartnerNightCard(w)
        }

        if (w != null) PartnerDetails(w, changed)
    }

    when (asking) {
        Ask.EXAM -> ExamAskSheet(onClose = { asking = null }, sent = { asking = null; openRequest(it) })
        Ask.MORE -> MoreAskSheet(onClose = { asking = null }, sent = { asking = null; openRequest(it) })
        Ask.SICK -> SickAskSheet(onClose = { asking = null }, sent = { asking = null; openRequest(it) })
        null -> {}
    }
    reviewing?.let { id ->
        val r = w?.requests?.firstOrNull { it.id == id }
        if (r == null) reviewing = null else ReviewSheet(r, onClose = { reviewing = null; changed() })
    }
}

/**
 * My recent requests to this partner (two weeks), newest first. Emergency unlocks stay on My rules; requests
 * made with an earlier partner stay in Activity and My rules ([Link.scope]).
 */
private fun myRequests(c: Context): List<Request> {
    val since = Clock.ms() - 14 * Penalties.DAY_MS
    val sc = Link.scope(c)
    return Rules.requests(c).filter { it.at >= since && sc.has(it.at) && !(it.kind == RKind.UNLOCK && it.instant) }.sortedByDescending { it.at }.take(8)
}

// ---------------- the partner's Night Lock ----------------

private enum class NightAsk { START, ON, OFF }

/**
 * The partner's Night Lock tonight, as their phone last sent it, and the three changes: a new start time,
 * Turn on now and Turn off tonight, each opened in the card itself. Each needs a reason (build 59), goes with
 * the change and shows on their phone; it is sent at once and shows Pending until their phone answers.
 */
@Composable
private fun PartnerNightCard(w: Wire?) {
    val c = LocalContext.current
    NightShare.version.intValue
    val name = Sync.partnerName(c)
    val n = w?.nightNow
    var asking by rememberSaveable { mutableStateOf<NightAsk?>(null) }
    val sent = NightShare.sentHere(c)
    val pending = sent.firstOrNull { it.open }
    val lastDone = sent.firstOrNull { !it.open }
    val fmt: (Long) -> String = { Night.fmtTime(it) }
    HubCard {
        if (n == null) {
            Text(
                "$name's phone needs the latest de-doom before you can see or change their Night Lock.",
                Modifier.padding(horizontal = 22.dp, vertical = 14.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = TextSecondary,
            )
            return@HubCard
        }
        val now = Clock.ms()
        val off = n.off > 0 && now >= n.off
        val status = when {
            off -> "Off for tonight"
            n.on -> "On since ${fmt(n.start)}"
            else -> "Tonight: starts ${fmt(n.start)}"
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp, top = 12.dp, bottom = 12.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FrostIcon(Glyph.MOON, size = 24.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(status, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
                val sub = buildList {
                    if (n.changed) add(if (n.by == NightShareCore.By.SELF) "Changed by $name" else "Changed by you")
                    add("As of ${ago(Sync.lastSync(c))}")
                }.joinToString(" · ")
                Text(sub, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                if (n.changed && n.by != NightShareCore.By.SELF && n.reason.isNotBlank()) {
                    Text("Your reason: ${n.reason}", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                }
                if (pending != null) {
                    Text(
                        "Pending: ${NightShareCore.what(pending.edit.act, pending.edit.start, fmt).lowercase()}. Applies when $name's phone gets it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TideAttention,
                    )
                } else if (lastDone != null && now - lastDone.doneAt < 12 * 3600_000L) {
                    val why = lastDone.ack?.why?.ifEmpty { null } ?: lastDone.gone.ifEmpty { null }
                    Text(
                        NightShareCore.what(lastDone.edit.act, lastDone.edit.start, fmt) + if (why == null) ": applied" else ": not applied, ${NightShareCore.reason(why)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (why == null) TideDone else TextSecondary,
                    )
                }
            }
        }
        val ask = asking
        if (ask == null) {
            HubDivider()
            HubRow(Glyph.CLOCK, "Change start time", sub = "Tonight only", onClickLabel = "Change tonight's start time") { asking = NightAsk.START }
            if (!n.on || off) {
                HubDivider()
                HubRow(Glyph.LOCK, "Turn on now", onClickLabel = "Turn $name's Night Lock on now") { asking = NightAsk.ON }
            }
            if (!off) {
                HubDivider()
                HubRow(Glyph.UNLOCK, "Turn off tonight", onClickLabel = "Turn $name's Night Lock off for tonight") { asking = NightAsk.OFF }
            }
        } else {
            NightChangeEditor(ask, n, name, onDone = { asking = null })
        }
    }
}

/**
 * One change to the partner's Night Lock, inside their Night Lock card (no sheet): what it does, the start time
 * for Change start time (the weekly plan's time pill), a reason they will see (required), then Cancel or send.
 */
@Composable
private fun NightChangeEditor(ask: NightAsk, n: NightNow, name: String, onDone: () -> Unit) {
    val c = LocalContext.current
    val fmt: (Long) -> String = { Night.fmtTime(it) }
    var reason by rememberSaveable(ask) { mutableStateOf("") }
    var pick by rememberSaveable(ask) { mutableIntStateOf(Night.fromMillis(n.start).let { it.hour * 60 + it.minute }) }
    val morning = NightShareCore.parse(n.morning)
    Column(Modifier.fillMaxWidth()) {
        HubDivider()
        Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                when (ask) {
                    NightAsk.START -> "Change tonight's start time"
                    NightAsk.ON -> "Turn on Night Lock now?"
                    NightAsk.OFF -> "Turn off Night Lock tonight?"
                },
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                fontWeight = FontWeight.SemiBold,
                color = TextMain,
            )
            Text(
                when (ask) {
                    NightAsk.START -> "Tonight only. Their weekly plan stays the same."
                    NightAsk.ON -> "Their apps lock as they do at night until the wake check, or until you turn it off."
                    NightAsk.OFF -> "Their apps stay open for the rest of tonight. It comes back tomorrow night as usual."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
        }
        if (ask == NightAsk.START) TimeRow("Starts at", pick) { pick = it }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ReasonField(reason, "Reason · $name sees it") { reason = it }
            val ok = reason.isNotBlank() && (ask != NightAsk.START || morning != null)
            if (!ok) Text("Type a reason to save.", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TideButton("Cancel", Modifier.weight(1f), style = TideButtonStyle.QUIET) { onDone() }
                TideButton(
                    when (ask) {
                        NightAsk.START -> "Save"
                        NightAsk.ON -> "Turn on"
                        NightAsk.OFF -> "Turn off"
                    },
                    Modifier.weight(1f),
                    enabled = ok,
                ) {
                    if (reason.isBlank()) return@TideButton
                    when (ask) {
                        NightAsk.START -> {
                            val at = NightShare.startAt(morning ?: return@TideButton, pick)
                            if (NightShare.send(c, NightShareCore.Act.START, n.morning, at, reason) != null) {
                                Toast.makeText(c, "Sent: start at ${fmt(at)}", Toast.LENGTH_SHORT).show()
                            }
                        }
                        NightAsk.ON -> NightShare.send(c, NightShareCore.Act.ON, n.morning, reason = reason)
                        NightAsk.OFF -> NightShare.send(c, NightShareCore.Act.OFF, n.morning, reason = reason)
                    }
                    onDone()
                }
            }
        }
    }
}

// ---------------- the link card ----------------

@Composable
private fun LinkCard(state: LinkState, open: (Page) -> Unit) {
    val c = LocalContext.current
    when (state) {
        LinkState.NONE, LinkState.WAITING -> Column(
            Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FrostIcon(Glyph.PEOPLE, size = 44.dp)
            val waiting = state == LinkState.WAITING
            Text(
                if (waiting) "Waiting for partner" else "Not linked yet",
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = TextMain, textAlign = TextAlign.Center,
            )
            if (waiting) Text(
                "Code entered. Waiting for their phone to connect.",
                style = MaterialTheme.typography.bodyMedium, color = TextSecondary, textAlign = TextAlign.Center,
            )
            TideButton(if (waiting) "Link details" else "Link partner", style = if (waiting) TideButtonStyle.SECONDARY else TideButtonStyle.PRIMARY) { open(Page.LINK) }
        }
        LinkState.LINKED -> {
            val name = Sync.partnerName(c)
            val last = Sync.lastSync(c)
            val stale = AppTimeView.stale(last, Clock.ms())
            Column(Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(vertical = 6.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                        .semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(Modifier.size(52.dp).frostFace(CircleShape, FrostTone.ICE), contentAlignment = Alignment.Center) {
                        Text(name.take(1).uppercase(), Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TideText)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            FrostBadge("Linked", FrostTone.DONE)
                        }
                        Text(
                            "Last synced ${ago(last)}" + if (stale) " · not current" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (stale) TideAttention else TextSecondary,
                        )
                    }
                }
                Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp)) {
                    TideButton("View activity", style = TideButtonStyle.SECONDARY, onClickLabel = "View partner activity") {
                        ActivityNav.showPartner.intValue++
                    }
                }
            }
        }
    }
}

// ---------------- rows ----------------

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
        color = TextMain,
    )
}

@Composable
internal fun HubCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(vertical = 4.dp), content = content)
}

@Composable
internal fun HubDivider() {
    HorizontalDivider(Modifier.padding(start = 62.dp, end = 20.dp), thickness = Dp.Hairline, color = Hairline)
}

/** A hub row: line icon, title (and a detail line), an optional value and a chevron. Plain at rest, glass while pressed. */
@Composable
internal fun HubRow(
    g: Glyph,
    title: String,
    sub: String? = null,
    value: String? = null,
    valueColor: Color = TextSecondary,
    onClickLabel: String,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .touchGlassPress(source)
            .clickable(interactionSource = source, indication = null, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .padding(start = 22.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FrostIcon(g, size = 24.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        if (value != null) Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor, maxLines = 1)
        TideChevron()
    }
}

private fun stateColor(s: ReqState): Color = when (s) {
    ReqState.SENDING -> TextSecondary
    ReqState.PENDING -> TideAttention
    ReqState.APPROVED, ReqState.TAKEN -> TideDone
    ReqState.DECLINED -> TideBad
}

private fun stateTone(s: ReqState): FrostTone = when (s) {
    ReqState.SENDING -> FrostTone.NEUTRAL
    ReqState.PENDING -> FrostTone.WARN
    ReqState.APPROVED, ReqState.TAKEN -> FrostTone.DONE
    ReqState.DECLINED -> FrostTone.NEUTRAL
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

private fun dayText(day: String): String {
    val d = runCatching { LocalDate.parse(day) }.getOrNull() ?: return day
    val today = Rules.activityDay()
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> d.format(shortDay)
    }
}

private fun targetLabel(r: Request) = if (r.more == Request.MORE_NIGHT) "Night Lock" else r.label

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
private fun HubSheet(onClose: () -> Unit, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberSheetCloser(sheet, onClose)
    OnSheet {
        ModalBottomSheet(
            onDismissRequest = onClose,
            sheetState = sheet,
            containerColor = SpaceDialog,
            contentColor = TextMain,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(start = 22.dp, end = 22.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) { content(close) }
        }
    }
}

@Composable
private fun SheetTitle(text: String, sub: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TextMain)
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodyLarge, color = TextSecondary)
    }
}

@Composable
private fun ReasonField(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(300)) },
        label = { Text(label) },
        minLines = 2,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SheetNote(text: String, color: Color = TextSecondary) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)

/** The existing request this form would repeat, shown instead of sending a second one. */
@Composable
private fun AlreadyAsked(r: Request, sent: (Request) -> Unit) {
    val c = LocalContext.current
    val st = RequestCore.state(r.status, r.at, Sync.deliveredUpTo(c))
    SheetNote("Already asked: ${st.title.lowercase()}.", stateColor(st))
    TideButton("Open request", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { sent(r) }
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
        if (existing != null) {
            AlreadyAsked(existing, sent)
        } else {
            ReasonField(reason, "Reason") { reason = it }
            SheetNote("Your partner chooses the cutoff.")
            TideButton("Send request", Modifier.fillMaxWidth(), enabled = !busy && reason.trim().length >= 3) {
                busy = true
                sent(Rules.requestExam(c, reason, morning))
            }
        }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

/** What can get more time now: an app whose daily limit is used up, or the Night Lock while it is on. */
private fun moreTargets(c: Context): List<Pair<String, String>> = buildList {
    if (Night.isNight(c)) add(Request.MORE_NIGHT to "Night Lock")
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
            Text("App or Night Lock", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
            Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape)) {
                targets.forEachIndexed { i, (key, label) ->
                    if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 18.dp), thickness = Dp.Hairline, color = Hairline)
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
                            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = TextMain)
                            Text(if (key == Request.MORE_NIGHT) "On now" else "Daily limit reached", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                        }
                        FrostRadio(target == key)
                    }
                }
            }
            val pending = target?.let { Limits.pendingMore(c, it) }
            if (pending != null) {
                AlreadyAsked(pending, sent)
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
                    sent(Rules.requestMoreTime(c, t, if (t == Request.MORE_NIGHT) "Night lock" else label, minutes, reason))
                }
            }
        }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

@Composable
private fun SickAskSheet(onClose: () -> Unit, sent: (Request) -> Unit) {
    val c = LocalContext.current
    var reason by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    HubSheet(onClose) { close ->
        SheetTitle("Sick day", "Today")
        val today = Rules.activityDay()
        val existing = Rules.sickFor(c, today)?.takeIf { Rules.blocksNew(c, it) }
        if (existing != null) {
            AlreadyAsked(existing, sent)
        } else {
            val used = Rules.sickUsedThisMonth(c)
            val free = used < Rules.SICK_FREE_PER_MONTH
            ReasonField(reason, "Reason") { reason = it }
            SheetNote(
                if (free) "Free: $used of ${Rules.SICK_FREE_PER_MONTH} used this month. Today's rules won't count, and your partner is told."
                else "Free sick days are used up this month. Your partner needs to approve this request; penalties wait until then.",
            )
            TideButton(if (free) "Take sick day" else "Send request", Modifier.fillMaxWidth(), enabled = !busy && reason.trim().length >= 3) {
                busy = true
                sent(Rules.requestSick(c, reason))
            }
        }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

// ---------------- reviewing the partner's request ----------------

@Composable
private fun ReviewSheet(r: Request, onClose: () -> Unit) {
    val c = LocalContext.current
    var cutoff by rememberSaveable(r.id) { mutableIntStateOf(-1) }
    var done by remember(r.id) { mutableStateOf(false) }
    HubSheet(onClose) { close ->
        val decide: (Boolean) -> Unit = { yes ->
            if (!done) {
                done = true
                Sync.decide(c, r.id, yes, if (r.kind == RKind.EXAM && yes) cutoff else -1)
                close()
            }
        }
        when {
            r.isMoreTime -> {
                SheetTitle("More app time", "${targetLabel(r)} · ${r.minutes} min")
                SheetNote("Asked at ${Night.fmtTime(r.at)}")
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
                Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape)) {
                    HubRow(Glyph.CLOCK, "Cutoff", sub = if (cutoff < 0) "Choose a time" else cutoffText(cutoff), onClickLabel = "Choose the cutoff") {
                        val start = if (cutoff >= 0) cutoff else 60
                        TimePickerDialog(c, { _, h, m -> cutoff = h * 60 + m }, start / 60, start % 60, false).show()
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TideButton("Decline", Modifier.weight(1f), style = TideButtonStyle.SECONDARY, enabled = !done) { decide(false) }
                    TideButton("Approve exam night", Modifier.weight(1f), enabled = !done && cutoff >= 0) { decide(true) }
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
private fun ReasonBox(text: String) {
    Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape).padding(16.dp).semantics(mergeDescendants = true) {}) {
        Text("Reason", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
        Text(text, style = MaterialTheme.typography.bodyLarge, color = TextMain)
    }
}

// ---------------- request details ----------------

@Composable
fun RequestPage(bottom: Dp) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(5_000)
    val r = Rules.requests(c).firstOrNull { it.id == RequestNav.id.value }
    PageColumn(bottom) {
        if (r == null) {
            Note("This request is no longer on this phone.")
            return@PageColumn
        }
        val st = RequestCore.state(r.status, r.at, Sync.deliveredUpTo(c))
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(titleOf(r), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = TextMain)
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
        Note(outcome(r, st), if (st == ReqState.SENDING && Sync.lastError.isNotEmpty()) TideAttention else TextSecondary)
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
            if (label != null) Text(label, style = MaterialTheme.typography.labelLarge, color = TextSecondary)
            Text(value, style = MaterialTheme.typography.bodyLarge, color = TextMain)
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
        r.isMoreTime -> "Approved: ${r.minutes} more min for ${targetLabel(r)}, from when it was approved."
        r.kind == RKind.EXAM -> "Approved: study until ${Night.fmtMin(r.cutoffMin)}. No alarm or college check the next morning."
        else -> "Approved: that day's rules don't count."
    }
    ReqState.DECLINED -> when {
        r.isMoreTime -> "Declined: it stayed locked. No penalty."
        r.kind == RKind.EXAM -> "Declined: a normal night."
        else -> "Declined: that day's rules count as usual."
    }
}

// ---------------- app time ----------------

/** The chosen-day chip (as on Activity): opens the date picker. */
@Composable
private fun DayChip(day: LocalDate, today: LocalDate, onClick: () -> Unit) {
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
                color = TextMain,
            )
            FrostArrow(FrostArrowDir.DOWN, size = 16.dp)
        }
    }
}

@Composable
internal fun CenterMessage(g: Glyph, title: String, text: String?, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(horizontal = 24.dp, vertical = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FrostIcon(g, size = 40.dp)
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = TextMain, textAlign = TextAlign.Center)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, textAlign = TextAlign.Center)
        action?.invoke()
    }
}

@Composable
private fun AppLineRow(pkg: String, label: String, value: String, sub: String? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppIcon(pkg, 36.dp, label = label)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = TextMain)
    }
}

private fun labelOf(c: Context, pkg: String) = Limits.appLabel(c, pkg)

/** "at 9:42 pm" today, "yesterday at 11:05 pm", or the date further back. */
private fun updatedAt(ms: Long): String {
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
    val rows by produceState<List<Pair<String, Long>>?>(null, day, access, resume, tick) {
        value = if (!access) null else withContext(Dispatchers.IO) { AppUsage.day(c, day) }
    }
    PageColumn(bottom) {
        DayChip(day, today) { picking = true }
        when {
            !access -> CenterMessage(
                Glyph.CHART, "Usage access is off",
                "Android's Usage access lets de-doom read how long each app was open. It stays on this phone.",
            ) { TideButton("Open Usage access") { AppUsage.openSettings(c) } }
            day.isAfter(today) -> CenterMessage(Glyph.CALENDAR, "This day hasn't happened yet", null)
            day.isBefore(today.minusDays(AppUsage.KEEP_DAYS - 1)) -> CenterMessage(Glyph.HISTORY, "Not kept by Android", "Android keeps about a week of app usage. Pick a more recent day.")
            rows == null -> Note("Loading…")
            rows!!.isEmpty() -> CenterMessage(Glyph.CHART, "No app time this day", null)
            else -> {
                val list = rows!!
                HubCard {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                        Text("Total", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
                        Text(fmtSecs(list.sumOf { it.second }), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = TextMain)
                    }
                    list.forEach { (pkg, s) ->
                        HubDivider()
                        AppLineRow(pkg, labelOf(c, pkg), fmtSecs(s))
                    }
                }
            }
        }
        Note("Days run midnight to midnight, as in Digital Wellbeing. Nothing here is shared unless you choose apps under Share my app time.")
    }
    if (picking) DatePickerSheet(day, today, onDone = { d -> dayEpoch = if (d == today) null else d.toEpochDay() }, onClose = { picking = false })
}

/**
 * Apps with a launcher icon, except de-doom. Loaded off the main thread, again each time the page comes
 * back to the front ([resume]), so an app installed meanwhile can be picked.
 */
@Composable
private fun rememberLauncherApps(resume: Int): List<Pair<String, String>>? {
    val c = LocalContext.current
    var last by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    val apps by produceState(last, resume) {
        value = withContext(Dispatchers.IO) {
            val pm = c.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName }.distinct().filter { it != c.packageName }
                .map { it to labelOf(c, it) }.sortedBy { it.second.lowercase() }
        }.also { last = it }
    }
    return apps
}

/** Share my app time: Off, Selected apps or All apps. */
private enum class ShareMode(val title: String, val sub: String) {
    OFF("Off", "Nothing is shared"),
    SELECTED("Selected apps", "Only the apps you pick"),
    ALL("All apps", "Every app, apps you install later too"),
}

/**
 * Share my app time: Off (the default), Selected apps (pick apps) or All apps. Every change that shares
 * more is confirmed first, naming who receives it; Off asks before stopping. Nothing changes until then.
 *
 * [locks]: the same page as "Share usage and allow app locks" (LockShareCore.kt): the same choices, one
 * consent for both (the partner sees app time and may set the Night Lock rule of the same apps). Sharing
 * app time alone shows here as app locks off, and is never turned into app locks without this consent.
 * Off stops both; "Stop app locks only" keeps the app time.
 */
@Composable
fun ShareAppTimePage(bottom: Dp, resume: Int, locks: Boolean = false) {
    val c = LocalContext.current
    Sync.version.intValue
    AppShare.version.intValue
    val state = linkState(c)
    val name = Sync.partnerName(c)
    // Consent names exactly who gets the totals: a nickname kept from an earlier link must not hide
    // that this is someone else, so their own name is added when it differs.
    val own = Sync.partner(c)?.from?.name?.trim().orEmpty()
    val who = if (own.isNotEmpty() && own != "Me" && !own.equals(name, ignoreCase = true)) "$name ($own)" else name
    val consent = AppShare.active(c)
    val granted = consent?.allowsLocks == true
    // Seen from the app-locks page, sharing app time alone is app locks off.
    val usageOnly = locks && consent != null && !granted
    val current = when {
        consent == null || usageOnly -> ShareMode.OFF
        consent.all -> ShareMode.ALL
        else -> ShareMode.SELECTED
    }
    // The option shown; it becomes the saved one only once confirmed (and follows the saved one when that changes).
    var mode by rememberSaveable(current, consent?.link) { mutableStateOf(current) }
    val listed = consent?.apps?.map { it.pkg }?.toSet().orEmpty()
    var chosen by rememberSaveable(consent?.apps?.size, consent?.link, current) { mutableStateOf(listed.toList()) }
    var query by rememberSaveable { mutableStateOf("") }
    var confirmAdd by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    // Saved across a rotation: Off shown without its "Stop sharing?" question would look like sharing stopped.
    var confirmAll by rememberSaveable { mutableStateOf(false) }
    var confirmOnly by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var confirmStop by rememberSaveable { mutableStateOf(false) }
    var confirmLocks by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var confirmStopLocks by rememberSaveable { mutableStateOf(false) }
    val apps = rememberLauncherApps(resume)
    val access = remember(resume) { AppUsage.hasAccess(c) }
    val tick = rememberTicker(30_000)
    tick.hashCode()

    // From All apps, the apps already listed on their own are the starting pick.
    val shared = if (current == ShareMode.SELECTED) listed else emptySet()
    val add = chosen.filter { it !in shared }
    val remove = shared.filter { it !in chosen }.toSet()
    val labels = apps.orEmpty().toMap()
    fun withLabels(pkgs: List<String>) = pkgs.map { it to (labels[it] ?: labelOf(c, it)) }
    val showBar = state == LinkState.LINKED && access && when (mode) {
        ShareMode.OFF -> false
        ShareMode.SELECTED -> true
        ShareMode.ALL -> current != ShareMode.ALL
    }
    val density = LocalDensity.current
    var barPx by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize()) {
        // A phone has many apps: the list scrolls under a pinned action, so it is always one tap away.
        PageColumn(if (showBar) bottom + with(density) { barPx.toDp() } + 12.dp else bottom) {
            when {
                state != LinkState.LINKED -> CenterMessage(
                    Glyph.PEOPLE,
                    if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet",
                    "App time can only be shared with a partner whose phone has confirmed the link.",
                )
                !access -> CenterMessage(
                    Glyph.CHART, "Usage access is off",
                    "Sharing needs Android's Usage access to count time in your apps.",
                ) { TideButton("Open Usage access") { AppUsage.openSettings(c) } }
                else -> {
                    Text(
                        when {
                            usageOnly -> "App locks are off. You share app time only, so $name can't change your rules. To allow both, choose Selected apps or All apps and confirm."
                            locks && current == ShareMode.OFF -> "Off. $name sees none of your app time and can't change your app locks."
                            locks && current == ShareMode.SELECTED -> "On for selected apps. $name sees daily time for the apps below and can set their Night Lock rules."
                            locks -> "On for all apps since ${Night.fmtDayTime(Night.fromMillis(consent!!.allSince))}. $name sees daily time for each app and can set the Night Lock rule of any app, apps you install later too."
                            current == ShareMode.OFF -> "Off. $name sees none of your app time."
                            current == ShareMode.SELECTED -> "On for selected apps. $name sees daily totals for the apps below, each counted from when you chose it." +
                                if (granted) " $name can also set their Night Lock rules." else ""
                            else -> "On for all apps since ${Night.fmtDayTime(Night.fromMillis(consent!!.allSince))}. $name sees daily time for each app, apps you install later too." +
                                if (granted) " $name can also set their Night Lock rules." else ""
                        },
                        Modifier.padding(horizontal = 8.dp),
                        style = MaterialTheme.typography.bodyLarge, color = TextMain,
                    )
                    HubCard {
                        Column(Modifier.selectableGroup()) {
                            ShareMode.entries.forEachIndexed { i, m ->
                                if (i > 0) HubDivider()
                                val sub = when {
                                    !locks || m != ShareMode.OFF -> m.sub
                                    usageOnly -> "No app locks. App time stays as set in Share my app time"
                                    else -> "No app time or app locks shared"
                                }
                                ModeRow(m, sub, selected = mode == m) {
                                    mode = m
                                    // Off asks first; cancelling keeps what is shared.
                                    if (m == ShareMode.OFF && current != ShareMode.OFF) confirmStop = true
                                }
                            }
                        }
                    }
                    when (mode) {
                        ShareMode.OFF -> Note(
                            if (locks) "Each of you decides from your own phone. Nothing is shared and no rule of yours can be changed until you choose Selected apps or All apps and confirm."
                            else "Each of you decides from your own phone. Nothing is shared until you choose Selected apps or All apps and confirm.",
                        )
                        ShareMode.ALL -> if (locks) {
                            LocksCard(name, all = true, on = current == ShareMode.ALL)
                            if (current == ShareMode.ALL) Note("To share fewer apps, choose Selected apps. To stop both, choose Off.")
                        } else {
                            HubCard {
                                Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("$name would see", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = TextMain)
                                    Text(
                                        "Time per app for each day, for every app on this phone, apps you install later too. " +
                                            "Counting starts when you confirm; apps you already share keep their start.",
                                        style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
                                    )
                                    Text("Never shared", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = TextMain)
                                    Text(
                                        "Anything from before you turn it on, a total for the whole phone, what you're doing right now, websites, messages or private tasks.",
                                        style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
                                    )
                                }
                            }
                            if (current == ShareMode.ALL) Note("To share fewer apps, choose Selected apps. To stop, choose Off.")
                        }
                        ShareMode.SELECTED -> {
                            if (locks) LocksCard(name, all = false, on = current == ShareMode.SELECTED)
                            if (current == ShareMode.SELECTED) consent?.let { cs ->
                                HubCard {
                                    cs.apps.forEachIndexed { i, a ->
                                        if (i > 0) HubDivider()
                                        AppLineRow(a.pkg, a.label, "", sub = "Shared since ${Night.fmtDayTime(Night.fromMillis(a.since))}")
                                    }
                                }
                            }
                            if (current == ShareMode.ALL) Note("Pick the apps to keep sharing. $name stops seeing every other app, past days included.")
                            FrostSearchField(query, { query = it }, "Search apps")
                            val q = query.trim()
                            // Shared apps first; a row never jumps while it is being ticked.
                            val list = apps.orEmpty().filter { q.isEmpty() || it.second.contains(q, true) }
                                .sortedBy { if (it.first in listed) 0 else 1 }
                            HubCard {
                                if (apps == null) Note("Loading apps…")
                                list.forEachIndexed { i, (pkg, label) ->
                                    key(pkg) {
                                        if (i > 0) HubDivider()
                                        val on = pkg in chosen
                                        val can = on || chosen.size < AppShareCore.MAX_APPS
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 60.dp)
                                                .toggleable(on, enabled = can, role = Role.Checkbox) { v -> chosen = if (v) chosen + pkg else chosen - pkg }
                                                .padding(horizontal = 18.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        ) {
                                            AppIcon(pkg, 36.dp)
                                            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = if (can) TextMain else TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            FrostCheck(on, enabled = can)
                                        }
                                    }
                                }
                            }
                            Note(
                                if (locks) "Never shared or changed: other apps, your total screen time, websites, messages, private tasks, Guard, emergency access and your other rules."
                                else "Never shared: other apps, your total screen time, websites, messages, when you open apps, or anything from before you turn it on.",
                            )
                        }
                    }
                    if (locks && granted) {
                        TideButton("Stop app locks only", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY, onClickLabel = "Stop app locks and keep sharing app time") {
                            confirmStopLocks = true
                        }
                    }
                }
            }
        }
        if (showBar) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottom)
                    .fillMaxWidth()
                    .onSizeChanged { barPx = it.height }
                    // Solid like a sheet: list rows scrolling underneath must not show through the button.
                    .clip(RoundedCornerShape(32.dp))
                    .background(CardHigh)
                    .padding(8.dp),
            ) {
                val n = chosen.size
                when {
                    mode == ShareMode.ALL -> TideButton(if (locks) "Allow for all apps" else "Share all apps", Modifier.fillMaxWidth()) { confirmAll = true }
                    locks && current == ShareMode.OFF -> TideButton(
                        if (n == 0) "Pick apps" else "Allow for $n app${if (n == 1) "" else "s"}",
                        Modifier.fillMaxWidth(), enabled = n > 0,
                    ) { confirmLocks = withLabels(chosen) }
                    current == ShareMode.OFF -> TideButton(
                        if (add.isEmpty()) "Pick apps to share" else "Share ${add.size} app${if (add.size == 1) "" else "s"}",
                        Modifier.fillMaxWidth(), enabled = add.isNotEmpty(),
                    ) { confirmAdd = withLabels(add) }
                    current == ShareMode.ALL -> TideButton(
                        if (n == 0) "Pick apps to keep" else "Share only $n app${if (n == 1) "" else "s"}",
                        Modifier.fillMaxWidth(), enabled = n > 0,
                    ) { confirmOnly = withLabels(chosen) }
                    else -> TideButton("Save changes", Modifier.fillMaxWidth(), enabled = add.isNotEmpty() || remove.isNotEmpty()) {
                        if (remove.isNotEmpty()) AppShare.remove(c, remove)
                        if (add.isNotEmpty()) confirmAdd = withLabels(add)
                        else Toast.makeText(c, "Saved. $name stops seeing the removed apps when their phone next syncs.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    confirmAdd?.let { add ->
        GlassAlertDialog(
            onDismissRequest = { confirmAdd = null },
            containerColor = CardHigh,
            title = { Text("Share with $who?") },
            text = {
                Text(
                    "$who will receive daily totals for: ${add.joinToString(", ") { it.second }}.\n\n" +
                        (if (granted) "$who can also set the Night Lock rule of these apps (Always open, Quick Peek allowed or Locked at night). Your phone applies their changes without asking you each time; you see each one in Activity.\n\n" else "") +
                        "Counting starts now; nothing from before is sent. You can change or stop this here, and it ends if you unlink.",
                )
            },
            confirmButton = {
                GlassTextButton(onClick = {
                    AppShare.start(c, who, add)
                    confirmAdd = null
                }) { Text("Start sharing ${add.size} app${if (add.size == 1) "" else "s"}") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmAdd = null }) { Text("Cancel") } },
        )
    }
    if (confirmAll) {
        GlassAlertDialog(
            onDismissRequest = { confirmAll = false },
            containerColor = CardHigh,
            title = { Text(if (locks) "Share usage and allow app locks for all apps?" else "Share all apps with $who?") },
            text = {
                val lockLine = "$who will also see the list of apps on this phone with each one's Night Lock rule, and can set the rule of any of them " +
                    "(Always open, Quick Peek allowed or Locked at night; never calls, messages, maps, payments or the other always-open apps). " +
                    "Your phone applies their changes without asking you each time; you see each one in Activity and can still change your own rules.\n\n"
                Text(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    text = "$who will receive your daily time in each app on this phone, apps you install later included, counted from now." +
                        (if (current == ShareMode.SELECTED) " Apps you already share keep their start." else "") + "\n\n" +
                        (if (locks || granted) lockLine else "") +
                        "Not shared: anything from before now, a total for the whole phone, what you're doing right now, websites, messages or private tasks.\n\n" +
                        "You can change or stop this here, and it ends if you unlink.",
                )
            },
            confirmButton = {
                GlassTextButton(onClick = {
                    if (locks) AppShare.allowLocksAll(c, who) else AppShare.shareAll(c, who)
                    confirmAll = false
                }) { Text(if (locks) "Allow for all apps" else "Share all apps") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmAll = false }) { Text("Cancel") } },
        )
    }
    confirmOnly?.let { keep ->
        GlassAlertDialog(
            onDismissRequest = { confirmOnly = null },
            containerColor = CardHigh,
            title = { Text("Share only ${keep.size} app${if (keep.size == 1) "" else "s"}?") },
            text = {
                Text(
                    "$name keeps seeing: ${keep.joinToString(", ") { it.second }}.\n\n" +
                        "Every other app, past days included, disappears from $name's view when their phone next syncs." +
                        if (granted) " $name can then set the Night Lock rule of these apps only." else "",
                )
            },
            confirmButton = {
                GlassTextButton(onClick = {
                    AppShare.shareOnly(c, keep)
                    confirmOnly = null
                }) { Text("Share only these") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmOnly = null }) { Text("Cancel") } },
        )
    }
    if (confirmStop) {
        val cancel = { confirmStop = false; mode = current }
        GlassAlertDialog(
            onDismissRequest = cancel,
            containerColor = CardHigh,
            title = { Text(if (granted) "Stop sharing app time and app locks?" else "Stop sharing app time?") },
            text = {
                Text(
                    "$name stops seeing your app time, past days included, when their phone next syncs." +
                        if (granted) " They can no longer change your Night Lock rules, and changes of theirs not applied yet are refused. Rules already set stay; you can change them in Protect." else "",
                )
            },
            confirmButton = { GlassTextButton(style = TideButtonStyle.DANGER, onClick = { AppShare.stop(c); confirmStop = false }) { Text("Stop sharing") } },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = cancel) { Text("Cancel") } },
        )
    }
    confirmLocks?.let { keep ->
        val keepPkgs = keep.map { it.first }.toSet()
        val dropped = consent?.takeIf { !it.all }?.apps?.filter { it.pkg !in keepPkgs }.orEmpty()
        GlassAlertDialog(
            onDismissRequest = { confirmLocks = null },
            containerColor = CardHigh,
            title = { Text("Share usage and allow app locks?") },
            text = {
                Text(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    text = "$who will be able to:\n\n" +
                        "• See your daily time in: ${keep.joinToString(", ") { it.second }}. Counting starts when you confirm (apps you already share keep their start).\n\n" +
                        "• See and set the Night Lock rule of these apps: Always open, Quick Peek allowed or Locked at night. " +
                        "Your phone applies their changes without asking you each time; you see who changed what in Activity.\n\n" +
                        (if (dropped.isNotEmpty()) "Stops being shared: ${dropped.joinToString(", ") { it.label }}.\n\n" else "") +
                        "You can still change your own rules. Nothing else can be changed: not Guard, emergency access, your schedule or other rules. " +
                        "You can turn this off here at any time, and it ends if you unlink.",
                )
            },
            confirmButton = {
                GlassTextButton(onClick = {
                    AppShare.allowLocksSelected(c, who, keep)
                    confirmLocks = null
                }) { Text("Allow for ${keep.size} app${if (keep.size == 1) "" else "s"}") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmLocks = null }) { Text("Cancel") } },
        )
    }
    if (confirmStopLocks) {
        GlassAlertDialog(
            onDismissRequest = { confirmStopLocks = false },
            containerColor = CardHigh,
            title = { Text("Stop app locks?") },
            text = {
                Text(
                    "$name can no longer change your Night Lock rules, and changes of theirs not applied yet are refused. " +
                        "You keep sharing app time as now. Rules already set stay; you can change them in Protect.",
                )
            },
            confirmButton = { GlassTextButton(style = TideButtonStyle.DANGER, onClick = { AppShare.stopLocks(c); confirmStopLocks = false }) { Text("Stop app locks") } },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmStopLocks = false }) { Text("Cancel") } },
        )
    }
}

/** What the partner could see and do with app locks, and what stays the person's own (the app-locks page). */
@Composable
private fun LocksCard(name: String, all: Boolean, on: Boolean) {
    HubCard {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (on) "$name can" else "$name would be able to", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = TextMain)
            Text(
                (if (all) "See your daily time in each app on this phone, apps you install later too, and the list of your apps. "
                else "See your daily time in the apps you pick. ") +
                    "Counting starts when you confirm.",
                style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
            )
            Text(
                "See and set the Night Lock rule of " + (if (all) "any of your apps" else "those apps") +
                    ": Always open, Quick Peek allowed or Locked at night. Your phone applies their changes without asking you each time, and Activity shows who changed what.",
                style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
            )
            Text("You stay in charge", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = TextMain)
            Text(
                "You can still change any rule in Protect; a change of yours wins over one of theirs made before it. " +
                    "Removing an app, choosing Off or unlinking ends their access at once. Rules already set stay, and you can change them.",
                style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
            )
        }
    }
}

/** One choice of [ShareMode]: a radio row (the whole row is the target). */
@Composable
private fun ModeRow(m: ShareMode, sub: String, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .selectable(selected = selected, interactionSource = source, indication = GlassFocusIndication, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(m.title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = TextMain)
            Text(sub, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        FrostRadio(selected)
    }
}

/** The partner's app time: only what they chose to share with me (some apps, or all), with the last sync. */
@Composable
fun PartnerAppTimePage(bottom: Dp) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(30_000)
    val state = linkState(c)
    val w = if (state == LinkState.LINKED) Sync.partner(c) else null
    val name = Sync.partnerName(c)
    val share = w?.appTime?.takeIf { it.apps.isNotEmpty() || it.allSince > 0 }
    // 0.4.1: whole days, midnight to midnight (as Digital Wellbeing); older phones send 5 am days.
    val whole = share?.whole == true
    val dayStartOf: (LocalDate) -> Long = if (whole) AppUsage::usageDayStart else AppUsage::dayStart
    val today = if (whole) Clock.today() else Rules.activityDay()
    var dayEpoch by rememberSaveable { mutableStateOf<Long?>(null) }
    val day = dayEpoch?.let { LocalDate.ofEpochDay(it) } ?: today
    var picking by rememberSaveable { mutableStateOf(false) }
    PageColumn(bottom) {
        when {
            state != LinkState.LINKED -> CenterMessage(Glyph.PEOPLE, if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet", null)
            share == null -> CenterMessage(Glyph.LOCK, "No app time shared", "$name chooses which apps to share.")
            else -> {
                DayChip(day, today) { picking = true }
                val all = share.allSince > 0
                // When her phone worked these totals out: shown at the top, so the numbers' age is clear.
                val asOf = share.asOf
                val usageStale = AppTimeView.usageStale(asOf, Clock.ms())
                Text(
                    when {
                        asOf <= 0 -> "Not updated yet"
                        usageStale -> "Updated ${updatedAt(asOf)} · not current"
                        else -> "Updated ${updatedAt(asOf)}"
                    },
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (usageStale) TideAttention else TextSecondary,
                    textAlign = TextAlign.Center,
                )
                SectionTitle(if (all) "All app time" else "Shared app time")
                val lines = AppTimeView.lines(share, day, dayStartOf)
                when (AppTimeView.dayState(share, day, dayStartOf)) {
                    AppTimeView.DayState.BEFORE -> CenterMessage(Glyph.CALENDAR, "Nothing shared for this date", "Sharing started after this day.")
                    AppTimeView.DayState.NO_DATA -> CenterMessage(Glyph.CALENDAR, "No data for this date", "$name's phone hasn't sent app time for this day.")
                    AppTimeView.DayState.NONE_USED -> CenterMessage(Glyph.CHART, "No app time this day", null)
                    AppTimeView.DayState.LINES -> HubCard {
                        val total = lines.sumOf { (it.secs ?: 0).toLong() }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                            Text("Total", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
                            Text(fmtSecs(total), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = TextMain)
                        }
                        lines.forEach { l ->
                            HubDivider()
                            val since = share.apps.firstOrNull { it.pkg == l.pkg }?.since ?: 0L
                            AppLineRow(
                                l.pkg, l.label,
                                l.secs?.let { fmtSecs(it.toLong()) } ?: "No data",
                                sub = if (l.partial) "Since ${Night.fmtTime(since)}" else null,
                            )
                        }
                    }
                }
                if (all && share.more > 0) {
                    Note("${share.more} more app${if (share.more == 1) "" else "s"} with the least time aren't listed: too many to send in one update.")
                }
                Note(
                    if (whole) "Days run midnight to midnight, as in Digital Wellbeing. $name's phone sends new totals every ${AppTimeView.FRESH_MS / 60_000} minutes while it's online."
                    else "$name's phone is on an older version: days start at ${Night.fmtMin(Limits.RESET_MIN)} and count from when sharing began."
                )
            }
        }
    }
    if (picking) DatePickerSheet(day, today, onDone = { d -> dayEpoch = if (d == today) null else d.toEpochDay() }, onClose = { picking = false })
}
