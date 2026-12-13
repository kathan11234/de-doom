package com.dedoom.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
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
    val finish: (String?) -> Unit = { msg ->
        if (!closed) {
            closed = true
            // A new task for today is handed to My Tasks now that the sheet is gone, so it settles in view.
            TaskArrival.pending?.let { TaskArrival.arrived.value = it }
            TaskArrival.pending = null
            onClose(msg)
        }
    }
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
    var due by rememberSaveable { mutableStateOf(task?.due ?: -1) }
    var details by rememberSaveable { mutableStateOf(task != null) }
    var error by remember { mutableStateOf<String?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val day = LocalDate.ofEpochDay(dayEpoch)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (task == null) runCatching { focus.requestFocus() } }

    val submit: () -> Unit = {
        val newId = if (task == null) PrivateTasks.newId() else null
        val r = PrivateTasks.change(c) { b ->
            if (task == null) b.add(title, note, day, newId!!, Clock.ms(), due)
            else b.edit(task.id, title, note, day, due)
        }
        if (r is TaskBook.Result.Ok && newId != null && day == today) TaskArrival.pending = newId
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
        SheetHeader(if (task == null) "New task" else "Task details") { close(null) }
        FrostField(
            value = title,
            onChange = { title = it.take(TaskBook.TITLE_MAX); error = null },
            label = "Title",
            placeholder = if (details) "e.g. Send assignment" else "Title",
            modifier = Modifier.focusRequester(focus),
            ime = ImeAction.Done,
            onIme = submit,
            showLabel = details,
        )
        if (task == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DetailsToggle(details) { details = !details }
                // Collapsed quick add still says which day it lands on when that isn't today.
                if (!details && day != today) Text("For ${dateValue(day, today)}", style = MaterialTheme.typography.bodyMedium, color = TideDim)
            }
        }
        if (details) {
            FrostField(
                value = note,
                onChange = { note = it.take(TaskBook.NOTE_MAX) },
                label = "Note · optional",
                placeholder = "Anything to remember",
                singleLine = false,
            )
            DateRow(day, today) { picking = true }
            DueRow(due, onPick = { due = it }, onClear = { due = -1 })
        }
        if (error != null) {
            Text(error!!, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, style = MaterialTheme.typography.bodyMedium, color = TideBad)
        }
        TideButton(if (task == null) "Add task" else "Save changes", Modifier.fillMaxWidth()) { submit() }
        if (task != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { askDelete = true },
                contentAlignment = Alignment.Center,
            ) {
                Text("Delete task", style = MaterialTheme.typography.titleMedium, color = DeleteInk)
            }
        }
    }

    if (picking) {
        DatePickerSheet(day, today, onDone = { dayEpoch = it.toEpochDay() }, onClose = { picking = false })
    }
    if (askDelete && task != null) {
        DeleteTaskDialog(task.title, onCancel = { askDelete = false }) {
            askDelete = false
            val r = PrivateTasks.change(c) { it.delete(task.id) }
            if (r is TaskBook.Result.Ok) { TaskUndoBus.last = r.undo; close("Task deleted.") }
        }
    }
}

private val DeleteInk: Color get() = Pal.bad
private val valueFmt = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)

/** "Sat, 12 Dec", with Today / Tomorrow / Yesterday in front when it is one of those. */
private fun dateValue(d: LocalDate, today: LocalDate): String {
    val v = d.format(valueFmt)
    return when (d) {
        today -> "Today, $v"
        today.plusDays(1) -> "Tomorrow, $v"
        today.minusDays(1) -> "Yesterday, $v"
        else -> v
    }
}

/** Sheet title, the "Only you" note and a frosted close button. */
@Composable
private fun SheetHeader(title: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title,
            Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = TideText,
        )
        Row(
            Modifier.semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FrostIcon(Glyph.LOCK, size = 16.dp, ink = TideDim)
            Text("Only you", style = MaterialTheme.typography.bodyMedium, color = TideDim)
        }
        Box(
            Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = "Close") { onClose() }
                .semantics { contentDescription = "Close" },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(34.dp).frostFace(RoundedCornerShape(10.dp), FrostTone.ICE), contentAlignment = Alignment.Center) {
                FrostIcon(Glyph.CROSS, size = 20.dp)
            }
        }
    }
}

