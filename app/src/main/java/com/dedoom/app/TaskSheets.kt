package com.dedoom.app

import android.app.DatePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// ============================== My Tasks: sheets ==============================
// Add (title only, details optional), edit (title, note, date, delete) and "left from yesterday"
// (move one to today, only on a tap). Tasks stay on this phone: see PrivateTasks.

private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
private val longDayFmt = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
fun taskDayText(d: LocalDate): String = d.format(dayFmt)
fun taskDayLong(d: LocalDate): String = d.format(longDayFmt)

/** "Today", "Tomorrow", "Yesterday" or "Fri 12 Dec", relative to the app day. */
fun relDay(d: LocalDate, today: LocalDate): String = when (d) {
    today -> "Today"
    today.plusDays(1) -> "Tomorrow"
    today.minusDays(1) -> "Yesterday"
    else -> taskDayText(d)
}

/**
 * The add / edit sheet. [taskId] null = a new task for [defaultDay]. [onClose] gets a short
 * confirmation to show (never the task's title), or null when nothing changed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskSheet(taskId: String?, defaultDay: LocalDate, onClose: (String?) -> Unit) {
    val c = LocalContext.current
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // Report once: a delete both removes the task (which ends the sheet) and finishes the hide animation.
    var closed by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val finish: (String?) -> Unit = { msg -> if (!closed) { closed = true; onClose(msg) } }
    val close: (String?) -> Unit = { msg -> closing = true; scope.launch { state.hide() }.invokeOnCompletion { finish(msg) } }
    val lastSeen = remember { arrayOfNulls<PrivateTask>(1) }
    ModalBottomSheet(
        onDismissRequest = { finish(null) },
        sheetState = state,
        containerColor = SpaceDialog,
        contentColor = TideText,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        PrivateTasks.version.intValue
        val live = taskId?.let { PrivateTasks.book(c).get(it) }
        if (live != null) lastSeen[0] = live
        // While closing after a delete, keep showing the form as the sheet slides away.
        val task = live ?: if (closing) lastSeen[0] else null
        if (taskId != null && task == null) {
            LaunchedEffect(Unit) { finish(null) }
            return@ModalBottomSheet
        }
        TaskForm(task, defaultDay, close)
    }
}

@Composable
private fun TaskForm(task: PrivateTask?, defaultDay: LocalDate, close: (String?) -> Unit) {
    val c = LocalContext.current
    val today = PrivateTasks.appDay()
    var title by rememberSaveable { mutableStateOf(task?.title ?: "") }
    var note by rememberSaveable { mutableStateOf(task?.note ?: "") }
    var dayEpoch by rememberSaveable { mutableStateOf(task?.day ?: defaultDay.toEpochDay()) }
    var details by rememberSaveable { mutableStateOf(task != null) }
    var error by remember { mutableStateOf<String?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    val day = LocalDate.ofEpochDay(dayEpoch)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (task == null) runCatching { focus.requestFocus() } }

    val submit: () -> Unit = {
        val r = PrivateTasks.change(c) { b ->
            if (task == null) b.add(title, note, day, PrivateTasks.newId(), Clock.ms())
            else b.edit(task.id, title, note, day)
        }
        when (r) {
            is TaskBook.Result.Invalid -> error = r.message
            is TaskBook.Result.Ok -> {
                // An edit that changes the date takes the task off this list, so offer Undo there.
                val moved = task != null && task.day != dayEpoch
                if (moved) TaskUndoBus.last = r.undo?.copy(message = "Moved to ${relDay(day, today)}.")
                close(
                    when {
                        day != defaultDay && task == null -> "Saved for ${relDay(day, today)}."
                        task == null -> "Task added."
                        moved -> "Moved to ${relDay(day, today)}."
                        else -> "Task saved."
                    }
                )
            }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (task == null) "New task" else "Task details",
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = TideText,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FrostBadge("Only you", FrostTone.NEUTRAL, glyph = Glyph.LOCK)
            Text("For ${relDay(day, today)}", style = MaterialTheme.typography.bodyMedium, color = TideDim)
        }
        FrostField(
            value = title,
            onChange = { title = it.take(TaskBook.TITLE_MAX); error = null },
            label = "Title",
            placeholder = "e.g. Send assignment",
            modifier = Modifier.focusRequester(focus),
            ime = ImeAction.Done,
            onIme = submit,
        )
        if (!details) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(onClickLabel = "Show note and date", role = Role.Button) { details = true }
                    .semantics { stateDescription = "Collapsed" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Add details", style = MaterialTheme.typography.labelLarge, color = TideAccent, fontWeight = FontWeight.SemiBold)
                FrostArrow(FrostArrowDir.DOWN, size = 16.dp)
                Text("· note, date", style = MaterialTheme.typography.bodyMedium, color = TideDim)
            }
        } else {
            FrostField(
                value = note,
                onChange = { note = it.take(TaskBook.NOTE_MAX) },
                label = "Note · optional",
                placeholder = "Anything to remember",
                singleLine = false,
            )
            Text("Date", style = MaterialTheme.typography.labelLarge, color = TideDim)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FrostArrowButton(FrostArrowDir.LEFT, "Day before") { dayEpoch -= 1 }
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .frostFace(RoundedCornerShape(14.dp), FrostTone.SMOKE)
                        .clickable(onClickLabel = "Pick a date", role = Role.Button) {
                            DatePickerDialog(c, { _, y, m, d -> dayEpoch = LocalDate.of(y, m + 1, d).toEpochDay() }, day.year, day.monthValue - 1, day.dayOfMonth).show()
                        }
                        .semantics { contentDescription = "Date: ${taskDayLong(day)}" },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FrostIcon(Glyph.CALENDAR, size = 18.dp)
                        Text(relDay(day, today).let { if (it == taskDayText(day)) it else "$it · ${taskDayText(day)}" }, style = MaterialTheme.typography.bodyLarge, color = TideText)
                    }
                }
                FrostArrowButton(FrostArrowDir.RIGHT, "Day after") { dayEpoch += 1 }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TideSelect("Today", day == today, { dayEpoch = today.toEpochDay() })
                TideSelect("Tomorrow", day == today.plusDays(1), { dayEpoch = today.plusDays(1).toEpochDay() })
            }
        }
        if (error != null) {
            Text(error!!, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, style = MaterialTheme.typography.bodyMedium, color = TideBad)
        }
        TideButton(if (task == null) "Add task" else "Save changes", Modifier.fillMaxWidth()) { submit() }
        if (task == null) {
            TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close(null) }
        } else {
            TideButton("Delete task", Modifier.fillMaxWidth(), style = TideButtonStyle.DANGER) { askDelete = true }
        }
    }

    if (askDelete && task != null) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            containerColor = CardHigh,
            title = { Text("Delete task?") },
            text = { Text("It's removed from this phone. You can undo right after.", color = TideDim) },
            confirmButton = {
                TextButton(onClick = {
                    askDelete = false
                    val r = PrivateTasks.change(c) { it.delete(task.id) }
                    if (r is TaskBook.Result.Ok) { TaskUndoBus.last = r.undo; close("Task deleted.") }
                }) { Text("Delete", color = TideBad) }
            },
            dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Cancel") } },
        )
    }
}

/** Hands a delete's or move's undo from the sheet to the task card that shows the Undo row. */
object TaskUndoBus {
    var last: TaskUndo? = null
}

