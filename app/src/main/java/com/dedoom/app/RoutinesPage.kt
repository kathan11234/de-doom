package com.dedoom.app

import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/** Settings › Routines: goals, college and the morning, unchanged from before. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutinesPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed = {
        v++
        Scheduler.scheduleAll(c)
        Enforcer.apply(c)
    }
    PageColumn(bottom) {
        TideGroup("Goals") {
            TideRow("Workout plan", subtitle = if (Workout.plan(c).all) "All of these every day" else "Any one a day", onClick = { open(Page.WORKOUT) }) { TideChevron() }
            TideDivider()
            TideRow("Study", subtitle = "${Study.goalMin(c)} min a day on alarm days", onClick = { open(Page.STUDY) }) { TideChevron() }
            TideDivider()
            TideRow("Monthly fitness test", onClick = { open(Page.FITNESS) }) { TideChevron() }
        }

        CollegeSettings(changed)

        TideGroup("Morning") {
            // Off by default (and after updating from 0.3.5): nothing rings. Only this switch turns alarms on.
            Alarms.version.intValue
            val alarmsOn = Alarms.on(c)
            SwitchRow(
                "Alarms",
                if (alarmsOn) "The wake alarm and leave-now reminder ring on alarm days."
                else "Off: no wake alarm or leave-now reminder. Times and days are kept.",
                alarmsOn,
            ) { on ->
                if (on) Alarms.switchOn(c) else Alarms.switchOff(c)
                v++
            }
            TideDivider()
            TimeRow("Alarm", Store.wakeMin(c)) { Store.setWakeMin(c, it); changed() }
            TideDivider()
            TimeRow("Leave-now reminder", Store.leaveMin(c)) { Store.setLeaveMin(c, it); changed() }
            TideDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text("Alarm days", style = MaterialTheme.typography.bodyLarge, color = Pal.text)
                val days = Store.alarmDays(c)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DayOfWeek.entries.forEach { d ->
                        val on = d.value in days
                        val source = remember { MutableInteractionSource() }
                        Box(
                            Modifier
                                .padding(vertical = 4.dp)
                                .pressBounce(source)
                                .heightIn(min = 48.dp)
                                .glassFace(CircleShape, LocalGlassBed.current, tint = if (on) Pal.green else null)
                                .clip(CircleShape)
                                .toggleable(value = on, interactionSource = source, indication = GlassFocusIndication, role = Role.Checkbox) {
                                    // Alarm days set when a night ends (without an end time): a night already begun keeps its end.
                                    NightSchedule.beforeAlarmDays(c)
                                    Store.setAlarmDays(c, if (on) days - d.value else days + d.value)
                                    changed()
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                (if (on) "✓ " else "") + d.getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (on) FrostTone.MINT.ink else Pal.text,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }
            TideDivider()
            // Build 62: once Night Lock has its own end time, that is the one automatic unlock; this row only says so.
            val nightEnd = Store.nightEndMin(c)
            if (nightEnd >= 0) {
                TideRow(
                    "No-alarm days: lock ends at",
                    subtitle = "Not used: Night Lock unlocks by ${Night.fmtMin(nightEnd)} every morning. Change it in Protect › Night Lock.",
                    onClick = { open(Page.NIGHT) },
                    onClickLabel = "Open Night Lock",
                ) { TideChevron() }
            } else {
                TimeRow("No-alarm days: lock ends at", Store.noAlarmUnlockMin(c)) {
                    NightSchedule.setNoAlarmUnlock(c, it)?.let { msg -> Toast.makeText(c, msg, Toast.LENGTH_LONG).show() }
                    changed()
                }
            }
        }
    }
}

@Composable
private fun CollegeSettings(changed: () -> Unit) {
    val c = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { changed() }
    TideGroup("College") {
        TimeRow("First lecture (check in by)", College.startMin(c)) { College.setStartMin(c, it); changed() }
        TideDivider()
        TideRow(
            if (College.configured(c)) "College spot saved" else "College spot not saved",
            subtitle = if (busy) "Finding where you are…" else "Save this while at college. Check-in works within ${College.RADIUS_M.toInt()} m. Your partner never sees a location.",
        )
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            TideButton(
                if (College.configured(c)) "I'm at college: save this spot again" else "I'm at college: save this spot",
                Modifier.fillMaxWidth(),
                style = TideButtonStyle.SECONDARY,
                enabled = !busy,
            ) {
                if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                } else {
                    busy = true
                    College.locate(c) { loc ->
                        busy = false
                        if (loc == null) {
                            Toast.makeText(c, "Couldn't get your location. Turn on Location and try again.", Toast.LENGTH_LONG).show()
                        } else {
                            College.save(c, loc)
                            Toast.makeText(c, "College spot saved. Checking in starts tomorrow.", Toast.LENGTH_LONG).show()
                        }
                        changed()
                    }
                }
            }
        }
    }
}

/** The whole row opens the time picker; the time shows as a pill on the right. */
@Composable
internal fun TimeRow(label: String, minutes: Int, onPick: (Int) -> Unit) {
    val c = LocalContext.current
    TideRow(
        label,
        onClick = {
            showTimePicker(c, minutes, onPick)
        },
        onClickLabel = "Change time",
    ) {
        Text(
            Night.fmtMin(minutes),
            Modifier
                .glassFace(CircleShape, LocalGlassBed.current, depth = 0.6f)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = Pal.text,
        )
    }
}
