@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

// ============================== Partner ==============================
// Partner reviews, in the Tide style. Role text only: no one's own name is shown here.

/** The activity day of a time, for [PartnerViewCore]. */
private fun activityDayOf(ms: Long) = Rules.activityDay(Night.fromMillis(ms))

/** How old the partner's last update is: whether it may be shown as now, and as today's. */
internal fun partnerAge(c: Context): PartnerViewCore.Age = PartnerViewCore.age(Sync.lastSync(c), Clock.ms(), ::activityDayOf)

/**
 * The partner's day, under their activity › Daily progress (PartnerSections.kt): what is on now and today at a glance. An
 * update older than 65 minutes is "Last known", in grey; one from an earlier day says nothing about today.
 */
@Composable
internal fun PartnerNow(w: Wire) {
    val c = LocalContext.current
    val l = w.live
    // Their phone says when today has no workout in their schedule (0.6.1).
    val rest = !l.workoutDone && w.days.any { it.day == Rules.activityDay().toString() && it.workout == RulesCore.REST }
    val now = Clock.ms()
    val last = Sync.lastSync(c)
    val age = partnerAge(c)

    // Right now: Night Lock, Lock Guard and Quick passes together (image 03).
    SectionTitle(if (age.current) "Right now" else if (last > 0) "Last known, ${updatedAt(last)}" else "Last known")
    HubCard {
        fun color(live: Color) = if (age.current) live else Pal.dim
        NowRow(Glyph.MOON, "Night Lock", if (l.night) "On" else "Off", color(if (l.night) Pal.done else Pal.dim))
        HubDivider()
        NowRow(Glyph.SHIELD, "Lock Guard", if (w.guardOn) "On" else "Off", color(if (w.guardOn) Pal.done else Pal.bad))
        HubDivider()
        val left = (Night.MAX_PASSES - l.passesUsed).coerceAtLeast(0)
        NowRow(Glyph.BOLT, "Quick Peek", "$left left" + if (!l.night && age.current) " tonight" else "", color(Pal.text))
    }
    val extra = buildList {
        if (l.studying && age.current) add("Studying now")
        if (w.unlockUntil > now) add("Unlocked until ${Night.fmtTime(w.unlockUntil)}")
        if (w.examTonight >= 0 && age.today) add("Exam night until ${Night.fmtMin(w.examTonight)}")
        if (now - last > 6 * 3600_000L) add("No update for a while: the phone may be off, or the app was stopped.")
    }
    if (extra.isNotEmpty()) TideNote(extra.joinToString(" · "))

    if (!age.today) {
        SectionTitle("No update yet today")
        TideNote("Wake check, workout and study show here once ${mid(Sync.partnerName(c))}'s phone sends them.")
        return
    }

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
        TodayLine(if (l.workoutDone) Glyph.CHECK else Glyph.BARBELL, if (l.workoutDone) FrostTone.DONE else FrostTone.NEUTRAL, "Workout", if (l.workoutDone) "Done" else if (rest) "Rest day" else "Open")
        HubDivider()
        TodayLine(if (l.studyDone) Glyph.CHECK else Glyph.BOOK, if (l.studyDone) FrostTone.DONE else FrostTone.NEUTRAL, "Study", if (l.studyDone) "Done" else "${l.studyMin} min")
    }
}

/** Extra time for their night and study locks: a row of its own, the existing flow (Sync.grant). */
@Composable
internal fun PartnerGive(changed: () -> Unit) {
    val c = LocalContext.current
    var giving by rememberSaveable { mutableStateOf(false) }
    val now = Clock.ms()
    val g = Sync.grantsGiven(c).lastOrNull()
    val end = g?.let { it.at + it.minutes * 60_000L } ?: 0L
    HubRow(
        Glyph.HOURGLASS, "Give extra time",
        sub = g?.let { "Last: ${it.minutes} min ${updatedAt(it.at)}" + if (end > now) " · ${Night.fmtWait(end - now)} left" else "" } ?: "Night and study locks",
        onClickLabel = "Give extra time",
    ) { giving = true }
    if (giving) GiveExtraSheet(onClose = { giving = false }, changed)
}

/** Their penalties. [changed]: they can be ended early here; null: only to read. */
@Composable
internal fun PartnerPenalties(w: Wire, changed: (() -> Unit)?) {
    val c = LocalContext.current
    val now = Clock.ms()
    val pens = w.penalties.filter { it.endedEarlyAt == 0L && (!it.accepted || it.until > now) }
    if (pens.isEmpty()) HubCard { TideNote("${Sync.partnerName(c)} has no penalties now.") }
    else {
        val ended = Db.getList(c, Db.K_END_EARLY, EndEarly.serializer()).map { it.penaltyId }.toSet()
        TideGroup("${Sync.partnerName(c)}'s penalties") {
            pens.forEachIndexed { i, p ->
                if (i > 0) TideDivider()
                val status = when {
                    p.id in ended -> "Ending early…"
                    !p.accepted && w.breaks.any { it.id == p.breakId && it.status == BStatus.ON_HOLD } -> "On hold: waiting for your sick-day answer"
                    !p.accepted -> "Waiting for them to accept (starts by itself at ${Night.fmtTime(p.autoAt())})"
                    else -> "On until ${Night.fmtDayTime(Night.fromMillis(p.until))}"
                }
                TideRow(p.option.label, subtitle = status)
                if (changed != null && p.accepted && p.id !in ended) {
                    TideButtons { TideButton("End early", style = TideButtonStyle.SECONDARY) { Sync.endEarly(c, p.id); changed() } }
                }
            }
        }
        if (changed != null) TideNote("You can end a penalty early, never make it longer.")
    }
}