/** Short filled slate button: "Add details ⌄" / "Hide details ⌃". Hiding keeps what was typed. */
@Composable
private fun DetailsToggle(open: Boolean, onToggle: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .clickable(role = Role.Button, onClickLabel = if (open) "Hide note and date" else "Show note and date") { onToggle() }
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.frostFace(shape, FrostTone.SLATE).padding(start = 16.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(if (open) "Hide details" else "Add details", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = FrostTone.SLATE.ink)
            FrostArrow(if (open) FrostArrowDir.UP else FrostArrowDir.DOWN, size = 16.dp, ink = FrostTone.SLATE.ink)
        }
    }
}

/** A field-like row: calendar, "Date", the chosen day and a chevron. Opens the date sheet. */
@Composable
private fun DateRow(day: LocalDate, today: LocalDate, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .frostFace(shape, FrostTone.SMOKE)
            .clickable(role = Role.Button, onClickLabel = "Pick a date") { onClick() }
            .semantics(mergeDescendants = true) { contentDescription = "Date, ${taskDayLong(day)}" }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FrostIcon(Glyph.CALENDAR, size = 20.dp)
        Text("Date", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = TideText)
        Text(dateValue(day, today), style = MaterialTheme.typography.bodyLarge, color = TideText)
        FrostArrow(FrostArrowDir.RIGHT, size = 16.dp)
    }
}

/** "Due time": optional. The row opens the time picker; Clear removes the time. */
@Composable
private fun DueRow(due: Int, onPick: (Int) -> Unit, onClear: () -> Unit) {
    val c = LocalContext.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .frostFace(shape, FrostTone.SMOKE)
            .clickable(role = Role.Button, onClickLabel = "Pick a due time") {
                val start = if (due >= 0) due else 21 * 60
                android.app.TimePickerDialog(c, { _, h, m -> onPick(h * 60 + m) }, start / 60, start % 60, false).show()
            }
            .semantics(mergeDescendants = true) { contentDescription = "Due time, " + if (due >= 0) Night.fmtMin(due) else "none" }
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FrostIcon(Glyph.CLOCK, size = 20.dp)
        Text("Due time", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = TideText)
        Text(if (due >= 0) Night.fmtMin(due) else "Optional", style = MaterialTheme.typography.bodyLarge, color = if (due >= 0) TideText else TideDim)
        if (due >= 0) {
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClickLabel = "Clear the due time") { onClear() }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { Text("Clear", style = MaterialTheme.typography.labelLarge, color = TideAccent, fontWeight = FontWeight.SemiBold) }
        } else {
            FrostArrow(FrostArrowDir.RIGHT, size = 16.dp, modifier = Modifier.padding(end = 12.dp))
        }
    }
}

private val monthFmt = DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH)

