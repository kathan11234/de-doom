package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.builtins.ListSerializer
import java.time.LocalDate

/*
 * Partner controls (rules in ControlsCore.kt, this phone's side in Controls.kt).
 *
 * Partner → Partner controls: what I may manage on my partner's phone, area by area, as their phone allows it
 * (nothing until they choose), and the exceptions. Every change needs a reason, which they see with it; it shows
 * Waiting for their phone, Waiting for approval, Applied (and when it applies) or Not applied (and why).
 *
 * Partner → Permissions: what my partner may manage on mine (Off, Ask me first or Change directly per area,
 * revocable at any time), the changes waiting for my approval, and a history of who changed what, why, and
 * when it applies.
 */

private fun ctlToast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()

internal fun areaGlyph(a: Area): Glyph = when (a) {
    Area.NIGHT -> Glyph.MOON
    Area.BEDTIME -> Glyph.BED
    Area.ALARMS -> Glyph.ALARM
    Area.WORKOUT -> Glyph.BARBELL
    Area.STUDY -> Glyph.SCHOOL
    Area.LIMITS -> Glyph.GRID
    Area.EXCEPTIONS -> Glyph.CALENDAR
    Area.UNLOCK -> Glyph.LOCK
}

/** What each area covers, in the owner's words. */
private fun areaCovers(a: Area): String = when (a) {
    Area.NIGHT -> "Tonight's cutoff, turning it on now or off tonight, the weekly plan, when the lock ends and which apps are locked."
    Area.BEDTIME -> "Bedtime and wake times, day by day. Never alarms or the wake check."
    Area.ALARMS -> "Adding, editing, turning on or off your de-doom alarms."
    Area.WORKOUT -> "Days, times, exercises, sets and amounts, and moving, swapping or excusing one workout."
    Area.STUDY -> "Study and school days and times, the study goal, pausing and resuming."
    Area.LIMITS -> "Daily app limits and lock windows."
    Area.EXCEPTIONS -> "Exam nights, sick day or out today, skipping or moving one routine, extra app time."
    Area.UNLOCK -> "A temporary unlock with a duration and a reason. Your own Unlock now always stays."
}

private fun stateTone(s: CtlCore.State): FrostTone = when (s) {
    CtlCore.State.SENDING, CtlCore.State.DELIVERING -> FrostTone.NEUTRAL
    CtlCore.State.WAITING -> FrostTone.WARN
    CtlCore.State.APPLIED -> FrostTone.DONE
    CtlCore.State.DECLINED, CtlCore.State.NOT_APPLIED -> FrostTone.NEUTRAL
}

/** "9:42 pm" today, "yesterday 11:05 pm", or the day and time further back. */
internal fun atText(ms: Long): String {
    val t = Night.fromMillis(ms)
    val today = Clock.today()
    return when (t.toLocalDate()) {
        today -> Night.fmtTime(ms)
        today.minusDays(1) -> "yesterday ${Night.fmtTime(ms)}"
        else -> Night.fmtDayTime(t)
    }
}

private val ctlGroupsSer = ListSerializer(DayGroup.serializer())

/** A hub row with an optional time pill (the Night Lock row), dimmed when not allowed. */
@Composable
private fun CtlRow(
    g: Glyph,
    title: String,
    sub: String? = null,
    pill: String? = null,
    value: String? = null,
    valueColor: Color = TideAttention,
    dim: Boolean = false,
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
        FrostIcon(g, size = 24.dp, ink = if (dim) TextSecondary else FrostInk)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = if (dim) TextSecondary else TextMain)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor, maxLines = 1)
        if (pill != null) {
            Text(
                pill,
                Modifier.frostFace(CircleShape, FrostTone.ICE).padding(horizontal = 14.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
                color = TextMain,
            )
        }
        TideChevron()
    }
}

/** The partner's name inside a sentence ("your partner", never "Your partner"). */
internal fun mid(name: String) = if (name == Roles.PARTNER) Roles.PARTNER_MID else name

/** "Managing Dhvisha's phone" and the Permissions pill (image 01). */
@Composable
private fun ManagingHeader(name: String, open: (Page) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Managing ${mid(name)}'s phone", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        TideButton("Permissions", style = TideButtonStyle.SECONDARY, onClickLabel = "Open permissions") { open(Page.CTL_PERMISSIONS) }
    }
}

// ============================== Partner controls (the hub) ==============================

private enum class ExcSheet { EXAM, OUT, ONCE, EXTRA, UNLOCK }

@Composable
fun PartnerControlsPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    Controls.version.intValue
    rememberTicker(30_000)
    val state = linkState(c)
    val w = if (state == LinkState.LINKED) Sync.partner(c) else null
    val name = Sync.partnerName(c)
    var sheet by rememberSaveable { mutableStateOf<ExcSheet?>(null) }
    PageColumn(bottom) {
        if (state != LinkState.LINKED || w == null) {
            CenterMessage(
                Glyph.PEOPLE, if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet",
                "Partner controls work once your partner's phone has confirmed the link.",
            )
            return@PageColumn
        }
        ManagingHeader(name, open)
        val offer = w.ctl
        if (offer == null) {
            CenterMessage(
                Glyph.SYNC, "$name needs the latest de-doom",
                "Their phone hasn't sent partner controls yet. Once it's updated, you can change their settings from here.",
            )
            return@PageColumn
        }
        val perms = CtlCore.perms(offer.perms)
        fun lv(a: Area) = CtlCore.level(perms, a)
        if (perms.isEmpty()) {
            Note("$name turned off everything you could manage. They can turn it on again in Permissions on their phone.")
        }
        val open0 = Controls.sentHere(c).filter { it.open }
        fun sub(a: Area) = when (lv(a)) {
            Level.OFF -> "Not allowed"
            Level.ASK -> "$name approves each change"
            Level.DIRECT -> "Changes apply directly"
        }
        fun pending(a: Area) = open0.count { it.edit.area == a.key }.takeIf { it > 0 }?.let { "$it pending" }

        SectionTitle("Schedules")
        HubCard {
            val n = w.nightNow
            val pill = if (lv(Area.NIGHT) != Level.OFF && n != null) Night.fmtTime(n.start) else null
            listOf(
                Area.NIGHT to Page.CTL_NIGHT, Area.BEDTIME to Page.CTL_BEDTIME, Area.ALARMS to Page.CTL_ALARMS,
                Area.WORKOUT to Page.CTL_WORKOUT, Area.STUDY to Page.CTL_STUDY, Area.LIMITS to Page.CTL_LIMITS,
            ).forEachIndexed { i, (a, p) ->
                if (i > 0) HubDivider()
                CtlRow(
                    areaGlyph(a), a.title, sub(a),
                    pill = if (a == Area.NIGHT) pill else null,
                    value = pending(a),
                    dim = lv(a) == Level.OFF,
                    onClickLabel = "Open ${a.title}",
                ) { open(p) }
            }
        }

        SectionTitle("Exceptions")
        HubCard {
            val exc = lv(Area.EXCEPTIONS)
            val rows = listOf(
                Triple(Glyph.CALENDAR, "Exam Night", ExcSheet.EXAM),
                Triple(Glyph.THERMO, "Sick day / Out today", ExcSheet.OUT),
                Triple(Glyph.CLOCK, "Skip or move a routine", ExcSheet.ONCE),
                Triple(Glyph.HOURGLASS, "Extra app time", ExcSheet.EXTRA),
            )
            rows.forEachIndexed { i, (g, t, s) ->
                if (i > 0) HubDivider()
                CtlRow(g, t, if (exc == Level.OFF) "Not allowed" else null, value = if (i == 0) pending(Area.EXCEPTIONS) else null, dim = exc == Level.OFF, onClickLabel = "Open $t") { sheet = s }
            }
            HubDivider()
            val un = lv(Area.UNLOCK)
            val until = offer.view.unlockUntil
            CtlRow(
                Glyph.LOCK, "Emergency Unlock",
                when {
                    un == Level.OFF -> "Not allowed"
                    until > Clock.ms() -> "Unlocked until ${Night.fmtTime(until)}"
                    else -> null
                },
                value = pending(Area.UNLOCK),
                dim = un == Level.OFF,
                onClickLabel = "Open Emergency Unlock",
            ) { sheet = ExcSheet.UNLOCK }
        }

        val recent = Controls.sentHere(c).take(6)
        if (recent.isNotEmpty()) {
            SectionTitle("Your recent changes")
            HubCard {
                recent.forEachIndexed { i, s ->
                    if (i > 0) HubDivider()
                    SentLine(s, name)
                }
            }
        }
        Note("Every change needs a reason; ${mid(name)} sees it with the change. One-off changes never rewrite the weekly plan and never add penalties.")
    }
    val ww = w
    if (ww?.ctl != null) when (sheet) {
        ExcSheet.EXAM -> ExamCtlSheet(ww, name) { sheet = null }
        ExcSheet.OUT -> OutCtlSheet(ww, name) { sheet = null }
        ExcSheet.ONCE -> OnceCtlSheet(ww, name) { sheet = null }
        ExcSheet.EXTRA -> ExtraCtlSheet(ww, name) { sheet = null }
        ExcSheet.UNLOCK -> UnlockCtlSheet(ww, name) { sheet = null }
        null -> {}
    }
}

