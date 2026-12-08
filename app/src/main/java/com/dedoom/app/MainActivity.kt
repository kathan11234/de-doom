package com.dedoom.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.installDay(this)
        Store.rampStart(this)
        setContent { DeDoomTheme { App(resumeTick.intValue) } }
    }

    override fun onResume() {
        super.onResume()
        Scheduler.scheduleAll(this)
        Enforcer.apply(this)
        val on = guardEnabled(this)
        if (on != Store.flag(this, "guard_was_on") || !Store.flag(this, "guard_seen")) {
            Store.setFlag(this, "guard_seen")
            if (on) Store.setFlag(this, "guard_was_on") else Store.clearFlag(this, "guard_was_on")
            Store.log(this, if (on) "GUARD_ON" else "GUARD_OFF", if (on) "Lock guard is on" else "Lock guard was switched off")
        }
        resumeTick.intValue++
    }
}

private val TABS = listOf("Today", "Apps", "Settings", "Setup", "Log")

@Composable
private fun App(resume: Int) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.statusBarsPadding()) {
            Text(
                "de-doom",
                modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 8.dp),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = Accent,
            )
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 12.dp) {
                TABS.forEachIndexed { i, name ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(name) })
                }
            }
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                when (tab) {
                    0 -> TodayTab(resume)
                    1 -> AppsTab()
                    2 -> SettingsTab()
                    3 -> SetupTab(resume)
                    4 -> LogTab(resume)
                }
            }
        }
    }
}

// ============================== Today ==============================

@Composable
private fun TodayTab(resume: Int) {
    val c = androidx.compose.ui.platform.LocalContext.current
    rememberTicker()
    resume.hashCode()
    val now = Night.now()
    val night = Night.isNight(c)
    val tonight = Night.morningOf(now)
    val cutoff = Night.cutoffMin(c, tonight)
    val week = Night.rampWeek(c, tonight) + 1
    val rampLen = Store.cutoffRamp(c).size
    val nextAlarm = Scheduler.nextWake(c, now)
    val wake = Night.wakeStatus(c)
    val pass = Night.passInfo(c)
    val guardOn = guardEnabled(c)

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!guardOn) Warning("Lock guard is OFF, so apps won't lock. Open the Setup tab.")
        if (!Grayscale.canControl(c) && !Store.flag(c, "skip_gray")) {
            Warning("Black & white isn't set up yet. See the Setup tab.")
        }

        InfoCard(if (night) "🌙 Night lock is ON" else "☀️ Day mode") {
            if (night) {
                Text("Locked apps stay closed and the screen is black & white until your morning check.")
                if (Night.passActive(c)) {
                    Text(
                        "Quick pass running: ${Night.fmtWait(Store.passUntil(c) - System.currentTimeMillis())} left",
                        color = Accent,
                    )
                }
            } else {
                Text("Everything is open. Tonight's cutoff: ${Night.fmtMin(cutoff)}")
            }
            Text(
                "Bedtime plan: week ${week.coerceAtMost(rampLen)}" +
                    if (week >= rampLen) " (final cutoff)" else " of $rampLen",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        InfoCard("⏰ Morning") {
            Text("Next alarm: " + (nextAlarm?.let { Night.fmtDayTime(it) } ?: "none set"))
            val (txt, color) = when (wake) {
                Night.Wake.NOT_TODAY -> "No alarm today" to Color.Unspecified
                Night.Wake.UPCOMING -> "Today's alarm hasn't rung yet" to Color.Unspecified
                Night.Wake.WAITING -> "Wake check running: walk ${Night.STEPS_NEEDED} steps!" to Accent
                Night.Wake.ON_TIME -> "✅ Up on time today" to Good
                Night.Wake.LATE -> "⚠️ Wake check done late" to Accent
                Night.Wake.MISSED -> "❌ Wake check missed today" to Bad
            }
            Text(txt, color = color)
            if (Night.canDoWakeCheck(c) && (night || wake == Night.Wake.WAITING || wake == Night.Wake.MISSED)) {
                Button(
                    onClick = { c.startActivity(Intent(c, WakeCheckActivity::class.java)) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Do my wake check (${Night.STEPS_NEEDED} steps)") }
            }
        }

        InfoCard("🌙 Tonight") {
            Text("Quick passes used: ${pass.used} / ${Night.MAX_PASSES}")
            Text("Times a locked app was blocked: ${Store.blocks(c, tonight)}")
        }
    }
}

@Composable
private fun Warning(text: String) {
    Surface(color = Bad.copy(alpha = 0.18f), shape = MaterialTheme.shapes.medium) {
        Text("⚠️ $text", Modifier.fillMaxWidth().padding(12.dp))
    }
}

// ============================== Apps ==============================

private data class AppRow(val pkg: String, val label: String, val game: Boolean)

@Composable
private fun AppsTab() {
    val c = androidx.compose.ui.platform.LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val apps = remember {
        val pm = c.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it !in Locks.NEVER }
            .map { pkg ->
                val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }
                    .getOrDefault(pkg)
                AppRow(pkg, label, Locks.isGame(c, pkg))
            }
            .sortedBy { it.label.lowercase() }
    }
    var lockGames by remember { mutableStateOf(Store.lockGames(c)) }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            Text(
                "Soft = opens during a 5-min quick pass. Hard = never opens at night.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Lock all games (hard)", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                Switch(checked = lockGames, onCheckedChange = {
                    lockGames = it
                    Store.setLockGames(c, it)
                })
            }
            HorizontalDivider()
        }
        items(apps, key = { it.pkg }) { app ->
            version.hashCode()
            val mode = Locks.chosenMode(c, app.pkg)
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(app.label + if (app.game && lockGames) "  🎮 locked as game" else "")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LockMode.entries.forEach { m ->
                        FilterChip(
                            selected = mode == m,
                            onClick = {
                                Store.setAppMode(c, app.pkg, m)
                                version++
                            },
                            label = { Text(m.name.lowercase().replaceFirstChar { it.uppercase() }) },
                        )
                    }
                }
            }
        }
    }
}

