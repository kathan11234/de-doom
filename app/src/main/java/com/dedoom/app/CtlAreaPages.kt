package com.dedoom.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

// ============================== one area of the partner's phone ==============================

/** A change that waits only for its reason. */
@Serializable
internal data class CtlAsk(val op: String, val d: CtlData)

/** Keeps a picked item (an app, a limit, a change) across a turn of the phone. */
internal fun <T : Any> jsonSaver(s: KSerializer<T>): Saver<T?, String> = Saver(
    save = { v -> v?.let { JsonCfg.encodeToString(s, it) } },
    restore = { runCatching { JsonCfg.decodeFromString(s, it) }.getOrNull() },
)

/** One area's page: who allows what, the reason for changes, and sending. */
internal class CtlCtx(
    val c: Context, val name: String, val level: Level, val w: Wire, val view: CtlView,
    /** My changes on this link, for what still waits ([waiting]). */
    private val sent: List<SentCtl>,
    private val reasonOf: () -> String,
    /** Asks for the reason of a change picked without one; the change is kept meanwhile. */
    private val askReason: (CtlAsk, () -> Unit) -> Unit,
) {
    val reason get() = CtlCore.cleanReason(reasonOf())

    /** Exactly this change was sent and isn't answered yet: its button reads Sent. */
    fun waiting(op: String, d: CtlData) = CtlCore.sameOpen(sent, op, d, Clock.ms()) != null

    /** Sends one change, then [done] (closes its sheet). Without a reason it asks for one first; nothing picked is lost. */
    fun send(op: String, d: CtlData, done: () -> Unit = {}) {
        if (CtlCore.sameOpen(Controls.sentHere(c), op, d, Clock.ms()) != null) {
            ctlToast(c, "Already sent. ${mid(name).replaceFirstChar { it.uppercase() }}'s phone hasn't answered yet.")
            done()
            return
        }
        if (reason.isEmpty()) {
            askReason(CtlAsk(op, d), done)
            return
        }
        if (Controls.send(c, op, d, reason) == null) {
            ctlToast(c, "$name doesn't allow this now.")
            return
        }
        ctlToast(c, if (level == Level.DIRECT) "Sent. It applies when ${mid(name)}'s phone gets it." else "Sent. $name approves it first.")
        done()
    }
}

/** A page's Send button: off, and "Sent", while the same change is unanswered. */
@Composable
internal fun CtlSend(x: CtlCtx, text: String, op: String, d: CtlData, enabled: Boolean, modifier: Modifier = Modifier.fillMaxWidth()) {
    val waiting = enabled && x.waiting(op, d)
    TideButton(if (waiting) "Sent" else text, modifier, enabled = enabled && !waiting) { x.send(op, d) }
}

/** The reason in a sheet, and that it is required (as on the area pages). */
@Composable
internal fun RequiredReason(value: String, name: String, onChange: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ReasonField(value, "Reason · $name sees it", onChange)
        SheetNote(if (value.isBlank()) "Required. Sent with the change." else "Sent with the change.", if (value.isBlank()) Pal.attention else Pal.dim)
    }
}