/** One change I sent: what, when, the reason, where it stands, and when it applies (or why not). */
@Composable
private fun SentLine(s: SentCtl, name: String) {
    val c = LocalContext.current
    val st = CtlCore.state(s, Sync.deliveredUpTo(c))
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(s.what, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = TextMain)
            FrostBadge(st.title, stateTone(st))
        }
        Text("You · ${atText(s.edit.at)}" + if (s.edit.reason.isNotBlank()) " · Reason: ${s.edit.reason}" else "", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        val why = s.gone.ifEmpty { s.ack?.why.orEmpty() }
        when (st) {
            CtlCore.State.APPLIED -> Text(
                "Applies: " + (s.ack?.applies?.ifEmpty { null } ?: CtlCore.applies(s.edit.op, s.edit.d, Rules.activityDay(), Night.now())),
                style = MaterialTheme.typography.bodyMedium, color = TideDone,
            )
            CtlCore.State.DECLINED -> Text("$name declined it. Nothing changed.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            CtlCore.State.NOT_APPLIED -> Text("Not applied: ${CtlCore.reason(why)}.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            else -> Text(
                "Would apply: " + CtlCore.applies(s.edit.op, s.edit.d, Rules.activityDay(), Night.now()),
                style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
            )
        }
    }
}

// ============================== one area of the partner's phone ==============================

/** One area's page: who allows what, the reason for changes, and sending. */
private class CtlCtx(val c: Context, val name: String, val level: Level, val w: Wire, val view: CtlView, private val reasonOf: () -> String) {
    val reason get() = CtlCore.cleanReason(reasonOf())

    /** Sends one change; false (and says why) when there's no reason or no access. */
    fun send(op: String, d: CtlData): Boolean {
        if (reason.isEmpty()) {
            ctlToast(c, "Add a reason first. $name sees it with the change.")
            return false
        }
        if (Controls.send(c, op, d, reason) == null) {
            ctlToast(c, "$name doesn't allow this now.")
            return false
        }
        ctlToast(c, if (level == Level.DIRECT) "Sent. It applies when ${mid(name)}'s phone gets it." else "Sent. $name approves it first.")
        return true
    }
}

@Composable
private fun ReasonCard(value: String, name: String, onChange: (String) -> Unit) {
    HubCard {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Reason for your changes", Modifier.padding(start = 6.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = TextMain)
            ReasonField(value, "Reason · $name sees it", onChange)
            Text(
                if (value.isBlank()) "Required. Sent with each change on this page." else "Sent with each change on this page.",
                Modifier.padding(start = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = if (value.isBlank()) TideAttention else TextSecondary,
            )
        }
    }
}

