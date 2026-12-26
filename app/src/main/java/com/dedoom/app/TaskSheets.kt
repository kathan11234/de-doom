package com.dedoom.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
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
    // A new task opens with the keyboard, rising with it (see GlassSheet); an existing one opens as usual.
    val state = if (taskId == null) rememberKeyboardSheetState() else rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // Report once: a delete both removes the task (which ends the sheet) and finishes the hide animation.
    var closed by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val finish: (String?) -> Unit = { msg ->
        if (!closed) {
            closed = true
            // A new task for today is handed to My Tasks now that the sheet is gone, so it settles in view.
            TaskArrival.land()
            onClose(msg)
        }
    }
    val close: (String?) -> Unit = { msg -> closing = true; scope.launch { state.hide() }.invokeOnCompletion { finish(msg) } }
    // An outside tap, a swipe or Back keeps what was typed for the next time (Drafts); the cross drops it.
    val lastSeen = remember { arrayOfNulls<PrivateTask>(1) }
    GlassSheet(onDismissRequest = { finish(null) }, sheetState = state, keyboardOpening = taskId == null) {
        PrivateTasks.version.intValue
        val live = taskId?.let { PrivateTasks.book(c).get(it) }
        if (live != null) lastSeen[0] = live
        // While closing after a delete, keep showing the form as the sheet slides away.
        val task = live ?: if (closing) lastSeen[0] else null
        if (taskId != null && task == null) {
            LaunchedEffect(Unit) { finish(null) }
            return@GlassSheet
        }
        TaskForm(task, defaultDay, closing, close)
    }
}

/**
 * The same form on Home's glass card (HomeCards.kt) instead of a sheet; [leave] takes the card away. Its title field asks
 * for the keyboard as the card opens, and the card goes to its place above it in one motion.
 */
@Composable
internal fun TaskCard(taskId: String?, defaultDay: LocalDate, leave: () -> Unit) {
    val c = LocalContext.current
    val home = LocalHomeLens.current
    PrivateTasks.version.intValue
    var closing by remember { mutableStateOf(false) }
    val lastSeen = remember { arrayOfNulls<PrivateTask>(1) }
    val live = taskId?.let { PrivateTasks.book(c).get(it) }
    if (live != null) lastSeen[0] = live
    // After a delete the form stays while the card goes back.
    val task = live ?: if (closing) lastSeen[0] else null
    if (taskId != null && task == null) {
        LaunchedEffect(Unit) { leave() }
        return
    }
    Box(Modifier.padding(top = 14.dp)) {
        TaskForm(task, defaultDay, closing) { msg ->
            if (!closing) {
                closing = true
                val u = TaskUndoBus.last
                TaskUndoBus.last = null
                // The Undo row already says what happened, so only plain saves get a toast.
                if (u != null && home != null) home.undo = u
                else if (msg != null) android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_SHORT).show()
                leave()
            }
        }
    }
}

/** Takes back what [HomeLens.undo] remembers, and puts that task in front again. */
internal fun undoTask(c: android.content.Context, home: HomeLens) {
    val u = home.undo ?: return
    PrivateTasks.change(c) { it.undo(u) }
    home.front = u.id
    home.undo = null
}

/** "Task complete" and Undo, on the pill that grew out of the round checkbox. It leaves by itself. */
@Composable
internal fun LensScope.TaskDonePill() {
    val c = LocalContext.current
    val home = LocalHomeLens.current ?: return
    LaunchedEffect(Unit) { delay(DONE_PILL_MS); hide(over = true) }
    CompactCard(Glyph.CHECK, "Task complete", "Undo", "Undo: Task completed.", Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        undoTask(c, home)
        hide(over = true)
    }
}

/** After it, Home's own Undo line stays for the rest of the time. */
private const val DONE_PILL_MS = 3_400L