// ============================== Settings ==============================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsTab() {
    val c = androidx.compose.ui.platform.LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed = {
        v++
        Scheduler.scheduleAll(c)
        Enforcer.apply(c)
    }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        InfoCard("⏰ Morning") {
            TimeRow("Alarm", Store.wakeMin(c)) { Store.setWakeMin(c, it); changed() }
            TimeRow("Leave-now reminder", Store.leaveMin(c)) { Store.setLeaveMin(c, it); changed() }
            Text("Alarm days", fontWeight = FontWeight.Bold)
            val days = Store.alarmDays(c)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DayOfWeek.entries.forEach { d ->
                    FilterChip(
                        selected = d.value in days,
                        onClick = {
                            Store.setAlarmDays(c, if (d.value in days) days - d.value else days + d.value)
                            changed()
                        },
                        label = { Text(d.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)) },
                    )
                }
            }
            TimeRow("No-alarm days: lock ends at", Store.noAlarmUnlockMin(c)) {
                Store.setNoAlarmUnlockMin(c, it); changed()
            }
        }

        InfoCard("🌙 Bedtime plan") {
            Text("The cutoff moves earlier each week. The last one stays forever.", style = MaterialTheme.typography.bodySmall)
            val ramp = Store.cutoffRamp(c)
            ramp.forEachIndexed { i, m ->
                TimeRow("Week ${i + 1}" + if (i == ramp.size - 1) "+" else "", m) { new ->
                    Store.setCutoffRamp(c, ramp.toMutableList().also { it[i] = new }); changed()
                }
            }
            Text("Week 1 started: ${Store.rampStart(c)}")
            OutlinedButton(onClick = { Store.setRampStart(c, LocalDate.now()); changed() }) {
                Text("Restart plan from today")
            }
        }

        InfoCard("🌐 Blocked websites") {
            SitesField("Hard (never at night)", Store.hardSitesText(c)) { Store.setHardSites(c, it) }
            SitesField("Soft (open in a quick pass)", Store.softSitesText(c)) { Store.setSoftSites(c, it) }
        }

        InfoCard("🧪 Test it") {
            Button(onClick = {
                Scheduler.testAlarmIn(c, 10_000)
                Toast.makeText(c, "Alarm in 10 seconds. Lock your phone.", Toast.LENGTH_LONG).show()
            }, modifier = Modifier.fillMaxWidth()) { Text("Test alarm in 10 seconds") }
            Button(onClick = {
                Store.setTestNightUntil(c, System.currentTimeMillis() + 3 * 60_000)
                Enforcer.apply(c)
                changed()
                Toast.makeText(c, "Night lock on for 3 minutes. Try opening Instagram.", Toast.LENGTH_LONG).show()
            }, modifier = Modifier.fillMaxWidth()) { Text("Test night lock for 3 minutes") }
            OutlinedButton(onClick = {
                Store.setTestNightUntil(c, 0)
                Enforcer.apply(c)
                changed()
            }, modifier = Modifier.fillMaxWidth()) { Text("Stop test") }
        }
    }
}

