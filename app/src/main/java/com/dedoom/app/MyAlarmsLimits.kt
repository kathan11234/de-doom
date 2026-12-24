package com.dedoom.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp

// ============================== my own alarms ==============================

@Composable
fun MyAlarmsPage(bottom: Dp, resume: Int) {
    val c = LocalContext.current
    Controls.version.intValue
    Alarms.version.intValue
    rememberTicker(30_000)
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var editingWake by rememberSaveable { mutableStateOf(false) }
    val list = UserAlarms.list(c)
    val wake = UserAlarms.wake(c)
    val alarmsOn = Alarms.on(c)
    val can = remember(resume, v) { UserAlarms.can(c) }
    PageColumn(bottom) {
        // Build 67: one alarm list. The wake alarm (60 steps after) is one entry, so a new alarm never leaves an
        // old morning time ringing somewhere else.
        AlarmStatusCard(list, alarmsOn, can.exact, can.notify, can.fullScreen, whose = "your", soonest = UserAlarms.nextRing(c)) {
            val pkgUri = Uri.parse("package:" + c.packageName)
            TideButton("Open settings", style = TideButtonStyle.SECONDARY) {
                runCatching {
                    when {
                        !can.notify -> c.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName))
                        !can.exact && Build.VERSION.SDK_INT >= 31 -> c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri))
                        !can.fullScreen && Build.VERSION.SDK_INT >= 34 -> c.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri))
                        else -> ctlToast(c, "Turn on Alarms just below.")
                    }
                }
            }
        }
        TideGroup(null) {
            // Off by default (and after updating from 0.3.5): nothing rings. Only this switch turns alarms on.
            SwitchRow(
                "Alarms",
                if (alarmsOn) "Every alarm below rings at its time." else "Off: nothing below rings. Times and days are kept.",
                alarmsOn,
            ) { on ->
                if (on) Alarms.switchOn(c) else Alarms.switchOff(c)
                v++
                if (on) UserAlarms.ringsToast(c, UserAlarms.nextRing(c)?.second)
            }
        }
        HubCard {
            WakeAlarmLine(wake) { editingWake = true }
            list.forEach { a ->
                HubDivider()
                AlarmLine(a, by = if (a.by == ByWho.PARTNER) "Set by ${mid(Sync.partnerName(c))}" else null, onToggle = { on ->
                    UserAlarms.setOn(c, a.id, on)
                    v++
                    if (on) UserAlarms.ringsToast(c, UserAlarms.list(c).firstOrNull { it.id == a.id }?.let { UserAlarmCore.next(it, Night.now()) })
                }) { editing = a.id }
            }
            if (list.size < UserAlarmCore.MAX) {
                HubDivider()
                CtlRow(Glyph.PLUS, "Add alarm", onClickLabel = "Add an alarm") { editing = "" }
            }
        }
        TideNote(
            "The alarm with 👣 60 steps after is your wake alarm: after Stop, walk ${Night.STEPS_NEEDED} steps within 3 minutes. " +
                "Its days are your alarm days. The others just ring. Bedtime never creates an alarm.",
        )
    }
    if (editingWake) {
        WakeAlarmSheet(wake, onClose = { editingWake = false }) { w ->
            UserAlarms.setWake(c, w)
            editingWake = false
            v++
            UserAlarms.ringsToast(c, Scheduler.nextWake(c, Night.now()))
        }
    }
    editing?.let { id ->
        val a = list.firstOrNull { it.id == id }
        val save: (UserAlarm) -> Boolean = { na ->
            UserAlarms.put(c, na.copy(by = ByWho.SELF, setAt = Clock.ms())).also { ok ->
                if (!ok) ctlToast(c, "You have ${UserAlarmCore.MAX} alarms already.")
            }
        }
        AlarmSheet(
            a,
            onClose = { editing = null },
            onSave = { na ->
                if (save(na)) {
                    editing = null
                    UserAlarms.ringsToast(c, UserAlarmCore.next(na, Night.now()))
                }
                v++
            },
            onDelete = a?.let { { UserAlarms.delete(c, it.id); editing = null; v++ } },
            onMakeWake = { na ->
                if (save(na) && UserAlarms.moveWakeTo(c, na.id)) {
                    editing = null
                    UserAlarms.ringsToast(c, Scheduler.nextWake(c, Night.now()))
                }
                v++
            },
            wakeNow = SchedCore.fmt(wake.min),
        )
    }
}

