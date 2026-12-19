@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Sub-pages opened from the tabs or the header (the bottom bar stays at four tabs). */
enum class Page(val title: String) {
    SETUP("Permissions & setup"),
    NIGHT("Night Lock"),
    ROUTINES("Routines"),
    SITES("Blocked websites"),
    TESTS("Test tools"),
    PARTNER("Partner"),
    ME("My rules"),
    LINK("Partner link"),
    LINK_JOIN("Join your partner"),
    PENALTIES("My penalty list"),
    WORKOUT("Workout"),
    STUDY("Study"),
    FITNESS("Fitness test"),
    PRIVACY("Privacy"),
    ACCOUNT("Account & backup"),
    LOCK_PREVIEW("Lock screen (test build)"),
    GAMES("Games"),
    ALWAYS_OPEN("Always open"),
    SCHEDULE("Schedule"),
    SCHEDULE_WORKOUT("Workout schedule"),
    SCHEDULE_SLEEP("Sleep schedule"),
    SCHEDULE_SCHOOL("School schedule"),
    SCHEDULE_STUDY("Study schedule"),
    WEEK_PREVIEW("Week preview"),
    REQUEST("Request details"),
    MY_APP_USAGE("My app usage"),
    SHARE_APP_TIME("Share my app time"),
    PARTNER_APP_TIME("Partner app time"),
    SHARE_APP_LOCKS("Share usage and app locks"),
    MANAGE_APP_LOCKS("Manage app locks"),
    BEDTIME("Bedtime"),
    CONTROLS("Partner controls"),
    CTL_PERMISSIONS("Permissions"),
    CTL_NIGHT("Night Lock"),
    CTL_BEDTIME("Bedtime & wake"),
    CTL_ALARMS("Alarms"),
    CTL_WORKOUT("Workout plans"),
    CTL_STUDY("Study & school"),
    CTL_LIMITS("App limits"),
    MY_ALARMS("My alarms"),
    MY_LIMITS("App limits & lock windows"),
}

private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
private fun dayLabel(s: String): String {
    val d = runCatching { LocalDate.parse(s) }.getOrNull() ?: return s
    val today = Clock.today()
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> d.format(dayFmt)
    }
}

private fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()

// ============================== small building blocks ==============================

@Composable
fun PageColumn(bottom: Dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Composable
fun Btn(text: String, modifier: Modifier = Modifier, filled: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    // Frosted: glossy mint when filled, iced glass otherwise (see TideButton).
    TideButton(text, modifier, style = if (filled) TideButtonStyle.PRIMARY else TideButtonStyle.SECONDARY, enabled = enabled, onClick = onClick)
}

@Composable
fun Buttons(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/**
 * A status line that comes and goes (working, done, an error) without the page jumping: it fades in
 * and out and the space eases open or closed. Empty [text] shows nothing.
 */
@Composable
fun NoteSlot(text: String, color: Color = TextSecondary) {
    // Kept while folding away, so the words don't vanish before the space closes.
    val last = remember { arrayOf(text to color) }
    if (text.isNotEmpty()) last[0] = text to color
    androidx.compose.animation.AnimatedVisibility(
        visible = text.isNotEmpty(),
        enter = androidx.compose.animation.fadeIn(tween(Motion.SWAP)) +
            androidx.compose.animation.expandVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
        exit = androidx.compose.animation.fadeOut(tween(Motion.SWAP * 2 / 3)) +
            androidx.compose.animation.shrinkVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
    ) {
        Swap(last[0], Modifier.fillMaxWidth(), key = { it.first }) { (t, col) -> Note(t, col) }
    }
}

@Composable
fun Note(text: String, color: Color = TextSecondary) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = color,
    )
}

/** Tappable warm banner, used for "needs your attention". */
@Composable
fun Banner(title: String, text: String, tint: Color = Accent, action: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tint.copy(alpha = 0.14f))
            .border(1.dp, tint.copy(alpha = 0.45f), shape)
            .clickable(onClickLabel = action, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        Text("$action ›", style = MaterialTheme.typography.labelLarge, color = tint, fontWeight = FontWeight.SemiBold)
    }
}

/** Asks for a typed reason (appeals, sick days, unlocks…). */
@Composable
fun ReasonDialog(
    title: String,
    info: String,
    confirm: String,
    onDismiss: () -> Unit,
    extra: (@Composable ColumnScope.() -> Unit)? = null,
    onSend: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(info, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                extra?.invoke(this)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(300) },
                    label = { Text("Reason") },
                    minLines = 2,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            GlassTextButton(onClick = { onSend(text) }, enabled = text.trim().length >= 3) { Text(confirm) }
        },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CheckRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FrostCheck(checked, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) TextMain else TextSecondary)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
    }
}

private fun pickTime(c: Context, initial: Int, onPick: (Int) -> Unit) = showTimePicker(c, initial, onPick)

// ============================== Today ==============================
// Today lives in Today.kt (commitments first, then app time left).

@Composable
private fun Chevron() = TideChevron()

fun ago(t: Long): String {
    val m = (Clock.ms() - t) / 60_000
    return when {
        t == 0L -> "never"
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        else -> "${m / 1440} days ago"
    }
}

// ============================== Partner ==============================
// Partner reviews, in the Tide style. Role text only: no one's own name is shown here.

/**
 * The partner's details under the Partner hub's requests and app time (0.3.11): what is on now, today
 * at a glance, extra time, their penalties, their last days, fitness tests and reporting a break, as on
 * the Partner page before. The link status and the reviews are at the top of the hub (PartnerHub.kt).
 */