@Composable
private fun TaskForm(task: PrivateTask?, defaultDay: LocalDate, closing: Boolean, close: (String?) -> Unit) {
    val c = LocalContext.current
    val today = PrivateTasks.appDay()
    val draftKey = "task_${task?.id.orEmpty()}"
    val base = remember { TaskDraft(task?.title ?: "", task?.note ?: "", task?.day ?: -1, task?.due ?: -1).encode() }
    // What was typed before a slip closed the sheet.
    val kept = remember { Drafts.get(draftKey, base)?.let { TaskDraft.decode(it) } }
    var title by rememberSaveable { mutableStateOf(kept?.title ?: task?.title ?: "") }
    var note by rememberSaveable { mutableStateOf(kept?.note ?: task?.note ?: "") }
    var dayEpoch by rememberSaveable { mutableStateOf(kept?.day?.takeIf { it >= 0 } ?: task?.day ?: defaultDay.toEpochDay()) }
    var due by rememberSaveable { mutableStateOf(kept?.due ?: task?.due ?: -1) }
    var details by rememberSaveable { mutableStateOf(task != null || kept != null && (kept.note.isNotEmpty() || kept.day >= 0 || kept.due >= 0)) }
    // A new task's day counts as typed only when another one was picked.
    val draft = TaskDraft(title, note, if (task == null && dayEpoch == defaultDay.toEpochDay()) -1 else dayEpoch, due).encode()
    LaunchedEffect(draft, closing) { if (!closing) Drafts.put(draftKey, base, draft) }
    val leave: (String?) -> Unit = { msg -> Drafts.drop(draftKey); close(msg) }
    var error by remember { mutableStateOf<String?>(null) }
    var askDelete by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val day = LocalDate.ofEpochDay(dayEpoch)
    val focus = remember { FocusRequester() }
    // A new task opens with the keyboard on the title, asked for once, as the sheet opens: the sheet
    // waits for the keyboard and rises with it (GlassSheet's keyboardOpening).
    LaunchedEffect(Unit) { if (task == null) runCatching { focus.requestFocus() } }

    // Once it is closing, a second tap saves nothing again.
    val submit: () -> Unit = submit@{
        if (closing) return@submit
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
                if (moved) TaskUndoBus.last = r.undo?.copy(message = "Moved to ${dayInText(day, today)}.")
                leave(
                    when {
                        day != defaultDay && task == null -> "Saved for ${dayInText(day, today)}."
                        task == null -> "Task added."
                        moved -> "Moved to ${dayInText(day, today)}."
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
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetHeader(if (task == null) "New task" else "Task details") { leave(null) }
        FrostField(
            value = title,
            // It grows to four lines, but stays one paragraph.
            onChange = { title = it.replace('\n', ' ').take(TaskBook.TITLE_MAX); error = null },
            maxLines = 4,
            label = "Title",
            placeholder = if (details) "" else "Title",
            modifier = Modifier.focusRequester(focus),
            ime = ImeAction.Done,
            onIme = submit,
            showLabel = details,
        )
        if (task == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DetailsToggle(details) { details = !details }
                // Collapsed quick add still says which day it lands on when that isn't today.
                if (!details && day != today) Text("For ${dateValue(day, today)}", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            }
        }
        if (details) {
            FrostField(
                value = note,
                onChange = { note = it.take(TaskBook.NOTE_MAX) },
                label = "Note · optional",
                placeholder = "",
                singleLine = false,
            )
            DateRow(day, today) { picking = true }
            DueRow(due, onPick = { due = it }, onClear = { due = -1 })
        }
        if (task != null && kept != null && draft != base) {
            Text("Your changes from before aren't saved yet.", style = MaterialTheme.typography.bodyMedium, color = Pal.attention)
        }
        if (error != null) {
            Text(error!!, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, style = MaterialTheme.typography.bodyMedium, color = Pal.bad)
        }
        TideButton(if (task == null) "Add task" else "Save changes", Modifier.fillMaxWidth()) { submit() }
        if (task != null) {
            TideButton("Delete task", Modifier.fillMaxWidth(), style = TideButtonStyle.DANGER) { askDelete = true }
        }
    }

    if (picking) {
        DatePickerSheet(day, today, onDone = { dayEpoch = it.toEpochDay() }, onClose = { picking = false })
    }
    if (askDelete && task != null) {
        DeleteTaskDialog(task.title, onCancel = { askDelete = false }) {
            askDelete = false
            val r = PrivateTasks.change(c) { it.delete(task.id) }
            if (r is TaskBook.Result.Ok) { TaskUndoBus.last = r.undo; leave("Task deleted.") }
        }
    }
}

/** What an open task sheet holds ([Drafts]). [day] -1: the day it opened for. */
@Serializable
private data class TaskDraft(val title: String, val note: String, val day: Long, val due: Int) {
    fun encode(): String = JsonCfg.encodeToString(serializer(), this)

    companion object {
        fun decode(s: String): TaskDraft? = runCatching { JsonCfg.decodeFromString(serializer(), s) }.getOrNull()
    }
}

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

/** Sheet title and a frosted close button (My Tasks itself is labeled Private). */
@Composable
internal fun SheetHeader(title: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title,
            Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = Pal.text,
        )
        GlassIconButton(Glyph.CROSS, "Close") { onClose() }
    }
}