/** Their last week, day by day. */
@Composable
internal fun PartnerRecentDays(w: Wire) {
    val c = LocalContext.current
    // Recent days: a short line each, opened in place (image 04).
    if (w.days.isNotEmpty()) {
        SectionTitle("Recent days")
        val lastDay = Sync.lastSync(c).takeIf { it > 0 }?.let(::activityDayOf)
        HubCard {
            w.days.take(7).forEachIndexed { i, d ->
                if (i > 0) HubDivider()
                RecentDay(d, lastDay)
            }
        }
        TideNote("Unverified means no check-in. It isn't a broken rule.")
    }
}

@Composable
internal fun PartnerFitness(w: Wire) {
    if (w.fitness.isNotEmpty()) {
        TideGroup("Fitness tests") {
            w.fitness.takeLast(6).reversed().forEachIndexed { i, f ->
                if (i > 0) TideDivider()
                TideInfoRow(SpanFmt.month(f.month), WorkoutCore.fitnessText(f))
            }
        }
    }
}

/** Report a break: separate and manual, at the end of the page. */
@Composable
internal fun PartnerReport(w: Wire, changed: () -> Unit, sub: String) {
    val c = LocalContext.current
    var reporting by rememberSaveable { mutableStateOf(false) }
    HubCard {
        HubRow(Glyph.CROSS, "Report a break", sub = sub, onClickLabel = "Report a break") { reporting = true }
    }
    if (reporting) {
        var rule by rememberSaveable { mutableStateOf(Rule.APP_OFF) }
        var yesterday by rememberSaveable { mutableStateOf(false) }
        val day = Rules.activityDay().let { if (yesterday) it.minusDays(1) else it }
        val not = RulesCore.notReportable(w, day, Clock.ms())
        val picked = rule.takeIf { it !in not } ?: Rule.entries.firstOrNull { it !in not }
        ReasonDialog(
            "Report a break",
            "It shows as a broken rule on their phone. They can appeal.",
            "Report",
            onDismiss = { reporting = false },
            extra = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Rule.entries.forEach { r -> TideSelect(r.title, picked == r, { rule = r }, compact = true, enabled = r !in not) }
                }
                if (not.isNotEmpty()) Text("Grey: already recorded, excused, done or not due.", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TideSelect("Today", !yesterday, { yesterday = false }, compact = true)
                    TideSelect("Yesterday", yesterday, { yesterday = true }, compact = true)
                }
            },
        ) { note ->
            if (picked != null) Sync.report(c, day, picked, note)
            toast(c, if (picked != null) "Reported" else "Nothing left to report for that day")
            reporting = false
            changed()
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
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            if (note != null) Text(note, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
    }
}

/** Penalties are never picked automatically: the reviewer chooses from the other's own list. */
@Composable
internal fun PickCard(w: Wire, b: Break, changed: () -> Unit) {
    val c = LocalContext.current
    var chosen by rememberSaveable(b.id, b.status) { mutableStateOf(listOf<String>()) }
    // A denied emergency unlock: one at most, also when an older version stored 3.
    val max = EmergencyPenalty.limit(b.id, b.needed)
    TideGroup(null, tint = Pal.bad) {
        TideInfoRow(
            "${RulesCore.headline(b)} · ${dayLabel(b.day)}",
            b.detail.ifEmpty { "Rule broken" },
            note = when {
                w.options.isEmpty() -> "Their penalty list is empty, so there is nothing to pick. You can close this without a penalty; their streak stays lost."
                b.repick > 0 -> "What you picked is no longer on their list. Pick again, up to $max."
                // A denied emergency unlock (id UNLOCK_...) allows one penalty at most; otherwise it was an appeal.
                b.status == BStatus.DENIED && EmergencyPenalty.isDenial(b.id) ->
                    "Not an emergency: their streak is lost. You may pick one penalty from their list. It lasts 24 hours."
                b.status == BStatus.DENIED -> "Appeal denied. Pick up to $max from their list."
                else -> "Pick up to $max from their list. Each lasts 24 hours. Nothing is picked for you."
            },
        )

        w.options.forEach { o ->
            TideDivider()
            val on = o.id in chosen
            TideCheckRow(o.label, o.type.title.takeIf { it != o.label }, on, enabled = on || chosen.size < max) {
                chosen = if (it) chosen + o.id else chosen - o.id
            }
        }
        TideButtons {
            if (w.options.isNotEmpty()) TideButton(
                if (chosen.isEmpty()) "Pick at least one" else "Give ${chosen.size} penalt${if (chosen.size == 1) "y" else "ies"}",
                enabled = chosen.isNotEmpty(),
            ) {
                Sync.pick(c, b.id, chosen.take(max))
                changed()
            }
            TideButton("No penalty this time", style = TideButtonStyle.SECONDARY) { Sync.pick(c, b.id, emptyList()); changed() }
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
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) Pal.text else Pal.dim)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
    }
}

