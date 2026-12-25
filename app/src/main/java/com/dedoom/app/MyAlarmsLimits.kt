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
    // "Save as wake alarm" that would take alarm days away asks first.
    var moving by rememberSaveable(stateSaver = openSaver(UserAlarm.serializer())) { mutableStateOf(null) }
    val list = UserAlarms.list(c)
    val wake = UserAlarms.wake(c)
    val alarmsOn = Alarms.on(c)
    val can = remember(resume, v) { UserAlarms.can(c) }
    val turnAlarms: (Boolean) -> Unit = { on ->
        if (on) Alarms.switchOn(c) else Alarms.switchOff(c)
        v++
        if (on) UserAlarms.ringsToast(c, UserAlarms.nextRing(c)?.second)
    }
    PageColumn(bottom) {
        // Build 67: one alarm list. The wake alarm (60 steps after) is one entry, so a new alarm never leaves an
        // old morning time ringing somewhere else.
        AlarmStatusCard(list, alarmsOn, can.exact, can.notify, can.fullScreen, whose = "your", soonest = UserAlarms.nextRing(c)) {
            val pkgUri = Uri.parse("package:" + c.packageName)
            val block = UserAlarms.block(alarmsOn, can.exact, can.notify, can.fullScreen)
            if (block == UserAlarms.Block.OFF) TideButton("Turn on alarms", style = TideButtonStyle.SECONDARY) { turnAlarms(true) }
            else TideButton("Open settings", style = TideButtonStyle.SECONDARY) {
                runCatching {
                    when (block) {
                        UserAlarms.Block.NOTIFY -> c.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName))
                        UserAlarms.Block.EXACT -> if (Build.VERSION.SDK_INT >= 31) c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri))
                        UserAlarms.Block.FULL_SCREEN -> if (Build.VERSION.SDK_INT >= 34) c.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri))
                        else -> {}
                    }
                }
            }
        }
        TideGroup(null) {
            // Off by default (and after updating from 0.3.5): nothing rings. Only this switch turns alarms on.
            SwitchRow(
                "Alarms",
                AlarmPlan.switchText(alarmsOn),
                alarmsOn,
                onChange = turnAlarms,
            )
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
            val no = UserAlarms.setWake(c, w)
            if (no != null) ctlToast(c, no)
            else {
                editingWake = false
                v++
                UserAlarms.wakeToast(c)
            }
        }
    }
    editing?.let { id ->
        val a = list.firstOrNull { it.id == id }
        val save: (UserAlarm) -> Boolean = { na ->
            UserAlarms.put(c, na.copy(by = ByWho.SELF, setAt = Clock.ms())).also { ok ->
                if (!ok) ctlToast(c, "You have ${UserAlarmCore.MAX} alarms already.")
            }
        }
        val makeWake: (UserAlarm) -> Unit = { na ->
            if (save(na) && UserAlarms.moveWakeTo(c, na.id)) {
                editing = null
                UserAlarms.wakeToast(c)
            }
            v++
        }
        moving?.let { na ->
            GlassAlertDialog(
                onDismissRequest = { moving = null },
                title = { Text("Move the wake alarm?") },
                text = { Text(UserAlarmCore.daysLost(wake, UserAlarmCore.wakeFrom(na, wake)).orEmpty()) },
                confirmButton = { GlassTextButton(onClick = { moving = null; makeWake(na) }) { Text("Move") } },
                dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { moving = null }) { Text("Cancel") } },
            )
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
                val next = UserAlarmCore.wakeFrom(na, wake)
                val no = UserAlarms.wakeNo(c, next)
                if (no != null) ctlToast(c, no)
                else if (UserAlarmCore.daysLost(wake, next) != null) moving = na
                else makeWake(na)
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
    var limitFor by rememberSaveable(stateSaver = limitSaver) { mutableStateOf(null) }
    var windowFor by rememberSaveable(stateSaver = windowSaver) { mutableStateOf(null) }
    var removeWindow by rememberSaveable(stateSaver = windowSaver) { mutableStateOf(null) }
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