/** Short filled slate button: "Add details ⌄" / "Hide details ⌃". Hiding keeps what was typed. */
@Composable
private fun DetailsToggle(open: Boolean, onToggle: () -> Unit) {
    val shape = RoundedCornerShape(50)
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .pressBounce(source)
            .clip(shape)
            .clickable(interactionSource = source, indication = GlassFocusIndication, role = Role.Button, onClickLabel = if (open) "Hide note and date" else "Show note and date") { onToggle() }
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.glassFace(shape, LocalGlassBed.current, tint = FrostTone.SLATE.tint, depth = 0.7f).padding(start = 16.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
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
    val shape = Corners.field
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .glassFace(shape, LocalGlassBed.current, edge = 0.8f, depth = 0.5f)
            .clickable(role = Role.Button, onClickLabel = "Pick a date") { onClick() }
            .semantics(mergeDescendants = true) { contentDescription = "Date, ${taskDayLong(day)}" }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FrostIcon(Glyph.CALENDAR, size = 20.dp)
        Text("Date", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = Pal.text, maxLines = 1, softWrap = false)
        Text(dateValue(day, today), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = Pal.text, textAlign = TextAlign.End)
        FrostArrow(FrostArrowDir.RIGHT, size = 16.dp)
    }
}

/** "Due time": optional. The row opens the time picker; Clear removes the time. */
@Composable
private fun DueRow(due: Int, onPick: (Int) -> Unit, onClear: () -> Unit) {
    val c = LocalContext.current
    val shape = Corners.field
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .glassFace(shape, LocalGlassBed.current, edge = 0.8f, depth = 0.5f)
            .clickable(role = Role.Button, onClickLabel = "Pick a due time") {
                val start = if (due >= 0) due else 21 * 60
                showTimePicker(c, start, onPick)
            }
            .semantics(mergeDescendants = true) { contentDescription = "Due time, " + if (due >= 0) Night.fmtMin(due) else "none" }
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FrostIcon(Glyph.CLOCK, size = 20.dp)
        Text("Due time", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = Pal.text)
        Text(if (due >= 0) Night.fmtMin(due) else "Optional", style = MaterialTheme.typography.bodyLarge, color = if (due >= 0) Pal.text else Pal.dim)
        if (due >= 0) {
            TideButton("Clear", style = TideButtonStyle.QUIET, onClickLabel = "Clear the due time") { onClear() }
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
    GlassSheet(onDismissRequest = onClose, sheetState = sheet) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Pick a date", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Pal.text)
                GlassIconButton(Glyph.CROSS, "Close") { onCancel() }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FrostArrowButton(FrostArrowDir.LEFT, "Previous month") { month = first.minusMonths(1).toEpochDay() }
                Row(
                    Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(first.format(monthFmt), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Pal.text)
                    Text("  ${first.year}", style = MaterialTheme.typography.titleMedium, color = Pal.dim)
                }
                FrostArrowButton(FrostArrowDir.RIGHT, "Next month") { month = first.plusMonths(1).toEpochDay() }
            }
            Row(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
                listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").forEach {
                    Text(it, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Pal.dim, textAlign = TextAlign.Center)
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
                                val shape = Corners.small
                                val source = remember { MutableInteractionSource() }
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .heightIn(min = 44.dp)
                                        // The newly picked day lands with one tiny settle.
                                        .settleOnChange(sel, active = sel)
                                        .pressBounce(source)
                                        .glassFace(shape, LocalGlassBed.current, tint = if (sel) Pal.green else null, edge = 0.85f, depth = 0.45f)
                                        .clip(shape)
                                        .then(if (d == today && !sel) Modifier.border(1.5.dp, Pal.green.copy(alpha = 0.85f), shape) else Modifier)
                                        .selectable(selected = sel, interactionSource = source, indication = GlassFocusIndication, role = Role.RadioButton) { picked = d.toEpochDay() }
                                        .semantics { contentDescription = taskDayLong(d) + if (d == today) ", today" else "" },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "$n",
                                        Modifier.clearAndSetSemantics {},
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                        color = if (sel) Pal.onGreen else Pal.text,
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
    OnSheet {
        Dialog(onDismissRequest = onCancel) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .glassPanel(Corners.hero)
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Delete task?", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Pal.text)
                Text(
                    "Remove \u201c$title\u201d from My Tasks? You can undo right after.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Pal.dim,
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
}

/**
 * A task just added for today: [pending] while the add sheet is still closing, then [arrived] (read by
 * My Tasks, which puts it in front with a short settle and clears it). Holds an id only, never the title.
 */
object TaskArrival {
    internal var pending: String? = null
    val arrived = mutableStateOf<String?>(null)

    /** The sheet or card is gone: it settles in view now. */
    fun land() {
        pending?.let { arrived.value = it }
        pending = null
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
    showLabel: Boolean = true,
    /** More than one: a one-line field that grows with a long text. */
    maxLines: Int = 1,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showLabel) Text(label, style = MaterialTheme.typography.labelLarge, color = Pal.dim)
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (singleLine) 52.dp else 88.dp)
                .frostFace(Corners.field, FrostTone.SMOKE)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            val style = MaterialTheme.typography.bodyLarge.copy(color = Pal.text)
            if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = style, color = Pal.dim.copy(alpha = 0.8f))
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = singleLine && maxLines == 1,
                maxLines = if (singleLine) maxLines else Int.MAX_VALUE,
                minLines = if (singleLine) 1 else 2,
                textStyle = style,
                cursorBrush = SolidColor(Pal.green),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ime),
                keyboardActions = KeyboardActions(onDone = { onIme?.invoke() }),
                modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
            )
        }
    }
}