@Composable
internal fun ColumnScope.PartnerDetails(w: Wire, changed: () -> Unit) {
    val c = LocalContext.current
    var reporting by remember { mutableStateOf(false) }
    var giving by rememberSaveable { mutableStateOf(false) }
    val l = w.live
    val now = Clock.ms()

    // Right now: Night Lock, Lock Guard and Quick passes together (image 03).
    SectionTitle("Right now")
    HubCard {
        NowRow(Glyph.MOON, "Night Lock", if (l.night) "On" else "Off", if (l.night) TideDone else TextSecondary)
        HubDivider()
        NowRow(Glyph.SHIELD, "Lock Guard", if (w.guardOn) "On" else "Off", if (w.guardOn) TideDone else TideBad)
        HubDivider()
        val left = (Night.MAX_PASSES - l.passesUsed).coerceAtLeast(0)
        NowRow(Glyph.BOLT, "Quick passes", "$left left" + if (!l.night) " tonight" else "", TextMain)
    }
    val extra = buildList {
        if (l.studying) add("Studying now")
        if (w.unlockUntil > now) add("Unlocked until ${Night.fmtTime(w.unlockUntil)}")
        if (w.examTonight >= 0) add("Exam night until ${Night.fmtMin(w.examTonight)}")
        if (now - Sync.lastSync(c) > 6 * 3600_000L) add("No update for a while: the phone may be off, or the app was stopped.")
    }
    if (extra.isNotEmpty()) Note(extra.joinToString(" · "))

    // Today: wake check, workout and study in one compact list.
    SectionTitle("Today")
    HubCard {
        val wakeOk = l.wake.contains("on time", true) || l.wake.contains("done", true)
        TodayLine(
            if (l.wake.isEmpty()) Glyph.SUN else if (wakeOk) Glyph.CHECK else Glyph.CLOCK,
            if (wakeOk) FrostTone.DONE else FrostTone.NEUTRAL,
            "Wake check", l.wake.ifEmpty { "Not yet" }.replaceFirstChar { it.uppercase() },
        )
        if (l.college.isNotEmpty()) {
            HubDivider()
            val ok = l.college.contains("arrived", true) || l.college.contains("on time", true)
            TodayLine(if (l.college.contains("unverified", true)) Glyph.QUESTION else if (ok) Glyph.CHECK else Glyph.SCHOOL, if (ok) FrostTone.DONE else FrostTone.NEUTRAL, "College", l.college.replaceFirstChar { it.uppercase() })
        }
        HubDivider()
        TodayLine(if (l.workoutDone) Glyph.CHECK else Glyph.BARBELL, if (l.workoutDone) FrostTone.DONE else FrostTone.NEUTRAL, "Workout", if (l.workoutDone) "Done" else "Open")
        HubDivider()
        TodayLine(if (l.studyDone) Glyph.CHECK else Glyph.BOOK, if (l.studyDone) FrostTone.DONE else FrostTone.NEUTRAL, "Study", if (l.studyDone) "Done" else "${l.studyMin} min")
    }

    // Give extra time: its own row, the existing flow (Sync.grant).
    HubCard {
        val g = Sync.grantsGiven(c).lastOrNull()
        val end = g?.let { it.at + it.minutes * 60_000L } ?: 0L
        HubRow(
            Glyph.HOURGLASS, "Give extra time",
            sub = g?.let { "Last: ${it.minutes} min at ${Night.fmtTime(it.at)}" + if (end > now) " · ${Night.fmtWait(end - now)} left" else "" },
            onClickLabel = "Give extra time",
        ) { giving = true }
    }

    // their penalties
    val pens = w.penalties.filter { it.endedEarlyAt == 0L && (!it.accepted || it.until > now) }
    if (pens.isNotEmpty()) {
        val ended = Db.getList(c, Db.K_END_EARLY, EndEarly.serializer()).map { it.penaltyId }.toSet()
        TideGroup("Their penalties") {
            pens.forEachIndexed { i, p ->
                if (i > 0) TideDivider()
                val status = when {
                    p.id in ended -> "Ending early…"
                    !p.accepted -> "Waiting for them to accept (starts by itself at ${Night.fmtTime(p.pickedAt + Penalties.AUTO_ACCEPT_MS)})"
                    else -> "On until ${Night.fmtDayTime(Night.fromMillis(p.until))}"
                }
                TideRow(p.option.label, subtitle = status)
                if (p.accepted && p.id !in ended) {
                    TideButtons { TideButton("End early", style = TideButtonStyle.SECONDARY) { Sync.endEarly(c, p.id); changed() } }
                }
            }
        }
        Note("You can end a penalty early, never make it longer.")
    }

    // Recent days: a short line each, opened in place (image 04).
    if (w.days.isNotEmpty()) {
        SectionTitle("Recent days")
        HubCard {
            w.days.take(7).forEachIndexed { i, d ->
                if (i > 0) HubDivider()
                RecentDay(d)
            }
        }
        Note("Unverified means no check-in. It isn't a broken rule.")
    }

    // Reporting stays separate and manual.
    HubCard {
        HubRow(Glyph.CROSS, "Report a break", sub = "For things the app can't see. They can appeal.", onClickLabel = "Report a break") { reporting = true }
    }

    if (w.fitness.isNotEmpty()) {
        TideGroup("Their fitness tests") {
            w.fitness.takeLast(6).reversed().forEachIndexed { i, f ->
                if (i > 0) TideDivider()
                TideInfoRow(f.month, "${f.pushups} push-ups · ${f.squats} squats · ${f.jogMin} min jog")
            }
        }
    }

    if (giving) GiveExtraSheet(onClose = { giving = false }, changed)
    if (reporting) {
        var rule by remember { mutableStateOf(Rule.APP_OFF) }
        var yesterday by remember { mutableStateOf(false) }
        ReasonDialog(
            "Report a break",
            "It shows as a broken rule on their phone. They can appeal.",
            "Report",
            onDismiss = { reporting = false },
            extra = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Rule.entries.forEach { r -> SelectPill(r.title, rule == r, { rule = r }) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SelectPill("Today", !yesterday, { yesterday = false })
                    SelectPill("Yesterday", yesterday, { yesterday = true })
                }
            },
        ) { note ->
            val d = Rules.activityDay().let { if (yesterday) it.minusDays(1) else it }
            Sync.report(c, d, rule, note)
            reporting = false
            changed()
        }
    }
}

