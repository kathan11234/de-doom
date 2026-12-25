@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.dedoom.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/*
 * Home › Your day, 0.3.9: the early wake check row and the Adjust today sheet. Neither changes an
 * alarm, a lock or a private task; an excused routine is simply not judged today.
 */

/**
 * One compact row above Next up. On alarm mornings, up to 4 h before the scheduled wake time: "I'm awake" only notes
 * the time, then the row reads "Got up at …" until the wake check is done or noon; the 60 steps are unchanged. On a
 * morning without an alarm, from 4:00 am while the Night Lock is on: "Woke up early" ends it ([Night.wakeEarly]).
 */
@Composable
internal fun WakeCheckRow() {
    val c = LocalContext.current
    Schedule.version.intValue
    // 4:00 am, the wake time and the lock's own end pass while Home is open.
    rememberTicker(30_000)
    val row = EarlyWake.row(c) ?: return
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp)
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FrostIcon(Glyph.SUN, size = 24.dp)
        Text(
            if (row is EarlyWake.Row.Release) "Night Lock is on" else "Up early?",
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            color = Pal.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        when (row) {
            is EarlyWake.Row.Open -> LensButton(
                "I'm awake",
                bed = LensBed.CARD,
                onClickLabel = "Record that I'm awake, before the ${Night.fmtTime(Night.millis(row.wake))} wake time",
            ) { EarlyWake.log(c, row.morning) }
            EarlyWake.Row.Release -> LensButton(
                "Woke up early",
                bed = LensBed.CARD,
                onClickLabel = "Record that I woke up and end Night Lock",
            ) { Night.wakeEarly(c) }
            is EarlyWake.Row.Logged -> Text(
                "Got up at ${Night.fmtTime(row.at)}",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = Pal.text,
                maxLines = 1,
            )
        }
    }
    HorizontalDivider(Modifier.padding(start = 22.dp, end = 22.dp, top = 10.dp, bottom = 14.dp), thickness = Dp.Hairline, color = Pal.hairline)
}

/**
 * Last night's sleep from phone use (build 67), on Home for the day it ends on: "Slept 11:30 pm – 7:00 am · 7 h 28 m".
 * A record only. Nothing shows until the first unlock of the morning, or when the night couldn't be worked out.
 */
@Composable
internal fun SleepRow() {
    val c = LocalContext.current
    Sleep.version.intValue
    rememberTicker(60_000)
    val now = Night.now()
    if (now.hour >= 18) return
    val r = Sleep.get(c, now.toLocalDate()) ?: return
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp)
            .heightIn(min = 52.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FrostIcon(Glyph.MOON, size = 24.dp)
        Column(Modifier.weight(1f)) {
            Text(
                "Slept ${SleepCore.dur(r.sleptMs)}",
                style = MaterialTheme.typography.titleMedium,
                color = Pal.text,
                maxLines = 1,
            )
            Text(
                listOfNotNull("${Night.fmtTime(r.asleep)} – ${Night.fmtTime(r.woke)}", SleepCore.upsText(r) { Night.fmtTime(it) }).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = Pal.dim,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    HorizontalDivider(Modifier.padding(start = 22.dp, end = 22.dp, top = 10.dp, bottom = 14.dp), thickness = Dp.Hairline, color = Pal.hairline)
}

/** The small glass button level with the Your day title. */
@Composable
internal fun AdjustTodayButton(day: Long, onClick: () -> Unit) {
    val c = LocalContext.current
    Schedule.version.intValue
    val adjusted = (RulesCore.excuseDays(Night.now()) + java.time.LocalDate.ofEpochDay(day)).any { Excuses.get(c, it) != null }
    // A small glass pill level with the title; the touch target stays 48 dp tall.
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(interactionSource = source, indication = null, onClickLabel = "Adjust today's routines", role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .pressBounce(source)
                .lensGlass(CircleShape, LensBed.CARD)
                .clip(CircleShape)
                .indication(source, GlassFocusIndication)
                .padding(horizontal = 14.dp, vertical = 7.dp),
        ) {
            Text(
                if (adjusted) "Adjusted" else "Adjust today",
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 14.sp),
                fontWeight = FontWeight.SemiBold,
                color = Pal.text,
            )
        }
    }
}

