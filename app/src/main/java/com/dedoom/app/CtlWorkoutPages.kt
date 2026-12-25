package com.dedoom.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.serialization.KSerializer

// ---------------- Workout plans ----------------

private val planSer = WorkoutPlan.serializer()

@Composable
fun CtlWorkoutPage(bottom: Dp) = AreaPage(Area.WORKOUT, bottom) { x ->
    val c = x.c
    val wv = x.view.workout
    if (wv == null) {
        Waiting(x.name, "their workout plan")
        return@AreaPage
    }
    val today = Rules.activityDay()
    SectionTitle("Today")
    HubCard {
        val o = wv.once.firstOrNull { it.day == today.toString() }
        val plan = o?.item?.takeIf { o.kind == CtlCore.Once.SWAP }?.let { WorkoutPlan(false, listOf(it)) } ?: wv.plan
        Column(Modifier.padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(WorkoutCore.planText(plan, wv.week), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
            Text(
                listOfNotNull(
                    if (wv.doneToday) "Done" else if (o?.kind == CtlCore.Once.SKIP) "Excused today" else "Open",
                    o?.let { onceText(it) },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = if (wv.doneToday) Pal.done else Pal.dim,
            )
        }
    }

    // One day only: move, swap or excuse; the weekly plan stays.
    SectionTitle("Change one day")
    var dayOff by rememberSaveable { mutableIntStateOf(0) }
    var swapping by rememberSaveable { mutableStateOf(false) }
    var excusing by rememberSaveable { mutableStateOf(false) }
    val day = today.plusDays(dayOff.toLong())
    DayPicker(today, dayOff) { dayOff = it }
    HubCard {
        CtlRow(Glyph.CLOCK, "Move to another time", onClickLabel = "Move the workout") {
            val start = wv.groups.firstOrNull { day.dayOfWeek.value in it.days }?.start ?: (18 * 60)
            showTimePicker(c, start) { m ->
                x.send(CtlCore.Op.WORKOUT_ONCE, CtlData(day = day.toString(), routine = RoutineId.WORKOUT.key, kind = CtlCore.Once.MOVE, min = m))
            }
        }
        HubDivider()
        CtlRow(Glyph.SYNC, "Swap for another exercise", onClickLabel = "Swap the workout") { swapping = true }
        HubDivider()
        CtlRow(Glyph.CHECK, "Excuse this workout", "Not judged that day; never marked done", onClickLabel = "Excuse the workout") { excusing = true }
    }
    TideNote("${CtlCore.dayText(day, today)} only. The weekly plan stays, nothing is marked done for ${mid(x.name)}, and no penalty is added.")
    if (swapping) SwapSheet(x.name, onClose = { swapping = false }) { item ->
        if (x.send(CtlCore.Op.WORKOUT_ONCE, CtlData(day = day.toString(), routine = RoutineId.WORKOUT.key, kind = CtlCore.Once.SWAP, item = item))) swapping = false
    }
    if (excusing) GlassAlertDialog(
        onDismissRequest = { excusing = false },
        title = { Text("Excuse ${CtlCore.dayText(day, today).lowercase()}'s workout?") },
        text = { Text("It isn't judged that day: no break, no penalty, and it isn't counted as done. The weekly plan stays.") },
        confirmButton = {
            GlassTextButton(onClick = {
                if (x.send(CtlCore.Op.WORKOUT_ONCE, CtlData(day = day.toString(), routine = RoutineId.WORKOUT.key, kind = CtlCore.Once.SKIP))) excusing = false
            }) { Text("Excuse") }
        },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { excusing = false }) { Text("Cancel") } },
    )

    // The weekly plan.
    SectionTitle("Weekly plan")
    val base = wv.next?.plan ?: wv.plan
    val baseJson = remember(base) { JsonCfg.encodeToString(planSer, base) }
    var planJson by rememberSaveable(baseJson) { mutableStateOf(baseJson) }
    val draft = remember(planJson) { runCatching { JsonCfg.decodeFromString(planSer, planJson) }.getOrDefault(base) }
    fun setPlan(p: WorkoutPlan) { planJson = JsonCfg.encodeToString(planSer, p) }
    wv.next?.let { TideNote("A new plan starts ${CtlCore.parseDay(it.from)?.let { d -> CtlCore.dayText(d, today) } ?: it.from}: ${WorkoutCore.planText(it.plan, wv.week)}.") }
    TideGroup(null) {
        SwitchRow("All of them every day", "Off: any one is enough.", draft.all) { setPlan(draft.copy(all = it)) }
        draft.items.forEach { item ->
            TideDivider()
            PlanItemEditor(item, onChange = { ni -> setPlan(draft.copy(items = draft.items.map { if (it.type == item.type) ni else it })) }) {
                setPlan(draft.copy(items = draft.items.filter { it.type != item.type }))
            }
        }
        TideDivider()
        TideButtons {
            WType.entries.filter { t -> draft.items.none { it.type == t } }.forEach { t ->
                TideButton("+ ${t.title}", style = TideButtonStyle.SECONDARY) { setPlan(draft.copy(items = draft.items + WItem(t, listOf(when (t) { WType.JOG -> 15; WType.STEPS -> 6000; else -> 10 })))) }
            }
        }
    }
    TideNote("Starts tomorrow on ${mid(x.name)}'s phone, so a plan change never turns today's workout done.")
    TideButton("Send weekly plan", Modifier.fillMaxWidth(), enabled = draft != base && WorkoutCore.validPlan(draft)) {
        x.send(CtlCore.Op.WORKOUT_PLAN, CtlData(plan = draft))
    }

    SectionTitle("Days and times")
    val (groups, setGroups) = rememberGroupsDraft(wv.groups)
    GroupsEditor(RoutineId.WORKOUT, groups, setGroups)
    val clean = groups
    GroupsProblem(groups)
    TideButton("Send days and times", Modifier.fillMaxWidth(), enabled = clean != wv.groups && DayTimes.validGroups(clean)) {
        x.send(CtlCore.Op.WORKOUT_DAYS, CtlData(groups = clean))
    }
}