/** Partner card head: an initial on frosted glass, the name and a status line. */
@Composable
internal fun PartnerHead(name: String, status: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(52.dp).frostFace(CircleShape, FrostTone.ICE), contentAlignment = Alignment.Center) {
            Text(name.take(1).uppercase(), Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TideText)
        }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = TideText)
            Text(status, style = MaterialTheme.typography.bodyMedium, color = TideDim)
        }
    }
}

/** A request's head: a glyph on a frosted tile, what is asked and the details. */
@Composable
private fun RequestHead(g: Glyph, title: String, detail: String, note: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FrostGlyph(g, size = 48.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TideText)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = TideDim)
            if (note != null) Text(note, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = TideDim)
        }
    }
}

/** Penalties are never picked automatically: the reviewer chooses from the other's own list. */
@Composable
internal fun PickCard(w: Wire, b: Break, changed: () -> Unit) {
    val c = LocalContext.current
    var chosen by remember(b.id, b.status) { mutableStateOf(setOf<String>()) }
    // A denied emergency unlock: one at most, also when an older version stored 3.
    val max = EmergencyPenalty.limit(b.id, b.needed)
    TideGroup(null, tint = TideBad) {
        TideInfoRow(
            "${b.rule.title} · ${dayLabel(b.day)}",
            b.detail.ifEmpty { "Rule broken" },
            note = when {
                // A denied emergency unlock (id UNLOCK_...) allows one penalty at most; otherwise it was an appeal.
                b.status == BStatus.DENIED && EmergencyPenalty.isDenial(b.id) ->
                    "Not an emergency: their streak is lost. You may pick one penalty from their list. It lasts 24 hours."
                b.status == BStatus.DENIED -> "Appeal denied. Pick up to $max from their list."
                else -> "Pick up to $max from their list. Each lasts 24 hours. Nothing is picked for you."
            },
        )
        if (w.options.isEmpty()) {
            TideDivider()
            TideNote("They haven't written their penalty list yet.")
            return@TideGroup
        }
        w.options.forEach { o ->
            TideDivider()
            val on = o.id in chosen
            TideCheckRow(o.label, o.type.title.takeIf { it != o.label }, on, enabled = on || chosen.size < max) {
                chosen = if (it) chosen + o.id else chosen - o.id
            }
        }
        TideButtons {
            TideButton(
                if (chosen.isEmpty()) "Pick at least one" else "Give ${chosen.size} penalt${if (chosen.size == 1) "y" else "ies"}",
                enabled = chosen.isNotEmpty(),
            ) {
                Sync.pick(c, b.id, chosen.toList().take(max))
                changed()
            }
        }
    }
}

@Composable
private fun TideCheckRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FrostCheck(checked, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) TideText else TideDim)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TideDim)
        }
    }
}

@Composable
internal fun AppealCard(b: Break, changed: () -> Unit) {
    val c = LocalContext.current
    TideGroup(null, tint = TideAttention) {
        TideInfoRow("${Roles.PARTNER} appealed · ${b.rule.title} · ${dayLabel(b.day)}", "“${b.appeal}”", note = b.detail)
        TideButtons {
            TideButton("Accept: no penalty") { Sync.decide(c, b.id, true); changed() }
            TideButton("Deny: you pick up to 3", style = TideButtonStyle.SECONDARY) { Sync.decide(c, b.id, false); changed() }
        }
    }
}

/** Give the partner extra time now: their night and study locks open for a while. Penalties stay. */
@Composable
private fun GiveExtraSheet(onClose: () -> Unit, changed: () -> Unit) {
    val c = LocalContext.current
    var mins by rememberSaveable { mutableIntStateOf(15) }
    HubSheet(onClose) { close ->
        SheetTitle("Give extra time", "Opens their night and study locks now")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 60).forEach { m -> TideSelect("$m min", m == mins, { mins = m }, Modifier.weight(1f)) }
        }
        SheetNote("Penalties stay on. The locks come back by themselves.")
        TideButton("Give $mins min", Modifier.fillMaxWidth()) { Sync.grant(c, mins); changed(); close() }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

/** One "Right now" line: glyph, title and its state on the right. */
@Composable
private fun NowRow(g: Glyph, title: String, value: String, color: Color) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 22.dp, end = 22.dp, top = 10.dp, bottom = 10.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FrostIcon(g, size = 24.dp)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = color)
    }
}

/** One compact Today line: a glyph tile, the routine and its state. */
@Composable
private fun TodayLine(g: Glyph, tone: FrostTone, title: String, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 22.dp, top = 8.dp, bottom = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FrostGlyph(g, tone = tone, size = 34.dp)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = TextMain)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = if (tone == FrostTone.DONE) TideDone else TextSecondary)
    }
}

/** What a past day's workout was: done (with what), still open today, or not done. */
private fun workoutWord(d: DayResult, today: Boolean): String = when {
    d.workout.startsWith("done") -> "Done" + d.workout.removePrefix("done").let { if (it.isNotBlank()) " ·" + it.removePrefix(" ·") else "" }
    today -> "Pending"
    else -> "Not done"
}

