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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.builtins.ListSerializer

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
internal fun SentLine(s: SentCtl, name: String) {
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