internal fun onceText(o: RoutineOnce): String {
    val by = if (o.by == ByWho.PARTNER) " (partner)" else ""
    return when (o.kind) {
        CtlCore.Once.MOVE -> "Moved to ${SchedCore.fmt(o.min)}$by"
        CtlCore.Once.SWAP -> "Swapped for ${o.item?.let { WorkoutCore.itemText(it, 0) } ?: "another exercise"}$by"
        else -> "Excused$by"
    }
}

/** Today and the next six days, as chips. */
@Composable
internal fun DayPicker(today: LocalDate, selected: Int, onPick: (Int) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        (0..OnceCore.AHEAD.toInt()).forEach { i ->
            val d = today.plusDays(i.toLong())
            TideSelect(
                when (i) { 0 -> "Today"; 1 -> "Tomorrow"; else -> SchedCore.dayShort(d.dayOfWeek.value) + " " + d.dayOfMonth },
                selected == i, { onPick(i) },
            )
        }
    }
}

/** One exercise of a plan: sets, the minimum per week (the last repeats), and remove. */
@Composable
internal fun PlanItemEditor(item: WItem, onChange: (WItem) -> Unit, onRemove: (() -> Unit)?) {
    var text by remember(item.type) { mutableStateOf(item.ramp.joinToString(", ")) }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.type.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
            if (onRemove != null) TideButton("Remove", style = TideButtonStyle.QUIET, onClickLabel = "Remove ${item.type.title}") { onRemove() }
        }
        SetsStepper(item.sets) { onChange(item.copy(sets = it)) }
        OutlinedTextField(
            text,
            { t ->
                text = t
                val parsed = t.split(',', ' ').mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
                if (parsed.isNotEmpty()) onChange(item.copy(ramp = parsed.take(12)))
            },
            label = { Text("${if (item.sets > 1) "Per set" else "Minimum"} per week (${item.type.unit})") },
            supportingText = { Text("Week 1, week 2, …; the last one repeats.") },
            singleLine = true,
            shape = Corners.field,
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Today: " + WorkoutCore.itemText(item, 0) + if (item.sets > 1) " (${WorkoutCore.total(item, 0)} in all)" else "", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
    }
}