/** A day of the partner's: one short summary line; tapped, the details open in place in two columns. */
@Composable
private fun RecentDay(d: DayResult) {
    var open by rememberSaveable(d.day) { mutableStateOf(false) }
    val today = d.day == Rules.activityDay().toString()
    val wake = d.wake.ifEmpty { null }?.let { if (it == "now") "Now" else it.replaceFirstChar { ch -> ch.uppercase() } }
    val study = d.study.removeSuffix(" ✓").ifEmpty { null }
    val summary = buildList {
        if (d.sick) add("Sick day")
        if (d.exam) add("After exam night")
        wake?.let { add("Wake ${it.lowercase()}") }
        add("Workout " + workoutWord(d, today).substringBefore(" ·").lowercase())
        study?.let { add("Study $it") }
    }.joinToString(" · ")
    val source = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .touchGlassPress(source)
                .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = if (open) "Hide details" else "Show details") { open = !open }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .padding(start = 22.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(dayLabel(d.day), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, maxLines = if (open) 3 else 1, overflow = TextOverflow.Ellipsis)
            }
            FrostArrow(if (open) FrostArrowDir.UP else FrostArrowDir.DOWN, size = 16.dp)
        }
        androidx.compose.animation.AnimatedVisibility(open) {
            val cells = buildList {
                add("Wake check" to (wake ?: "No alarm"))
                if (d.college.isNotEmpty()) add("College" to d.college.replaceFirstChar { it.uppercase() })
                add("Workout" to workoutWord(d, today))
                add("Study" to (study?.let { it + if (d.study.endsWith("✓")) " · done" else "" } ?: "Not a study day"))
                if (d.sick) add("Sick day" to "Rules didn't count")
                if (d.exam) add("Exam night" to "No wake or college check")
            }
            Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                cells.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { (k, v) ->
                            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                                Text(k, style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                                Text(v, style = MaterialTheme.typography.bodyLarge, color = if (v == "Unverified") TextSecondary else TextMain)
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
internal fun RequestCard(r: Request, changed: () -> Unit) {
    val c = LocalContext.current
    val practice = Rules.inPractice(c)
    TideGroup(null, tint = if (r.instant) TideAttention else TideAccent) {
        when {
            r.isMoreTime -> {
                val what = if (r.more == Request.MORE_NIGHT) "the night lock" else "${r.label} (daily limit used up)"
                RequestHead(
                    Glyph.HOURGLASS,
                    "More time",
                    "${r.minutes} min · $what",
                    note = listOfNotNull(
                        r.reason.takeIf { it.isNotBlank() }?.let { "“$it”" },
                        "Asked at ${Night.fmtTime(r.at)}. Locked until you answer.",
                    ).joinToString("\n"),
                )
                TideButtons {
                    TideButton("✓ Allow ${r.minutes} min", onClickLabel = "Allow ${r.minutes} more minutes") { Sync.decide(c, r.id, true); changed() }
                    TideButton("Decline", style = TideButtonStyle.SECONDARY, onClickLabel = "Decline, keep it locked") { Sync.decide(c, r.id, false); changed() }
                }
                TideNote("Declining has no penalty. It stays locked.")
            }
            r.kind == RKind.UNLOCK && r.instant -> {
                RequestHead(
                    Glyph.SHIELD,
                    "${Roles.PARTNER} used an emergency unlock",
                    "${r.minutes} min, already open · ${Night.fmtDayTime(Night.fromMillis(r.at))}",
                    note = "“${r.reason}”\nWas it an emergency?",
                )
                TideButtons {
                    TideButton("Yes, it was") { Sync.decide(c, r.id, true); changed() }
                    TideButton(
                        when {
                            practice -> "No (practice week: no penalty)"
                            Sync.partner(c)?.options.isNullOrEmpty() -> "No: streak lost"
                            else -> "No: streak lost, you may pick one penalty"
                        },
                        style = TideButtonStyle.SECONDARY,
                    ) { Sync.decide(c, r.id, false); changed() }
                }
                if (!practice) TideNote(
                    if (Sync.partner(c)?.options.isNullOrEmpty()) "Say no and their streak is lost. Their penalty list is empty, so no penalty."
                    else "Say no and you may pick one penalty from their list. Nothing is picked for you.",
                )
            }
            else -> {
                val what = when (r.kind) {
                    RKind.SICK -> "Sick day (${dayLabel(r.day)})"
                    RKind.UNLOCK -> "Emergency unlock, ${r.minutes} min"
                    RKind.EXAM -> "Exam night before ${dayLabel(r.day).lowercase()}"
                }
                RequestHead(
                    when (r.kind) { RKind.SICK -> Glyph.THERMO; RKind.EXAM -> Glyph.SCHOOL; RKind.UNLOCK -> Glyph.SHIELD },
                    "${Roles.PARTNER} asks", what, note = "“${r.reason}”",
                )
                TideButtons {
                    if (r.kind == RKind.EXAM) {
                        TideButton("Approve and pick bedtime") {
                            pickTime(c, 60) { m ->
                                // A one-night cutoff: from 9:00 pm to 9:00 am only.
                                if (CutoffWindow.allowed(m)) { Sync.decide(c, r.id, true, m); changed() } else toast(c, CutoffWindow.TEXT)
                            }
                        }
                    } else {
                        TideButton("Approve") { Sync.decide(c, r.id, true); changed() }
                    }
                    TideButton("Deny", style = TideButtonStyle.SECONDARY) { Sync.decide(c, r.id, false); changed() }
                }
            }
        }
    }
}

// ============================== Me ==============================

@Composable
fun MePage(bottom: Dp) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(5_000)
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed: () -> Unit = { v++ }
    var appealing by remember { mutableStateOf<Break?>(null) }
    var dialog by remember { mutableStateOf<RKind?>(null) }
    val now = Clock.ms()

    var info by rememberSaveable { mutableStateOf<String?>(null) }
    var breakOpen by rememberSaveable { mutableStateOf<String?>(null) }
    PageColumn(bottom) {
        // Streak and practice week, compact (image 02); the rules behind them are unchanged.
        HubCard {
            val streak = Rules.streak(c)
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Streak", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                Text("$streak ${if (streak == 1) "day" else "days"} in a row", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TextMain)
                Text("7 days: bonus hour · 14 days: skip pass", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            }
            if (Rules.inPractice(c)) {
                HubDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Practice week", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
                        FrostBadge("Active", FrostTone.DONE)
                    }
                    Text(
                        if (Link.paired(c)) "Until ${Night.fmtDayTime(Night.fromMillis(Rules.practiceUntil(c)))}" else "Until you link with your partner",
                        style = MaterialTheme.typography.bodyLarge, color = TideDone,
                    )
                    Text("Breaks are logged. No penalties.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                }
            }
            HubDivider()
            CountRow("Bonus hours", Rules.bonusHours(c)) { info = "bonus" }
            HubDivider()
            CountRow("Skip passes", Rules.skipPasses(c)) { info = "skip" }
            if (Rules.unlockActive(c)) {
                HubDivider()
                CountRow("Unlocked", null, value = "Until ${Night.fmtTime(Rules.unlockUntil(c))}") { }
            }
        }

        // Broken rules, the last two weeks, right under it.
        val breaks = Rules.breaks(c).filter { now - it.at < 14 * Penalties.DAY_MS }.sortedByDescending { it.at }
        HubCard {
            Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Broken rules", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
                Text("Last 2 weeks", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            }
            if (breaks.isEmpty()) Note("No broken rules.")
            breaks.forEach { b ->
                HubDivider()
                BreakRow(b) { breakOpen = b.id }
            }
        }

        val waiting = Penalties.waiting(c)
        val active = Penalties.active(c)
        if (waiting.isNotEmpty() || active.isNotEmpty()) {
            GroupCard("My penalties") {
                waiting.forEachIndexed { i, p ->
                    if (i > 0) InsetDivider()
                    ListRow(p.option.label, subtitle = "Starts by itself at ${Night.fmtTime(p.pickedAt + Penalties.AUTO_ACCEPT_MS)}", subtitleColor = Bad)
                    Buttons { Btn("Accept penalty") { Penalties.accept(c, p.id); changed() } }
                }
                active.forEachIndexed { i, p ->
                    if (i > 0 || waiting.isNotEmpty()) InsetDivider()
                    ListRow(p.option.label, subtitle = "On until ${Night.fmtDayTime(Night.fromMillis(p.until))}")
                }
            }
        }

        // Emergency unlock stays here, separate from the requests on Partner (it opens at once and is
        // judged later). Sick days, exam nights and more app time are asked on Partner.
        GroupCard(null) {
            ListRow(
                "Emergency unlock",
                subtitle = "${LockCopy.SOS_LINE} ${Rules.unlocksThisWeek(c)} used this week.",
                onClick = { dialog = RKind.UNLOCK },
                onClickLabel = "Use an emergency unlock",
            ) { Chevron() }
        }
    }

    when (info) {
        "bonus" -> HubSheet({ info = null }) { close ->
            val n = Rules.bonusHours(c)
            SheetTitle("Bonus hours", "$n left")
            SheetNote("An hour of any app with the night locks off. Penalties stay on. You earn one for each 7-day streak.")
            if (n > 0) TideButton("Use one now", Modifier.fillMaxWidth()) { Rules.useBonusHour(c); changed(); close() }
            TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
        }
        "skip" -> HubSheet({ info = null }) { close ->
            SheetTitle("Skip passes", "${Rules.skipPasses(c)} left")
            SheetNote("Cancels one broken rule without a penalty, while your partner hasn't picked penalties for it yet. Open the broken rule below to use one. You earn one for each 14-day streak.")
            TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
        }
        else -> {}
    }
    breakOpen?.let { id ->
        val b = Rules.breaks(c).firstOrNull { it.id == id }
        if (b == null) breakOpen = null else HubSheet({ breakOpen = null }) { close ->
            SheetTitle(breakTitle(b.rule), dayLabel(b.day))
            if (b.detail.isNotBlank()) SheetNote(b.detail)
            SheetNote(
                when {
                    b.status != BStatus.DENIED || !EmergencyPenalty.isDenial(b.id) -> b.status.title
                    Penalties.options(c).isEmpty() -> "Not an emergency: your penalty list is empty, so no penalty"
                    else -> "Not an emergency: partner may pick one penalty"
                },
                breakColor(b.status),
            )
            if (Rules.canAppeal(c, b)) TideButton("Appeal", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { appealing = b; close() }
            if (b.status == BStatus.OPEN && Rules.skipPasses(c) > 0) TideButton("Use skip pass", Modifier.fillMaxWidth()) { Rules.useSkip(c, b.id); changed(); close() }
            TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
        }
    }

    appealing?.let { b ->
        ReasonDialog(
            "Appeal: ${b.rule.title}",
            "Your partner reads this and decides. Accepted: no penalty. Denied: 3 penalties instead of 2.",
            "Send appeal",
            onDismiss = { appealing = null },
        ) {
            Rules.appeal(c, b.id, it)
            appealing = null
            changed()
        }
    }

    when (dialog) {
        RKind.UNLOCK -> {
            var minutes by remember { mutableIntStateOf(30) }
            ReasonDialog(
                "Emergency unlock",
                LockCopy.SOS_INFO,
                "Unlock now",
                onDismiss = { dialog = null },
                extra = {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15, 30, 60).forEach { m -> SelectPill("$m min", minutes == m, { minutes = m }) }
                    }
                },
            ) {
                Rules.requestUnlock(c, it, minutes)
                dialog = null
                changed()
            }
        }
        else -> {}
    }
}

/** A short title for a broken rule (My rules). */
private fun breakTitle(r: Rule) = when (r) {
    Rule.WAKE -> "Missed wake check"
    Rule.COLLEGE -> "Late for college"
    Rule.WORKOUT -> "Missed workout"
    Rule.STUDY -> "Missed study"
    Rule.CUTOFF -> "Night cutoff broken"
    Rule.APP_OFF -> "App turned off"
}

private fun breakStatus(b: Break) = when (b.status) {
    BStatus.PRACTICE -> "No penalty"
    BStatus.OPEN -> "Penalty pending"
    BStatus.ON_HOLD -> "On hold"
    BStatus.APPEALED -> "Appealed"
    BStatus.DENIED -> if (EmergencyPenalty.isDenial(b.id)) "Not an emergency" else "Appeal denied"
    BStatus.PENALIZED -> "Penalty given"
    BStatus.CANCELLED -> "Cancelled"
    BStatus.SKIPPED -> "Skip pass used"
}

private fun breakColor(s: BStatus) = when (s) {
    BStatus.CANCELLED, BStatus.SKIPPED, BStatus.PRACTICE -> TextSecondary
    BStatus.OPEN, BStatus.DENIED -> Bad
    else -> Accent
}

private val breakDayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

@Composable
private fun BreakRow(b: Break, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .touchGlassPress(source)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = "Open ${breakTitle(b.rule).lowercase()}", onClick = onClick)
            .padding(start = 22.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(breakTitle(b.rule), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = TextMain)
            Text(breakStatus(b), style = MaterialTheme.typography.bodyMedium, color = breakColor(b.status))
        }
        Text(runCatching { LocalDate.parse(b.day).format(breakDayFmt) }.getOrDefault(b.day), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        TideChevron()
    }
}