/** A labelled text field on smoked frosted glass. */
@Composable
fun FrostField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    ime: ImeAction = ImeAction.Default,
    onIme: (() -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = TideDim)
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (singleLine) 52.dp else 88.dp)
                .frostFace(RoundedCornerShape(16.dp), FrostTone.SMOKE)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            val style = MaterialTheme.typography.bodyLarge.copy(color = TideText)
            if (value.isEmpty()) Text(placeholder, style = style, color = TideDim.copy(alpha = 0.8f))
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = singleLine,
                minLines = if (singleLine) 1 else 2,
                textStyle = style,
                cursorBrush = SolidColor(TideMint),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ime),
                keyboardActions = KeyboardActions(onDone = { onIme?.invoke() }),
                modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
            )
        }
    }
}

/** Unfinished tasks from yesterday. Nothing moves by itself: one tap moves one task to today. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YesterdaySheet(onMoved: (TaskUndo) -> Unit, onClose: () -> Unit) {
    val c = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SpaceDialog,
        contentColor = TideText,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        PrivateTasks.version.intValue
        val today = PrivateTasks.appDay()
        val left = PrivateTasks.book(c).leftFrom(today)
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Left from yesterday", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("${taskDayText(today.minusDays(1))} · Nothing moves by itself.", style = MaterialTheme.typography.bodyMedium, color = TideDim)
            if (left.isEmpty()) Text("Nothing left from yesterday.", style = MaterialTheme.typography.bodyLarge, color = TideDim)
            left.forEach { t ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(t.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = TideText)
                    TideButton("Move to today", style = TideButtonStyle.SECONDARY, onClickLabel = "Move ${t.title} to today") {
                        val r = PrivateTasks.change(c) { it.moveToToday(t.id, today) }
                        if (r is TaskBook.Result.Ok && r.undo != null) onMoved(r.undo)
                    }
                }
                TideDivider()
            }
            TideButton("Done", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { onClose() }
        }
    }
}
