@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Workout ==============================

private fun howTo(t: WType) = when (t) {
    WType.PUSHUPS -> "Phone face up on the floor under your chest. Each time you come down to it counts 1."
    WType.SQUATS -> "Phone in your front pocket. Squat at a steady pace: down, then up."
    WType.JOG -> "Phone in your pocket. Every minute with 140+ steps counts as a jogging minute."
    WType.ROPE -> "Phone in your pocket. Each jump counts as a skip."
    WType.PLANK -> "Phone on the floor under your face. Seconds count while you hold over it."
}

@Composable
fun WorkoutPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    rememberTicker(1_000)
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val day = Rules.activityDay()
    val plan = Workout.plan(c)
    val running = WorkoutService.type
    if (running != null) {
        val view = LocalView.current
        DisposableEffect(Unit) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
    }
    val askAct = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { v++ }

    PageColumn(bottom) {
        if (running != null) {
            FrostSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill("Counting · ${running.title}", Accent)
                    Text(
                        "${WorkoutService.count}",
                        style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = TextMain,
                        modifier = Modifier.semantics { },
                    )
                    Text(
                        when (running) {
                            WType.JOG -> "jogging minutes · last minute ${WorkoutService.cadence} steps"
                            WType.PLANK -> "seconds"
                            WType.ROPE -> "skips"
                            else -> "reps"
                        } + " this session",
                        color = TextSecondary,
                    )
                    if (WorkoutService.warning.isNotEmpty()) Text(WorkoutService.warning, color = Bad)
                    Text(howTo(running), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    Btn("Stop", Modifier.fillMaxWidth()) { WorkoutService.stop(c); v++ }
                }
            }
        }

        GroupCard(if (plan.all) "Today: all of these" else "Today: any one of these") {
            plan.items.forEachIndexed { i, item ->
                if (i > 0) InsetDivider()
                val goal = Workout.goal(c, item, day)
                val got = Workout.progress(c, day, item.type)
                val stretch = Workout.stretch(c, item, day)
                Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                FrostGlyph(
                    when (item.type) { WType.JOG -> Glyph.SHOE; WType.ROPE -> Glyph.ROPE; else -> Glyph.BARBELL },
                    tone = if (got >= goal) FrostTone.DONE else FrostTone.ICE,
                    size = 40.dp,
                )
                ListRow(
                    item.type.title,
                    Modifier.weight(1f),
                    subtitle = "${Workout.fmt(item.type, got)} of $goal" + (if (got >= goal) " · done" else "") +
                        (if (stretch != null && stretch > goal) " · goal $stretch (no penalty)" else "") +
                        (if (Penalties.workoutFactor(c, day) > 1) " · doubled by a penalty" else ""),
                    subtitleColor = if (got >= goal) Good else TextSecondary,
                ) {
                    if (running == null) {
                        TideButton("Start", onClickLabel = "Start ${item.type.title}") {
                            if (c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
                                askAct.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                            } else {
                                runCatching { WorkoutService.start(c, item.type) }.onFailure { toast(c, "Couldn't start the workout. Try again.") }
                                v++
                            }
                        }
                    }
                }
                }
                FrostBar(if (goal > 0) got / goal.toFloat() else 0f, Modifier.padding(start = 72.dp, end = 20.dp, bottom = 14.dp))
            }
        }
        Note("Week ${Workout.week(c, day) + 1} of the plan. The minimum counts for your streak; the goal is optional.")
        Workout.nextPlan(c)?.let { np ->
            Note("From ${CtlCore.parseDay(np.from)?.let { CtlCore.dayText(it, day) } ?: np.from}: ${WorkoutCore.planText(np.plan, Workout.week(c, day))} (changed by ${Roles.PARTNER_MID}). A change of yours here starts today and replaces it.")
        }

        GroupCard("Plan") {
            SwitchRow("All of them every day", "Off: any one is enough.", plan.all) {
                Workout.setPlan(c, plan.copy(all = it)); v++
            }
            InsetDivider()
            plan.items.forEachIndexed { i, item ->
                if (i > 0) InsetDivider()
                RampField(item) { ramp ->
                    Workout.setPlan(c, plan.copy(items = plan.items.map { if (it.type == item.type) it.copy(ramp = ramp) else it })); v++
                }
                Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    SetsStepper(item.sets) { n ->
                        Workout.setPlan(c, plan.copy(items = plan.items.map { if (it.type == item.type) it.copy(sets = n) else it })); v++
                    }
                }
            }
            InsetDivider()
            Buttons {
                WType.entries.filter { t -> plan.items.none { it.type == t } }.forEach { t ->
                    Btn("+ ${t.title}", filled = false) {
                        Workout.setPlan(c, plan.copy(items = plan.items + WItem(t, listOf(if (t == WType.JOG) 15 else 10)))); v++
                    }
                }
            }
            Buttons {
                Btn("Use preset: any one", filled = false) { Workout.setPlan(c, Workout.PRESET_ANY); v++ }
                Btn("Use preset: all of these", filled = false) { Workout.setPlan(c, Workout.PRESET_ALL); v++ }
            }
        }
        GroupCard(null) {
            ListRow("Monthly fitness test", onClick = { open(Page.FITNESS) }) { Chevron() }
        }
    }
}

@Composable
private fun RampField(item: WItem, onSave: (List<Int>) -> Unit) {
    var text by remember(item) { mutableStateOf(item.ramp.joinToString(", ")) }
    val parsed = text.split(',', ' ').mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            text, { text = it },
            label = { Text("${item.type.title}: minimum per week (${item.type.unit})") },
            supportingText = { Text("Week 1, week 2, …; the last one repeats.") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        if (parsed.isNotEmpty() && parsed != item.ramp) {
            Btn("Save", filled = false) { onSave(parsed) }
        }
    }
}