@Composable
private fun AreaPage(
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
    PageColumn(bottom) {
        val offer = w?.ctl
        val level = offer?.let { CtlCore.level(CtlCore.perms(it.perms), area) } ?: Level.OFF
        when {
            state != LinkState.LINKED || w == null -> CenterMessage(Glyph.PEOPLE, if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet", null)
            offer == null -> CenterMessage(Glyph.SYNC, "$name needs the latest de-doom", "Their phone hasn't sent partner controls yet.")
            level == Level.OFF -> CenterMessage(
                areaGlyph(area), "Not allowed",
                "$name turned off changes to ${area.title}. They can turn it on again in Partner → Permissions on their phone.",
            )
            else -> {
                val x = CtlCtx(c, name, level, w, offer.view) { reason }
                Text(
                    "On ${mid(name)}'s phone · " + if (level == Level.DIRECT) "changes apply directly" else "$name approves each change",
                    Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextSecondary,
                )
                top(x)
                ReasonCard(reason, name) { reason = it }
                content(x)
                val mine = Controls.sentHere(c).filter { it.edit.area == area.key }.take(5)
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
private fun Waiting(name: String, what: String) = Note("Waiting for ${mid(name)}'s phone to send $what. It comes with their next sync.")

// ---------------- Night Lock ----------------

private enum class NightConfirm { ON, OFF }

@Composable
fun CtlNightPage(bottom: Dp) = AreaPage(
    Area.NIGHT, bottom,
    top = { x -> PartnerTonightCard(x) },
) { x ->
    val c = x.c
    val nv = x.view.night
    if (nv == null) {
        Waiting(x.name, "their Night Lock")
        return@AreaPage
    }
    val n = x.w.nightNow
    var confirm by remember { mutableStateOf<NightConfirm?>(null) }
    if (n != null) {
        SectionTitle("Tonight")
        HubCard {
            CtlRow(Glyph.CLOCK, "Change tonight's cutoff", "Tonight only. The weekly plan stays.", onClickLabel = "Change tonight's cutoff") {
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
                CtlRow(Glyph.LOCK, "Turn on now", if (can) "Locks until the morning check" else "Only from 9:00 pm to 9:00 am", dim = !can, onClickLabel = "Turn ${x.name}'s Night Lock on now") {
                    if (can) confirm = NightConfirm.ON else ctlToast(c, CutoffWindow.TEXT)
                }
            }
            if (!off) {
                HubDivider()
                CtlRow(Glyph.UNLOCK, "Turn off tonight", "Back tomorrow night as usual", onClickLabel = "Turn ${x.name}'s Night Lock off tonight") { confirm = NightConfirm.OFF }
            }
        }
    }

    // Build 63: "Lock ends at", every morning. Their phone checks it again and keeps a night that has begun as it is.
    SectionTitle("Lock ends at")
    HubCard {
        val fallback = "by 12:00 pm on alarm days and ${Night.fmtMin(nv.noAlarmUnlock)} on other days"
        CtlRow(
            Glyph.SUN, "Lock ends at",
            when {
                !nv.endEdit -> "${x.name} needs the latest de-doom before you can change this"
                nv.end >= 0 -> "Every morning. Wake Check can unlock earlier."
                else -> "Not set: $fallback"
            },
            pill = if (nv.end >= 0) Night.fmtMin(nv.end) else null,
            dim = !nv.endEdit,
            onClickLabel = "Change when ${mid(x.name)}'s Night Lock ends",
        ) {
            if (!nv.endEdit) {
                ctlToast(c, "${x.name} needs the latest de-doom before you can change this.")
                return@CtlRow
            }
            showTimePicker(c, if (nv.end >= 0) nv.end else 7 * 60) { m ->
                val tonightStart = n?.takeIf { it.changed && it.start > 0 }?.let { CutoffWindow.minOf(Night.fromMillis(it.start)) } ?: -1
                when (val no = NightEnd.check(m, nv.ramp, tonightStart)) {
                    null -> if (m != nv.end) x.send(CtlCore.Op.NIGHT_END, CtlData(min = m))
                    NightEnd.No.Range -> ctlToast(c, NightEnd.TEXT)
                    is NightEnd.No.Start -> ctlToast(
                        c,
                        (if (no.week > 0) "Week ${no.week} of their plan starts at ${Night.fmtMin(no.startMin)}."
                        else "Tonight's lock starts at ${Night.fmtMin(no.startMin)}.") + " The lock has to end after it starts.",
                    )
                }
            }
        }
        if (nv.endEdit && nv.end >= 0) {
            HubDivider()
            CtlRow(Glyph.CLOCK, "Remove end time", "Back to $fallback", onClickLabel = "Remove ${mid(x.name)}'s Night Lock end time") {
                x.send(CtlCore.Op.NIGHT_END, CtlData(min = NightEnd.NOT_SET))
            }
        }
    }

    // The weekly plan: new times from 9:00 pm to 9:00 am; saved ones stay as they are.
    SectionTitle("Weekly plan")
    var draft by rememberSaveable(nv.ramp) { mutableStateOf(nv.ramp) }
    TideGroup(null) {
        Text(
            "Week ${nv.week + 1} of ${nv.ramp.size} now. The cutoff moves earlier each week, then stays at the last one.",
            Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 2.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
        )
        draft.forEachIndexed { i, m ->
            if (i > 0) TideDivider()
            TimeRow("Week ${i + 1}" + if (i == draft.size - 1) "+" else "", m) { new ->
                val next = draft.toMutableList().also { it[i] = new }
                when {
                    !CutoffWindow.planOk(nv.ramp, next) -> ctlToast(c, CutoffWindow.TEXT)
                    NightEnd.planClash(nv.end, nv.ramp, next) != null ->
                        ctlToast(c, "Their Night Lock ends by ${Night.fmtMin(nv.end)}. Pick a start before it.")
                    else -> draft = next
                }
            }
        }
        Text(
            CutoffWindow.TEXT + if (nv.end >= 0) " Their lock ends by ${Night.fmtMin(nv.end)} every morning (Lock ends at, above)."
            else " The morning unlock on days without an alarm stays at ${Night.fmtMin(nv.noAlarmUnlock)}.",
            Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
        )
        TideButton(
            "Send weekly plan",
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            enabled = draft != nv.ramp,
        ) { x.send(CtlCore.Op.NIGHT_PLAN, CtlData(ramp = draft)) }
    }

    // Which apps are locked at night.
    SectionTitle("Locked apps")
    var modeFor by remember { mutableStateOf<AppMode?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    HubCard {
        if (nv.locked.isEmpty()) Note("No apps of their own are locked at night yet. Their always-locked apps stay as they are.")
        nv.locked.forEachIndexed { i, a ->
            if (i > 0) HubDivider()
            AppRuleRow(a, lockTitle(a.mode)) { modeFor = a }
        }
        HubDivider()
        CtlRow(Glyph.PLUS, "Add an app", onClickLabel = "Add an app to lock at night") { picking = true }
    }
    if (picking) AppPickSheet(x.view.apps, multi = false, title = "Lock an app at night", onClose = { picking = false }) { list ->
        picking = false
        modeFor = list.firstOrNull()?.copy(mode = LockMode.HARD.name)
    }
    modeFor?.let { a ->
        ModeSheet(a, x.name, onClose = { modeFor = null }) { mode ->
            if (x.send(CtlCore.Op.NIGHT_APPS, CtlData(apps = listOf(a.copy(mode = mode))))) modeFor = null
        }
    }
    confirm?.let { k ->
        GlassAlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (k == NightConfirm.ON) "Turn on ${x.name}'s Night Lock now?" else "Turn off ${x.name}'s Night Lock tonight?") },
            text = {
                Text(
                    if (k == NightConfirm.ON) "Their apps lock as they do at night until the morning check. Your reason goes with it."
                    else "Their apps stay open for the rest of tonight. It comes back tomorrow night. Your reason goes with it.",
                )
            },
            confirmButton = {
                GlassTextButton(onClick = {
                    val m = n?.morning.orEmpty()
                    if (x.send(if (k == NightConfirm.ON) CtlCore.Op.NIGHT_ON else CtlCore.Op.NIGHT_OFF, CtlData(morning = m))) confirm = null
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
                    Text("Tonight's cutoff not sent yet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
                    return@Column
                }
                val off = n.off > 0 && Clock.ms() >= n.off
                Text("Effective cutoff", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                Text(
                    when {
                        off -> "Off for tonight"
                        n.on -> "On since ${Night.fmtTime(n.start)}"
                        else -> "Tonight at ${Night.fmtTime(n.start)}"
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp), fontWeight = FontWeight.SemiBold, color = TextMain,
                )
                val sub = buildList {
                    if (n.changed) add(if (n.by == NightShareCore.By.SELF) "Changed by ${x.name}" else "Changed by you")
                    add("As of ${atText(Sync.lastSync(x.c))}")
                }.joinToString(" · ")
                Text(sub, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                if (n.changed && n.by != NightShareCore.By.SELF && n.reason.isNotBlank()) {
                    Text("Your reason: ${n.reason}", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                }
            }
        }
    }
}

private fun lockTitle(mode: String) = when (mode) {
    LockMode.SOFT.name -> "Quick Peek allowed"
    LockMode.HARD.name -> "Locked at night"
    else -> "Always open"
}

@Composable
private fun AppRuleRow(a: AppMode, value: String, onClick: () -> Unit) {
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
            Text(a.label.ifBlank { a.pkg }, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        TideChevron()
    }
}

/** Always open, Quick Peek allowed or Locked at night, for one app. */
@Composable
private fun ModeSheet(a: AppMode, name: String, onClose: () -> Unit, onSend: (String) -> Unit) {
    var mode by rememberSaveable(a.pkg) { mutableStateOf(a.mode.ifEmpty { LockMode.HARD.name }) }
    HubSheet(onClose) { close ->
        SheetTitle(a.label.ifBlank { a.pkg }, "At night on ${mid(name)}'s phone")
        Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape).selectableGroup()) {
            listOf(LockMode.HARD, LockMode.SOFT, LockMode.OFF).forEachIndexed { i, m ->
                if (i > 0) HubDivider()
                RadioLine(lockTitle(m.name), null, mode == m.name) { mode = m.name }
            }
        }
        TideButton("Send", Modifier.fillMaxWidth(), enabled = mode != a.mode) { onSend(mode) }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

@Composable
private fun RadioLine(title: String, sub: String?, selected: Boolean, onClick: () -> Unit) {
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
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = TextMain)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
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
        Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape)) {
            if (apps.isEmpty()) Note("No apps to pick from yet.")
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
                        Text(a.label.ifBlank { a.pkg }, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
private fun rememberGroupsDraft(from: List<DayGroup>): Pair<List<DayGroup>, (List<DayGroup>) -> Unit> {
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
    Note("Day by day: bedtime and wake time. Separate from Night Lock and Alarms: no alarm is created or changed, and the wake check stays as it is.")
    val (draft, set) = rememberGroupsDraft(bed)
    GroupsEditor(RoutineId.SLEEP, draft, set)
    val clean = draft.filter { it.days.isNotEmpty() }
    TideButton("Send bedtime & wake", Modifier.fillMaxWidth(), enabled = clean != bed && DayTimes.validGroups(clean)) {
        x.send(CtlCore.Op.BED_GROUPS, CtlData(groups = clean))
    }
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
    AlarmStatusCard(av.list, av.on, av.exact, av.notify, av.fullScreen, whose = "their")
    HubCard {
        if (av.list.isEmpty()) Note("No de-doom alarms yet.")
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
    Note("These are de-doom alarms only. The wake check and its alarm stay as ${x.name} set them, and changing Bedtime never creates an alarm.")
    editing?.let { id ->
        val a = av.list.firstOrNull { it.id == id }
        AlarmSheet(
            a,
            onClose = { editing = null },
            onSave = { na -> if (x.send(CtlCore.Op.ALARM_PUT, CtlData(alarm = na))) editing = null },
            onDelete = a?.let { { if (x.send(CtlCore.Op.ALARM_DEL, CtlData(id = it.id, label = it.label.ifBlank { SchedCore.fmt(it.min) }))) editing = null } },
        )
    }
}

/** The next ring of [list], and what keeps alarms from ringing on that phone. */
@Composable
internal fun AlarmStatusCard(list: List<UserAlarm>, on: Boolean, exact: Boolean, notify: Boolean, fullScreen: Boolean, whose: String, fix: (@Composable () -> Unit)? = null) {
    val next = UserAlarmCore.nextOfAll(list, Night.now())
    val block = UserAlarms.blocker(on, exact, notify, fullScreen, whose)
    HubCard {
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp, top = 12.dp, bottom = 12.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FrostIcon(Glyph.ALARM, size = 24.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Next ring", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                Text(
                    next?.let { (_, t) -> "${CtlCore.dayText(t.toLocalDate(), Clock.today())}, ${SchedCore.fmt(t.hour * 60 + t.minute)}" } ?: "None set to ring",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp), fontWeight = FontWeight.SemiBold, color = TextMain,
                )
                if (block != null) Text(block, style = MaterialTheme.typography.bodyMedium, color = TideAttention)
            }
        }
        if (block != null && fix != null) Box(Modifier.padding(start = 22.dp, end = 18.dp, bottom = 12.dp)) { fix() }
    }
}

@Composable
private fun AlarmLine(a: UserAlarm, by: String?, onToggle: (Boolean) -> Unit, onClick: () -> Unit) {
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
            Text(SchedCore.fmt(a.min), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = if (a.on) TextMain else TextSecondary)
            val when0 = if (a.days.isNotEmpty()) SchedCore.daysText(a.days) else (CtlCore.parseDay(a.date)?.let { "Once · " + CtlCore.dayText(it, Clock.today()) } ?: "Once")
            Text(listOfNotNull(when0, a.label.ifBlank { null }, by).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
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

/** Add or edit one de-doom alarm: time, repeat days (none: once), label. */
@Composable
internal fun AlarmSheet(initial: UserAlarm?, onClose: () -> Unit, onSave: (UserAlarm) -> Unit, onDelete: (() -> Unit)?) {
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
                    .frostFace(RoundedCornerShape(24.dp), FrostTone.ICE)
                    .clickable(interactionSource = source, indication = GlassFocusIndication, role = Role.Button, onClickLabel = "Change time") { showTimePicker(c, min) { min = it } }
                    .padding(horizontal = 28.dp, vertical = 12.dp),
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
                color = TextMain,
            )
        }
        Text("Repeat", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SchedCore.ALL_DAYS.forEach { d ->
                TideSelect(SchedCore.dayShort(d), d in days, { days = if (d in days) days - d else (days + d).sorted() })
            }
        }
        val once = UserAlarmCore.onceDate(min, Night.now())
        SheetNote(if (days.isEmpty()) "Rings once: ${CtlCore.dayText(once, Clock.today())} at ${SchedCore.fmt(min)}." else "Rings every ${SchedCore.daysText(days)} at ${SchedCore.fmt(min)}.")
        OutlinedTextField(
            label, { label = it.take(UserAlarmCore.MAX_LABEL) },
            label = { Text("Label · optional") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        TideButton("Save", Modifier.fillMaxWidth()) {
            onSave(
                UserAlarm(
                    initial?.id ?: Db.newId(10), min, days.sorted(), if (days.isEmpty()) once.toString() else "", label.trim(),
                    on = true, by = initial?.by.orEmpty(), setAt = initial?.setAt ?: 0,
                ),
            )
        }
        if (onDelete != null) TideButton("Delete alarm", Modifier.fillMaxWidth(), style = TideButtonStyle.DANGER) { onDelete() }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

// ---------------- Workout plans ----------------

private val planSer = WorkoutPlan.serializer()

@Composable
fun CtlWorkoutPage(bottom: Dp) = AreaPage(Area.WORKOUT, bottom) { x ->
    val c = x.c
    val wv = x.view.workout
    if (wv == null) {
        Waiting(x.name, "their workout plan")
        return@AreaPage
    }
    val today = Rules.activityDay()
    SectionTitle("Today")
    HubCard {
        val o = wv.once.firstOrNull { it.day == today.toString() }
        val plan = o?.item?.takeIf { o.kind == CtlCore.Once.SWAP }?.let { WorkoutPlan(false, listOf(it)) } ?: wv.plan
        Column(Modifier.padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(WorkoutCore.planText(plan, wv.week), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
            Text(
                listOfNotNull(
                    if (wv.doneToday) "Done" else if (o?.kind == CtlCore.Once.SKIP) "Excused today" else "Open",
                    o?.let { onceText(it) },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = if (wv.doneToday) TideDone else TextSecondary,
            )
        }
    }

    // One day only: move, swap or excuse; the weekly plan stays.
    SectionTitle("Change one day")
    var dayOff by rememberSaveable { mutableIntStateOf(0) }
    var swapping by rememberSaveable { mutableStateOf(false) }
    var excusing by rememberSaveable { mutableStateOf(false) }
    val day = today.plusDays(dayOff.toLong())
    DayPicker(today, dayOff) { dayOff = it }
    HubCard {
        CtlRow(Glyph.CLOCK, "Move to another time", onClickLabel = "Move the workout") {
            val start = wv.groups.firstOrNull { day.dayOfWeek.value in it.days }?.start ?: (18 * 60)
            showTimePicker(c, start) { m ->
                x.send(CtlCore.Op.WORKOUT_ONCE, CtlData(day = day.toString(), routine = RoutineId.WORKOUT.key, kind = CtlCore.Once.MOVE, min = m))
            }
        }
        HubDivider()
        CtlRow(Glyph.SYNC, "Swap for another exercise", onClickLabel = "Swap the workout") { swapping = true }
        HubDivider()
        CtlRow(Glyph.CHECK, "Excuse this workout", "Not judged that day; never marked done", onClickLabel = "Excuse the workout") { excusing = true }
    }
    Note("${CtlCore.dayText(day, today)} only. The weekly plan stays, nothing is marked done for ${x.name}, and no penalty is added.")
    if (swapping) SwapSheet(x.name, onClose = { swapping = false }) { item ->
        if (x.send(CtlCore.Op.WORKOUT_ONCE, CtlData(day = day.toString(), routine = RoutineId.WORKOUT.key, kind = CtlCore.Once.SWAP, item = item))) swapping = false
    }
    if (excusing) GlassAlertDialog(
        onDismissRequest = { excusing = false },
        title = { Text("Excuse ${CtlCore.dayText(day, today).lowercase()}'s workout?") },
        text = { Text("It isn't judged that day: no break, no penalty, and it isn't counted as done. The weekly plan stays.") },
        confirmButton = {
            GlassTextButton(onClick = {
                if (x.send(CtlCore.Op.WORKOUT_ONCE, CtlData(day = day.toString(), routine = RoutineId.WORKOUT.key, kind = CtlCore.Once.SKIP))) excusing = false
            }) { Text("Excuse") }
        },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { excusing = false }) { Text("Cancel") } },
    )

    // The weekly plan.
    SectionTitle("Weekly plan")
    val base = wv.next?.plan ?: wv.plan
    val baseJson = remember(base) { JsonCfg.encodeToString(planSer, base) }
    var planJson by rememberSaveable(baseJson) { mutableStateOf(baseJson) }
    val draft = remember(planJson) { runCatching { JsonCfg.decodeFromString(planSer, planJson) }.getOrDefault(base) }
    fun setPlan(p: WorkoutPlan) { planJson = JsonCfg.encodeToString(planSer, p) }
    wv.next?.let { Note("A new plan starts ${CtlCore.parseDay(it.from)?.let { d -> CtlCore.dayText(d, today) } ?: it.from}: ${WorkoutCore.planText(it.plan, wv.week)}.") }
    TideGroup(null) {
        SwitchRow("All of them every day", "Off: any one is enough.", draft.all) { setPlan(draft.copy(all = it)) }
        draft.items.forEach { item ->
            TideDivider()
            PlanItemEditor(item, onChange = { ni -> setPlan(draft.copy(items = draft.items.map { if (it.type == item.type) ni else it })) }) {
                setPlan(draft.copy(items = draft.items.filter { it.type != item.type }))
            }
        }
        TideDivider()
        Buttons {
            WType.entries.filter { t -> draft.items.none { it.type == t } }.forEach { t ->
                Btn("+ ${t.title}", filled = false) { setPlan(draft.copy(items = draft.items + WItem(t, listOf(if (t == WType.JOG) 15 else 10)))) }
            }
        }
    }
    Note("Starts tomorrow on ${x.name}'s phone, so a plan change never turns today's workout done.")
    TideButton("Send weekly plan", Modifier.fillMaxWidth(), enabled = draft != base && WorkoutCore.validPlan(draft)) {
        x.send(CtlCore.Op.WORKOUT_PLAN, CtlData(plan = draft))
    }

    SectionTitle("Days and times")
    val (groups, setGroups) = rememberGroupsDraft(wv.groups)
    GroupsEditor(RoutineId.WORKOUT, groups, setGroups)
    val clean = groups.filter { it.days.isNotEmpty() }
    TideButton("Send days and times", Modifier.fillMaxWidth(), enabled = clean != wv.groups && DayTimes.validGroups(clean)) {
        x.send(CtlCore.Op.WORKOUT_DAYS, CtlData(groups = clean))
    }
}

internal fun onceText(o: RoutineOnce): String {
    val by = if (o.by == ByWho.PARTNER) " (partner)" else ""
    return when (o.kind) {
        CtlCore.Once.MOVE -> "Moved to ${SchedCore.fmt(o.min)}$by"
        CtlCore.Once.SWAP -> "Swapped for ${o.item?.let { WorkoutCore.itemText(it, 0) } ?: "another exercise"}$by"
        else -> "Excused$by"
    }
}

/** Today and the next six days, as chips. */
@Composable
private fun DayPicker(today: LocalDate, selected: Int, onPick: (Int) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        (0..OnceCore.AHEAD.toInt()).forEach { i ->
            val d = today.plusDays(i.toLong())
            TideSelect(
                when (i) { 0 -> "Today"; 1 -> "Tomorrow"; else -> SchedCore.dayShort(d.dayOfWeek.value) + " " + d.dayOfMonth },
                selected == i, { onPick(i) },
            )
        }
    }
}

/** One exercise of a plan: sets, the minimum per week (the last repeats), and remove. */
@Composable
internal fun PlanItemEditor(item: WItem, onChange: (WItem) -> Unit, onRemove: (() -> Unit)?) {
    var text by remember(item.type) { mutableStateOf(item.ramp.joinToString(", ")) }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.type.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
            if (onRemove != null) TideButton("Remove", style = TideButtonStyle.QUIET, onClickLabel = "Remove ${item.type.title}") { onRemove() }
        }
        SetsStepper(item.sets) { onChange(item.copy(sets = it)) }
        OutlinedTextField(
            text,
            { t ->
                text = t
                val parsed = t.split(',', ' ').mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
                if (parsed.isNotEmpty()) onChange(item.copy(ramp = parsed.take(12)))
            },
            label = { Text("${if (item.sets > 1) "Per set" else "Minimum"} per week (${item.type.unit})") },
            supportingText = { Text("Week 1, week 2, …; the last one repeats.") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Today: " + WorkoutCore.itemText(item, 0) + if (item.sets > 1) " (${WorkoutCore.total(item, 0)} in all)" else "", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
    }
}

@Composable
internal fun SetsStepper(sets: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Sets", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = TextMain)
        TideButton("−", style = TideButtonStyle.SECONDARY, enabled = sets > 1, onClickLabel = "Fewer sets") { onChange(sets - 1) }
        Text("$sets", Modifier.widthIn(min = 28.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
        TideButton("+", style = TideButtonStyle.SECONDARY, enabled = sets < WorkoutCore.MAX_SETS, onClickLabel = "More sets") { onChange(sets + 1) }
    }
}

@Composable
private fun SwapSheet(name: String, onClose: () -> Unit, onSend: (WItem) -> Unit) {
    var type by rememberSaveable { mutableStateOf(WType.JOG) }
    var amount by rememberSaveable { mutableStateOf("15") }
    var sets by rememberSaveable { mutableIntStateOf(1) }
    HubSheet(onClose) { close ->
        SheetTitle("Swap for one day", "$name does this instead, that day only")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            WType.entries.forEach { t -> TideSelect(t.title, type == t, { type = t }) }
        }
        OutlinedTextField(
            amount, { amount = it.filter { ch -> ch.isDigit() }.take(5) },
            label = { Text("Amount (${type.unit})") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        SetsStepper(sets) { sets = it }
        val item = amount.toIntOrNull()?.takeIf { it > 0 }?.let { WItem(type, listOf(it), sets = sets) }
        SheetNote("If what they've already done would count, the swap is refused: it can never mark the day done.")
        TideButton("Send swap", Modifier.fillMaxWidth(), enabled = item != null && WorkoutCore.validItem(item)) { item?.let(onSend) }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

// ---------------- Study & school ----------------

@Composable
fun CtlStudyPage(bottom: Dp) = AreaPage(Area.STUDY, bottom) { x ->
    val sv = x.view.study
    if (sv == null) {
        Waiting(x.name, "their study and school")
        return@AreaPage
    }
    val today = Rules.activityDay()
    SectionTitle("Study goal")
    val effective = sv.nextGoal?.min ?: sv.goal
    var goal by rememberSaveable(effective) { mutableIntStateOf(effective) }
    HubCard {
        Text(
            "Now ${sv.goal} min a day" + (sv.nextGoal?.let { " · ${it.min} min from ${CtlCore.parseDay(it.from)?.let { d -> CtlCore.dayText(d, today) } ?: it.from}" } ?: ""),
            Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyLarge, color = TextMain,
        )
        FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(30, 45, 60, 90, 120, 180, 240).forEach { m ->
                SelectPill(if (m < 60) "$m min" else "${m / 60} h" + if (m % 60 > 0) " ${m % 60}" else "", goal == m, { goal = m })
            }
        }
        TideButton("Send goal", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), enabled = goal != effective) {
            x.send(CtlCore.Op.STUDY_GOAL, CtlData(minutes = goal))
        }
    }
    Note("A new goal starts tomorrow; today's stays.")

    SectionTitle("Pause or resume")
    HubCard {
        SwitchRow("Study paused", if (sv.pausedStudy) "Paused: not judged until resumed" else "On: judged as usual", sv.pausedStudy) {
            x.send(CtlCore.Op.STUDY_PAUSE, CtlData(routine = RoutineId.STUDY.key, on = it))
        }
        HubDivider()
        SwitchRow("School paused", if (sv.pausedSchool) "Paused: not judged until resumed" else "On: judged as usual", sv.pausedSchool) {
            x.send(CtlCore.Op.STUDY_PAUSE, CtlData(routine = RoutineId.SCHOOL.key, on = it))
        }
    }
    Note("Switches show ${x.name}'s phone as it last synced; a change shows below until it's applied.")

    SectionTitle("Study days and times")
    val (study, setStudy) = rememberGroupsDraft(sv.study)
    GroupsEditor(RoutineId.STUDY, study, setStudy)
    val cs = study.filter { it.days.isNotEmpty() }
    TideButton("Send study times", Modifier.fillMaxWidth(), enabled = cs != sv.study && DayTimes.validGroups(cs)) {
        x.send(CtlCore.Op.STUDY_DAYS, CtlData(groups = cs))
    }

    SectionTitle("School days and times")
    val (school, setSchool) = rememberGroupsDraft(sv.school)
    GroupsEditor(RoutineId.SCHOOL, school, setSchool)
    val cc = school.filter { it.days.isNotEmpty() }
    TideButton("Send school times", Modifier.fillMaxWidth(), enabled = cc != sv.school && DayTimes.validGroups(cc)) {
        x.send(CtlCore.Op.SCHOOL_DAYS, CtlData(groups = cc))
    }
    if (sv.collegeMin >= 0) Note("School check-in stays at ${Night.fmtMin(sv.collegeMin)}.")
}

// ---------------- App limits ----------------

@Composable
fun CtlLimitsPage(bottom: Dp) = AreaPage(Area.LIMITS, bottom) { x ->
    val lv = x.view.limits
    if (lv == null) {
        Waiting(x.name, "their app limits")
        return@AreaPage
    }
    var pickFor by rememberSaveable { mutableStateOf(false) }
    var limitFor by remember { mutableStateOf<AppLimit?>(null) }
    var windowFor by remember { mutableStateOf<LockWindow?>(null) }
    var removeWindow by remember { mutableStateOf<LockWindow?>(null) }
    SectionTitle("Daily app limits")
    HubCard {
        if (lv.limits.isEmpty()) Note("No daily limits yet.")
        lv.limits.forEachIndexed { i, l ->
            if (i > 0) HubDivider()
            AppRuleRow(AppMode(l.pkg, label = l.label), "${l.min} min a day" + if (l.by == ByWho.PARTNER) " · set by you" else "") { limitFor = l }
        }
        HubDivider()
        CtlRow(Glyph.PLUS, "Add a daily limit", onClickLabel = "Add a daily app limit") { pickFor = true }
    }
    Note("Counted like ${x.name}'s other app limits (Protect), reset at ${Limits.resetText()}.")
    SectionTitle("Lock windows")
    HubCard {
        if (lv.windows.isEmpty()) Note("No lock windows yet.")
        lv.windows.forEachIndexed { i, w ->
            if (i > 0) HubDivider()
            CtlRow(Glyph.LOCK, WindowCore.text(w), if (w.by == ByWho.PARTNER) "Set by you" else null, onClickLabel = "Change lock window") { removeWindow = w }
        }
        HubDivider()
        CtlRow(Glyph.PLUS, "Add a lock window", onClickLabel = "Add a lock window") {
            windowFor = LockWindow(Db.newId(10), emptyList(), listOf(1, 2, 3, 4, 5), 9 * 60, 13 * 60)
        }
    }
    Note("During a window those apps stay locked. Emergency unlock still works.")
    if (pickFor) AppPickSheet(x.view.apps, multi = false, title = "Limit an app", onClose = { pickFor = false }) { list ->
        pickFor = false
        list.firstOrNull()?.let { limitFor = AppLimit(it.pkg, it.label, 30) }
    }
    limitFor?.let { l ->
        LimitSheet(l, exists = lv.limits.any { it.pkg == l.pkg }, onClose = { limitFor = null },
            onSave = { m -> if (x.send(CtlCore.Op.LIMIT_PUT, CtlData(pkg = l.pkg, label = l.label, minutes = m))) limitFor = null },
            onRemove = { if (x.send(CtlCore.Op.LIMIT_DEL, CtlData(pkg = l.pkg, label = l.label))) limitFor = null })
    }
    windowFor?.let { w ->
        WindowSheet(w, x.view.apps, onClose = { windowFor = null }) { nw -> if (x.send(CtlCore.Op.WINDOW_PUT, CtlData(window = nw))) windowFor = null }
    }
    removeWindow?.let { w ->
        GlassAlertDialog(
            onDismissRequest = { removeWindow = null },
            title = { Text("Lock window") },
            text = { Text(WindowCore.text(w)) },
            confirmButton = {
                GlassTextButton(style = TideButtonStyle.DANGER, onClick = {
                    if (x.send(CtlCore.Op.WINDOW_DEL, CtlData(id = w.id, label = WindowCore.text(w)))) removeWindow = null
                }) { Text("Remove") }
            },
            dismissButton = {
                GlassTextButton(style = TideButtonStyle.QUIET, onClick = { removeWindow = null; windowFor = w }) { Text("Edit") }
            },
        )
    }
}

@Composable
internal fun LimitSheet(l: AppLimit, exists: Boolean, onClose: () -> Unit, onSave: (Int) -> Unit, onRemove: () -> Unit) {
    var m by rememberSaveable(l.pkg) { mutableIntStateOf(l.min) }
    HubSheet(onClose) { close ->
        SheetTitle(l.label.ifBlank { l.pkg }, "Daily limit")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 45, 60, 90, 120, 180).forEach { v -> TideSelect(if (v < 60) "$v min" else "${v / 60} h" + if (v % 60 > 0) " ${v % 60}" else "", m == v, { m = v }) }
        }
        SheetNote("When it's used up the app locks until ${Limits.resetText()}.")
        TideButton("Save $m min", Modifier.fillMaxWidth(), enabled = !exists || m != l.min) { onSave(m) }
        if (exists) TideButton("Remove limit", Modifier.fillMaxWidth(), style = TideButtonStyle.DANGER) { onRemove() }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

@Composable
internal fun WindowSheet(w: LockWindow, apps: List<AppMode>, onClose: () -> Unit, onSave: (LockWindow) -> Unit) {
    val c = LocalContext.current
    var chosen by rememberSaveable(w.id) { mutableStateOf(w.apps.map { it.pkg }) }
    var days by rememberSaveable(w.id) { mutableStateOf(w.days) }
    var start by rememberSaveable(w.id) { mutableIntStateOf(w.start) }
    var end by rememberSaveable(w.id) { mutableIntStateOf(w.end) }
    var picking by rememberSaveable { mutableStateOf(false) }
    HubSheet(onClose) { close ->
        SheetTitle("Lock window", "These apps stay locked during the window")
        val labels = (apps + w.apps).associateBy { it.pkg }
        CtlRow(Glyph.GRID, if (chosen.isEmpty()) "Pick apps" else LockShareCore.names(chosen.map { labels[it]?.label?.ifBlank { null } ?: it }), onClickLabel = "Pick apps") { picking = true }
        Text("Days", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SchedCore.ALL_DAYS.forEach { d -> TideSelect(SchedCore.dayShort(d), d in days, { days = if (d in days) days - d else (days + d).sorted() }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TideButton("From ${SchedCore.fmt(start)}", Modifier.weight(1f), style = TideButtonStyle.SECONDARY) { showTimePicker(c, start) { start = it } }
            TideButton("Until ${SchedCore.fmt(end)}", Modifier.weight(1f), style = TideButtonStyle.SECONDARY) { showTimePicker(c, end) { end = it } }
        }
        if (end <= start) SheetNote("Ends the next morning.")
        val nw = w.copy(apps = chosen.map { labels[it]?.let { a -> AppMode(a.pkg, label = a.label) } ?: AppMode(it) }, days = days, start = start, end = end)
        TideButton("Save", Modifier.fillMaxWidth(), enabled = WindowCore.valid(nw)) { onSave(nw) }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
    if (picking) AppPickSheet(apps, multi = true, title = "Apps to lock", initial = chosen, onClose = { picking = false }) { list ->
        chosen = list.map { it.pkg }
        picking = false
    }
}

// ============================== exceptions (sheets from the hub) ==============================

@Composable
private fun ExcSheetFrame(w: Wire, area: Area, name: String, title: String, sub: String?, onClose: () -> Unit, content: @Composable ColumnScope.(level: Level, close: () -> Unit) -> Unit) {
    val level = w.ctl?.let { CtlCore.level(CtlCore.perms(it.perms), area) } ?: Level.OFF
    HubSheet(onClose) { close ->
        SheetTitle(title, sub)
        if (level == Level.OFF) {
            SheetNote("$name turned this off. They can turn it on again in Partner → Permissions on their phone.")
            TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
        } else {
            SheetNote(if (level == Level.DIRECT) "Applies directly when ${mid(name)}'s phone gets it." else "$name approves it first.")
            content(level, close)
            TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
        }
    }
}

private fun sendExc(c: Context, name: String, op: String, d: CtlData, reason: String): Boolean {
    val r = CtlCore.cleanReason(reason)
    if (r.isEmpty()) { ctlToast(c, "Add a reason first. $name sees it with the change."); return false }
    if (Controls.send(c, op, d, r) == null) { ctlToast(c, "$name doesn't allow this now."); return false }
    ctlToast(c, "Sent to ${mid(name)}.")
    return true
}

@Composable
private fun ExamCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    var tomorrow by rememberSaveable { mutableStateOf(false) }
    var cutoff by rememberSaveable { mutableIntStateOf(60) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.EXCEPTIONS, name, "Exam Night", "A later cutoff for one night", onClose) { _, close ->
        val today = Rules.activityDay()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TideSelect("Tonight", !tomorrow, { tomorrow = false }, Modifier.weight(1f))
            TideSelect("Tomorrow night", tomorrow, { tomorrow = true }, Modifier.weight(1f))
        }
        val morning = today.plusDays(if (tomorrow) 2 else 1)
        Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape)) {
            HubRow(Glyph.CLOCK, "Study until", sub = cutoffText(cutoff), onClickLabel = "Choose the cutoff") {
                showTimePicker(c, cutoff) { if (CutoffWindow.allowed(it)) cutoff = it else ctlToast(c, CutoffWindow.TEXT) }
            }
        }
        w.ctl?.view?.exceptions?.exams?.firstOrNull { it.morning == morning.toString() }?.let {
            SheetNote("Already an exam night: study until ${Night.fmtMin(it.cutoff)}. Sending replaces it.", TideAttention)
        }
        SheetNote(
            "What changes: Night Lock starts at ${Night.fmtMin(cutoff)}, no alarm or college check the next morning, and no quick passes. " +
                "Ends ${CtlCore.dayShort(morning)} at 12:00 pm. The weekly plan stays; no penalty is added.",
        )
        ReasonField(reason, "Reason · $name sees it") { reason = it }
        TideButton("Send exam night", Modifier.fillMaxWidth(), enabled = reason.isNotBlank()) {
            if (sendExc(c, name, CtlCore.Op.EXC_EXAM, CtlData(morning = morning.toString(), min = cutoff), reason)) close()
        }
    }
}

@Composable
private fun OutCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    var sick by rememberSaveable { mutableStateOf(true) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.EXCEPTIONS, name, "Sick day / Out today", "Today only", onClose) { _, close ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TideSelect("Sick day", sick, { sick = true }, Modifier.weight(1f))
            TideSelect("Out today", !sick, { sick = false }, Modifier.weight(1f))
        }
        val excused = w.ctl?.view?.exceptions?.excusedToday.orEmpty()
        if (excused.isNotEmpty()) SheetNote("Already excused today: " + excused.joinToString(", ") { CtlCore.routineTitle(it).lowercase() } + ".")
        SheetNote("What changes: today's routines aren't judged, so no breaks and no penalties. Ones already counted stay. Ends at ${Limits.resetText()}. It doesn't use their free sick days.")
        ReasonField(reason, "Reason · $name sees it") { reason = it }
        TideButton(if (sick) "Send sick day" else "Send out today", Modifier.fillMaxWidth(), enabled = reason.isNotBlank()) {
            if (sendExc(c, name, CtlCore.Op.EXC_OUT, CtlData(day = Rules.activityDay().toString(), kind = if (sick) CtlCore.Out.SICK else CtlCore.Out.OUT), reason)) close()
        }
    }
}

@Composable
private fun OnceCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    var routine by rememberSaveable { mutableStateOf(RoutineId.WORKOUT.key) }
    var dayOff by rememberSaveable { mutableIntStateOf(0) }
    var move by rememberSaveable { mutableStateOf(false) }
    var min by rememberSaveable { mutableIntStateOf(18 * 60) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.EXCEPTIONS, name, "Skip or move a routine", "One day only", onClose) { _, close ->
        val today = Rules.activityDay()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(RoutineId.WORKOUT, RoutineId.STUDY, RoutineId.SCHOOL).forEach { r -> TideSelect(r.title, routine == r.key, { routine = r.key }) }
        }
        DayPicker(today, dayOff) { dayOff = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TideSelect("Skip", !move, { move = false }, Modifier.weight(1f))
            TideSelect("Move", move, { move = true }, Modifier.weight(1f))
        }
        if (move) TideButton("To ${SchedCore.fmt(min)}", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { showTimePicker(c, min) { min = it } }
        val day = today.plusDays(dayOff.toLong())
        val title = CtlCore.routineTitle(routine).lowercase()
        SheetNote(
            if (move) "What changes: ${CtlCore.dayText(day, today).lowercase()}'s $title starts at ${SchedCore.fmt(min)}. Ends after that day; the weekly plan stays."
            else "What changes: ${CtlCore.dayText(day, today).lowercase()}'s $title isn't judged: no break, no penalty, and it isn't counted as done. Ends after that day; the weekly plan stays.",
        )
        ReasonField(reason, "Reason · $name sees it") { reason = it }
        TideButton("Send", Modifier.fillMaxWidth(), enabled = reason.isNotBlank()) {
            val d = CtlData(day = day.toString(), routine = routine, kind = if (move) CtlCore.Once.MOVE else CtlCore.Once.SKIP, min = if (move) min else -1)
            if (sendExc(c, name, CtlCore.Op.EXC_ONCE, d, reason)) close()
        }
    }
}

@Composable
private fun ExtraCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    val apps = w.ctl?.view?.exceptions?.limited.orEmpty()
    var pkg by rememberSaveable { mutableStateOf(apps.firstOrNull()?.pkg) }
    var minutes by rememberSaveable { mutableIntStateOf(15) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.EXCEPTIONS, name, "Extra app time", "Today only", onClose) { _, close ->
        if (apps.isEmpty()) {
            SheetNote("$name has no app with a daily limit today.")
            return@ExcSheetFrame
        }
        Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape).selectableGroup()) {
            apps.forEachIndexed { i, a ->
                if (i > 0) HubDivider()
                RadioLine(a.label.ifBlank { a.pkg }, null, pkg == a.pkg) { pkg = a.pkg }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 60).forEach { m -> TideSelect("+$m min", minutes == m, { minutes = m }, Modifier.weight(1f)) }
        }
        SheetNote("What changes: $minutes more minutes today. Ends at ${Limits.resetText()}; the daily limit stays.")
        ReasonField(reason, "Reason · $name sees it") { reason = it }
        TideButton("Send extra time", Modifier.fillMaxWidth(), enabled = reason.isNotBlank() && pkg != null) {
            val a = apps.firstOrNull { it.pkg == pkg } ?: return@TideButton
            if (sendExc(c, name, CtlCore.Op.EXC_EXTRA, CtlData(pkg = a.pkg, label = a.label, minutes = minutes), reason)) close()
        }
    }
}

@Composable
private fun UnlockCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    var minutes by rememberSaveable { mutableIntStateOf(30) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.UNLOCK, name, "Emergency Unlock", "A temporary unlock", onClose) { _, close ->
        val until = w.ctl?.view?.unlockUntil ?: -1
        if (until > Clock.ms()) SheetNote("Unlocked now until ${Night.fmtTime(until)}. Sending adds to it.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 60, 120).forEach { m -> TideSelect(if (m < 60) "$m min" else "${m / 60} h", minutes == m, { minutes = m }, Modifier.weight(1f)) }
        }
        SheetNote("What changes: every lock opens for $minutes min, then the locks come back as they were. Their own Unlock now stays available, with its review and penalty rules.")
        ReasonField(reason, "Reason · $name sees it") { reason = it }
        TideButton("Send unlock", Modifier.fillMaxWidth(), enabled = reason.isNotBlank()) {
            if (sendExc(c, name, CtlCore.Op.UNLOCK, CtlData(minutes = minutes), reason)) close()
        }
    }
}

// ============================== Permissions (what my partner may manage here) ==============================

@Composable
fun CtlPermissionsPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    Controls.version.intValue
    rememberTicker(30_000)
    val state = linkState(c)
    val name = Sync.partnerName(c)
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmAll by rememberSaveable { mutableStateOf(false) }
    PageColumn(bottom) {
        if (state != LinkState.LINKED) {
            CenterMessage(Glyph.PEOPLE, if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet", "Permissions are for a linked partner.")
            return@PageColumn
        }
        val pending = Controls.pending(c)
        if (pending.isNotEmpty()) {
            SectionTitle("Waiting for your approval")
            pending.forEach { PendingCard(it, name) }
        }

        SectionTitle("What ${mid(name)} can manage")
        Text(
            "On your phone. Being linked is enough: ${mid(name)} can change these directly, each time with a reason you see in History. You can set any area to Ask me first or Off at any time; while it's Off, changes are refused on this phone.",
            Modifier.padding(horizontal = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
        )
        HubCard {
            Area.entries.forEachIndexed { i, a ->
                if (i > 0) HubDivider()
                val l = Controls.myLevel(c, a)
                CtlRow(areaGlyph(a), a.title, l.title, value = null, dim = l == Level.OFF, onClickLabel = "Change what ${mid(name)} can do in ${a.title}") { editing = a.key }
            }
        }
        if (Area.entries.any { Controls.myLevel(c, it) != Level.OFF }) {
            TideButton("Turn off all access", Modifier.fillMaxWidth(), style = TideButtonStyle.DANGER) { confirmAll = true }
        }

        SectionTitle("What you can manage")
        val offer = Controls.partnerOffer(c)
        HubCard {
            if (offer == null) {
                Note("$name's phone needs the latest de-doom first.")
            } else {
                val p = CtlCore.perms(offer.perms)
                if (p.isEmpty()) Note("$name turned off everything.")
                else Area.entries.filter { CtlCore.level(p, it) != Level.OFF }.forEachIndexed { i, a ->
                    if (i > 0) HubDivider()
                    CtlRow(areaGlyph(a), a.title, CtlCore.level(p, a).title, onClickLabel = "Open partner controls") { open(Page.CONTROLS) }
                }
            }
        }

        val hist = Controls.history(c).take(30)
        if (hist.isNotEmpty()) {
            SectionTitle("History")
            HubCard {
                hist.forEachIndexed { i, h ->
                    if (i > 0) HubDivider()
                    HistLine(h, name)
                }
            }
        }
    }
    editing?.let { k ->
        val a = Area.of(k)
        if (a == null) editing = null else LevelSheet(a, name, Controls.myLevel(c, a), onClose = { editing = null }) { l ->
            Controls.setLevel(c, a, l)
            editing = null
        }
    }
    if (confirmAll) GlassAlertDialog(
        onDismissRequest = { confirmAll = false },
        title = { Text("Turn off all of ${mid(name)}'s access?") },
        text = { Text("$name can't change anything on your phone, and changes of theirs still waiting are refused. Settings they changed before stay; you can change them yourself.") },
        confirmButton = { GlassTextButton(style = TideButtonStyle.DANGER, onClick = { Controls.revokeAll(c); confirmAll = false }) { Text("Turn off all") } },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmAll = false }) { Text("Cancel") } },
    )
}

