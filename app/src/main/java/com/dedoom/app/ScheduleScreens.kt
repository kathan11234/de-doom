@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.builtins.ListSerializer
import java.time.LocalDate

/*
 * Settings › App preferences › Schedule (0.3.9): Workout, Sleep, School and Study with their days and
 * times at a glance; a routine opens its editor (day groups with their own times, unscheduled days,
 * overnight sleep, sharing with the partner); Week preview shows one day in order and warns about
 * overlaps without refusing anything. A plan only: alarms, locks and the rules keep their own settings.
 */

fun RoutineId.glyph(): Glyph = when (this) {
    RoutineId.WORKOUT -> Glyph.BARBELL
    RoutineId.SLEEP -> Glyph.MOON
    RoutineId.SCHOOL -> Glyph.SCHOOL
    RoutineId.STUDY -> Glyph.BOOK
}

fun RoutineId.page(): Page = when (this) {
    RoutineId.WORKOUT -> Page.SCHEDULE_WORKOUT
    RoutineId.SLEEP -> Page.SCHEDULE_SLEEP
    RoutineId.SCHOOL -> Page.SCHEDULE_SCHOOL
    RoutineId.STUDY -> Page.SCHEDULE_STUDY
}

@Composable
fun SchedulePage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Schedule.version.intValue
    val shared = Schedule.shared(c)
    PageColumn(bottom) {
        Text(
            "Your weekly routine",
            Modifier.padding(horizontal = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            color = TextSecondary,
        )
        Column(Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(vertical = 4.dp)) {
            RoutineId.entries.forEachIndexed { i, r ->
                if (i > 0) HorizontalDivider(Modifier.padding(start = 66.dp, end = 20.dp), thickness = Dp.Hairline, color = Hairline)
                val groups = Schedule.groups(c, r)
                ScheduleRow(
                    r.glyph(),
                    r.title,
                    SchedCore.summary(groups),
                    if (r.key in shared) "Shared with your partner" else null,
                ) { open(r.page()) }
            }
        }
        Column(Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(vertical = 4.dp)) {
            ScheduleRow(Glyph.CALENDAR, "Week preview", "Each day in order, with overlaps", null) { open(Page.WEEK_PREVIEW) }
        }
        Note("A plan for your day: Your day on Home follows it. Alarms, the Night Lock and the rules keep their own settings in Routines and Night Lock.")
    }
}

/**
 * A Schedule row: line icon, title, the days and times, and a chevron. Plain at rest; while a finger is
 * on it, the same glass press as the other App preferences rows ([touchGlassPress]).
 */