// ============================== my own limits and lock windows ==============================

@Composable
fun MyLimitsPage(bottom: Dp, resume: Int) {
    val c = LocalContext.current
    DayPlan.version.intValue
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val launcher = rememberLauncherApps(resume)
    val apps = launcher.orEmpty().filter { !Locks.never(c, it.first) }.map { AppMode(it.first, label = it.second) }
    var pickFor by rememberSaveable { mutableStateOf(false) }
    var limitFor by remember { mutableStateOf<AppLimit?>(null) }
    var windowFor by remember { mutableStateOf<LockWindow?>(null) }
    var removeWindow by remember { mutableStateOf<LockWindow?>(null) }
    val limits = DayPlan.limits(c)
    val windows = DayPlan.windows(c)
    val partner = Sync.partnerName(c)
    PageColumn(bottom) {
        SectionTitle("Daily app limits")
        HubCard {
            if (limits.isEmpty()) TideNote("No daily limits of your own.")
            limits.forEachIndexed { i, l ->
                if (i > 0) HubDivider()
                AppRuleRow(AppMode(l.pkg, label = l.label), "${l.min} min a day" + if (l.by == ByWho.PARTNER) " · set by ${mid(partner)}" else "") { limitFor = l }
            }
            HubDivider()
            CtlRow(Glyph.PLUS, "Add a daily limit", onClickLabel = "Add a daily app limit") { pickFor = true }
        }
        SectionTitle("Lock windows")
        HubCard {
            if (windows.isEmpty()) TideNote("No lock windows.")
            windows.forEachIndexed { i, w ->
                if (i > 0) HubDivider()
                CtlRow(Glyph.LOCK, WindowCore.text(w), if (w.by == ByWho.PARTNER) "Set by ${mid(partner)}" else null, onClickLabel = "Change lock window") { removeWindow = w }
            }
            HubDivider()
            CtlRow(Glyph.PLUS, "Add a lock window", onClickLabel = "Add a lock window") {
                windowFor = LockWindow(Db.newId(10), emptyList(), listOf(1, 2, 3, 4, 5), 9 * 60 , 13 * 60)
            }
        }
        TideNote("Limits reset at ${Limits.resetText()}. Your penalty limits stay as they are. Emergency unlock still works.")
    }
    removeWindow?.let { w ->
        GlassAlertDialog(
            onDismissRequest = { removeWindow = null },
            title = { Text("Lock window") },
            text = { Text(WindowCore.text(w)) },
            confirmButton = { GlassTextButton(style = TideButtonStyle.DANGER, onClick = { DayPlan.removeWindow(c, w.id); removeWindow = null; v++ }) { Text("Remove") } },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { removeWindow = null; windowFor = w }) { Text("Edit") } },
        )
    }
    if (pickFor) AppPickSheet(apps, multi = false, title = "Limit an app", onClose = { pickFor = false }) { list ->
        pickFor = false
        list.firstOrNull()?.let { limitFor = DayPlan.limitOf(c, it.pkg) ?: AppLimit(it.pkg, it.label, 30) }
    }
    limitFor?.let { l ->
        LimitSheet(l, exists = limits.any { it.pkg == l.pkg }, onClose = { limitFor = null },
            onSave = { m -> if (DayPlan.putLimit(c, l.copy(min = m, by = ByWho.SELF, setAt = Clock.ms()))) limitFor = null else ctlToast(c, "Too many limits."); v++ },
            onRemove = { DayPlan.removeLimit(c, l.pkg); limitFor = null; v++ })
    }
    windowFor?.let { w ->
        WindowSheet(w, apps, onClose = { windowFor = null }) { nw ->
            if (DayPlan.putWindow(c, nw.copy(by = ByWho.SELF, setAt = Clock.ms()))) windowFor = null else ctlToast(c, "Too many lock windows.")
            v++
        }
    }
}