/** Unfinished tasks from earlier days. Nothing moves by itself: one tap moves one task to today. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YesterdaySheet(onMoved: (TaskUndo) -> Unit, onClose: () -> Unit) {
    val c = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberSheetCloser(sheet, onClose)
    GlassSheet(onDismissRequest = onClose, sheetState = sheet) {
        PrivateTasks.version.intValue
        val today = PrivateTasks.appDay()
        val left = PrivateTasks.book(c).leftEarlier(today)
        val onlyYesterday = left.all { it.day == today.toEpochDay() - 1 }
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (onlyYesterday) "Left from yesterday" else "Left from earlier days", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Pal.text)
                GlassIconButton(Glyph.CROSS, "Close") { close() }
            }
            if (left.isEmpty()) Text("Nothing left from earlier days.", style = MaterialTheme.typography.bodyLarge, color = Pal.dim)
            left.forEach { t ->
                val shape = Corners.field
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp)
                        .frostFace(shape, FrostTone.SMOKE)
                        .padding(start = 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(t.title, style = MaterialTheme.typography.bodyLarge, color = Pal.text)
                        if (!onlyYesterday) Text(relDay(LocalDate.ofEpochDay(t.day), today), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                    }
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
                color = Pal.dim,
                textAlign = TextAlign.Center,
            )
        }
    }
}
