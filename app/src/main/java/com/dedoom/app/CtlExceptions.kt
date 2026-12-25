package com.dedoom.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

// ============================== exceptions (sheets from the hub) ==============================

@Composable
private fun ExcSheetFrame(w: Wire, area: Area, name: String, title: String, sub: String?, onClose: () -> Unit, content: @Composable ColumnScope.(level: Level, close: () -> Unit) -> Unit) {
    val level = w.ctl?.let { CtlCore.level(CtlCore.perms(it.perms), area) } ?: Level.OFF
    HubSheet(onClose) { close ->
        SheetTitle(title, sub)
        if (level == Level.OFF) {
            SheetNote("$name turned this off. They can turn it on again in Partner → Permissions on their phone.")
            TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
        } else {
            SheetNote(if (level == Level.DIRECT) "Applies directly when ${mid(name)}'s phone gets it." else "$name approves it first.")
            content(level, close)
            TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
        }
    }
}

private fun sendExc(c: Context, name: String, op: String, d: CtlData, reason: String): Boolean {
    if (Controls.send(c, op, d, reason) == null) { ctlToast(c, "$name doesn't allow this now."); return false }
    ctlToast(c, "Sent to ${mid(name)}.")
    return true
}

/** The reason and the Send button of an exception's sheet: off until there is a reason, "Sent" while the same one is unanswered. */
@Composable
private fun ExcSend(name: String, text: String, op: String, d: CtlData?, reason: String, onReason: (String) -> Unit, close: () -> Unit) {
    val c = LocalContext.current
    val sent = remember(Controls.version.intValue, Sync.version.intValue) { Controls.sentHere(c) }
    val waiting = d != null && CtlCore.sameOpen(sent, op, d, Clock.ms()) != null
    RequiredReason(reason, name, onReason)
    TideButton(if (waiting) "Sent" else text, Modifier.fillMaxWidth(), enabled = d != null && !waiting && CtlCore.cleanReason(reason).isNotEmpty()) {
        if (d != null && sendExc(c, name, op, d, reason)) close()
    }
}

/**
 * Choices in one row of equal buttons, as long as their words fit; four of them, or larger text, take their
 * natural width and wrap (as in the app limit sheet), so no label breaks in two.
 */
@Composable
private fun <T> Choices(items: List<Pair<T, String>>, picked: T, onPick: (T) -> Unit) {
    if (items.size < 4 && LocalDensity.current.fontScale <= 1.15f) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (v, text) -> TideSelect(text, v == picked, { onPick(v) }, Modifier.weight(1f)) }
    } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (v, text) -> TideSelect(text, v == picked, { onPick(v) }) }
    }
}

@Composable
internal fun ExamCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    var tomorrow by rememberSaveable { mutableStateOf(false) }
    var cutoff by rememberSaveable { mutableIntStateOf(60) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.EXCEPTIONS, name, "Exam Night", "A later cutoff for one night", onClose) { _, close ->
        val today = Rules.activityDay()
        Choices(listOf(false to "Tonight", true to "Tomorrow night"), tomorrow) { tomorrow = it }
        val morning = today.plusDays(if (tomorrow) 2 else 1)
        Column(Modifier.fillMaxWidth().liquidGlass(Corners.group)) {
            HubRow(Glyph.CLOCK, "Study until", sub = cutoffText(cutoff), onClickLabel = "Choose the cutoff") {
                showTimePicker(c, cutoff) { if (CutoffWindow.allowed(it)) cutoff = it else ctlToast(c, CutoffWindow.TEXT) }
            }
        }
        w.ctl?.view?.exceptions?.exams?.firstOrNull { it.morning == morning.toString() }?.let {
            SheetNote("Already an exam night: study until ${Night.fmtMin(it.cutoff)}. Sending replaces it.", Pal.attention)
        }
        // The end their phone will use, when it shared its Night Lock settings.
        val end = w.ctl?.view?.night?.let { NightEnd.autoEnd(morning, it.end, alarmDay = false, it.noAlarmUnlock) }
        SheetNote(
            "What changes: Night Lock starts at ${Night.fmtMin(cutoff)}, no alarm or college check the next morning, and no quick passes. " +
                "Ends ${CtlCore.dayShort(morning)} ${end?.let { "at ${Night.fmtMin(CutoffWindow.minOf(it))}" } ?: "in the morning"}. The weekly plan stays; no penalty is added.",
        )
        ExcSend(name, "Send exam night", CtlCore.Op.EXC_EXAM, CtlData(morning = morning.toString(), min = cutoff), reason, { reason = it }, close)
    }
}