@Composable
internal fun SetsStepper(sets: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Sets", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = Pal.text)
        TideButton("−", style = TideButtonStyle.SECONDARY, enabled = sets > 1, onClickLabel = "Fewer sets") { onChange(sets - 1) }
        Text("$sets", Modifier.widthIn(min = 28.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
        TideButton("+", style = TideButtonStyle.SECONDARY, enabled = sets < WorkoutCore.MAX_SETS, onClickLabel = "More sets") { onChange(sets + 1) }
    }
}

@Composable
private fun SwapSheet(name: String, onClose: () -> Unit, onSend: (WItem) -> Unit) {
    var type by rememberSaveable { mutableStateOf(WType.JOG) }
    var amount by rememberSaveable { mutableStateOf("15") }
    var sets by rememberSaveable { mutableIntStateOf(1) }
    HubSheet(onClose) { close ->
        SheetTitle("Swap for one day", "$name does this instead, that day only")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            WType.entries.forEach { t -> TideSelect(t.title, type == t, { type = t }) }
        }
        OutlinedTextField(
            amount, { amount = it.filter { ch -> ch.isDigit() }.take(5) },
            label = { Text("Amount (${type.unit})") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = Corners.field,
            modifier = Modifier.fillMaxWidth(),
        )
        SetsStepper(sets) { sets = it }
        val item = amount.toIntOrNull()?.takeIf { it > 0 }?.let { WItem(type, listOf(it), sets = sets) }
        SheetNote("If what they've already done would count, the swap is refused: it can never mark the day done.")
        TideButton("Send swap", Modifier.fillMaxWidth(), enabled = item != null && WorkoutCore.validItem(item)) { item?.let(onSend) }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

// ---------------- Study & school ----------------

@Composable
fun CtlStudyPage(bottom: Dp) = AreaPage(Area.STUDY, bottom) { x ->
    val sv = x.view.study
    if (sv == null) {
        Waiting(x.name, "their study and school")
        return@AreaPage
    }
    val today = Rules.activityDay()
    SectionTitle("Study goal")
    val effective = sv.nextGoal?.min ?: sv.goal
    var goal by rememberSaveable(effective) { mutableIntStateOf(effective) }
    HubCard {
        Text(
            "Now ${sv.goal} min a day" + (sv.nextGoal?.let { " · ${it.min} min from ${CtlCore.parseDay(it.from)?.let { d -> CtlCore.dayText(d, today) } ?: it.from}" } ?: ""),
            Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyLarge, color = Pal.text,
        )
        FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(30, 45, 60, 90, 120, 180, 240).forEach { m ->
                TideSelect(if (m < 60) "$m min" else "${m / 60} h" + if (m % 60 > 0) " ${m % 60}" else "", goal == m, { goal = m }, compact = true)
            }
        }
        TideButton("Send goal", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), enabled = goal != effective) {
            x.send(CtlCore.Op.STUDY_GOAL, CtlData(minutes = goal))
        }
    }
    TideNote("A new goal starts tomorrow; today's stays.")

    SectionTitle("Pause or resume")
    HubCard {
        SwitchRow("Study paused", if (sv.pausedStudy) "Paused: not judged until resumed" else "On: judged as usual", sv.pausedStudy) {
            x.send(CtlCore.Op.STUDY_PAUSE, CtlData(routine = RoutineId.STUDY.key, on = it))
        }
        HubDivider()
        SwitchRow("School paused", if (sv.pausedSchool) "Paused: not judged until resumed" else "On: judged as usual", sv.pausedSchool) {
            x.send(CtlCore.Op.STUDY_PAUSE, CtlData(routine = RoutineId.SCHOOL.key, on = it))
        }
    }
    TideNote("Switches show ${mid(x.name)}'s phone as it last synced; a change shows below until it's applied.")

    SectionTitle("Study days and times")
    val (study, setStudy) = rememberGroupsDraft(sv.study)
    GroupsEditor(RoutineId.STUDY, study, setStudy)
    val cs = study
    GroupsProblem(study)
    TideButton("Send study times", Modifier.fillMaxWidth(), enabled = cs != sv.study && DayTimes.validGroups(cs)) {
        x.send(CtlCore.Op.STUDY_DAYS, CtlData(groups = cs))
    }

    SectionTitle("School days and times")
    val (school, setSchool) = rememberGroupsDraft(sv.school)
    GroupsEditor(RoutineId.SCHOOL, school, setSchool)
    val cc = school
    GroupsProblem(school)
    TideButton("Send school times", Modifier.fillMaxWidth(), enabled = cc != sv.school && DayTimes.validGroups(cc)) {
        x.send(CtlCore.Op.SCHOOL_DAYS, CtlData(groups = cc))
    }
    if (sv.collegeMin >= 0) TideNote("School check-in stays at ${Night.fmtMin(sv.collegeMin)}.")
}

// ---------------- App limits ----------------

@Composable
fun CtlLimitsPage(bottom: Dp) = AreaPage(Area.LIMITS, bottom) { x ->
    val lv = x.view.limits
    if (lv == null) {
        Waiting(x.name, "their app limits")
        return@AreaPage
    }
    var pickFor by rememberSaveable { mutableStateOf(false) }
    var limitFor by rememberSaveable(stateSaver = limitSaver) { mutableStateOf(null) }
    var windowFor by rememberSaveable(stateSaver = windowSaver) { mutableStateOf(null) }
    var removeWindow by rememberSaveable(stateSaver = windowSaver) { mutableStateOf(null) }
    SectionTitle("Daily app limits")
    HubCard {
        if (lv.limits.isEmpty()) TideNote("No daily limits yet.")
        lv.limits.forEachIndexed { i, l ->
            if (i > 0) HubDivider()
            AppRuleRow(AppMode(l.pkg, label = l.label), "${l.min} min a day" + if (l.by == ByWho.PARTNER) " · set by you" else "") { limitFor = l }
        }
        HubDivider()
        CtlRow(Glyph.PLUS, "Add a daily limit", onClickLabel = "Add a daily app limit") { pickFor = true }
    }
    TideNote("Counted like ${mid(x.name)}'s other app limits (Protect), reset at ${Limits.resetText()}.")
    SectionTitle("Lock windows")
    HubCard {
        if (lv.windows.isEmpty()) TideNote("No lock windows yet.")
        lv.windows.forEachIndexed { i, w ->
            if (i > 0) HubDivider()
            CtlRow(Glyph.LOCK, WindowCore.text(w), if (w.by == ByWho.PARTNER) "Set by you" else null, onClickLabel = "Change lock window") { removeWindow = w }
        }
        HubDivider()
        CtlRow(Glyph.PLUS, "Add a lock window", onClickLabel = "Add a lock window") {
            windowFor = LockWindow(Db.newId(10), emptyList(), listOf(1, 2, 3, 4, 5), 9 * 60, 13 * 60)
        }
    }
    TideNote("During a window those apps stay locked. Emergency unlock still works.")
    if (pickFor) AppPickSheet(x.view.apps, multi = false, title = "Limit an app", onClose = { pickFor = false }) { list ->
        pickFor = false
        list.firstOrNull()?.let { limitFor = AppLimit(it.pkg, it.label, 30) }
    }
    limitFor?.let { l ->
        LimitSheet(l, exists = lv.limits.any { it.pkg == l.pkg }, onClose = { limitFor = null },
            onSave = { m -> if (x.send(CtlCore.Op.LIMIT_PUT, CtlData(pkg = l.pkg, label = l.label, minutes = m))) limitFor = null },
            onRemove = { if (x.send(CtlCore.Op.LIMIT_DEL, CtlData(pkg = l.pkg, label = l.label))) limitFor = null })
    }
    windowFor?.let { w ->
        WindowSheet(w, x.view.apps, onClose = { windowFor = null }) { nw -> if (x.send(CtlCore.Op.WINDOW_PUT, CtlData(window = nw))) windowFor = null }
    }
    removeWindow?.let { w ->
        GlassAlertDialog(
            onDismissRequest = { removeWindow = null },
            title = { Text("Lock window") },
            text = { Text(WindowCore.text(w)) },
            confirmButton = {
                GlassTextButton(style = TideButtonStyle.DANGER, onClick = {
                    if (x.send(CtlCore.Op.WINDOW_DEL, CtlData(id = w.id, label = WindowCore.text(w)))) removeWindow = null
                }) { Text("Remove") }
            },
            dismissButton = {
                GlassTextButton(style = TideButtonStyle.QUIET, onClick = { removeWindow = null; windowFor = w }) { Text("Edit") }
            },
        )
    }
}

/** Keeps an open limit or lock-window sheet when the phone turns (what was picked in it is kept by the sheet). */
private fun <T : Any> openSaver(ser: KSerializer<T>): Saver<T?, String> =
    Saver(save = { v -> v?.let { JsonCfg.encodeToString(ser, it) }.orEmpty() }, restore = { s -> if (s.isEmpty()) null else runCatching { JsonCfg.decodeFromString(ser, s) }.getOrNull() })
internal val limitSaver = openSaver(AppLimit.serializer())
internal val windowSaver = openSaver(LockWindow.serializer())

@Composable
internal fun LimitSheet(l: AppLimit, exists: Boolean, onClose: () -> Unit, onSave: (Int) -> Unit, onRemove: () -> Unit) {
    var m by rememberSaveable(l.pkg) { mutableIntStateOf(l.min) }
    HubSheet(onClose) { close ->
        SheetTitle(l.label.ifBlank { l.pkg }, "Daily limit")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 45, 60, 90, 120, 180).forEach { v -> TideSelect(if (v < 60) "$v min" else "${v / 60} h" + if (v % 60 > 0) " ${v % 60}" else "", m == v, { m = v }) }
        }
        SheetNote("When it's used up the app locks until ${Limits.resetText()}.")
        TideButton("Save $m min", Modifier.fillMaxWidth(), enabled = !exists || m != l.min) { onSave(m) }
        if (exists) TideButton("Remove limit", Modifier.fillMaxWidth(), style = TideButtonStyle.DANGER) { onRemove() }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}