@Composable
private fun PendingCard(p: PendingCtl, name: String) {
    val c = LocalContext.current
    val e = p.edit
    var busy by remember(e.id) { mutableStateOf(false) }
    HubCard {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(CtlCore.what(e.op, e.d, Rules.activityDay(), Night::fromMillis), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
            Text("$name · ${Area.of(e.area)?.title.orEmpty()} · ${atText(p.at)}", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            if (e.reason.isNotBlank()) ReasonBox(e.reason)
            Text("Applies: " + CtlCore.applies(e.op, e.d, Rules.activityDay(), Night.now()), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TideButton("Decline", Modifier.weight(1f), style = TideButtonStyle.SECONDARY, enabled = !busy) { busy = true; Controls.decline(c, e.id) }
                TideButton("Approve", Modifier.weight(1f), enabled = !busy) { busy = true; Controls.approve(c, e.id) }
            }
        }
    }
}

@Composable
private fun HistLine(h: CtlHist, name: String) {
    val who = when (h.dir) {
        CtlCore.Dir.IN -> name
        CtlCore.Dir.OUT -> "You, on ${mid(name)}'s phone"
        else -> "You"
    }
    val (st, color) = when (h.st) {
        CtlCore.St.WAIT -> "Waiting for approval" to TideAttention
        CtlCore.St.OK -> "Applied" to TideDone
        CtlCore.St.NO -> "Declined" to TextSecondary
        CtlCore.St.REJ -> ("Not applied: " + if (h.dir == CtlCore.Dir.IN) CtlCore.ownerReason(h.why) else CtlCore.reason(h.why)) to TextSecondary
        else -> (if (h.dir == CtlCore.Dir.OUT) "Sent" else "") to TextSecondary
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(h.what, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = TextMain)
        Text("$who · ${atText(h.at)}", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        if (h.reason.isNotBlank()) Text("Why: ${h.reason}", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        if (h.applies.isNotBlank() && h.st != CtlCore.St.REJ && h.st != CtlCore.St.NO) Text("When: ${h.applies}", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        if (st.isNotEmpty()) Text(st, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

@Composable
private fun LevelSheet(a: Area, name: String, current: Level, onClose: () -> Unit, onSave: (Level) -> Unit) {
    var pick by rememberSaveable(a.key) { mutableStateOf(current.key) }
    HubSheet(onClose) { close ->
        SheetTitle(a.title, areaCovers(a))
        Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape).selectableGroup()) {
            RadioLine("Off", "$name can't change this. Changes of theirs still waiting are refused.", pick == Level.OFF.key) { pick = Level.OFF.key }
            HubDivider()
            RadioLine("Ask me first", "$name sends changes; you approve or decline each one.", pick == Level.ASK.key) { pick = Level.ASK.key }
            HubDivider()
            RadioLine("Change directly", "$name's changes apply without asking, each with a reason you see in History. The default while you're linked.", pick == Level.DIRECT.key) { pick = Level.DIRECT.key }
        }
        if (a == Area.ALARMS) SheetNote("Alarms still need Android's alarm and notification permissions on this phone.")
        if (a == Area.UNLOCK) SheetNote("Your own Unlock now never waits for ${mid(name)}.")
        TideButton("Save", Modifier.fillMaxWidth(), enabled = pick != current.key) { onSave(Level.of(pick)) }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

// ============================== my own alarms ==============================

@Composable
fun MyAlarmsPage(bottom: Dp, resume: Int) {
    val c = LocalContext.current
    Controls.version.intValue
    Alarms.version.intValue
    rememberTicker(30_000)
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val list = UserAlarms.list(c)
    val can = remember(resume, v) { UserAlarms.can(c) }
    PageColumn(bottom) {
        AlarmStatusCard(list, Alarms.on(c), can.exact, can.notify, can.fullScreen, whose = "your") {
            val pkgUri = Uri.parse("package:" + c.packageName)
            TideButton("Open settings", style = TideButtonStyle.SECONDARY) {
                runCatching {
                    when {
                        !can.notify -> c.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName))
                        !can.exact && Build.VERSION.SDK_INT >= 31 -> c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri))
                        !can.fullScreen && Build.VERSION.SDK_INT >= 34 -> c.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri))
                        else -> ctlToast(c, "Turn Alarms on in Settings → Alarms.")
                    }
                }
            }
        }
        HubCard {
            if (list.isEmpty()) Note("No alarms yet.")
            list.forEachIndexed { i, a ->
                if (i > 0) HubDivider()
                AlarmLine(a, by = if (a.by == ByWho.PARTNER) "Set by ${Sync.partnerName(c)}" else null, onToggle = { on -> UserAlarms.setOn(c, a.id, on); v++ }) { editing = a.id }
            }
            if (list.size < UserAlarmCore.MAX) {
                HubDivider()
                CtlRow(Glyph.PLUS, "Add alarm", onClickLabel = "Add an alarm") { editing = "" }
            }
        }
        Note("These ring at their time without a wake check. The morning wake check and its alarm stay as set in Alarms, and Bedtime never creates an alarm.")
    }
    editing?.let { id ->
        val a = list.firstOrNull { it.id == id }
        AlarmSheet(
            a,
            onClose = { editing = null },
            onSave = { na ->
                if (UserAlarms.put(c, na.copy(by = ByWho.SELF, setAt = Clock.ms()))) editing = null
                else ctlToast(c, "You have ${UserAlarmCore.MAX} alarms already.")
                v++
            },
            onDelete = a?.let { { UserAlarms.delete(c, it.id); editing = null; v++ } },
        )
    }
}

// ============================== my own limits and lock windows ==============================

@Composable
fun MyLimitsPage(bottom: Dp, resume: Int) {
    val c = LocalContext.current
    DayPlan.version.intValue
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val launcher = rememberLauncherApps(resume)
    val apps = launcher.orEmpty().filter { !Locks.never(c, it.first) }.map { AppMode(it.first, label = it.second) }
    var pickFor by rememberSaveable { mutableStateOf(false) }
    var limitFor by remember { mutableStateOf<AppLimit?>(null) }
    var windowFor by remember { mutableStateOf<LockWindow?>(null) }
    var removeWindow by remember { mutableStateOf<LockWindow?>(null) }
    val limits = DayPlan.limits(c)
    val windows = DayPlan.windows(c)
    val partner = Sync.partnerName(c)
    PageColumn(bottom) {
        SectionTitle("Daily app limits")
        HubCard {
            if (limits.isEmpty()) Note("No daily limits of your own.")
            limits.forEachIndexed { i, l ->
                if (i > 0) HubDivider()
                AppRuleRow(AppMode(l.pkg, label = l.label), "${l.min} min a day" + if (l.by == ByWho.PARTNER) " · set by $partner" else "") { limitFor = l }
            }
            HubDivider()
            CtlRow(Glyph.PLUS, "Add a daily limit", onClickLabel = "Add a daily app limit") { pickFor = true }
        }
        SectionTitle("Lock windows")
        HubCard {
            if (windows.isEmpty()) Note("No lock windows.")
            windows.forEachIndexed { i, w ->
                if (i > 0) HubDivider()
                CtlRow(Glyph.LOCK, WindowCore.text(w), if (w.by == ByWho.PARTNER) "Set by $partner" else null, onClickLabel = "Change lock window") { removeWindow = w }
            }
            HubDivider()
            CtlRow(Glyph.PLUS, "Add a lock window", onClickLabel = "Add a lock window") {
                windowFor = LockWindow(Db.newId(10), emptyList(), listOf(1, 2, 3, 4, 5), 9 * 60 , 13 * 60)
            }
        }
        Note("Limits reset at ${Limits.resetText()}. Your penalty limits stay as they are. Emergency unlock still works.")
    }
    removeWindow?.let { w ->
        GlassAlertDialog(
            onDismissRequest = { removeWindow = null },
            title = { Text("Lock window") },
            text = { Text(WindowCore.text(w)) },
            confirmButton = { GlassTextButton(style = TideButtonStyle.DANGER, onClick = { DayPlan.removeWindow(c, w.id); removeWindow = null; v++ }) { Text("Remove") } },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { removeWindow = null; windowFor = w }) { Text("Edit") } },
        )
    }
    if (pickFor) AppPickSheet(apps, multi = false, title = "Limit an app", onClose = { pickFor = false }) { list ->
        pickFor = false
        list.firstOrNull()?.let { limitFor = DayPlan.limitOf(c, it.pkg) ?: AppLimit(it.pkg, it.label, 30) }
    }
    limitFor?.let { l ->
        LimitSheet(l, exists = limits.any { it.pkg == l.pkg }, onClose = { limitFor = null },
            onSave = { m -> if (DayPlan.putLimit(c, l.copy(min = m, by = ByWho.SELF, setAt = Clock.ms()))) limitFor = null else ctlToast(c, "Too many limits."); v++ },
            onRemove = { DayPlan.removeLimit(c, l.pkg); limitFor = null; v++ })
    }
    windowFor?.let { w ->
        WindowSheet(w, apps, onClose = { windowFor = null }) { nw ->
            if (DayPlan.putWindow(c, nw.copy(by = ByWho.SELF, setAt = Clock.ms()))) windowFor = null else ctlToast(c, "Too many lock windows.")
            v++
        }
    }
}