/** A short count row with details on tap ("Bonus hours  0 ›"). */
@Composable
private fun CountRow(title: String, n: Int?, value: String? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .touchGlassPress(source)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = "Show $title", onClick = onClick)
            .padding(start = 22.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = TextMain)
        Text(value ?: "$n", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = if (value != null) Accent else TextMain)
        if (n != null) TideChevron()
    }
}

// ============================== Link ==============================
// Partner link and Join your partner: LinkPage.kt.

// ============================== Penalty list ==============================

private data class AppPick(val pkg: String, val label: String)

@Composable
fun PenaltiesPage(bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    var adding by remember { mutableStateOf(false) }
    val mine = Penalties.options(c)

    PageColumn(bottom) {
        Note("Write your own list. Break a rule and your partner picks up to 2 (3 if your appeal is denied, 1 for a fake emergency). Each lasts 24 hours. Never add real family.")
        GroupCard("My list") {
            if (mine.isEmpty()) Note("No penalties")
            mine.forEachIndexed { i, o ->
                if (i > 0) InsetDivider()
                ListRow(o.label, subtitle = o.type.title.takeIf { it != o.label }) {
                    GlassTextButton(style = TideButtonStyle.QUIET, onClick = { Penalties.setOptions(c, mine.filter { it.id != o.id }); v++ }) { Text("Remove") }
                }
            }
        }
        val missing = Penalties.suggestions().filter { s -> mine.none { it.type == s.type && it.pkg == s.pkg } }
        if (missing.isNotEmpty()) {
            GroupCard("Suggestions") {
                missing.forEachIndexed { i, s ->
                    if (i > 0) InsetDivider()
                    ListRow(s.label, subtitle = s.type.title.takeIf { it != s.label }) {
                        GlassTextButton(style = TideButtonStyle.QUIET, onClick = { Penalties.setOptions(c, mine + s.copy(id = Db.newId())); v++ }) { Text("Add") }
                    }
                }
            }
        }
        Buttons { Btn("Write my own") { adding = true } }
        Note("Call penalties block normal calls only. WhatsApp and Snapchat always work. Calling twice within 3 minutes always gets through.")
    }

    if (adding) CustomPenaltyDialog(onDismiss = { adding = false }) {
        Penalties.setOptions(c, Penalties.options(c) + it)
        adding = false
        v++
    }
}

