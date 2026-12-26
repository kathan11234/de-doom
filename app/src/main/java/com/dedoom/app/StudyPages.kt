@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Study ==============================

@Composable
fun StudyPage(bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    LiveNow.beat.intValue
    val day = Rules.activityDay()
    val active = Study.active(c)
    // Every second only while a clock runs here.
    val clock = active || Study.onBreak(c)
    key(clock) { rememberTicker(if (clock) 1_000L else SLOW_TICK_MS) }
    val pause = if (active) null else Study.pause(c)

    PageColumn(bottom) {
        if (active) {
            FrostSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StudyRunning(220.dp) { v++ }
                }
            }
        }
        if (pause != null) {
            FrostSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StudyPaused(pause, 220.dp) { v++ }
                }
            }
        }
        TideGroup("Today") {
            TideInfoRow("Studied", Study.summary(c, day), if (Study.done(c, day)) Pal.done else Pal.text,
                note = "Done = ${Study.goalMin(c)} min, or ${Study.POMOS_NEEDED} pomodoros. Due when Night Lock starts.")
        }
        if (!active && pause == null) {
            TideGroup("Start") {
                TideButtons {
                    TideButton("Focus ${Study.goalMin(c).coerceAtMost(120)} min") { Study.start(c, false, Study.goalMin(c).coerceAtMost(120)); v++ }
                    TideButton("Pomodoro ${Study.POMO_MIN} min", style = TideButtonStyle.SECONDARY) { Study.start(c, true); v++ }
                    // With a 30-minute goal the first button is already this one.
                    if (Study.goalMin(c).coerceAtMost(120) != 30) TideButton("Focus 30 min", style = TideButtonStyle.SECONDARY) { Study.start(c, false, 30); v++ }
                }
                TideNote(LOCKS_NOTE)
            }
        }
        TideGroup("Daily goal") {
            FlowRow(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Study.GOALS.forEach { m ->
                    TideSelect(Study.goalText(m), Study.goalMin(c) == m, {
                        Study.setGoalMin(c, m); Sync.changed(c); v++
                    }, compact = true)
                }
            }
        }
        Study.nextGoal(c)?.let { g ->
            TideNote("From ${CtlCore.parseDay(g.from)?.let { CtlCore.dayText(it, day).replace("Tomorrow", "tomorrow") } ?: g.from}: ${Study.goalText(g.min)}, set by ${Roles.PARTNER_MID}. A change of yours here starts today and replaces it.")
        }
        TideNote("The app can't see whether you really study. Your partner sees the minutes, not the work.")
    }
}

/** The session that runs now: on Study's page and on Home's glass card. */
@Composable
private fun ColumnScope.StudyRunning(ring: Dp, changed: () -> Unit) {
    val c = LocalContext.current
    StatusPill(if (Study.kind(c) == "pomo") "Pomodoro" else "Focus", Pal.greenInk)
    val start = Study.startedAt(c)
    val end = Study.until(c)
    val left = Study.left(c)
    val gone = if (end > start && start > 0) 1f - left / (end - start).toFloat() else 0f
    FrostRing(gone, Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp), size = ring) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                DropFace.clock(left),
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Pal.text,
            )
            Text(if (Study.kind(c) == "pomo") "Pomodoro" else "Focus", style = MaterialTheme.typography.titleMedium, color = Pal.dim)
        }
    }
    Text(
        "Distractions locked until ${Night.fmtTime(Study.until(c))}" +
            if (Study.added(c) > 0) " · +${Study.added(c)} min for trying locked apps" else "",
        color = Pal.dim,
    )
    TideButton("Stop early", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { Study.stop(c); changed() }
    Text(
        "Stopping early keeps the minutes, but a pomodoro only counts when finished.",
        style = MaterialTheme.typography.bodyMedium, color = Pal.dim,
    )
}