/**
 * Adjust today: a reason (Sick, Out, Other) and the routines it covers, or All routines. They are
 * excused today: Excused instead of Done or Missed, and no missed-routine penalty ([Excuses]). Earlier
 * days stay as recorded and tomorrow follows the schedule. A linked
 * partner reads the reason in Activity, so none is chosen until the user does.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdjustTodaySheet(onClose: () -> Unit) {
    val c = LocalContext.current
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // Until 5 am there are two days one can mean: the coming morning's (chosen first) and the one ending.
    val days = RulesCore.excuseDays(Night.now())
    var dayKey by rememberSaveable { mutableStateOf(days.first().toString()) }
    val day = days.firstOrNull { it.toString() == dayKey } ?: days.first()
    val current = Excuses.get(c, day)
    var reason by rememberSaveable(day.toString()) { mutableStateOf(if (current == null) "" else Excuses.reasonOf(current).name) }
    var picked by rememberSaveable(day.toString()) { mutableStateOf(current?.routines?.joinToString(",") ?: "") }
    val chosen = picked.split(',').mapNotNull { RoutineId.of(it) }.toSet()
    fun pick(next: Set<RoutineId>) { picked = RoutineId.entries.filter { it in next }.joinToString(",") { it.key } }
    val close: () -> Unit = { scope.launch { state.hide() }.invokeOnCompletion { onClose() } }

    GlassSheet(onDismissRequest = onClose, sheetState = state) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Adjust today",
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Pal.text,
            )
            if (days.size > 1) {
                ExcuseDayPick(days, day) { dayKey = it.toString() }
                SheetNote(excuseDayText(day))
            }
            Text(
                "REASON",
                Modifier.padding(top = 4.dp).semantics { heading(); contentDescription = "Reason" },
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp),
                fontWeight = FontWeight.SemiBold,
                color = Pal.label,
            )
            // Wraps to more lines with large text instead of squeezing the words.
            FlowRow(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ExcuseReason.entries.forEach { r ->
                    TideSelect(r.label, reason == r.name, { reason = r.name }, Modifier.weight(1f))
                }
            }
            // A routine already counted as missed today can't be excused (its break stays).
            val before = current?.routines?.mapNotNull { RoutineId.of(it) }?.toSet().orEmpty()
            // Their time has passed: they stay excused, or going back to normal would record them as missed.
            val stay = remember(day.toString(), Schedule.version.intValue) { Excuses.locked(c, day) }
            // One already done stays shown as done, and a rest day has no workout to excuse.
            val done = RoutineId.entries.filter { it !in before && Excuses.done(c, it, day) }
            val rest = RoutineId.WORKOUT !in before && RoutineId.WORKOUT !in done && !Rules.isWorkoutDay(c, day)
            val open = RoutineId.entries.filter { it in before || it !in done && !(rest && it == RoutineId.WORKOUT) && !Excuses.counted(c, it, day) }
            Column(Modifier.fillMaxWidth()) {
                PickRow("All routines", null, open.isNotEmpty() && chosen.containsAll(open), enabled = open.isNotEmpty(), divider = false) { on ->
                    pick(if (on) open.toSet() else stay)
                }
                RoutineId.entries.forEach { r ->
                    val line = when {
                        r == RoutineId.SLEEP && r in stay -> "This morning stays excused"
                        r in stay -> "Its time has passed, so it stays excused"
                        r in done -> "Done today"
                        rest && r == RoutineId.WORKOUT -> "Rest day"
                        r !in open -> "Already counted as missed today"
                        r == RoutineId.SLEEP -> if (days.size > 1) "The wake check of ${CtlCore.dayShort(day)}" else "This morning's wake check"
                        else -> null
                    }
                    PickRow(r.title, line, r in chosen || r in stay, enabled = r in open && r !in stay) { on -> pick(if (on) chosen + r else chosen - r) }
                }
            }
            Text(
                "No missed-routine penalty ${if (days.size > 1) "that day" else "today"}. App locks stay on." +
                    if (Link.paired(c)) " Your partner sees this with the reason." else "",
                Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodyMedium,
                color = Pal.dim,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            val n = (chosen + stay).size
            // Only what can't be taken back is left of an excuse that covered more.
            val back = current != null && (chosen - stay).isEmpty() && current.routines.size > stay.size
            TideButton(
                when {
                    back -> if (days.size > 1) "Back to normal" else "Back to normal today"
                    n == 0 -> "Choose routines"
                    reason.isEmpty() -> "Choose a reason"
                    n == 1 -> "Excuse 1 routine"
                    else -> "Excuse $n routines"
                },
                Modifier.fillMaxWidth(),
                enabled = (n > 0 && reason.isNotEmpty()) || (n == 0 && current != null),
            ) {
                Excuses.setToday(c, ExcuseReason.entries.firstOrNull { it.name == reason } ?: Excuses.reasonOf(current), chosen, day)
                close()
            }
        }
    }
}

@Composable
private fun PickRow(title: String, line: String?, checked: Boolean, enabled: Boolean = true, divider: Boolean = true, onChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        if (divider) HorizontalDivider(Modifier.padding(start = 50.dp), thickness = Dp.Hairline, color = Pal.hairline)
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            FrostCheck(checked, enabled = enabled, size = 24.dp)
            Column {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = if (enabled) Pal.text else Pal.dim)
                if (line != null) Text(line, style = MaterialTheme.typography.bodySmall, color = Pal.dim)
            }
        }
    }
}