@Composable
private fun CustomPenaltyDialog(onDismiss: () -> Unit, onAdd: (PenaltyOption) -> Unit) {
    val c = LocalContext.current
    var type by remember { mutableStateOf(PType.APP_LOCK) }
    var label by remember { mutableStateOf("") }
    var number by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("15") }
    var query by remember { mutableStateOf("") }
    var app by remember { mutableStateOf<AppPick?>(null) }
    val apps = remember {
        val pm = c.packageManager
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }.distinct().filter { !Locks.never(c, it) }
            .map { AppPick(it, runCatching { pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString() }.getOrDefault(it)) }
            .sortedBy { it.label.lowercase() }
    }
    val needsApp = type == PType.APP_LOCK || type == PType.APP_LIMIT
    val needsNumber = type == PType.BLOCK_CONTACT
    val needsMin = type == PType.APP_LIMIT || type == PType.EARLIER_CUTOFF
    val mins = minutes.toIntOrNull() ?: 0
    val auto = when (type) {
        PType.APP_LOCK -> app?.let { "${it.label} locked" }
        PType.APP_LIMIT -> app?.let { "${it.label}: $mins min a day" }
        PType.EARLIER_CUTOFF -> "Bedtime $mins min earlier"
        PType.BLOCK_CONTACT -> if (label.isNotBlank()) "No normal calls with ${label.trim()}" else null
        else -> type.title
    }
    val ok = (!needsApp || app != null) && (!needsNumber || Penalties.digits(number).length >= 6) && (!needsMin || mins in 5..240) && auto != null

    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New penalty") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PType.entries.forEach { t -> SelectPill(t.title, type == t, { type = t }) }
                }
                if (needsApp) {
                    FrostSearchField(query, { query = it }, "Find app")
                    apps.filter { query.isBlank() || it.label.contains(query, true) }.take(6).forEach { a ->
                        SelectPill(a.label, app == a, { app = a })
                    }
                }
                if (needsNumber) {
                    OutlinedTextField(label, { label = it.take(30) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        number, { number = it.take(20) }, label = { Text("Their number") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (needsMin) {
                    OutlinedTextField(
                        minutes, { minutes = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text(if (type == PType.APP_LIMIT) "Minutes a day" else "Minutes earlier") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (auto != null) Text("Shows as: $auto", color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            GlassTextButton(enabled = ok, onClick = {
                onAdd(PenaltyOption(Db.newId(), type, auto ?: type.title, pkg = app?.pkg.orEmpty(), number = number.trim(), minutes = if (needsMin) mins else 0))
            }) { Text("Add") }
        },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = onDismiss) { Text("Cancel") } },
    )
}

// ============================== Workout ==============================

private fun howTo(t: WType) = when (t) {
    WType.PUSHUPS -> "Phone face up on the floor under your chest. Each time you come down to it counts 1."
    WType.SQUATS -> "Phone in your front pocket. Squat at a steady pace: down, then up."
    WType.JOG -> "Phone in your pocket. Every minute with 140+ steps counts as a jogging minute."
    WType.ROPE -> "Phone in your pocket. Each jump counts as a skip."
    WType.PLANK -> "Phone on the floor under your face. Seconds count while you hold over it."
}

@Composable
fun WorkoutPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    rememberTicker(1_000)
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val day = Rules.activityDay()
    val plan = Workout.plan(c)
    val running = WorkoutService.type
    if (running != null) {
        val view = LocalView.current
        DisposableEffect(Unit) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
    }
    val askAct = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { v++ }

    PageColumn(bottom) {
        if (running != null) {
            FrostSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill("Counting · ${running.title}", Accent)
                    Text(
                        "${WorkoutService.count}",
                        style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = TextMain,
                        modifier = Modifier.semantics { },
                    )
                    Text(
                        when (running) {
                            WType.JOG -> "jogging minutes · last minute ${WorkoutService.cadence} steps"
                            WType.PLANK -> "seconds"
                            WType.ROPE -> "skips"
                            else -> "reps"
                        } + " this session",
                        color = TextSecondary,
                    )
                    if (WorkoutService.warning.isNotEmpty()) Text(WorkoutService.warning, color = Bad)
                    Text(howTo(running), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    Btn("Stop", Modifier.fillMaxWidth()) { WorkoutService.stop(c); v++ }
                }
            }
        }

        GroupCard(if (plan.all) "Today: all of these" else "Today: any one of these") {
            plan.items.forEachIndexed { i, item ->
                if (i > 0) InsetDivider()
                val goal = Workout.goal(c, item, day)
                val got = Workout.progress(c, day, item.type)
                val stretch = Workout.stretch(c, item, day)
                Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                FrostGlyph(
                    when (item.type) { WType.JOG -> Glyph.SHOE; WType.ROPE -> Glyph.ROPE; else -> Glyph.BARBELL },
                    tone = if (got >= goal) FrostTone.DONE else FrostTone.ICE,
                    size = 40.dp,
                )
                ListRow(
                    item.type.title,
                    Modifier.weight(1f),
                    subtitle = "${Workout.fmt(item.type, got)} of $goal" + (if (got >= goal) " · done" else "") +
                        (if (stretch != null && stretch > goal) " · goal $stretch (no penalty)" else "") +
                        (if (Penalties.workoutFactor(c, day) > 1) " · doubled by a penalty" else ""),
                    subtitleColor = if (got >= goal) Good else TextSecondary,
                ) {
                    if (running == null) {
                        TideButton("Start", onClickLabel = "Start ${item.type.title}") {
                            if (c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
                                askAct.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                            } else {
                                runCatching { WorkoutService.start(c, item.type) }.onFailure { toast(c, "Couldn't start the workout. Try again.") }
                                v++
                            }
                        }
                    }
                }
                }
                FrostBar(if (goal > 0) got / goal.toFloat() else 0f, Modifier.padding(start = 72.dp, end = 20.dp, bottom = 14.dp))
            }
        }
        Note("Week ${Workout.week(c, day) + 1} of the plan. The minimum counts for your streak; the goal is optional.")
        Workout.nextPlan(c)?.let { np ->
            Note("From ${CtlCore.parseDay(np.from)?.let { CtlCore.dayText(it, day) } ?: np.from}: ${WorkoutCore.planText(np.plan, Workout.week(c, day))} (changed by ${Roles.PARTNER_MID}). A change of yours here starts today and replaces it.")
        }

        GroupCard("Plan") {
            SwitchRow("All of them every day", "Off: any one is enough.", plan.all) {
                Workout.setPlan(c, plan.copy(all = it)); v++
            }
            InsetDivider()
            plan.items.forEachIndexed { i, item ->
                if (i > 0) InsetDivider()
                RampField(item) { ramp ->
                    Workout.setPlan(c, plan.copy(items = plan.items.map { if (it.type == item.type) it.copy(ramp = ramp) else it })); v++
                }
                Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    SetsStepper(item.sets) { n ->
                        Workout.setPlan(c, plan.copy(items = plan.items.map { if (it.type == item.type) it.copy(sets = n) else it })); v++
                    }
                }
            }
            InsetDivider()
            Buttons {
                WType.entries.filter { t -> plan.items.none { it.type == t } }.forEach { t ->
                    Btn("+ ${t.title}", filled = false) {
                        Workout.setPlan(c, plan.copy(items = plan.items + WItem(t, listOf(if (t == WType.JOG) 15 else 10)))); v++
                    }
                }
            }
            Buttons {
                Btn("Use preset: any one", filled = false) { Workout.setPlan(c, Workout.PRESET_ANY); v++ }
                Btn("Use preset: all of these", filled = false) { Workout.setPlan(c, Workout.PRESET_ALL); v++ }
            }
        }
        GroupCard(null) {
            ListRow("Monthly fitness test", onClick = { open(Page.FITNESS) }) { Chevron() }
        }
    }
}