@Composable
internal fun WindowSheet(w: LockWindow, apps: List<AppMode>, onClose: () -> Unit, onSave: (LockWindow) -> Unit) {
    val c = LocalContext.current
    var chosen by rememberSaveable(w.id) { mutableStateOf(w.apps.map { it.pkg }) }
    var days by rememberSaveable(w.id) { mutableStateOf(w.days) }
    var start by rememberSaveable(w.id) { mutableIntStateOf(w.start) }
    var end by rememberSaveable(w.id) { mutableIntStateOf(w.end) }
    var picking by rememberSaveable { mutableStateOf(false) }
    HubSheet(onClose) { close ->
        SheetTitle("Lock window", "These apps stay locked during the window")
        val labels = (apps + w.apps).associateBy { it.pkg }
        CtlRow(Glyph.GRID, if (chosen.isEmpty()) "Pick apps" else LockShareCore.names(chosen.map { labels[it]?.label?.ifBlank { null } ?: it }), onClickLabel = "Pick apps") { picking = true }
        Text("Days", style = MaterialTheme.typography.labelLarge, color = Pal.dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SchedCore.ALL_DAYS.forEach { d -> TideSelect(SchedCore.dayShort(d), d in days, { days = if (d in days) days - d else (days + d).sorted() }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TideButton("From ${SchedCore.fmt(start)}", Modifier.weight(1f), style = TideButtonStyle.SECONDARY) { showTimePicker(c, start) { start = it } }
            TideButton("Until ${SchedCore.fmt(end)}", Modifier.weight(1f), style = TideButtonStyle.SECONDARY) { showTimePicker(c, end) { end = it } }
        }
        if (end == start) SheetNote("Pick two different times.")
        else if (end < start) SheetNote(if (end < 12 * 60) "Ends the next morning." else "Ends the next day.")
        val nw = w.copy(apps = chosen.map { labels[it]?.let { a -> AppMode(a.pkg, label = a.label) } ?: AppMode(it) }, days = days, start = start, end = end)
        TideButton("Save", Modifier.fillMaxWidth(), enabled = WindowCore.valid(nw)) { onSave(nw) }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
    if (picking) AppPickSheet(apps, multi = true, title = "Apps to lock", initial = chosen, onClose = { picking = false }) { list ->
        chosen = list.map { it.pkg }
        picking = false
    }
}
