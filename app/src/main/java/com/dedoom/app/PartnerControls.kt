package com.dedoom.app

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.builtins.ListSerializer

/*
 * Partner controls (rules in ControlsCore.kt, this phone's side in Controls.kt).
 *
 * Partner › Manage their phone: what I may manage on my partner's phone, area by area, as their phone allows it
 * (nothing until they choose), and the exceptions. Every change needs a reason, which they see with it; it shows
 * Waiting for their phone, Waiting for approval, Applied (and when it applies) or Not applied (and why).
 *
 * Partner › Partner link › Permissions: what my partner may manage on mine (Off, Ask first or Direct per area,
 * revocable at any time), the changes waiting for my approval, and a history of who changed what, why, and
 * when it applies.
 */

internal fun ctlToast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()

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
internal fun areaCovers(a: Area): String = when (a) {
    Area.NIGHT -> "Tonight's cutoff, turning it on now or off tonight, the weekly plan, when the lock ends and which apps are locked."
    Area.BEDTIME -> "Bedtime and wake times, day by day. Never alarms or the wake check."
    Area.ALARMS -> "Adding, editing, turning on or off your de-doom alarms."
    Area.WORKOUT -> "Days, times, exercises, sets and amounts, and moving, swapping or excusing one workout."
    Area.STUDY -> "Study and school days and times, the study goal, pausing and resuming."
    Area.LIMITS -> "Daily app limits and lock windows."
    Area.EXCEPTIONS -> "Exam nights, sick day or out today, skipping or moving one routine, extra app time."
    Area.UNLOCK -> "A temporary unlock with a duration and a reason. Your own Unlock now always stays."
}

internal fun stateTone(s: CtlCore.State): FrostTone = when (s) {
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

internal val ctlGroupsSer = ListSerializer(DayGroup.serializer())

/** A hub row with an optional time pill (the Night Lock row), dimmed when not allowed. */
@Composable
internal fun CtlRow(
    g: Glyph,
    title: String,
    sub: String? = null,
    pill: String? = null,
    value: String? = null,
    valueColor: Color = Pal.attention,
    dim: Boolean = false,
    onClickLabel: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    val small = LocalInGroup.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (small) 50.dp else 56.dp)
            .then(
                // Only shown, nothing to open: read as one item.
                if (onClick == null) Modifier.semantics(mergeDescendants = true) {}
                else Modifier
                    .touchGlassPress(source)
                    .clickable(interactionSource = source, indication = null, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick),
            )
            .padding(start = 22.dp, end = 18.dp, top = if (small) 7.dp else 10.dp, bottom = if (small) 7.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (pill != null) 10.dp else if (small) 12.dp else 16.dp),
    ) {
        FrostIcon(g, size = if (small) 22.dp else 24.dp, ink = if (dim) Pal.dim else Pal.text)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = rowStyle(small), fontWeight = FontWeight.SemiBold, color = if (dim) subInk() else titleInk())
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = subInk())
        }
        if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor, maxLines = 1)
        if (pill != null) {
            Text(
                pill,
                Modifier.frostFace(CircleShape, FrostTone.ICE).padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
                color = Pal.text,
            )
        }
        // Without an arrow the pill still lines up with the rows around it.
        if (onClick != null) TideChevron() else Spacer(Modifier.width(18.dp))
    }
}

/** The partner's name inside a sentence ("your partner", never "Your partner"). */
internal fun mid(name: String) = if (name == Roles.PARTNER) Roles.PARTNER_MID else name

// ============================== Manage their phone ==============================

private enum class ExcSheet { EXAM, OUT, ONCE, EXTRA, UNLOCK }