@Composable
private fun TimeRow(label: String, minutes: Int, onPick: (Int) -> Unit) {
    val c = androidx.compose.ui.platform.LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        OutlinedButton(onClick = {
            TimePickerDialog(c, { _, h, m -> onPick(h * 60 + m) }, minutes / 60, minutes % 60, false).show()
        }) { Text(Night.fmtMin(minutes)) }
    }
}

@Composable
private fun SitesField(label: String, initial: String, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; onSave(it) },
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
    )
}

// ============================== Setup ==============================

@Composable
private fun SetupTab(resume: Int) {
    val c = androidx.compose.ui.platform.LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    rememberTicker(2000)
    resume.hashCode(); v.hashCode()
    val pkgUri = Uri.parse("package:${c.packageName}")
    val askPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { v++ }

    val nm = c.getSystemService(NotificationManager::class.java)
    val am = c.getSystemService(AlarmManager::class.java)
    val pm = c.getSystemService(PowerManager::class.java)

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Do these once. Each one needs to show ✅.", style = MaterialTheme.typography.bodySmall)

        Step(
            "1. Lock guard (Accessibility)",
            "Settings → Accessibility → Installed apps → de-doom guard → On. If it's greyed out: " +
                "App info → ⋮ (top right) → Allow restricted settings, then try again.",
            guardEnabled(c),
            listOf(
                "Open Accessibility" to { c.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                "App info" to { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)) },
            ),
        )
        Step(
            "2. Notifications",
            "For the alarm, night mode and reminders.",
            nm.areNotificationsEnabled(),
            listOf("Allow" to {
                if (Build.VERSION.SDK_INT >= 33) askPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                else c.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName))
            }),
        )
        Step(
            "3. Physical activity",
            "To count your morning steps.",
            c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED,
            listOf("Allow" to { askPerm.launch(Manifest.permission.ACTIVITY_RECOGNITION) }),
        )
        Step(
            "4. Show on top of other apps",
            "So the lock screen can appear over a locked app.",
            Settings.canDrawOverlays(c),
            listOf("Open" to { c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)) }),
        )
        if (Build.VERSION.SDK_INT >= 34) {
            Step(
                "5. Full-screen alarm",
                "So the alarm shows even when the phone is locked.",
                nm.canUseFullScreenIntent(),
                listOf("Open" to { c.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri)) }),
            )
        }
        Step(
            "6. Exact alarms",
            "So the alarm and cutoff happen on the minute.",
            Scheduler.canExact(am),
            listOf("Open" to {
                if (Build.VERSION.SDK_INT >= 31) c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri))
            }),
        )
        Step(
            "7. Battery: unrestricted",
            "Phones put apps to sleep. Samsung: Settings → Battery → Background usage limits → de-doom must " +
                "NOT be in Sleeping or Deep sleeping apps. OnePlus: Settings → Apps → de-doom → Battery usage → " +
                "turn on Allow background activity and Allow auto launch.",
            pm.isIgnoringBatteryOptimizations(c.packageName),
            listOf("Allow" to {
                @Suppress("BatteryLife")
                c.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri))
            }),
        )
        Step(
            "8. Black & white (one time, over USB)",
            "Connect the phone to the laptop and run the command below once. OnePlus / Oppo / Realme: first turn on " +
                "Developer options → Disable permission monitoring, or the command is refused.",
            Grayscale.canControl(c) || Store.flag(c, "skip_gray"),
            listOf("Test 5 seconds" to {
                if (Grayscale.set(c, true)) {
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ Grayscale.set(c, false) }, 5000)
                } else {
                    Toast.makeText(c, "Not set up yet: run the USB command first.", Toast.LENGTH_LONG).show()
                }
            }),
        ) {
            SelectionContainer {
                Text(Grayscale.ADB_COMMAND, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Accent)
            }
            if (!Grayscale.canControl(c)) {
                val skipped = Store.flag(c, "skip_gray")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Skip black & white on this phone", Modifier.weight(1f))
                    Switch(checked = skipped, onCheckedChange = {
                        if (it) Store.setFlag(c, "skip_gray") else Store.clearFlag(c, "skip_gray")
                        v++
                    })
                }
            }
        }
    }
}

