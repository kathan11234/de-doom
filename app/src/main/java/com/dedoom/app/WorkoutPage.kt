@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import android.Manifest
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Workout ==============================

private fun howTo(t: WType) = when (t) {
    WType.PUSHUPS -> "Phone face up on the floor under your chest. Each time you come down to it counts 1."
    WType.SQUATS -> "Phone in your front pocket. Squat at a steady pace: down, then up."
    WType.JOG -> "Phone in your pocket. Every minute with 140+ steps counts as a jogging minute."
    WType.ROPE -> "Phone in your pocket. Each jump counts as a skip."
    WType.PLANK -> "Phone on the floor under your face. Seconds count while you hold over it."
    WType.STEPS -> "Counted all day while the lock guard is on. No need to start anything."
}

@Composable
fun WorkoutPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    // The count and Stop are states of the session; the rest (steps, the day) is read again every 3 s.
    rememberTicker(SLOW_TICK_MS)
    StepsSync()
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val day = Rules.activityDay()
    val plan = Workout.plan(c)
    // What counts today: a partner's swap for the day replaces the weekly plan.
    val today = Workout.dayPlan(c, day)
    val swap = DayPlan.once(c, RoutineId.WORKOUT, day)?.takeIf { it.kind == CtlCore.Once.SWAP && it.item != null }
    val rest = !Rules.isWorkoutDay(c, day)
    val running = WorkoutService.type

    PageColumn(bottom) {
        if (running != null) {
            FrostSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    WorkoutRunning(running) { v++ }
                }
            }
        }

        TideGroup(when { rest -> "Today: rest day, nothing due"; swap != null -> "Today"; today.all -> "Today: all of these"; else -> "Today: any one of these" }) {
            if (swap != null) TideNote("Swapped for today by ${Roles.PARTNER_MID}.")
            WorkoutRows(day) { v++ }
        }
        TideNote("Week ${Workout.week(c, day) + 1} of the plan. The minimum counts for your streak; the goal is optional.")
        Workout.nextPlan(c)?.let { np ->
            TideNote("From ${CtlCore.parseDay(np.from)?.let { CtlCore.dayText(it, day) } ?: np.from}: ${WorkoutCore.planText(np.plan, Workout.week(c, day))} (changed by ${Roles.PARTNER_MID}). A change of yours here starts today and replaces it.")
        }

        TideGroup("Plan") {
            SwitchRow("All of them every day", "Off: any one is enough.", plan.all) {
                Workout.setPlan(c, plan.copy(all = it)); v++
            }
            TideDivider()
            plan.items.forEachIndexed { i, item ->
                if (i > 0) TideDivider()
                RampField(item) { ramp ->
                    Workout.setPlan(c, plan.copy(items = plan.items.map { if (it.type == item.type) it.copy(ramp = ramp) else it })); v++
                }
                // A day's steps aren't done in sets.
                if (item.type != WType.STEPS) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    SetsStepper(item.sets) { n ->
                        Workout.setPlan(c, plan.copy(items = plan.items.map { if (it.type == item.type) it.copy(sets = n) else it })); v++
                    }
                }
            }
            TideDivider()
            TideButtons {
                WType.entries.filter { t -> plan.items.none { it.type == t } }.forEach { t ->
                    TideButton("+ ${t.title}", style = TideButtonStyle.SECONDARY) {
                        val first = when (t) { WType.JOG -> 15; WType.STEPS -> 6000; else -> 10 }
                        Workout.setPlan(c, plan.copy(items = plan.items + WItem(t, listOf(first)))); v++
                    }
                }
            }
            TideButtons {
                TideButton("Use preset: any one", style = TideButtonStyle.SECONDARY) { Workout.setPlan(c, Workout.PRESET_ANY); v++ }
                TideButton("Use preset: all of these", style = TideButtonStyle.SECONDARY) { Workout.setPlan(c, Workout.PRESET_ALL); v++ }
            }
        }
        TideGroup(null) {
            TideRow("Monthly fitness test", onClick = { open(Page.FITNESS) }) { Chevron() }
        }
    }
}

/** Steps the sensor still holds are asked for while the workout is in view. */
@Composable
private fun StepsSync() {
    val c = LocalContext.current
    LaunchedEffect(Unit) { while (true) { AutoSteps.sync(c); kotlinx.coroutines.delay(30_000) } }
}

/** The session that counts now, with Pause's Resume and Stop: on its page and on Home's glass card. */
@Composable
private fun ColumnScope.WorkoutRunning(running: WType, changed: () -> Unit) {
    val c = LocalContext.current
    // On hold the screen may go off.
    if (!WorkoutService.paused) {
        val view = LocalView.current
        DisposableEffect(Unit) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
    }
    StatusPill((if (WorkoutService.paused) "Paused" else "Counting") + " · ${running.title}", if (WorkoutService.paused) Pal.attention else Pal.greenInk)
    Text(
        "${WorkoutService.count}",
        style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.SemiBold),
        color = Pal.text,
        modifier = Modifier.semantics { },
    )
    Text(
        when (running) {
            WType.JOG -> "jogging minutes · last minute ${WorkoutService.cadence} steps"
            WType.PLANK -> "seconds"
            WType.ROPE -> "skips"
            else -> "reps"
        } + " this session",
        color = Pal.dim,
    )
    if (WorkoutService.warning.isNotEmpty()) Text(WorkoutService.warning, color = Pal.bad)
    Text(howTo(running), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
    if (WorkoutService.paused) TideButton("Resume", Modifier.fillMaxWidth()) { WorkoutService.togglePause() }
    TideButton("Stop", Modifier.fillMaxWidth(), style = if (WorkoutService.paused) TideButtonStyle.SECONDARY else TideButtonStyle.PRIMARY) { WorkoutService.stop(c); changed() }
}