@Composable
internal fun AppealCard(b: Break, changed: () -> Unit) {
    val c = LocalContext.current
    TideGroup(null, tint = Pal.attention) {
        TideInfoRow("${Roles.PARTNER} appealed · ${RulesCore.headline(b)} · ${dayLabel(b.day)}", "“${b.appeal}”", note = b.detail)
        TideButtons {
            TideButton("Accept: no penalty") { Sync.decide(c, b.id, true); changed() }
            TideButton("Deny: you pick up to ${EmergencyPenalty.limit(b.id, 3)}", style = TideButtonStyle.SECONDARY) { Sync.decide(c, b.id, false); changed() }
        }
    }
}

/** Give the partner extra time now: their night and study locks open for a while. Penalties stay. */
@Composable
private fun GiveExtraSheet(onClose: () -> Unit, changed: () -> Unit) {
    val c = LocalContext.current
    var mins by rememberSaveable { mutableIntStateOf(15) }
    var given by remember { mutableStateOf(false) }
    HubSheet(onClose) { close ->
        SheetTitle("Give extra time", "Opens their night and study locks now")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 60).forEach { m -> TideSelect("$m min", m == mins, { mins = m }, Modifier.weight(1f)) }
        }
        SheetNote("Penalties stay on. The locks come back by themselves.")
        TideButton("Give $mins min", Modifier.fillMaxWidth(), enabled = !given) { given = true; Sync.grant(c, mins); changed(); close() }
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
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = Pal.text)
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
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Pal.text)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = if (tone == FrostTone.DONE) Pal.done else Pal.dim)
    }
}

/** A day of the partner's: one short summary line; tapped, the details open in place in two columns. */
@Composable
private fun RecentDay(d: DayResult, lastDay: LocalDate?) {
    var open by rememberSaveable(d.day) { mutableStateOf(false) }
    val workout = PartnerViewCore.workoutWord(d, Rules.activityDay(), lastDay)
    val wake = d.wake.ifEmpty { null }?.let { if (it == "now") "Now" else it.replaceFirstChar { ch -> ch.uppercase() } }
    val study = d.study.removeSuffix(" ✓").ifEmpty { null }
    val summary = buildList {
        if (d.sick) add("Sick day")
        if (d.exam) add("After exam night")
        wake?.let { add("Wake ${it.lowercase()}") }
        add(workout.substringBefore(" ·").lowercase().let { if (it == RulesCore.REST) "Workout: $it" else "Workout $it" })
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
                // Days turn at 5:00 am here: after midnight the day still open is Today.
                Text(dayText(d.day), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = Pal.dim, maxLines = if (open) 3 else 1, overflow = TextOverflow.Ellipsis)
            }
            FrostArrow(if (open) FrostArrowDir.UP else FrostArrowDir.DOWN, size = 16.dp)
        }
        androidx.compose.animation.AnimatedVisibility(open) {
            val cells = buildList {
                add("Wake check" to (wake ?: "No alarm"))
                if (d.college.isNotEmpty()) add("College" to d.college.replaceFirstChar { it.uppercase() })
                add("Workout" to workout)
                add("Study" to (study?.let { it + if (d.study.endsWith("✓")) " · done" else "" } ?: "Not a study day"))
                if (d.sick) add("Sick day" to "Rules didn't count")
                if (d.exam) add("Exam night" to "No wake or college check")
            }
            Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                cells.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { (k, v) ->
                            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                                Text(k, style = MaterialTheme.typography.labelLarge, color = Pal.dim)
                                Text(v, style = MaterialTheme.typography.bodyLarge, color = if (v == "Unverified") Pal.dim else Pal.text)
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
    // Their practice week, not mine; an older app doesn't send it.
    val practice = Sync.partner(c)?.practiceUntil?.takeIf { it > 0 }?.let { r.at < it } ?: Rules.inPractice(c)
    TideGroup(null, tint = if (r.instant) Pal.attention else Pal.greenInk) {
        when {
            r.isMoreTime -> {
                val what = if (r.more == Request.MORE_NIGHT) "the ${LockCopy.moreLabel(r)}" else "${r.label} (daily limit used up)"
                RequestHead(
                    Glyph.HOURGLASS,
                    "More time",
                    "${r.minutes} min · $what",
                    note = listOfNotNull(
                        r.reason.takeIf { it.isNotBlank() }?.let { "“$it”" },
                        "Asked ${updatedAt(r.at)}. Locked until you answer.",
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