@Composable
private fun Step(
    title: String,
    body: String,
    ok: Boolean,
    actions: List<Pair<String, () -> Unit>>,
    extra: @Composable () -> Unit = {},
) {
    InfoCard((if (ok) "✅ " else "⬜ ") + title) {
        Text(body, style = MaterialTheme.typography.bodySmall)
        extra()
        if (!ok) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                actions.forEach { (label, act) ->
                    OutlinedButton(onClick = { runCatching { act() } }) { Text(label) }
                }
            }
        } else if (actions.isNotEmpty() && title.startsWith("8") && Grayscale.canControl(LocalContext.current)) {
            Spacer(Modifier.height(4.dp))
            OutlinedButton(onClick = { runCatching { actions.first().second() } }) { Text(actions.first().first) }
        }
    }
}

fun guardEnabled(c: Context): Boolean {
    val enabled = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        ?: return false
    val me = ComponentName(c, GuardService::class.java)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}

// ============================== Log ==============================

@Composable
private fun LogTab(resume: Int) {
    val c = androidx.compose.ui.platform.LocalContext.current
    resume.hashCode()
    rememberTicker(3000)
    val events = Store.events(c).reversed()
    if (events.isEmpty()) {
        Text("Nothing yet. Your nights, mornings and passes will show up here.")
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(events) { e ->
            Row {
                Text(
                    Night.fmtDayTime(Night.fromMillis(e.at)),
                    Modifier.width(150.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                Column {
                    Text(prettyType(e.type), fontWeight = FontWeight.Bold)
                    if (e.detail.isNotBlank()) Text(e.detail, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun prettyType(t: String) = when (t) {
    "NIGHT_START" -> "🌙 Night lock started"
    "WAKE_ON_TIME" -> "✅ Up on time"
    "WAKE_LATE" -> "⚠️ Wake check late"
    "WAKE_MISSED" -> "❌ Wake check missed"
    "WAKE_DONE" -> "☀️ Morning check done"
    "QUICK_PASS" -> "⏱️ Quick pass used"
    "GUARD_ON" -> "🛡️ Guard on"
    "GUARD_OFF" -> "⚠️ Guard turned off"
    "CLOCK_CHANGED" -> "⚠️ Phone clock changed"
    else -> t
}
