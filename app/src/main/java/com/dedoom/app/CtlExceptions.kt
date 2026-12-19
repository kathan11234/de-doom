package com.dedoom.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
    val r = CtlCore.cleanReason(reason)
    if (r.isEmpty()) { ctlToast(c, "Add a reason first. $name sees it with the change."); return false }
    if (Controls.send(c, op, d, r) == null) { ctlToast(c, "$name doesn't allow this now."); return false }
    ctlToast(c, "Sent to ${mid(name)}.")
    return true
}

@Composable
internal fun ExamCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    var tomorrow by rememberSaveable { mutableStateOf(false) }
    var cutoff by rememberSaveable { mutableIntStateOf(60) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.EXCEPTIONS, name, "Exam Night", "A later cutoff for one night", onClose) { _, close ->
        val today = Rules.activityDay()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TideSelect("Tonight", !tomorrow, { tomorrow = false }, Modifier.weight(1f))
            TideSelect("Tomorrow night", tomorrow, { tomorrow = true }, Modifier.weight(1f))
        }
        val morning = today.plusDays(if (tomorrow) 2 else 1)
        Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape)) {
            HubRow(Glyph.CLOCK, "Study until", sub = cutoffText(cutoff), onClickLabel = "Choose the cutoff") {
                showTimePicker(c, cutoff) { if (CutoffWindow.allowed(it)) cutoff = it else ctlToast(c, CutoffWindow.TEXT) }
            }
        }
        w.ctl?.view?.exceptions?.exams?.firstOrNull { it.morning == morning.toString() }?.let {
            SheetNote("Already an exam night: study until ${Night.fmtMin(it.cutoff)}. Sending replaces it.", TideAttention)
        }
        SheetNote(
            "What changes: Night Lock starts at ${Night.fmtMin(cutoff)}, no alarm or college check the next morning, and no quick passes. " +
                "Ends ${CtlCore.dayShort(morning)} at 12:00 pm. The weekly plan stays; no penalty is added.",
        )
        ReasonField(reason, "Reason · $name sees it") { reason = it }
        TideButton("Send exam night", Modifier.fillMaxWidth(), enabled = reason.isNotBlank()) {
            if (sendExc(c, name, CtlCore.Op.EXC_EXAM, CtlData(morning = morning.toString(), min = cutoff), reason)) close()
        }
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
        val excused = w.ctl?.view?.exceptions?.excusedToday.orEmpty()
        if (excused.isNotEmpty()) SheetNote("Already excused today: " + excused.joinToString(", ") { CtlCore.routineTitle(it).lowercase() } + ".")
        SheetNote("What changes: today's routines aren't judged, so no breaks and no penalties. Ones already counted stay. Ends at ${Limits.resetText()}. It doesn't use their free sick days.")
        ReasonField(reason, "Reason · $name sees it") { reason = it }
        TideButton(if (sick) "Send sick day" else "Send out today", Modifier.fillMaxWidth(), enabled = reason.isNotBlank()) {
            if (sendExc(c, name, CtlCore.Op.EXC_OUT, CtlData(day = Rules.activityDay().toString(), kind = if (sick) CtlCore.Out.SICK else CtlCore.Out.OUT), reason)) close()
        }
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
        ReasonField(reason, "Reason · $name sees it") { reason = it }
        TideButton("Send", Modifier.fillMaxWidth(), enabled = reason.isNotBlank()) {
            val d = CtlData(day = day.toString(), routine = routine, kind = if (move) CtlCore.Once.MOVE else CtlCore.Once.SKIP, min = if (move) min else -1)
            if (sendExc(c, name, CtlCore.Op.EXC_ONCE, d, reason)) close()
        }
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
        Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape).selectableGroup()) {
            apps.forEachIndexed { i, a ->
                if (i > 0) HubDivider()
                RadioLine(a.label.ifBlank { a.pkg }, null, pkg == a.pkg) { pkg = a.pkg }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 60).forEach { m -> TideSelect("+$m min", minutes == m, { minutes = m }, Modifier.weight(1f)) }
        }
        SheetNote("What changes: $minutes more minutes today. Ends at ${Limits.resetText()}; the daily limit stays.")
        ReasonField(reason, "Reason · $name sees it") { reason = it }
        TideButton("Send extra time", Modifier.fillMaxWidth(), enabled = reason.isNotBlank() && pkg != null) {
            val a = apps.firstOrNull { it.pkg == pkg } ?: return@TideButton
            if (sendExc(c, name, CtlCore.Op.EXC_EXTRA, CtlData(pkg = a.pkg, label = a.label, minutes = minutes), reason)) close()
        }
    }
}

@Composable
internal fun UnlockCtlSheet(w: Wire, name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    var minutes by rememberSaveable { mutableIntStateOf(30) }
    var reason by rememberSaveable { mutableStateOf("") }
    ExcSheetFrame(w, Area.UNLOCK, name, "Emergency Unlock", "A temporary unlock", onClose) { _, close ->
        val until = w.ctl?.view?.unlockUntil ?: -1
        if (until > Clock.ms()) SheetNote("Unlocked now until ${Night.fmtTime(until)}. Sending adds to it.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 60, 120).forEach { m -> TideSelect(if (m < 60) "$m min" else "${m / 60} h", minutes == m, { minutes = m }, Modifier.weight(1f)) }
        }
        SheetNote("What changes: every lock opens for $minutes min, then the locks come back as they were. Their own Unlock now stays available, with its review and penalty rules.")
        ReasonField(reason, "Reason · $name sees it") { reason = it }
        TideButton("Send unlock", Modifier.fillMaxWidth(), enabled = reason.isNotBlank()) {
            if (sendExc(c, name, CtlCore.Op.UNLOCK, CtlData(minutes = minutes), reason)) close()
        }
    }
}