@Composable
private fun RampField(item: WItem, onSave: (List<Int>) -> Unit) {
    var text by remember(item) { mutableStateOf(item.ramp.joinToString(", ")) }
    val parsed = text.split(',', ' ').mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            text, { text = it },
            label = { Text("${item.type.title}: minimum per week (${item.type.unit})") },
            supportingText = { Text("Week 1, week 2, …; the last one repeats.") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        if (parsed.isNotEmpty() && parsed != item.ramp) {
            Btn("Save", filled = false) { onSave(parsed) }
        }
    }
}

// ============================== Study ==============================

@Composable
fun StudyPage(bottom: Dp) {
    val c = LocalContext.current
    rememberTicker(1_000)
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val day = Rules.activityDay()
    val active = Study.active(c)

    PageColumn(bottom) {
        if (active) {
            FrostSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill(if (Study.kind(c) == "pomo") "Pomodoro" else "Focus", Accent)
                    val start = Study.startedAt(c)
                    val end = Study.until(c)
                    val gone = if (end > start && start > 0) (Clock.ms() - start) / (end - start).toFloat() else 0f
                    FrostRing(gone, Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp), size = 220.dp) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                Night.fmtWait(end - Clock.ms()),
                                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = TextMain,
                            )
                            Text("Focus", style = MaterialTheme.typography.titleMedium, color = TideDim)
                        }
                    }
                    Text(
                        "Distractions locked until ${Night.fmtTime(Study.until(c))}" +
                            if (Study.added(c) > 0) " · +${Study.added(c)} min for trying locked apps" else "",
                        color = TextSecondary,
                    )
                    Btn("Stop early", Modifier.fillMaxWidth(), filled = false) { Study.stop(c); v++ }
                    Text(
                        "Stopping early keeps the minutes, but a pomodoro only counts when finished.",
                        style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
                    )
                }
            }
        }
        GroupCard("Today") {
            InfoRow("Studied", Study.summary(c, day), if (Study.done(c, day)) Good else TextMain,
                note = "Done = ${Study.goalMin(c)} min, or ${Study.POMOS_NEEDED} pomodoros. Due by bedtime.")
        }
        if (!active) {
            GroupCard("Start") {
                Buttons {
                    Btn("Focus ${Study.goalMin(c).coerceAtMost(120)} min") { Study.start(c, false, Study.goalMin(c).coerceAtMost(120)); v++ }
                    Btn("Pomodoro ${Study.POMO_MIN} min", filled = false) { Study.start(c, true); v++ }
                    // With a 30-minute goal the first button is already this one.
                    if (Study.goalMin(c).coerceAtMost(120) != 30) Btn("Focus 30 min", filled = false) { Study.start(c, false, 30); v++ }
                }
                Note("While it runs, every restricted app and game is locked. Each try adds ${Study.ADD_MIN} minutes.")
            }
        }
        GroupCard("Daily goal") {
            FlowRow(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(30, 45, 60, 90, 120, 180, 360).forEach { m ->
                    SelectPill(if (m < 60) "$m min" else "${m / 60} h" + if (m % 60 > 0) " ${m % 60}" else "", Study.goalMin(c) == m, {
                        Study.setGoalMin(c, m); Sync.changed(c); v++
                    })
                }
            }
        }
        Note("The app can't see whether you really study. Your partner sees the minutes, not the work.")
    }
}