/**
 * "Pick a date": a Monday-first month grid on frosted tiles, Cancel and Done. Done hands the date over
 * at once ([onDone]); the sheet then slides away and [onClose] removes it (also after Cancel, a swipe
 * or Back).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DatePickerSheet(initial: LocalDate, today: LocalDate, onDone: (LocalDate) -> Unit, onClose: () -> Unit) {
    var picked by rememberSaveable { mutableStateOf(initial.toEpochDay()) }
    var month by rememberSaveable { mutableStateOf(initial.withDayOfMonth(1).toEpochDay()) }
    val first = LocalDate.ofEpochDay(month)
    val chosen = LocalDate.ofEpochDay(picked)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val onCancel = rememberSheetCloser(sheet, onClose)
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = sheet,
        containerColor = SpaceDialog,
        contentColor = TideText,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Pick a date", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TideText)
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClickLabel = "Close") { onCancel() }
                        .semantics { contentDescription = "Close" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(34.dp).frostFace(RoundedCornerShape(10.dp), FrostTone.ICE), contentAlignment = Alignment.Center) {
                        FrostIcon(Glyph.CROSS, size = 20.dp)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FrostArrowButton(FrostArrowDir.LEFT, "Previous month") { month = first.minusMonths(1).toEpochDay() }
                Row(
                    Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(first.format(monthFmt), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = TideText)
                    Text("  ${first.year}", style = MaterialTheme.typography.titleMedium, color = TideDim)
                }
                FrostArrowButton(FrostArrowDir.RIGHT, "Next month") { month = first.plusMonths(1).toEpochDay() }
            }
            Row(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
                listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").forEach {
                    Text(it, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = TideDim, textAlign = TextAlign.Center)
                }
            }
            val lead = first.dayOfWeek.value - 1
            val days = first.lengthOfMonth()
            val rows = (lead + days + 6) / 7
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (r in 0 until rows) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (col in 0 until 7) {
                            val n = r * 7 + col - lead + 1
                            if (n < 1 || n > days) {
                                Spacer(Modifier.weight(1f))
                            } else {
                                val d = first.withDayOfMonth(n)
                                val sel = d == chosen
                                val shape = RoundedCornerShape(12.dp)
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .heightIn(min = 44.dp)
                                        // The newly picked day lands with one tiny settle.
                                        .settleOnChange(sel, active = sel)
                                        .clip(shape)
                                        .frostFace(shape, if (sel) FrostTone.MINT else FrostTone.ICE)
                                        .then(if (d == today && !sel) Modifier.border(1.5.dp, TideMint.copy(alpha = 0.85f), shape) else Modifier)
                                        .selectable(selected = sel, role = Role.RadioButton) { picked = d.toEpochDay() }
                                        .semantics { contentDescription = taskDayLong(d) + if (d == today) ", today" else "" },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "$n",
                                        Modifier.clearAndSetSemantics {},
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                        color = if (sel) FrostMintInk else TideText,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TideButton("Cancel", Modifier.weight(1f), style = TideButtonStyle.SECONDARY) { onCancel() }
                TideButton("Done", Modifier.weight(1f)) { onDone(LocalDate.ofEpochDay(picked)); onCancel() }
            }
        }
    }
}

/** "Delete task?" on a frosted card, naming the task. Shown on this phone only. */
@Composable
private fun DeleteTaskDialog(title: String, onCancel: () -> Unit, onDelete: () -> Unit) {
    Dialog(onDismissRequest = onCancel) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(SpaceDialog)
                .frostFace(RoundedCornerShape(28.dp), FrostTone.ICE)
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Delete task?", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TideText)
            Text(
                "Remove \u201c$title\u201d from My Tasks? You can undo right after.",
                style = MaterialTheme.typography.bodyLarge,
                color = TideDim,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TideButton("Cancel", Modifier.weight(1f), style = TideButtonStyle.SECONDARY) { onCancel() }
                TideButton("Delete task", Modifier.weight(1f), style = TideButtonStyle.DANGER) { onDelete() }
            }
        }
    }
}

/**
 * A task just added for today: [pending] while the add sheet is still closing, then [arrived] (read by
 * My Tasks, which puts it in front with a short settle and clears it). Holds an id only, never the title.
 */
object TaskArrival {
    internal var pending: String? = null
    val arrived = mutableStateOf<String?>(null)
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
    showLabel: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showLabel) Text(label, style = MaterialTheme.typography.labelLarge, color = TideDim)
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
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberSheetCloser(sheet, onClose)
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = sheet,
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
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Left from yesterday", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TideText)
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClickLabel = "Close") { close() }
                        .semantics { contentDescription = "Close" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(34.dp).frostFace(RoundedCornerShape(10.dp), FrostTone.ICE), contentAlignment = Alignment.Center) {
                        FrostIcon(Glyph.CROSS, size = 20.dp)
                    }
                }
            }
            if (left.isEmpty()) Text("Nothing left from yesterday.", style = MaterialTheme.typography.bodyLarge, color = TideDim)
            left.forEach { t ->
                val shape = RoundedCornerShape(16.dp)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp)
                        .frostFace(shape, FrostTone.SMOKE)
                        .padding(start = 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(t.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = TideText)
                    TideButton("Move to today", style = TideButtonStyle.SECONDARY, onClickLabel = "Move ${t.title} to today") {
                        val r = PrivateTasks.change(c) { it.moveToToday(t.id, today) }
                        if (r is TaskBook.Result.Ok && r.undo != null) onMoved(r.undo)
                    }
                }
            }
            Text(
                "Tasks stay on their original date until you move them.",
                Modifier.fillMaxWidth().padding(top = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = TideDim,
                textAlign = TextAlign.Center,
            )
        }
    }
}