/** Asks for the missing reason of [a], over the sheet or page it was picked on. */
@Composable
private fun ReasonAskSheet(a: CtlAsk, name: String, reason: String, onReason: (String) -> Unit, onClose: () -> Unit, onSend: () -> Unit) {
    HubSheet(onClose) { close ->
        SheetTitle("Reason for this change", CtlCore.what(a.op, a.d, Rules.activityDay(), Night::fromMillis))
        RequiredReason(reason, name, onReason)
        TideButton("Send", Modifier.fillMaxWidth(), enabled = CtlCore.cleanReason(reason).isNotEmpty()) { onSend() }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

@Composable
private fun ReasonCard(value: String, name: String, onChange: (String) -> Unit) {
    HubCard {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Reason for your changes", Modifier.padding(start = 6.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Pal.text)
            ReasonField(value, "Reason · $name sees it", onChange)
            Text(
                if (value.isBlank()) "Required. Sent with each change on this page." else "Sent with each change on this page.",
                Modifier.padding(start = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = if (value.isBlank()) Pal.attention else Pal.dim,
            )
        }
    }
}

@Composable
internal fun AreaPage(
    area: Area,
    bottom: Dp,
    top: @Composable ColumnScope.(CtlCtx) -> Unit = {},
    content: @Composable ColumnScope.(CtlCtx) -> Unit,
) {
    val c = LocalContext.current
    Sync.version.intValue
    Controls.version.intValue
    rememberTicker(30_000)
    val state = linkState(c)
    val w = if (state == LinkState.LINKED) Sync.partner(c) else null
    val name = Sync.partnerName(c)
    var reason by rememberSaveable(area) { mutableStateOf("") }
    var ask by rememberSaveable(area, stateSaver = jsonSaver(CtlAsk.serializer())) { mutableStateOf(null) }
    // What closes the sheet the change came from. Gone after a turn of the phone: that sheet then stays open.
    val after = remember { arrayOf({}) }
    PageColumn(bottom) {
        val offer = w?.ctl
        val level = offer?.let { CtlCore.level(CtlCore.perms(it.perms), area) } ?: Level.OFF
        when {
            state != LinkState.LINKED || w == null -> CenterMessage(Glyph.PEOPLE, if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet", null)
            offer == null -> CenterMessage(Glyph.SYNC, "$name needs the latest de-doom", "Their phone hasn't sent partner controls yet.")
            level == Level.OFF -> CenterMessage(
                areaGlyph(area), "Not allowed",
                "$name turned off changes to ${area.title}. They can turn it on again on their phone, under Partner › Partner link › Permissions.",
            )
            else -> {
                val sentHere = Controls.sentHere(c)
                val x = CtlCtx(c, name, level, w, offer.view, sentHere, { reason }) { a, done -> after[0] = done; ask = a }
                Text(
                    "On ${mid(name)}'s phone · " + if (level == Level.DIRECT) "changes apply directly" else "$name approves each change",
                    Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Pal.dim,
                )
                top(x)
                ReasonCard(reason, name) { reason = it }
                content(x)
                ask?.let { a ->
                    ReasonAskSheet(a, name, reason, { reason = it }, onClose = { ask = null; after[0] = {} }) {
                        val done = after[0]
                        ask = null
                        after[0] = {}
                        x.send(a.op, a.d, done)
                    }
                }
                val mine = sentHere.filter { it.edit.area == area.key }.take(5)
                if (mine.isNotEmpty()) {
                    SectionTitle("Your changes")
                    HubCard {
                        mine.forEachIndexed { i, s ->
                            if (i > 0) HubDivider()
                            SentLine(s, name)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Waiting(name: String, what: String) = TideNote("Waiting for ${mid(name)}'s phone to send $what. It comes with their next sync.")

// ---------------- Night Lock ----------------

private enum class NightConfirm { ON, OFF }

@Composable
fun CtlNightPage(bottom: Dp, open: (Page) -> Unit) = AreaPage(
    Area.NIGHT, bottom,
    top = { x ->
        PartnerTonightCard(x)
        HubCard { HubRow(Glyph.HISTORY, "Night Lock history", sub = "Starts, ends, Quick Peeks and emergency unlocks", onClickLabel = "Open Night Lock history") { open(Page.PARTNER_NIGHTS) } }
    },
) { x ->
    val c = x.c
    val nv = x.view.night
    if (nv == null) {
        Waiting(x.name, "their Night Lock")
        return@AreaPage
    }
    val n = x.w.nightNow
    var confirm by rememberSaveable { mutableStateOf<NightConfirm?>(null) }
    if (n != null) {
        SectionTitle("Tonight")
        HubCard {
            CtlRow(Glyph.CLOCK, "Change tonight's start", "Tonight only. The weekly plan stays.", onClickLabel = "Change tonight's start") {
                val start = Night.fromMillis(n.start).let { it.hour * 60 + it.minute }
                showTimePicker(c, start) { m ->
                    val morning = NightShareCore.parse(n.morning)
                    when {
                        !CutoffWindow.allowed(m) -> ctlToast(c, CutoffWindow.TEXT)
                        morning == null -> {}
                        n.ends > 0 && NightShare.startAt(morning, m) >= n.ends ->
                            ctlToast(c, "Their Night Lock ends at ${Night.fmtTime(n.ends)} that morning. Pick a start before it.")
                        else -> x.send(CtlCore.Op.NIGHT_TONIGHT, CtlData(morning = n.morning, start = NightShare.startAt(morning, m)))
                    }
                }
            }
            val off = n.off > 0 && Clock.ms() >= n.off
            if (!n.on || off) {
                HubDivider()
                val can = CutoffWindow.allowed(CutoffWindow.minOf(Night.now()))
                CtlRow(Glyph.LOCK, "Turn on now", if (can) "Locks until the morning check" else "Only from 9:00 pm to 9:00 am", dim = !can, onClickLabel = "Turn ${mid(x.name)}'s Night Lock on now") {
                    if (can) confirm = NightConfirm.ON else ctlToast(c, CutoffWindow.TEXT)
                }
            }
            if (!off) {
                HubDivider()
                CtlRow(Glyph.UNLOCK, "Turn off tonight", "Back tomorrow night as usual", onClickLabel = "Turn ${mid(x.name)}'s Night Lock off tonight") { confirm = NightConfirm.OFF }
            }
        }
    }

    // Build 75: a Mon–Fri and a Sat–Sun start. New times from 9:00 pm to 9:00 am; saved ones stay as they are.
    SectionTitle("Weekly plan")
    if (nv.days.isEmpty()) HubCard {
        TideNote("${x.name} needs the latest de-doom for a Mon – Fri and a Sat – Sun start. Until then: ${nv.ramp.mapIndexed { i, m -> "week ${i + 1}${if (i == nv.ramp.size - 1) "+" else ""} ${Night.fmtMin(m)}" }.joinToString(", ")}.")
    } else {
        var draft by rememberSaveable(nv.days) { mutableStateOf(nv.days) }
        TideGroup(null) {
            draft.forEachIndexed { i, m ->
                if (i > 0) TideDivider()
                TimeRow(NightDays.name(i), m) { new ->
                    val next = draft.toMutableList().also { it[i] = new }
                    when {
                        !CutoffWindow.planOk(nv.days, next) -> ctlToast(c, CutoffWindow.TEXT)
                        NightEnd.planClash(nv.end, nv.days, next) != null ->
                            ctlToast(c, "Their Night Lock ends by ${Night.fmtMin(nv.end)}. Pick a start before it.")
                        else -> draft = next
                    }
                }
            }
            Text(
                (if (nv.movingTo >= 0) "The start still moves week by week to ${Night.fmtMin(nv.movingTo)}. Setting a time here stops that. " else "") +
                    "A one-night change keeps the weekly plan in place. " + CutoffWindow.TEXT,
                Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = Pal.dim,
            )
            CtlSend(
                x, "Send weekly plan", CtlCore.Op.NIGHT_PLAN, CtlData(days = draft), enabled = draft != nv.days,
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            )
        }
    }

    // Build 63: "Lock ends at", every morning. Their phone checks it again and keeps a night that has begun as it is.
    SectionTitle("Lock ends at")
    HubCard {
        CtlRow(
            Glyph.SUN, "Automatic end",
            when {
                !nv.endEdit -> "${x.name} needs the latest de-doom before you can change this"
                nv.end >= 0 -> "Every morning"
                else -> "On alarm days, until you set a time"
            },
            pill = if (nv.end >= 0) Night.fmtMin(nv.end) else Night.fmtMin(12 * 60),
            dim = !nv.endEdit,
            onClickLabel = "Change when ${mid(x.name)}'s Night Lock ends",
        ) {
            if (!nv.endEdit) {
                ctlToast(c, "${x.name} needs the latest de-doom before you can change this.")
                return@CtlRow
            }
            showTimePicker(c, if (nv.end >= 0) nv.end else 7 * 60) { m ->
                val tonightStart = n?.takeIf { it.changed && it.start > 0 }?.let { CutoffWindow.minOf(Night.fromMillis(it.start)) } ?: -1
                // While the older plan goes on, all of its starts count.
                val days = nv.days.isNotEmpty() && nv.movingTo < 0
                when (val no = NightEnd.check(m, if (days) nv.days else nv.ramp, tonightStart)) {
                    null -> if (m != nv.end) x.send(CtlCore.Op.NIGHT_END, CtlData(min = m))
                    NightEnd.No.Range -> ctlToast(c, NightEnd.TEXT)
                    is NightEnd.No.Start -> ctlToast(
                        c,
                        (if (no.place > 0) "${if (days) NightDays.name(no.place - 1) else "Week ${no.place} of their plan"} starts at ${Night.fmtMin(no.startMin)}."
                        else "Tonight's lock starts at ${Night.fmtMin(no.startMin)}.") + " The lock has to end after it starts.",
                    )
                }
            }
        }
        HubDivider()
        // An end time counts every morning, so days without an alarm have it too.
        CtlRow(Glyph.SUN, "No alarm days", pill = Night.fmtMin(if (nv.end >= 0) nv.end else nv.noAlarmUnlock))
        if (nv.endEdit && nv.end >= 0) {
            HubDivider()
            CtlRow(
                Glyph.CLOCK, "Remove end time", "Back to 12:00 pm on alarm days and ${Night.fmtMin(nv.noAlarmUnlock)} on other days",
                onClickLabel = "Remove ${mid(x.name)}'s Night Lock end time",
            ) { x.send(CtlCore.Op.NIGHT_END, CtlData(min = NightEnd.NOT_SET)) }
        }
        TideNote("The wake check can unlock earlier.")
    }

    // Which apps are locked at night.
    SectionTitle("Locked apps")
    var modeFor by rememberSaveable(stateSaver = jsonSaver(AppMode.serializer())) { mutableStateOf(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    if (nv.appsOff) HubCard { TideNote("Not allowed. ${x.name} turned off app locks for you.") }
    else HubCard {
        if (nv.locked.isEmpty()) TideNote("No apps of their own are locked at night yet. Their always-locked apps stay as they are.")
        nv.locked.forEachIndexed { i, a ->
            if (i > 0) HubDivider()
            AppRuleRow(a, lockTitle(a.mode)) { modeFor = a }
        }
        HubDivider()
        CtlRow(Glyph.PLUS, "Add an app", onClickLabel = "Add an app to lock at night") { picking = true }
    }
    if (picking) AppPickSheet(x.view.apps, multi = false, title = "Lock an app at night", onClose = { picking = false }) { list ->
        picking = false
        // With its real rule: the sheet offers Locked at night, and Send works at once.
        modeFor = list.firstOrNull()
    }
    modeFor?.let { a ->
        ModeSheet(a, x.name, onClose = { modeFor = null }) { mode ->
            x.send(CtlCore.Op.NIGHT_APPS, CtlData(apps = listOf(a.copy(mode = mode)))) { modeFor = null }
        }
    }
    confirm?.let { k ->
        GlassAlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (k == NightConfirm.ON) "Turn on ${mid(x.name)}'s Night Lock now?" else "Turn off ${mid(x.name)}'s Night Lock tonight?") },
            text = {
                Text(
                    (if (k == NightConfirm.ON) "Their apps lock as they do at night until the morning check. "
                    else "Their apps stay open for the rest of tonight. It comes back tomorrow night. ") +
                        if (x.reason.isEmpty()) "You give a reason next." else "Your reason goes with it.",
                )
            },
            confirmButton = {
                GlassTextButton(onClick = {
                    val m = n?.morning.orEmpty()
                    x.send(if (k == NightConfirm.ON) CtlCore.Op.NIGHT_ON else CtlCore.Op.NIGHT_OFF, CtlData(morning = m)) { confirm = null }
                }) { Text(if (k == NightConfirm.ON) "Turn on" else "Turn off") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

/** The effective cutoff tonight on the partner's phone, as it last synced, and who changed it. */
@Composable
private fun PartnerTonightCard(x: CtlCtx) {
    val n = x.w.nightNow
    HubCard {
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp, top = 12.dp, bottom = 12.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FrostIcon(Glyph.MOON, size = 24.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                if (n == null) {
                    Text("Tonight's start not sent yet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
                    return@Column
                }
                val off = n.off > 0 && Clock.ms() >= n.off
                Text("Night Lock", style = MaterialTheme.typography.labelLarge, color = Pal.dim)
                Text(
                    when {
                        off -> "Off for tonight"
                        n.on -> "On since ${Night.fmtTime(n.start)}"
                        else -> "Tonight at ${Night.fmtTime(n.start)}"
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp), fontWeight = FontWeight.SemiBold, color = Pal.text,
                )
                val sub = buildList {
                    if (n.changed) add(if (n.by == NightShareCore.By.SELF) "Changed by ${mid(x.name)}" else "Changed by you")
                    add("As of ${atText(Sync.lastSync(x.c))}")
                }.joinToString(" · ")
                Text(sub, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                if (n.changed && n.by != NightShareCore.By.SELF && n.reason.isNotBlank()) {
                    Text("Your reason: ${n.reason}", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                }
            }
        }
    }
}

internal fun lockTitle(mode: String) = when (mode) {
    LockMode.SOFT.name -> "Quick Peek allowed"
    LockMode.HARD.name -> "Locked at night"
    else -> "Always open"
}

@Composable
internal fun AppRuleRow(a: AppMode, value: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .touchGlassPress(source)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = "Change ${a.label}", onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppIcon(a.pkg, 36.dp, label = a.label)
        Column(Modifier.weight(1f)) {
            Text(a.label.ifBlank { a.pkg }, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
        TideChevron()
    }
}

/** Always open, Quick Peek allowed or Locked at night, for one app. */
@Composable
private fun ModeSheet(a: AppMode, name: String, onClose: () -> Unit, onSend: (String) -> Unit) {
    var mode by rememberSaveable(a.pkg) { mutableStateOf(CtlCore.startMode(a.mode)) }
    HubSheet(onClose) { close ->
        SheetTitle(a.label.ifBlank { a.pkg }, "At night on ${mid(name)}'s phone")
        Column(Modifier.fillMaxWidth().liquidGlass(Corners.group).selectableGroup()) {
            listOf(LockMode.HARD, LockMode.SOFT, LockMode.OFF).forEachIndexed { i, m ->
                if (i > 0) HubDivider()
                RadioLine(lockTitle(m.name), null, mode == m.name) { mode = m.name }
            }
        }
        TideButton("Send", Modifier.fillMaxWidth(), enabled = mode != a.mode.ifEmpty { LockMode.OFF.name }) { onSend(mode) }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

@Composable
internal fun RadioLine(title: String, sub: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = Pal.text)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
        FrostRadio(selected)
    }
}

/** Picks one app (or several) from [apps], with a search. */
@Composable
internal fun AppPickSheet(apps: List<AppMode>, multi: Boolean, title: String, initial: List<String> = emptyList(), onClose: () -> Unit, onDone: (List<AppMode>) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf(initial) }
    HubSheet(onClose) { close ->
        SheetTitle(title)
        FrostSearchField(query, { query = it }, "Search apps")
        val q = query.trim()
        val list = apps.filter { q.isEmpty() || it.label.contains(q, true) }.take(80)
        Column(Modifier.fillMaxWidth().liquidGlass(Corners.group)) {
            if (apps.isEmpty()) TideNote("No apps to pick from yet.")
            list.forEachIndexed { i, a ->
                key(a.pkg) {
                    if (i > 0) HubDivider()
                    val on = a.pkg in chosen
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .toggleable(on, role = if (multi) Role.Checkbox else Role.RadioButton) {
                                if (multi) chosen = if (on) chosen - a.pkg else chosen + a.pkg
                                else { onDone(listOf(a)); close() }
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        AppIcon(a.pkg, 32.dp, label = a.label)
                        Text(a.label.ifBlank { a.pkg }, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = Pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (multi) FrostCheck(on)
                    }
                }
            }
        }
        if (multi) TideButton(if (chosen.isEmpty()) "Pick apps" else "Done · ${chosen.size}", Modifier.fillMaxWidth(), enabled = chosen.isNotEmpty()) {
            onDone(apps.filter { it.pkg in chosen })
            close()
        }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

// ---------------- Bedtime & wake ----------------

@Composable
internal fun rememberGroupsDraft(from: List<DayGroup>): Pair<List<DayGroup>, (List<DayGroup>) -> Unit> {
    val start = remember(from) { JsonCfg.encodeToString(ctlGroupsSer, from) }
    var json by rememberSaveable(start) { mutableStateOf(start) }
    val draft = remember(json) { runCatching { JsonCfg.decodeFromString(ctlGroupsSer, json) }.getOrDefault(emptyList()) }
    return draft to { next -> json = JsonCfg.encodeToString(ctlGroupsSer, next) }
}

@Composable
fun CtlBedtimePage(bottom: Dp) = AreaPage(Area.BEDTIME, bottom) { x ->
    val bed = x.view.bed
    if (bed == null) {
        Waiting(x.name, "their bedtime")
        return@AreaPage
    }
    TideNote("Day by day: bedtime and wake time. Separate from Night Lock and Alarms: no alarm is created or changed, and the wake check stays as it is.")
    val (draft, set) = rememberGroupsDraft(bed)
    GroupsEditor(RoutineId.SLEEP, draft, set)
    val clean = draft
    GroupsProblem(draft)
    CtlSend(x, "Send bedtime & wake", CtlCore.Op.BED_GROUPS, CtlData(groups = clean), enabled = clean != bed && DayTimes.validGroups(clean))
}

// ---------------- Alarms ----------------

@Composable
fun CtlAlarmsPage(bottom: Dp) = AreaPage(Area.ALARMS, bottom) { x ->
    val av = x.view.alarms
    if (av == null) {
        Waiting(x.name, "their alarms")
        return@AreaPage
    }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val next = PartnerDash.alarm(av, Night.now())
    val wake = av.wakeMin >= 0
    AlarmStatusCard(av.list, av.on, av.exact, av.notify, av.fullScreen, whose = "their", soonest = next.at?.let { next.alarm!!.label.ifBlank { "Alarm" } to it })
    HubCard {
        if (wake) {
            WakeAlarmLine(UserAlarmCore.Wake(av.wakeMin, av.wakeDays.toSet()))
            if (av.list.isNotEmpty()) HubDivider()
        } else if (av.list.isEmpty()) TideNote("No de-doom alarms yet.")
        av.list.forEachIndexed { i, a ->
            if (i > 0) HubDivider()
            AlarmLine(a, by = if (a.by == ByWho.PARTNER) "Set by you" else null, onToggle = { on ->
                x.send(CtlCore.Op.ALARM_ON, CtlData(id = a.id, on = on, label = a.label.ifBlank { SchedCore.fmt(a.min) }))
            }) { editing = a.id }
        }
        if (av.list.size < UserAlarmCore.MAX) {
            HubDivider()
            CtlRow(Glyph.PLUS, "Add alarm", onClickLabel = "Add an alarm") { editing = "" }
        }
    }
    TideNote("These are de-doom alarms only. The wake alarm" + (if (wake) ", with 60 steps after," else "") + " can only be changed by ${mid(x.name)}, and changing Bedtime never creates an alarm.")
    editing?.let { id ->
        val a = av.list.firstOrNull { it.id == id }
        AlarmSheet(
            a,
            onClose = { editing = null },
            onSave = { na -> x.send(CtlCore.Op.ALARM_PUT, CtlData(alarm = na)) { editing = null } },
            onDelete = a?.let { { x.send(CtlCore.Op.ALARM_DEL, CtlData(id = it.id, label = it.label.ifBlank { SchedCore.fmt(it.min) })) { editing = null } } },
        )
    }
}

/** The next ring of [list], and what keeps alarms from ringing on that phone. */
@Composable
internal fun AlarmStatusCard(
    list: List<UserAlarm>, on: Boolean, exact: Boolean, notify: Boolean, fullScreen: Boolean, whose: String,
    /** The soonest ring with its name, when the caller knows more than [list] (this phone: the wake alarm too). */
    soonest: Pair<String, java.time.LocalDateTime>? = UserAlarmCore.nextOfAll(list, Night.now())?.let { (a, t) -> a.label.ifBlank { "Alarm" } to t },
    fix: (@Composable () -> Unit)? = null,
) {
    val now = Night.now()
    val next = soonest
    val block = UserAlarms.blocker(on, exact, notify, fullScreen, whose)
    HubCard {
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp, top = 12.dp, bottom = 12.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FrostIcon(Glyph.ALARM, size = 24.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Next ring", style = MaterialTheme.typography.labelLarge, color = Pal.dim)
                Text(
                    if (!on) "Alarms are off" else next?.let { (_, t) -> "${CtlCore.dayText(t.toLocalDate(), Clock.today())}, ${SchedCore.fmt(t.hour * 60 + t.minute)}" } ?: "None set to ring",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp), fontWeight = FontWeight.SemiBold, color = Pal.text,
                )
                // Build 67: how long until it rings, while Alarms are on.
                if (next != null && on) Text("${next.first} · rings in ${UserAlarmCore.ringsIn(now, next.second)}", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                if (block != null) Text(block, style = MaterialTheme.typography.bodyMedium, color = Pal.attention)
            }
        }
        if (block != null && fix != null) Box(Modifier.padding(start = 22.dp, end = 18.dp, bottom = 12.dp)) { fix() }
    }
}

@Composable
internal fun AlarmLine(a: UserAlarm, by: String?, onToggle: (Boolean) -> Unit, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .touchGlassPress(source)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = "Edit alarm", onClick = onClick)
            .padding(start = 22.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(SchedCore.fmt(a.min), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = if (a.on) Pal.text else Pal.dim)
            val when0 = if (a.days.isNotEmpty()) SchedCore.daysText(a.days) else (CtlCore.parseDay(a.date)?.let { "Once · " + CtlCore.dayText(it, Clock.today()) } ?: "Once")
            Text(listOfNotNull(when0, a.label.ifBlank { null }, by).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
        val press = remember { MutableInteractionSource() }
        Box(
            Modifier
                .heightIn(min = 48.dp)
                .toggleable(a.on, interactionSource = press, indication = null, role = Role.Switch) { onToggle(it) }
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) { FrostSwitch(a.on, press = press) }
    }
}

/** The morning wake alarm in the list (build 67): "60 steps after" instead of an on/off switch. No [onClick]: only to see. */
@Composable
internal fun WakeAlarmLine(w: UserAlarmCore.Wake, onClick: (() -> Unit)? = null) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .then(
                if (onClick == null) Modifier.semantics(mergeDescendants = true) {}
                else Modifier.touchGlassPress(source)
                    .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = "Edit wake alarm", onClick = onClick),
            )
            .padding(start = 22.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val off = w.days.isEmpty()
        Column(Modifier.weight(1f)) {
            Text(SchedCore.fmt(w.min), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = if (off) Pal.dim else Pal.text)
            Text(SchedCore.daysText(w.days) + " · 👣 60 steps after", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
        Text("Wake", style = MaterialTheme.typography.labelLarge, color = if (off) Pal.dim else Pal.green)
    }
}

/** Edit the wake alarm: its time and alarm days (no days: no alarm and no wake check). No delete, no label. */
@Composable
internal fun WakeAlarmSheet(initial: UserAlarmCore.Wake, onClose: () -> Unit, onSave: (UserAlarmCore.Wake) -> Unit) {
    val c = LocalContext.current
    var min by rememberSaveable { mutableIntStateOf(initial.min) }
    var days by rememberSaveable { mutableStateOf(initial.days.sorted()) }
    HubSheet(onClose) { close ->
        SheetTitle("Wake alarm")
        val source = remember { MutableInteractionSource() }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                SchedCore.fmt(min),
                Modifier
                    .pressBounce(source)
                    .frostFace(Corners.group, FrostTone.ICE)
                    .clickable(interactionSource = source, indication = GlassFocusIndication, role = Role.Button, onClickLabel = "Change time") { showTimePicker(c, min) { min = it } }
                    .padding(horizontal = 28.dp, vertical = 12.dp),
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Pal.text,
            )
        }
        Text("Alarm days", style = MaterialTheme.typography.labelLarge, color = Pal.dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SchedCore.ALL_DAYS.forEach { d ->
                TideSelect(SchedCore.dayShort(d), d in days, { days = if (d in days) days - d else (days + d).sorted() })
            }
        }
        SheetNote(
            if (days.isEmpty()) "No alarm days: no wake alarm and no wake check."
            else "Rings ${SchedCore.everyText(days)} at ${SchedCore.fmt(min)}. After Stop, walk ${Night.STEPS_NEEDED} steps within 3 minutes. Study and college are due on these days too, and they decide when Night Lock ends if it has no end time.",
        )
        TideButton("Save", Modifier.fillMaxWidth()) { onSave(UserAlarmCore.Wake(min, days.toSet())) }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

/** Add or edit one de-doom alarm: time, repeat days (none: once), label. */
@Composable
internal fun AlarmSheet(
    initial: UserAlarm?, onClose: () -> Unit, onSave: (UserAlarm) -> Unit, onDelete: (() -> Unit)?,
    /** This phone only (build 67): save this alarm and move "60 steps after" to it from [wakeNow]. */
    onMakeWake: ((UserAlarm) -> Unit)? = null,
    wakeNow: String? = null,
) {
    val c = LocalContext.current
    var min by rememberSaveable { mutableIntStateOf(initial?.min ?: 7 * 60) }
    var days by rememberSaveable { mutableStateOf(initial?.days ?: emptyList()) }
    var label by rememberSaveable { mutableStateOf(initial?.label.orEmpty()) }
    HubSheet(onClose) { close ->
        SheetTitle(if (initial == null) "New alarm" else "Edit alarm")
        val source = remember { MutableInteractionSource() }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                SchedCore.fmt(min),
                Modifier
                    .pressBounce(source)
                    .frostFace(Corners.group, FrostTone.ICE)
                    .clickable(interactionSource = source, indication = GlassFocusIndication, role = Role.Button, onClickLabel = "Change time") { showTimePicker(c, min) { min = it } }
                    .padding(horizontal = 28.dp, vertical = 12.dp),
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Pal.text,
            )
        }
        Text("Repeat", style = MaterialTheme.typography.labelLarge, color = Pal.dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SchedCore.ALL_DAYS.forEach { d ->
                TideSelect(SchedCore.dayShort(d), d in days, { days = if (d in days) days - d else (days + d).sorted() })
            }
        }
        val once = UserAlarmCore.onceDate(min, Night.now())
        SheetNote(if (days.isEmpty()) "Rings once: ${CtlCore.dayText(once, Clock.today())} at ${SchedCore.fmt(min)}." else "Rings ${SchedCore.everyText(days)} at ${SchedCore.fmt(min)}.")
        OutlinedTextField(
            label, { label = it.take(UserAlarmCore.MAX_LABEL) },
            label = { Text("Label · optional") },
            singleLine = true,
            shape = Corners.field,
            modifier = Modifier.fillMaxWidth(),
        )
        val id = rememberSaveable { initial?.id ?: Db.newId(10) }
        val draft = UserAlarm(
            id, min, days.sorted(), if (days.isEmpty()) once.toString() else "", label.trim(),
            on = true, by = initial?.by.orEmpty(), setAt = initial?.setAt ?: 0,
        )
        TideButton("Save", Modifier.fillMaxWidth()) { onSave(draft) }
        if (onMakeWake != null) {
            TideButton("Save as wake alarm · 👣 60 steps after", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { onMakeWake(draft) }
            SheetNote(
                "The wake check moves here" + (wakeNow?.let { " from $it" } ?: "") + ". The old time stays in the list, turned off." +
                    if (days.isEmpty()) " Alarm days stay as they are." else " These become your alarm days, for study and college too.",
            )
        }
        if (onDelete != null) TideButton("Delete alarm", Modifier.fillMaxWidth(), style = TideButtonStyle.DANGER) { onDelete() }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}