// ============================== Fitness test ==============================

@Composable
fun FitnessPage(bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val month = Clock.today().toString().take(7)
    val list = Db.getList(c, Db.K_FITNESS, FitnessEntry.serializer())
    val cur = list.firstOrNull { it.month == month }
    var push by remember { mutableStateOf(cur?.pushups?.toString() ?: "") }
    var squat by remember { mutableStateOf(cur?.squats?.toString() ?: "") }
    var jog by remember { mutableStateOf(cur?.jogMin?.toString() ?: "") }

    PageColumn(bottom) {
        Note("Your partner sees your results.")
        GroupCard("This month ($month)") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(
                    Triple("Max push-ups in a row", push) { s: String -> push = s },
                    Triple("Max squats in a row", squat) { s: String -> squat = s },
                    Triple("Longest jog (minutes)", jog) { s: String -> jog = s },
                ).forEach { (label, value, set) ->
                    OutlinedTextField(
                        value, { set(it.filter { ch -> ch.isDigit() }.take(4)) }, label = { Text(label) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
                    )
                }
                Btn("Save") {
                    val e = FitnessEntry(month, push.toIntOrNull() ?: 0, squat.toIntOrNull() ?: 0, jog.toIntOrNull() ?: 0)
                    Db.update(c, Db.K_FITNESS, FitnessEntry.serializer()) { l -> l.filter { it.month != month } + e }
                    Store.log(c, "FITNESS", "${e.pushups} push-ups · ${e.squats} squats · ${e.jogMin} min jog")
                    Sync.changed(c)
                    toast(c, "Saved")
                    v++
                }
            }
        }
        if (list.isNotEmpty()) {
            GroupCard("History") {
                list.sortedByDescending { it.month }.forEachIndexed { i, f ->
                    if (i > 0) InsetDivider()
                    InfoRow(f.month, "${f.pushups} push-ups · ${f.squats} squats · ${f.jogMin} min jog")
                }
            }
        }
    }
}

// ============================== Privacy ==============================

@Composable
fun PrivacyPage(bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    var pinDialog by remember { mutableStateOf(false) }

    PageColumn(bottom) {
        GroupCard("Discreet mode") {
            SwitchRow(
                "Show as “Daily Planner”",
                "Plain name and icon on the home screen. Partner news shows only “1 new update”.",
                Discreet.on(c),
            ) {
                Discreet.set(c, it)
                v++
                toast(c, if (it) "The home screen icon is now “Daily Planner”. It can take a few seconds to change." else "The home screen icon is back to de-doom.")
            }
            InsetDivider()
            ListRow(
                if (Discreet.hasPin(c)) "PIN is on" else "Add a PIN",
                onClick = { pinDialog = true },
                onClickLabel = "Change PIN",
            ) { Chevron() }
        }
        Note("Your partner sees goals, breaks, requests, penalties and streak. College shows only arrived or missed, never location. The server stores only encrypted data.")
    }

    if (pinDialog) {
        var pin by remember { mutableStateOf("") }
        GlassAlertDialog(
            onDismissRequest = { pinDialog = false },
            title = { Text(if (Discreet.hasPin(c)) "Change or remove PIN" else "Add a PIN") },
            text = {
                OutlinedTextField(
                    pin, { pin = it.filter { ch -> ch.isDigit() }.take(8) }, label = { Text("4 to 8 digits (empty = no PIN)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                GlassTextButton(style = if (pin.isEmpty()) TideButtonStyle.DANGER else TideButtonStyle.PRIMARY, enabled = pin.isEmpty() || pin.length >= 4, onClick = { Discreet.setPin(c, pin); pinDialog = false; v++ }) {
                    Text(if (pin.isEmpty()) "Remove PIN" else "Save")
                }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { pinDialog = false }) { Text("Cancel") } },
        )
    }
}

/** Full-screen PIN gate (discreet mode). */
@Composable
fun PinGate(onUnlock: () -> Unit) {
    val c = LocalContext.current
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Enter PIN", style = MaterialTheme.typography.headlineSmall, color = TextMain)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            pin, { pin = it.filter { ch -> ch.isDigit() }.take(8); wrong = false }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
            isError = wrong,
            supportingText = { if (wrong) Text("Wrong PIN") },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Btn("Open", Modifier.fillMaxWidth(), enabled = pin.length >= 4) {
            if (Discreet.checkPin(c, pin)) onUnlock() else wrong = true
        }
    }
}