/** Manage their phone: every setting of theirs I may change, and the changes I sent. */
@Composable
fun PartnerControlsPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    Controls.version.intValue
    PartnerLocks.version.intValue
    rememberTicker(30_000)
    val name = Sync.partnerName(c)
    val who = ownerName()
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    var sheet by rememberSaveable { mutableStateOf<ExcSheet?>(null) }
    val w = if (linkState(c) == LinkState.LINKED) Sync.partner(c) else null
    PageColumn(bottom) {
        if (linkedWire() == null || w == null) return@PageColumn
        val offer = w.ctl
        val perms = CtlCore.perms(offer?.perms.orEmpty())
        fun lv(a: Area) = CtlCore.level(perms, a)
        if (offer == null) TideNote("$name's phone needs the latest de-doom before you can change its settings. App locks and extra time work already.")
        else if (perms.isEmpty()) TideNote("$name turned off everything you could manage. They can turn it on again on their phone, under Partner › Partner link › Permissions.")
        val open0 = Controls.sentHere(c).filter { it.open }
        /** What is set now, as far as their phone sent it; then how a change of mine goes. */
        fun sub(a: Area, now: String = "") = when {
            offer == null -> "Needs the latest de-doom"
            lv(a) == Level.OFF -> "Not allowed"
            lv(a) == Level.ASK -> listOf(now, "Ask first").filter { it.isNotEmpty() }.joinToString(" · ")
            else -> now.ifEmpty { Level.DIRECT.title }
        }
        fun pending(a: Area) = open0.count { it.edit.area == a.key }.takeIf { it > 0 }?.let { "$it pending" }
        val row = @Composable { a: Area, title: String, now: String, p: Page ->
            CtlRow(areaGlyph(a), title, sub(a, now), value = pending(a), dim = lv(a) == Level.OFF, onClickLabel = "Open $title") { open(p) }
        }
        val s = PartnerStatus.read(c, w, Clock.ms())
        val v0 = offer?.view
        val excOff = lv(Area.EXCEPTIONS) == Level.OFF
        SectionList(listOf(
            Group("Locks") {
                row(Area.NIGHT, "Night Lock", when (s.night.state) {
                    PartnerDash.Lamp.ACTIVE -> "On · Ends by ${Night.fmtTime(s.night.ends)}"
                    PartnerDash.Lamp.SCHEDULED -> "Off · Starts at ${Night.fmtTime(s.night.start)}"
                    PartnerDash.Lamp.OFF -> "Off tonight"
                    PartnerDash.Lamp.UNKNOWN -> PartnerDash.WAITING
                }, Page.CTL_NIGHT)
                HubDivider()
                val g = w.locks
                val waiting = PartnerLocks.sentHere(c).count { it.open }
                CtlRow(
                    Glyph.LOCK, "App locks",
                    when {
                        g == null -> "Not shared with you now"
                        g.all -> "Lock or allow specific apps"
                        else -> "${g.apps.size} app${if (g.apps.size == 1) "" else "s"} shared"
                    },
                    value = if (waiting > 0) "$waiting pending" else null, dim = g == null, onClickLabel = "Open app locks",
                ) { open(Page.MANAGE_APP_LOCKS) }
                HubDivider()
                row(Area.LIMITS, "App limits & lock windows", v0?.limits?.let { l ->
                    if (l.limits.isEmpty() && l.windows.isEmpty()) "None set"
                    else listOfNotNull(
                        l.limits.size.takeIf { it > 0 }?.let { "$it daily limit${if (it == 1) "" else "s"}" },
                        l.windows.size.takeIf { it > 0 }?.let { "$it lock window${if (it == 1) "" else "s"}" },
                    ).joinToString(" · ")
                }.orEmpty(), Page.CTL_LIMITS)
            },
            Group("Bedtime and alarms") {
                row(Area.BEDTIME, "Bedtime & wake", v0?.bed?.let(SchedCore::summary).orEmpty(), Page.CTL_BEDTIME)
                HubDivider()
                row(Area.ALARMS, "Alarms", when (s.alarm.state) {
                    PartnerDash.Ring.SET -> "${SchedCore.fmt(s.alarm.at!!.hour * 60 + s.alarm.at.minute)} · ${s.alarm.alarm!!.days.let { if (it.isEmpty()) "Once" else SchedCore.daysText(it) }}"
                    PartnerDash.Ring.OFF -> "Alarms off"
                    PartnerDash.Ring.NONE -> "None set"
                    PartnerDash.Ring.NONE_SENT -> "None besides the wake alarm"
                    PartnerDash.Ring.NOT_SHARED -> ""
                }, Page.CTL_ALARMS)
            },
            Group("Workout and study") {
                row(Area.WORKOUT, "Workout plans", v0?.workout?.let { SchedCore.summary(it.groups) }.orEmpty(), Page.CTL_WORKOUT)
                HubDivider()
                row(Area.STUDY, "Study & school", v0?.study?.let { if (it.pausedStudy) "Study paused" else SchedCore.summary(it.study) }.orEmpty(), Page.CTL_STUDY)
            },
            Group("Routine exceptions") {
                listOf(
                    Triple(Glyph.CLOCK, "Skip or move a routine", ExcSheet.ONCE),
                    Triple(Glyph.SCHOOL, "Exam night", ExcSheet.EXAM),
                    Triple(Glyph.THERMO, "Sick day or out today", ExcSheet.OUT),
                ).forEachIndexed { i, (g, t, s) ->
                    if (i > 0) HubDivider()
                    CtlRow(g, t, if (lv(Area.EXCEPTIONS) != Level.DIRECT) sub(Area.EXCEPTIONS) else null, value = if (i == 0) pending(Area.EXCEPTIONS) else null, dim = excOff, onClickLabel = "Open $t") { sheet = s }
                }
            },
            Group("Unlock $who's phone") {
                PartnerGive { v++ }
                HubDivider()
                CtlRow(Glyph.GRID, "More of an app's daily limit", sub(Area.EXCEPTIONS, "For one app, today"), dim = excOff, onClickLabel = "Open more of an app's daily limit") { sheet = ExcSheet.EXTRA }
                HubDivider()
                val until = v0?.unlockUntil ?: 0
                CtlRow(
                    Glyph.BOLT, "Emergency unlock",
                    sub(Area.UNLOCK, if (until > Clock.ms()) "Unlocked until ${Night.fmtTime(until)}" else ""),
                    value = pending(Area.UNLOCK), dim = lv(Area.UNLOCK) == Level.OFF, onClickLabel = "Open emergency unlock",
                ) { sheet = ExcSheet.UNLOCK }
            },
        ), bottom) {
            val waiting = open0.size + PartnerLocks.sentHere(c).count { it.open }
            HubRow(
                Glyph.HISTORY, "Changes you sent", sub = "Applied, pending, declined and failed",
                value = if (waiting > 0) "$waiting pending" else null, valueColor = waitingInk(), onClickLabel = "Open changes you sent",
            ) { open(Page.CTL_SENT) }
        }
        TideNote("Every change of a setting needs a reason; ${mid(name)} sees it with the change. One-off changes never rewrite the weekly plan and never add penalties.")
    }
    if (w?.ctl != null) when (sheet) {
        ExcSheet.EXAM -> ExamCtlSheet(w, name) { sheet = null }
        ExcSheet.OUT -> OutCtlSheet(w, name) { sheet = null }
        ExcSheet.ONCE -> OnceCtlSheet(w, name) { sheet = null }
        ExcSheet.EXTRA -> ExtraCtlSheet(w, name) { sheet = null }
        ExcSheet.UNLOCK -> UnlockCtlSheet(w, name) { sheet = null }
        null -> {}
    }
}