/** A session on its break or on hold. */
@Composable
private fun ColumnScope.StudyPaused(pause: StudyBreak, ring: Dp, changed: () -> Unit) {
    val c = LocalContext.current
    val rest = Study.onBreak(c)
    StatusPill(if (rest) "Break" else "Paused", Pal.attention)
    val start = Study.startedAt(c)
    val done = pause.studied(start)
    FrostRing(
        if (rest) (Clock.ms() - pause.at) / StudyBreak.MS.toFloat() else done / (done + pause.left).coerceAtLeast(1).toFloat(),
        Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp), size = ring,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                DropFace.clock(if (rest) pause.until - Clock.ms() else pause.left),
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Pal.text,
            )
            Text(if (rest) "Break" else "Left to study", style = MaterialTheme.typography.titleMedium, color = Pal.dim)
        }
    }
    Text(
        if (rest) "Study's lock is open until you resume. ${DropFace.clock(pause.left)} left to study."
        else "Your break is over. Study stays paused until you resume, or until 5:00 am.",
        color = Pal.dim,
    )
    TideButton("Resume", Modifier.fillMaxWidth()) { Study.resume(c); changed() }
    TideButton("Stop early", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { Study.stop(c); changed() }
}

/** Study on Home's glass card: the session as on its page, or [head] and, when one [can] begin, its Start buttons. */
@Composable
internal fun ColumnScope.StudyCard(can: Boolean, open: () -> Unit, changed: () -> Unit, head: @Composable () -> Unit) {
    val c = LocalContext.current
    val active = Study.active(c)
    val pause = if (active) null else Study.pause(c)
    // Also what a notification or the partner changes meanwhile.
    val clock = active || pause != null
    key(clock) { rememberTicker(if (clock) 1_000L else SLOW_TICK_MS) }
    if (active || pause != null) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (active) StudyRunning(170.dp, changed) else StudyPaused(pause!!, 170.dp, changed)
    } else {
        head()
        if (can) {
            val goal = Study.goalMin(c).coerceAtMost(120)
            TideButton("Start study", Modifier.fillMaxWidth(), onClickLabel = "Start a $goal minute focus session") { Study.start(c, false, goal); changed() }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TideButton("Pomodoro ${Study.POMO_MIN} min", Modifier.weight(1f), style = TideButtonStyle.SECONDARY) { Study.start(c, true); changed() }
                if (goal != 30) TideButton("Focus 30 min", Modifier.weight(1f), style = TideButtonStyle.SECONDARY) { Study.start(c, false, 30); changed() }
            }
            Text(LOCKS_NOTE, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
    }
    TideButton("Open Study page", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET, onClick = open)
}

private const val LOCKS_NOTE = "While it runs, every restricted app and game is locked. Each try adds ${Study.ADD_MIN} minutes."

// ============================== Fitness test ==============================

@Composable
fun FitnessPage(bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val month = Clock.today().toString().take(7)
    val list = Db.getList(c, Db.K_FITNESS, FitnessEntry.serializer())
    val cur = list.firstOrNull { it.month == month }
    fun stored(n: Int?) = n?.takeIf { it > 0 }?.toString() ?: ""
    var push by rememberDraft("fit_push_$month", stored(cur?.pushups))
    var squat by rememberDraft("fit_squat_$month", stored(cur?.squats))
    var jog by rememberDraft("fit_jog_$month", stored(cur?.jogMin))

    PageColumn(bottom) {
        TideNote("Your partner sees your results.")
        TideGroup("This month (${SpanFmt.month(month)})") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(
                    Triple("Max push-ups in a row", push) { s: String -> push = s },
                    Triple("Max squats in a row", squat) { s: String -> squat = s },
                    Triple("Longest jog (minutes)", jog) { s: String -> jog = s },
                ).forEach { (label, value, set) ->
                    OutlinedTextField(
                        value, { set(it.filter { ch -> ch.isDigit() }.take(4)) }, label = { Text(label) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = Corners.field, modifier = Modifier.fillMaxWidth(),
                    )
                }
                TideButton("Save") {
                    val e = FitnessEntry(month, push.toIntOrNull() ?: 0, squat.toIntOrNull() ?: 0, jog.toIntOrNull() ?: 0)
                    if (e.pushups + e.squats + e.jogMin == 0) { toast(c, "Enter at least one result."); return@TideButton }
                    Db.update(c, Db.K_FITNESS, FitnessEntry.serializer()) { l -> l.filter { it.month != month } + e }
                    Store.log(c, "FITNESS", WorkoutCore.fitnessText(e))
                    Sync.changed(c)
                    toast(c, "Saved")
                    v++
                }
            }
        }
        if (list.isNotEmpty()) {
            TideGroup("History") {
                list.sortedByDescending { it.month }.forEachIndexed { i, f ->
                    if (i > 0) TideDivider()
                    TideInfoRow(SpanFmt.month(f.month), WorkoutCore.fitnessText(f))
                }
            }
        }
    }
}
