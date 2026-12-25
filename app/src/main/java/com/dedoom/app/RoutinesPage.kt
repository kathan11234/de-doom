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

/** Settings › Routines: goals and college. The morning alarms moved to Protect › My alarms (build 67). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutinesPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    SettingRows.version.intValue // the plan and goal are changed on their own pages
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

        TideNote("Alarms and alarm days are in Protect › My alarms.")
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
        // Rings only with Alarms on (Protect › My alarms), on alarm days.
        TimeRow("Leave-now reminder", Store.leaveMin(c)) { Store.setLeaveMin(c, it); changed() }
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