/** One change I sent: what, when, the reason, where it stands, and when it applies (or why not). */
@Composable
internal fun SentLine(s: SentCtl, name: String) {
    val c = LocalContext.current
    val st = CtlCore.state(s, Sync.deliveredUpTo(c))
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(s.what, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Pal.text)
            FrostBadge(st.title, stateTone(st))
        }
        Text("You · ${atText(s.edit.at)}" + if (s.edit.reason.isNotBlank()) " · Reason: ${s.edit.reason}" else "", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        val why = s.gone.ifEmpty { s.ack?.why.orEmpty() }
        when (st) {
            CtlCore.State.APPLIED -> Text(
                "Applies: " + (s.ack?.applies?.ifEmpty { null } ?: CtlCore.applies(s.edit.op, s.edit.d, Rules.activityDay(), Night.now())),
                style = MaterialTheme.typography.bodyMedium, color = Pal.done,
            )
            CtlCore.State.DECLINED -> Text("$name declined it. Nothing changed.", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            CtlCore.State.NOT_APPLIED -> Text("Not applied: ${CtlCore.reason(why, s.edit.area)}.", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            else -> Text(
                "Would apply: " + CtlCore.applies(s.edit.op, s.edit.d, Rules.activityDay(), Night.now()),
                style = MaterialTheme.typography.bodyMedium, color = Pal.dim,
            )
        }
    }
}