@Composable
private fun ScheduleRow(g: Glyph, title: String, line: String, extra: String?, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .touchGlassPress(source)
            .clickable(interactionSource = source, indication = null, onClickLabel = "Open $title", role = Role.Button, onClick = onClick)
            .padding(start = 22.dp, end = 18.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FrostIcon(g, size = 26.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
            Text(line, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            if (extra != null) Text(extra, style = MaterialTheme.typography.bodySmall, color = Accent)
        }
        TideChevron()
    }
}

// ============================== one routine ==============================

private val groupsSer = ListSerializer(DayGroup.serializer())

@Composable
fun ScheduleEditPage(r: RoutineId, bottom: Dp, close: () -> Unit) {
    val c = LocalContext.current
    Schedule.version.intValue
    // The draft: kept while this page is open (also under a page opened from it, and through a canceled
    // Back swipe); saved only with Save.
    var draftJson by rememberSaveable(r) { mutableStateOf(JsonCfg.encodeToString(groupsSer, Schedule.groups(c, r))) }
    val draft = remember(draftJson) { runCatching { JsonCfg.decodeFromString(groupsSer, draftJson) }.getOrDefault(emptyList()) }
    fun set(next: List<DayGroup>) { draftJson = JsonCfg.encodeToString(groupsSer, next) }
    // The routine times this phone already had, shown until the person changes them.
    val derived = remember(r) { if (Schedule.saved(c, r) == null) Schedule.fromRoutines(c, r) else null }

    PageColumn(bottom) {
        Text(
            "Set different times on different days.",
            Modifier.padding(horizontal = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            color = TextSecondary,
        )
        if (draft.isNotEmpty() && draft == derived) {
            Note(
                when (r) {
                    RoutineId.SLEEP -> "From your bedtime plan and alarm times. Changing it here doesn't move the alarm or the Night Lock."
                    RoutineId.SCHOOL -> "From your first lecture time on alarm days. Changing it here doesn't move the college check-in."
                    else -> "From your saved routine times."
                },
            )
        }
        draft.forEachIndexed { i, g ->
            GroupCard(r, g, draft, onChange = { ng -> set(draft.mapIndexed { j, x -> if (j == i) ng else x.copy(days = x.days - ng.days.toSet()) }) }) {
                set(draft.filterIndexed { j, _ -> j != i })
            }
        }
        val free = SchedCore.unscheduled(draft)
        if (free.isNotEmpty()) {
            Text(
                SchedCore.daysText(free) + " · Not scheduled",
                Modifier.padding(horizontal = 12.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = TextSecondary,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            TideButton(
                if (draft.isEmpty()) "Add days and times" else "Add different times",
                style = TideButtonStyle.SECONDARY,
                enabled = free.isNotEmpty() || draft.isEmpty(),
            ) {
                val last = draft.lastOrNull()
                val start = last?.start ?: defaultStart(r)
                val end = last?.end ?: defaultEnd(r, start)
                set(draft + DayGroup(free.ifEmpty { SchedCore.ALL_DAYS }, start, end))
            }
        }
        TideButton("Save", Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Schedule.save(c, r, draft)
            close()
        }
        TideGroup(null) {
            val shared = r.key in Schedule.shared(c)
            SwitchRow(
                "Share with partner",
                "Your partner sees this routine's days and times and whether it's done, missed, excused or upcoming. " +
                    "Never your reasons, private tasks or app use.",
                shared,
            ) { Schedule.setShared(c, r, it) }
        }
    }
}

private fun defaultStart(r: RoutineId) = when (r) {
    RoutineId.WORKOUT -> 7 * 60
    RoutineId.SLEEP -> 23 * 60
    RoutineId.SCHOOL -> 8 * 60
    RoutineId.STUDY -> 18 * 60
}

private fun defaultEnd(r: RoutineId, start: Int) = when (r) {
    RoutineId.SLEEP -> (start + 8 * 60) % 1440
    else -> (start + 60) % 1440
}

/** One day group: its days, start and end. Picking a day here takes it out of any other group. */
@Composable
private fun GroupCard(r: RoutineId, g: DayGroup, all: List<DayGroup>, onChange: (DayGroup) -> Unit, onRemove: () -> Unit) {
    val c = LocalContext.current
    Column(
        Modifier.fillMaxWidth().liquidGlass(TideGroupShape).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (g.days.isEmpty()) "No days yet" else SchedCore.daysText(g.days),
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = TextMain,
            )
            TideButton("Remove", style = TideButtonStyle.QUIET, onClickLabel = "Remove these days and times") { onRemove() }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SchedCore.ALL_DAYS.forEach { d ->
                val on = d in g.days
                val elsewhere = !on && all.any { it !== g && d in it.days }
                DayChip(SchedCore.dayShort(d), on, elsewhere, SchedCore.dayLong(d)) {
                    onChange(g.copy(days = if (on) g.days - d else (g.days + d).sorted()))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TimePick("Start", g.start, Modifier.weight(1f)) { onChange(g.copy(start = it)) }
            if (g.end == DayGroup.NO_END) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("End", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                    TideButton("Add end time", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) {
                        TimePickerDialog(c, { _, h, m -> onChange(g.copy(end = h * 60 + m)) }, (g.start / 60 + 1) % 24, g.start % 60, false).show()
                    }
                }
            } else {
                TimePick("End", g.end, Modifier.weight(1f)) { onChange(g.copy(end = it)) }
            }
        }
        if (g.overnight) {
            Text("Ends the next morning.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        if (g.end != DayGroup.NO_END && r != RoutineId.SLEEP) {
            Row { TideButton("No end time", style = TideButtonStyle.QUIET) { onChange(g.copy(end = DayGroup.NO_END)) } }
        }
        if (g.days.isEmpty()) Text("Pick at least one day, or remove this.", style = MaterialTheme.typography.bodyMedium, color = TideAttention)
    }
}

@Composable
private fun DayChip(label: String, on: Boolean, elsewhere: Boolean, long: String, onToggle: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .pressBounce(source)
            .heightIn(min = 44.dp)
            .widthIn(min = 52.dp)
            .glassFace(CircleShape, LocalGlassBed.current, tint = if (on) Pal.green.copy(alpha = 0.16f) else null)
            .clip(CircleShape)
            .toggleable(value = on, interactionSource = source, indication = GlassFocusIndication, role = Role.Checkbox) { onToggle() }
            .semantics {
                contentDescription = long
                stateDescription = when {
                    on -> "In these times"
                    elsewhere -> "Has other times; tap to move here"
                    else -> "Not scheduled"
                }
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = if (on) FrostTone.MINT_SOFT.ink else if (elsewhere) TextSecondary else TextMain,
            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

/** A time in a glass pill; the whole pill opens Android's time picker. */
@Composable
private fun TimePick(label: String, minutes: Int, modifier: Modifier = Modifier, onPick: (Int) -> Unit) {
    val c = LocalContext.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = TextSecondary)
        val source = remember { MutableInteractionSource() }
        Row(
            Modifier
                .fillMaxWidth()
                .pressBounce(source)
                .heightIn(min = 48.dp)
                .glassFace(RoundedCornerShape(16.dp), LocalGlassBed.current)
                .clip(RoundedCornerShape(16.dp))
                .clickable(interactionSource = source, indication = GlassFocusIndication, role = Role.Button, onClickLabel = "Change $label time") {
                    TimePickerDialog(c, { _, h, m -> onPick(h * 60 + m) }, minutes / 60, minutes % 60, false).show()
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(SchedCore.fmt(minutes), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = TextMain)
            FrostArrow(FrostArrowDir.DOWN, size = 14.dp)
        }
    }
}

// ============================== week preview ==============================

@Composable
fun WeekPreviewPage(bottom: Dp) {
    val c = LocalContext.current
    Schedule.version.intValue
    val today = LocalDate.now()
    var dow by rememberSaveable { mutableStateOf(today.dayOfWeek.value) }
    val all = Schedule.all(c)
    PageColumn(bottom) {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SchedCore.ALL_DAYS.forEach { d ->
                val sel = d == dow
                val source = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .weight(1f)
                        .pressBounce(source)
                        .heightIn(min = 44.dp)
                        .glassFace(CircleShape, LocalGlassBed.current, tint = if (sel) Pal.green.copy(alpha = 0.16f) else null)
                        .clip(CircleShape)
                        .selectable(selected = sel, interactionSource = source, indication = GlassFocusIndication, role = Role.Tab) { dow = d }
                        .semantics { contentDescription = SchedCore.dayLong(d) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        SchedCore.dayShort(d),
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (sel) FrostTone.MINT_SOFT.ink else TextSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
        // The coming date with that weekday (today included), so last night's sleep spill is the real one.
        DayPreview(all, today.plusDays(((dow - today.dayOfWeek.value + 7) % 7).toLong()))
    }
}

@Composable
private fun DayPreview(all: Map<RoutineId, List<DayGroup>>, date: LocalDate) {
    val items = SchedCore.day(all, date)
    val spill = SchedCore.day(all, date.minusDays(1)).filter { it.end != null && it.end.toLocalDate() == date && it.end.toLocalTime().toSecondOfDay() > 0 }
    val overlaps = SchedCore.overlaps(all, date)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            SchedCore.dayLong(date.dayOfWeek.value),
            Modifier.padding(horizontal = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = TextMain,
        )
        if (items.isEmpty() && spill.isEmpty()) {
            Note("Nothing scheduled on ${SchedCore.dayLong(date.dayOfWeek.value)}.")
        }
        spill.forEach { o ->
            PreviewRow(o.routine, "until " + SchedCore.fmt(o.end!!.hour * 60 + o.end.minute), "from the night before")
        }
        items.forEach { o ->
            val start = o.start.hour * 60 + o.start.minute
            val end = o.end?.let { it.hour * 60 + it.minute } ?: DayGroup.NO_END
            PreviewRow(o.routine, SchedCore.timeText(start, end), null)
        }
        Spacer(Modifier.height(4.dp))
        if (overlaps.isEmpty()) {
            Text(
                "No overlaps on ${SchedCore.dayLong(date.dayOfWeek.value)}",
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
        } else {
            overlaps.forEach { (a, b) ->
                Text(
                    "${a.routine.title} and ${b.routine.title} overlap. You can still save both.",
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TideAttention,
                )
            }
        }
    }
}

@Composable
private fun PreviewRow(r: RoutineId, time: String, note: String?) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .liquidGlass(RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        LensGlyph(r.glyph(), FrostTone.ICE, size = 38.dp)
        Column(Modifier.weight(1f)) {
            Text(time, style = MaterialTheme.typography.titleMedium, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        Text(r.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, color = TextMain)
        Spacer(Modifier.width(4.dp))
    }
}