/** What the workout of [day] asks for, one row each with how far it is and its Start. */
@Composable
private fun ColumnScope.WorkoutRows(day: java.time.LocalDate, changed: () -> Unit) {
    val c = LocalContext.current
    val ask = rememberPermission(changed)
    val activity = arrayOf(Manifest.permission.ACTIVITY_RECOGNITION)
    Workout.dayPlan(c, day).items.forEachIndexed { i, item ->
        if (i > 0) TideDivider()
        val goal = Workout.goal(c, item, day)
        val got = Workout.progress(c, day, item.type)
        val stretch = Workout.stretch(c, item, day)
        Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        FrostGlyph(
            when (item.type) { WType.JOG, WType.STEPS -> Glyph.SHOE; WType.ROPE -> Glyph.ROPE; else -> Glyph.BARBELL },
            tone = if (got >= goal) FrostTone.DONE else FrostTone.ICE,
            size = 40.dp,
        )
        TideRow(
            item.type.title,
            Modifier.weight(1f),
            subtitle = Workout.ofGoal(item.type, got, goal) + (if (got >= goal) " · done" else "") +
                // Build 67: steps and jog minutes count by themselves too.
                (if (item.type == WType.STEPS || item.type == WType.JOG) " · counts by itself" else "") +
                (if (stretch != null && stretch > goal) " · goal $stretch (no penalty)" else "") +
                (if (Penalties.workoutFactor(c, day) > 1) " · doubled by a penalty" else ""),
            subtitleColor = if (got >= goal) Pal.done else Pal.dim,
        ) {
            if (item.type == WType.STEPS) {
                // No session: the lock guard counts steps all day once Physical activity is allowed.
                if (!AutoSteps.allowed(c)) TideButton("Allow", onClickLabel = "Allow Physical activity to count steps") {
                    ask(activity, "Physical activity") {}
                }
            } else if (WorkoutService.type == null) {
                TideButton("Start", onClickLabel = "Start ${item.type.title}") {
                    ask(activity, "Physical activity") {
                        runCatching { WorkoutService.start(c, item.type) }.onFailure { toast(c, "Couldn't start the workout. Try again.") }
                        changed()
                    }
                }
            }
        }
        }
        FrostBar(if (goal > 0) got / goal.toFloat() else 0f, Modifier.padding(start = 72.dp, end = 20.dp, bottom = 14.dp))
    }
}

/**
 * Workout on Home's glass card. [day]: the day it is for; a later one shows its plan only. [can]: it can be started or
 * goes on now, as on its page. [head]: its time and state.
 */
@Composable
internal fun ColumnScope.WorkoutCard(day: java.time.LocalDate, can: Boolean, open: () -> Unit, changed: () -> Unit, head: @Composable () -> Unit) {
    val c = LocalContext.current
    val running = WorkoutService.type
    val today = day == Rules.activityDay()
    rememberTicker(SLOW_TICK_MS)
    if (today && running != null) {
        StepsSync()
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) { WorkoutRunning(running, changed) }
    } else {
        head()
        if (today && can) {
            StepsSync()
            TideDivider()
            Column(Modifier.bleed(16.dp)) { WorkoutRows(day, changed) }
        } else Workout.dayPlan(c, day).items.forEach { CardRow(it.type.title, Workout.fmt(it.type, Workout.goal(c, it, day))) }
    }
    if (today) TideButton("Open workout page", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET, onClick = open)
}

@Composable
private fun RampField(item: WItem, onSave: (List<Int>) -> Unit) {
    // Filled again only when the stored numbers change; what was typed also outlives the page (Drafts).
    var text by rememberDraft("ramp_${item.type}", item.ramp.joinToString(", "))
    val parsed = text.split(',', ' ').mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
    val changed = parsed.isNotEmpty() && parsed != item.ramp
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            text, { text = it },
            label = { Text("${item.type.title}: daily minimum (${item.type.unit})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingText = { Text("Week 1, week 2, …; the last one repeats.") },
            singleLine = true,
            // Done saves too: the button may be under the keyboard.
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (changed) onSave(parsed); defaultKeyboardAction(ImeAction.Done) }),
            shape = Corners.field,
            modifier = Modifier.fillMaxWidth(),
        )
        if (changed) {
            TideButton("Save", style = TideButtonStyle.SECONDARY) { onSave(parsed) }
        }
    }
}
