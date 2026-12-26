package com.dedoom.app

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.LocalDate

// ============================== My Tasks ==============================
// Home › My Tasks: every private task across dates. Upcoming and Overdue are grouped by day; a picked day
// shows all of its tasks, finished ones too. The same store as Home's ticket: only on this phone.

private const val UPCOMING = 0
private const val OVERDUE = 1
private const val DAY = 2

@Composable
internal fun MyTasksPage(bottom: Dp) {
    val c = LocalContext.current
    val today = PrivateTasks.appDay()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf<Long?>(null) }
    var undo by remember { mutableStateOf<TaskUndo?>(null) }
    LaunchedEffect(undo) { if (undo != null) { delay(8_000); undo = null } }
    fun toastFor(msg: String?) { if (msg != null) Toast.makeText(c, msg, Toast.LENGTH_SHORT).show() }

    MyTasksList(Modifier.fillMaxSize().padding(top = 4.dp), bottom, fill = true, undo, { undo = it }, add = { adding = it.toEpochDay() }) { editing = it }

    adding?.let { TaskSheet(null, LocalDate.ofEpochDay(it)) { msg -> adding = null; toastFor(msg) } }
    editing?.let { id ->
        TaskSheet(id, today) { msg ->
            editing = null
            val u = TaskUndoBus.last
            TaskUndoBus.last = null
            // The Undo row already says what happened, so only plain saves get a toast.
            if (u != null) undo = u else toastFor(msg)
        }
    }
}

/** The list on Home's glass card (HomeCards.kt): one Undo with Home, and a task or a new one opens on the same glass. */
@Composable
internal fun LensScope.MyTasksCard() {
    val home = LocalHomeLens.current ?: return
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.padding(start = 6.dp)) { SheetHeader("My Tasks") { back() } }
        MyTasksList(Modifier.weight(1f, fill = false), 14.dp, fill = false, home.undo, { home.undo = it }, add = { turnTo(HomeCard.Add(it.toEpochDay())) }) { turnTo(HomeCard.Task(it)) }
    }
}

/** Every task, filtered; [fill]: as tall as the page, else as its rows. [edit] gets a task's id. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MyTasksList(
    modifier: Modifier, bottom: Dp, fill: Boolean, undo: TaskUndo?, onUndo: (TaskUndo?) -> Unit, add: (LocalDate) -> Unit, edit: (String) -> Unit,
) {
    val c = LocalContext.current
    rememberTicker(SLOW_TICK_MS)
    PrivateTasks.version.intValue
    val today = PrivateTasks.appDay()
    val now = Clock.now()
    val nowMin = now.hour * 60 + now.minute
    val book = PrivateTasks.book(c)
    var view by rememberSaveable { mutableStateOf(UPCOMING) }
    var dayEpoch by rememberSaveable { mutableStateOf<Long?>(null) }
    val day = dayEpoch?.let { LocalDate.ofEpochDay(it) } ?: today
    var picking by rememberSaveable { mutableStateOf(false) }

    val overdue = book.overdue(today, nowMin)
    val upcoming = book.upcoming(today, nowMin)
    val late = overdue.mapTo(HashSet()) { it.id }
    val shown = when (view) {
        UPCOMING -> upcoming
        OVERDUE -> overdue
        else -> book.open(day) + book.completed(day)
    }
    val groups = shown.groupBy { it.day }.toList()

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TideSelect("Upcoming", view == UPCOMING, { view = UPCOMING })
            TideSelect(if (overdue.isEmpty()) "Overdue" else "Overdue · ${overdue.size}", view == OVERDUE, { view = OVERDUE })
            TideSelect(if (view == DAY) relDay(day, today) else "Pick a day", view == DAY, { picking = true })
        }
        // Above the list, so it is in view wherever the list is scrolled.
        undo?.let { u ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(u.message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                TideButton("Undo", style = TideButtonStyle.QUIET, onClickLabel = "Undo: ${u.message}") {
                    PrivateTasks.change(c) { it.undo(u) }
                    onUndo(null)
                }
            }
        }
        val list = rememberLazyListState()
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = fill).topFade(list),
            state = list,
            contentPadding = PaddingValues(bottom = bottom),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (groups.isEmpty()) item(key = "empty") {
                TideNote(
                    when (view) {
                        UPCOMING -> "No upcoming tasks."
                        OVERDUE -> "Nothing overdue."
                        else -> "No tasks for ${dayInText(day, today)}."
                    }
                )
            }
            items(groups, key = { it.first }) { (epoch, list) ->
                val d = LocalDate.ofEpochDay(epoch)
                HubCard {
                    Text(
                        relDay(d, today),
                        Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp).semantics { heading(); contentDescription = taskDayLong(d) },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Pal.text,
                    )
                    list.forEachIndexed { i, t ->
                        if (i > 0) HubDivider()
                        TaskLine(t, late = t.id in late, onEdit = { edit(t.id) }) {
                            val r = PrivateTasks.change(c) { it.toggle(t.id, Clock.ms()) }
                            if (r is TaskBook.Result.Ok) onUndo(r.undo)
                        }
                    }
                }
            }
            item(key = "add") {
                TideButton(
                    if (view == DAY && day != today) "Add a task for ${dayInText(day, today)}" else "Add a task",
                    Modifier.fillMaxWidth(),
                ) { add(if (view == DAY) day else today) }
            }
            item(key = "private") {
                TideNote(
                    if (PrivateTasks.unavailable) "Tasks can't be saved on this phone right now. Changes last until the app closes."
                    else "Private: tasks stay on this phone. They're never shared, backed up or exported.",
                    if (PrivateTasks.unavailable) Pal.attention else Pal.dim,
                )
            }
        }
    }

    if (picking) DatePickerSheet(day, today, onDone = { dayEpoch = it.toEpochDay(); view = DAY }, onClose = { picking = false })
}

/** [relDay] inside a sentence: "tomorrow", "Fri 12 Dec". */
internal fun dayInText(d: LocalDate, today: LocalDate): String = relDay(d, today).let { if (it.startsWith("To") || it.startsWith("Yes")) it.lowercase() else it }

/** One task: its box completes or reopens it, the rest opens it for editing. */
@Composable
private fun TaskLine(t: PrivateTask, late: Boolean, onEdit: () -> Unit, onToggle: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(48.dp)
                .toggleable(value = t.done, interactionSource = null, indication = GlassFocusIndication, role = Role.Checkbox) { onToggle() }
                .semantics { contentDescription = t.title },
            contentAlignment = Alignment.Center,
        ) { FrostCheck(t.done, size = 24.dp) }
        Row(
            Modifier
                .weight(1f)
                .heightIn(min = 56.dp)
                .touchGlassPress(source)
                .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = "Edit task", onClick = onEdit)
                .padding(start = 6.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    t.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = if (t.done) Pal.dim else Pal.text,
                    textDecoration = if (t.done) TextDecoration.LineThrough else null,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (t.note.isNotEmpty()) {
                    Text(t.note, style = MaterialTheme.typography.bodyMedium, color = Pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (t.due >= 0) {
                    Text("Due ${Night.fmtMin(t.due)}", style = MaterialTheme.typography.bodyMedium, color = if (late) Pal.attention else Pal.dim)
                }
            }
            TideChevron()
        }
    }
}