@Composable
internal fun OutCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    var sick by rememberSaveable { mutableStateOf(true) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.EXCEPTIONS, name, "Sick day / Out today", "Today only", onClose) { _, close ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TideSelect("Sick day", sick, { sick = true }, Modifier.weight(1f))
            TideSelect("Out today", !sick, { sick = false }, Modifier.weight(1f))
        }
        val excused = w.ctl?.view?.exceptions?.excusedToday.orEmpty().takeIf { partnerAge(c).today }.orEmpty()
        if (excused.isNotEmpty()) SheetNote("Already excused today: " + excused.joinToString(", ") { CtlCore.routineTitle(it).lowercase() } + ".")
        SheetNote("What changes: today's routines aren't judged, so no breaks and no penalties. Ones already counted stay. Ends at ${Limits.resetText()}. It doesn't use their free sick days.")
        val d = CtlData(day = Rules.activityDay().toString(), kind = if (sick) CtlCore.Out.SICK else CtlCore.Out.OUT)
        ExcSend(name, if (sick) "Send sick day" else "Send out today", CtlCore.Op.EXC_OUT, d, reason, { reason = it }, close)
    }
}

@Composable
internal fun OnceCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    var routine by rememberSaveable { mutableStateOf(RoutineId.WORKOUT.key) }
    var dayOff by rememberSaveable { mutableIntStateOf(0) }
    var move by rememberSaveable { mutableStateOf(false) }
    var min by rememberSaveable { mutableIntStateOf(18 * 60) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.EXCEPTIONS, name, "Skip or move a routine", "One day only", onClose) { _, close ->
        val today = Rules.activityDay()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(RoutineId.WORKOUT, RoutineId.STUDY, RoutineId.SCHOOL).forEach { r -> TideSelect(r.title, routine == r.key, { routine = r.key }) }
        }
        DayPicker(today, dayOff) { dayOff = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TideSelect("Skip", !move, { move = false }, Modifier.weight(1f))
            TideSelect("Move", move, { move = true }, Modifier.weight(1f))
        }
        if (move) TideButton("To ${SchedCore.fmt(min)}", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { showTimePicker(c, min) { min = it } }
        val day = today.plusDays(dayOff.toLong())
        val title = CtlCore.routineTitle(routine).lowercase()
        SheetNote(
            if (move) "What changes: ${CtlCore.dayText(day, today).lowercase()}'s $title starts at ${SchedCore.fmt(min)}. Ends after that day; the weekly plan stays."
            else "What changes: ${CtlCore.dayText(day, today).lowercase()}'s $title isn't judged: no break, no penalty, and it isn't counted as done. Ends after that day; the weekly plan stays.",
        )
        val d = CtlData(day = day.toString(), routine = routine, kind = if (move) CtlCore.Once.MOVE else CtlCore.Once.SKIP, min = if (move) min else -1)
        ExcSend(name, "Send", CtlCore.Op.EXC_ONCE, d, reason, { reason = it }, close)
    }
}

@Composable
internal fun ExtraCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    val apps = w.ctl?.view?.exceptions?.limited.orEmpty()
    var pkg by rememberSaveable { mutableStateOf(apps.firstOrNull()?.pkg) }
    var minutes by rememberSaveable { mutableIntStateOf(15) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.EXCEPTIONS, name, "Extra app time", "Today only", onClose) { _, close ->
        if (apps.isEmpty()) {
            SheetNote("$name has no app with a daily limit today.")
            return@ExcSheetFrame
        }
        Column(Modifier.fillMaxWidth().liquidGlass(Corners.group).selectableGroup()) {
            apps.forEachIndexed { i, a ->
                if (i > 0) HubDivider()
                RadioLine(a.label.ifBlank { a.pkg }, null, pkg == a.pkg) { pkg = a.pkg }
            }
        }
        Choices(listOf(15, 30, 60).map { it to "+$it min" }, minutes) { minutes = it }
        SheetNote("What changes: $minutes more minutes today. Ends at ${Limits.resetText()}; the daily limit stays.")
        // Its day goes along: their phone gives nothing once that day is over.
        val d = apps.firstOrNull { it.pkg == pkg }?.let { CtlData(day = Rules.activityDay().toString(), pkg = it.pkg, label = it.label, minutes = minutes) }
        ExcSend(name, "Send extra time", CtlCore.Op.EXC_EXTRA, d, reason, { reason = it }, close)
    }
}

@Composable
internal fun UnlockCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    var minutes by rememberSaveable { mutableIntStateOf(30) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.UNLOCK, name, "Emergency Unlock", "A temporary unlock", onClose) { _, close ->
        val until = w.ctl?.view?.unlockUntil ?: -1
        if (until > Clock.ms()) SheetNote("Unlocked now until ${Night.fmtTime(until)}. A new unlock counts from when it arrives; it isn't added on top.")
        Choices(listOf(15, 30, 60, 120).map { it to if (it < 60) "$it min" else "${it / 60} h" }, minutes) { minutes = it }
        SheetNote("What changes: every lock opens for $minutes min, then the locks come back as they were. Their own Unlock now stays available, with its review and penalty rules.")
        ExcSend(name, "Send unlock", CtlCore.Op.UNLOCK, CtlData(minutes = minutes), reason, { reason = it }, close)
    }
}
