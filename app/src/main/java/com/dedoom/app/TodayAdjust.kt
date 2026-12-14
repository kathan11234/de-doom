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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
 * Home › Your day, 0.3.9: the early Wake Check row and the Adjust today sheet. Neither changes an
 * alarm, a lock or a private task; an excused routine is simply not judged today.
 */

/**
 * One compact row above Next up while the early wake window is open (up to 4 h before the scheduled
 * wake time): "I'm awake" records the time once, then the row reads "Woke up at …" for the rest of
 * that morning. No steps, no confirmation; the alarm's own wake check is unchanged.
 */
@Composable
internal fun WakeCheckRow() {
    val c = LocalContext.current
    Schedule.version.intValue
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
            "Wake Check",
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            color = TideText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        when (row) {
            is EarlyWake.Row.Open -> LensButton(
                "I'm awake",
                bed = LensBed.CARD,
                onClickLabel = "Record that I'm awake, before the ${Night.fmtTime(Night.millis(row.wake))} wake time",
            ) { EarlyWake.log(c, row.morning) }
            is EarlyWake.Row.Logged -> Text(
                "Woke up at ${Night.fmtTime(row.at)}",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = TideDone,
                maxLines = 1,
            )
        }
    }
    HorizontalDivider(Modifier.padding(start = 22.dp, end = 22.dp, top = 10.dp, bottom = 14.dp), thickness = Dp.Hairline, color = TideHairline)
}

/** The small glass button level with the Your day title. */
@Composable
internal fun AdjustTodayButton(onClick: () -> Unit) {
    val c = LocalContext.current
    Schedule.version.intValue
    val adjusted = Excuses.get(c, Excuses.day()) != null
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
                color = TideText,
            )
        }
    }
}

/**
 * Adjust today: a reason (Sick, Out, Other) and the routines it covers, or All routines. They are
 * excused today: Excused instead of Done or Missed, and no missed-routine penalty ([Excuses]). Earlier
 * days stay as recorded and tomorrow follows the schedule. The reason stays on this phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdjustTodaySheet(onClose: () -> Unit) {
    val c = LocalContext.current
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val day = Excuses.day()
    val current = Excuses.get(c, day)
    var reason by rememberSaveable { mutableStateOf(Excuses.reasonOf(current).name) }
    var picked by rememberSaveable { mutableStateOf(current?.routines?.joinToString(",") ?: "") }
    val chosen = picked.split(',').mapNotNull { RoutineId.of(it) }.toSet()
    fun pick(next: Set<RoutineId>) { picked = RoutineId.entries.filter { it in next }.joinToString(",") { it.key } }
    val close: () -> Unit = { scope.launch { state.hide() }.invokeOnCompletion { onClose() } }

    OnSheet {
        ModalBottomSheet(
            onDismissRequest = onClose,
            sheetState = state,
            containerColor = SpaceDialog,
            contentColor = TideText,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Adjust today",
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = TideText,
                )
                Text(
                    "Choose which routines to excuse today.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = TideDim,
                )
                Text(
                    "REASON",
                    Modifier.padding(top = 4.dp).semantics { heading(); contentDescription = "Reason" },
                    style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = Pal.label,
                )
                Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ExcuseReason.entries.forEach { r ->
                        TideSelect(r.label, reason == r.name, { reason = r.name }, Modifier.weight(1f))
                    }
                }
                // A routine already counted as missed today can't be excused (its break stays).
                val before = current?.routines?.mapNotNull { RoutineId.of(it) }?.toSet().orEmpty()
                val open = RoutineId.entries.filter { it in before || !Excuses.counted(c, it, day) }
                Column(Modifier.fillMaxWidth()) {
                    PickRow("All routines", null, open.isNotEmpty() && chosen.containsAll(open), enabled = open.isNotEmpty(), divider = false) { on ->
                        pick(if (on) open.toSet() else emptySet())
                    }
                    RoutineId.entries.forEach { r ->
                        val line = when {
                            r !in open -> "Already counted as missed today"
                            r == RoutineId.SLEEP -> "This morning's wake check"
                            else -> null
                        }
                        PickRow(r.title, line, r in chosen, enabled = r in open) { on -> pick(if (on) chosen + r else chosen - r) }
                    }
                }
                Text(
                    "Excused routines won\u2019t trigger a missed-routine penalty today. App locks stay on.",
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TideDim,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                val n = chosen.size
                TideButton(
                    when {
                        n == 0 && current != null -> "Back to normal today"
                        n == 0 -> "Choose routines"
                        n == 1 -> "Excuse 1 routine"
                        else -> "Excuse $n routines"
                    },
                    Modifier.fillMaxWidth(),
                    enabled = n > 0 || current != null,
                ) {
                    Excuses.setToday(c, ExcuseReason.valueOf(reason), chosen)
                    close()
                }
            }
        }
    }
}

@Composable
private fun PickRow(title: String, line: String?, checked: Boolean, enabled: Boolean = true, divider: Boolean = true, onChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        if (divider) HorizontalDivider(Modifier.padding(start = 50.dp), thickness = Dp.Hairline, color = TideHairline)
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
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = if (enabled) TideText else TideDim)
                if (line != null) Text(line, style = MaterialTheme.typography.bodySmall, color = TideDim)
            }
        }
    }
}
