package com.dedoom.app

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.mutableIntStateOf
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * This phone's one-off routine changes, daily app limits and lock windows of its own, study and school
 * pauses (rules in DayPlanCore.kt). Each can be set here or by the partner through partner controls
 * ([Controls]); [ByWho] records which. Own limits and lock windows are backed up as routines (BackupCore:
 * held until "Turn on", then [reload]); one-off changes and pauses never are.
 */
object DayPlan {
    /** Bumped after every change, so screens redraw. */
    val version = mutableIntStateOf(0)

    private const val K_ONCE = "once_list"
    private const val K_LIMITS = "own_limits"
    private const val K_WINDOWS = "lock_windows"
    private const val K_PAUSES = "pauses"

    private fun changed(c: Context) {
        version.intValue++
        Schedule.version.intValue++
        Sync.changed(c)
    }

    // ---------------- one-off changes ----------------

    fun onces(c: Context): List<RoutineOnce> = Db.getList(c, K_ONCE, RoutineOnce.serializer())

    fun once(c: Context, r: RoutineId, d: LocalDate): RoutineOnce? = OnceCore.find(onces(c), r, d)

    fun putOnce(c: Context, o: RoutineOnce) {
        Db.setList(c, K_ONCE, RoutineOnce.serializer(), OnceCore.put(onces(c), o, Rules.activityDay()))
        changed(c)
        College.dayChanged(c)
        // A skip is judged at once (nothing to judge); an undone skip, too.
        runCatching { Rules.evaluate(c) }
    }

    fun skipped(c: Context, d: LocalDate): Set<RoutineId> = runCatching { OnceCore.skipped(onces(c), d) }.getOrDefault(emptySet())

    // ---------------- daily limits and lock windows (read on every lock check: kept in memory) ----------------

    @Volatile private var limitCache: List<AppLimit>? = null
    @Volatile private var windowCache: List<LockWindow>? = null

    /** Forgets the in-memory limits and lock windows, so the next check reads what is stored (after a restore). */
    fun reload(c: Context) {
        limitCache = null
        windowCache = null
        changed(c)
    }

    fun limits(c: Context): List<AppLimit> = limitCache ?: Db.getList(c, K_LIMITS, AppLimit.serializer()).also { limitCache = it }

    fun limitOf(c: Context, pkg: String): AppLimit? = limits(c).firstOrNull { it.pkg == pkg }

    /** Null when the list is full. */
    fun putLimit(c: Context, l: AppLimit): Boolean {
        val next = LimitCore.put(limits(c), l) ?: return false
        Db.setList(c, K_LIMITS, AppLimit.serializer(), next)
        limitCache = next
        Controls.ownChange(c, CtlCore.Own.limit(l.pkg))
        Store.log(c, "LIMIT_SET", "${l.label.ifBlank { l.pkg }}: ${l.min} min a day" + if (l.by == ByWho.PARTNER) ", set by ${Roles.PARTNER_MID}" else "")
        Enforcer.apply(c)
        changed(c)
        return true
    }

    fun removeLimit(c: Context, pkg: String, by: String = ByWho.SELF) {
        val old = limitOf(c, pkg) ?: return
        val next = limits(c).filter { it.pkg != pkg }
        Db.setList(c, K_LIMITS, AppLimit.serializer(), next)
        limitCache = next
        Controls.ownChange(c, CtlCore.Own.limit(pkg))
        Store.log(c, "LIMIT_OFF", "${old.label.ifBlank { pkg }}: daily limit removed" + if (by == ByWho.PARTNER) " by ${Roles.PARTNER_MID}" else "")
        changed(c)
    }

    fun windows(c: Context): List<LockWindow> = windowCache ?: Db.getList(c, K_WINDOWS, LockWindow.serializer()).also { windowCache = it }

    fun putWindow(c: Context, w: LockWindow): Boolean {
        val next = WindowCore.put(windows(c), w) ?: return false
        Db.setList(c, K_WINDOWS, LockWindow.serializer(), next)
        windowCache = next
        Controls.ownChange(c, CtlCore.Own.window(w.id))
        Store.log(c, "WINDOW_SET", WindowCore.text(w) + if (w.by == ByWho.PARTNER) ", set by ${Roles.PARTNER_MID}" else "")
        Enforcer.apply(c)
        changed(c)
        return true
    }

    fun removeWindow(c: Context, id: String, by: String = ByWho.SELF) {
        val old = windows(c).firstOrNull { it.id == id } ?: return
        val next = windows(c).filter { it.id != id }
        Db.setList(c, K_WINDOWS, LockWindow.serializer(), next)
        windowCache = next
        Controls.ownChange(c, CtlCore.Own.window(id))
        Store.log(c, "WINDOW_OFF", WindowCore.text(old) + " removed" + if (by == ByWho.PARTNER) " by ${Roles.PARTNER_MID}" else "")
        changed(c)
    }

    /** The lock window locking [pkg] at [t], if any. */
    fun windowFor(c: Context, pkg: String, t: LocalDateTime = Night.now()): LockWindow? =
        windows(c).firstOrNull { WindowCore.covers(it, pkg) && WindowCore.active(it, t) }

    // ---------------- pauses ----------------

    fun pauses(c: Context): List<PauseSpan> = Db.getList(c, K_PAUSES, PauseSpan.serializer())

    fun paused(c: Context, r: RoutineId): PauseSpan? = PauseCore.open(pauses(c), r)

    fun pausedAt(c: Context, r: RoutineId, t: Long): Boolean = runCatching { PauseCore.pausedAt(pauses(c), r, t) }.getOrDefault(false)

    fun setPaused(c: Context, r: RoutineId, on: Boolean, by: String = ByWho.SELF) {
        if (r.key !in PauseCore.PAUSABLE) return
        val now = Clock.ms()
        val next = if (on) PauseCore.pause(pauses(c), r, now, by) else PauseCore.resume(pauses(c), r, now)
        Db.setList(c, K_PAUSES, PauseSpan.serializer(), next)
        Store.log(c, if (on) "PAUSED" else "RESUMED", "${r.title} " + (if (on) "paused" else "resumed") + if (by == ByWho.PARTNER) " by ${Roles.PARTNER_MID}" else "")
        changed(c)
        College.dayChanged(c)
        runCatching { Rules.evaluate(c) }
    }
}

/**
 * De-doom alarms of one's own (rules in [UserAlarmCore]), separate from the morning wake alarm and its wake
 * check. They ring on the alarm screen only while the Alarms switch is on, and they follow Android's own
 * permissions: without exact alarms they may ring late, without notifications or full-screen permission the
 * screen may not open by itself. Not backed up.
 */
object UserAlarms {
    const val ACTION = "com.dedoom.app.USER_ALARM"
    const val EXTRA_ID = "user_alarm"
    private const val K = "user_alarms"
    /** PendingIntent request codes 100..(100+MAX); the morning alarms use 1..5. */
    private const val BASE = 100

    fun list(c: Context): List<UserAlarm> = Db.getList(c, K, UserAlarm.serializer())

    private fun save(c: Context, l: List<UserAlarm>) {
        Db.setList(c, K, UserAlarm.serializer(), l)
        schedule(c)
        Alarms.version.intValue++
        Sync.changed(c)
    }

    /** False when the list is full or the alarm can't be read. */
    fun put(c: Context, a: UserAlarm): Boolean {
        if (!UserAlarmCore.valid(a)) return false
        val next = UserAlarmCore.put(list(c), a) ?: return false
        save(c, next)
        Controls.ownChange(c, CtlCore.Own.alarm(a.id))
        Store.log(c, "ALARM_SET", "Alarm " + UserAlarmCore.text(a, Clock.today()) + (if (!a.on) " (off)" else "") + if (a.by == ByWho.PARTNER) ", set by ${Roles.PARTNER_MID}" else "")
        return true
    }

    fun setOn(c: Context, id: String, on: Boolean, by: String = ByWho.SELF): Boolean {
        val a = list(c).firstOrNull { it.id == id } ?: return false
        // A one-time alarm in the past turned on again moves to its next day.
        val date = if (on && a.days.isEmpty() && UserAlarmCore.next(a.copy(on = true), Night.now()) == null) UserAlarmCore.onceDate(a.min, Night.now()).toString() else a.date
        save(c, list(c).map { if (it.id == id) it.copy(on = on, date = date, by = by, setAt = Clock.ms()) else it })
        Controls.ownChange(c, CtlCore.Own.alarm(id))
        Store.log(c, if (on) "ALARM_ON" else "ALARM_OFF", "Alarm ${SchedCore.fmt(a.min)} turned ${if (on) "on" else "off"}" + if (by == ByWho.PARTNER) " by ${Roles.PARTNER_MID}" else "")
        return true
    }

    fun delete(c: Context, id: String, by: String = ByWho.SELF): Boolean {
        val l = list(c)
        val a = l.firstOrNull { it.id == id } ?: return false
        cancel(c, l.indexOf(a))
        save(c, l.filter { it.id != id })
        Controls.ownChange(c, CtlCore.Own.alarm(id))
        Store.log(c, "ALARM_DELETED", "Alarm ${SchedCore.fmt(a.min)} deleted" + if (by == ByWho.PARTNER) " by ${Roles.PARTNER_MID}" else "")
        return true
    }

    private fun intent(c: Context, id: String) = Intent(c, AlarmReceiver::class.java).setAction(ACTION).putExtra(EXTRA_ID, id)

    private fun cancel(c: Context, slot: Int) {
        if (slot < 0) return
        val pi = PendingIntent.getBroadcast(c, BASE + slot, Intent(c, AlarmReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) ?: return
        c.getSystemService(AlarmManager::class.java).cancel(pi)
        pi.cancel()
    }

    /**
     * Sets each alarm's next ring (one AlarmManager entry per slot). With the Alarms switch off nothing is set
     * and every slot is cancelled: they never ring then. Called from [Scheduler.scheduleAll].
     */
    fun schedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        val now = Night.now()
        val stored = list(c)
        val l = UserAlarmCore.expire(stored, now)
        if (l != stored) {
            Db.setList(c, K, UserAlarm.serializer(), l)
            Alarms.version.intValue++
        }
        val on = Alarms.on(c)
        for (slot in 0 until UserAlarmCore.MAX) {
            val a = l.getOrNull(slot)
            val next = if (on && a != null) UserAlarmCore.next(a, now) else null
            if (a == null || next == null) {
                cancel(c, slot)
                continue
            }
            val pi = PendingIntent.getBroadcast(c, BASE + slot, intent(c, a.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val at = Night.millis(next)
            runCatching {
                if (Scheduler.canExact(am)) {
                    val show = Notif.openApp(c, LiveNow.Go.ALARMS)
                    am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
                } else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    /** One fired: ring it (only with the Alarms switch on), and a one-time alarm turns itself off. */
    fun fired(c: Context, id: String) {
        val a = list(c).firstOrNull { it.id == id } ?: return
        if (!a.on || !AlarmPlan.mayRing(Alarms.on(c))) return
        if (a.days.isEmpty()) Db.setList(c, K, UserAlarm.serializer(), UserAlarmCore.afterRing(list(c), id))
        // A late delivery (phone off, battery saver) more than 10 minutes after its time doesn't ring.
        val now = Night.now()
        val due = listOf(now.toLocalDate(), now.toLocalDate().minusDays(1)).map { it.atStartOfDay().plusMinutes(a.min.toLong()) }
            .filter { !it.isAfter(now) && (a.days.isEmpty() || it.dayOfWeek.value in a.days) }.maxOrNull()
        if (due == null || java.time.Duration.between(due, now).toMinutes() > UserAlarmCore.LATE_MIN) {
            Alarms.version.intValue++
            return
        }
        Store.log(c, "ALARM_RANG", "Alarm ${SchedCore.fmt(a.min)}" + if (a.label.isNotBlank()) " · ${a.label}" else "")
        val act = Intent(c, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_ID, a.id)
            .putExtra(AlarmActivity.EXTRA_LABEL, a.label.ifBlank { "Alarm" })
        val pi = PendingIntent.getActivity(c, 12, act, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        Notif.show(c, Notif.ID_ALARM, Notif.CH_ALARM, "⏰ ${a.label.ifBlank { "Alarm" }}", "${SchedCore.fmt(a.min)}. Tap to stop.", tap = pi, fullScreen = pi, ongoing = true, discreet = "Alarm, ${SchedCore.fmt(a.min)}. Tap to stop.",
            inbox = listOf(a.label.ifBlank { "Alarm" } to "Rang at ${SchedCore.fmt(a.min)}"))
        runCatching { c.startActivity(act) }
        Alarms.version.intValue++
        Sync.changed(c)
    }

    // ---------------- the wake alarm as one entry of the list (build 67) ----------------

    /** The morning wake alarm (60 steps after it): kept where it always was, the wake time and the alarm days. */
    fun wake(c: Context) = UserAlarmCore.Wake(Store.wakeMin(c), Store.alarmDays(c))

    fun wakeText(w: UserAlarmCore.Wake) = "${SchedCore.fmt(w.min)} · ${SchedCore.daysText(w.days)}"

    /** Why [w] can't be the wake alarm now, or null when it can. */
    fun wakeNo(c: Context, w: UserAlarmCore.Wake): String? = UserAlarmCore.wakeNo(wake(c), w, Night.lockOn(c))?.text

    /**
     * Saves the wake alarm. Alarm days decide when a night ends, so a night already begun keeps its end; a morning
     * whose alarm has passed keeps its own ([Night.editWake]). Returns why it was refused, or null when saved.
     */
    fun setWake(c: Context, w: UserAlarmCore.Wake): String? {
        wakeNo(c, w)?.let { return it }
        if (w.days != Store.alarmDays(c)) NightSchedule.beforeAlarmDays(c)
        Night.editWake(c) {
            Store.setWakeMin(c, w.min)
            Store.setAlarmDays(c, w.days)
        }
        Store.log(c, "WAKE_ALARM_SET", "Wake alarm " + wakeText(w))
        Scheduler.scheduleAll(c)
        Enforcer.apply(c)
        Alarms.version.intValue++
        Sync.changed(c)
        return null
    }

    /** "60 steps after" moves to the alarm [id]; the old wake time stays in the list, turned off. */
    fun moveWakeTo(c: Context, id: String): Boolean {
        val (w, l) = UserAlarmCore.moveWake(list(c), wake(c), id, Db.newId(10), Night.now()) ?: return false
        if (wakeNo(c, w) != null) return false
        Db.setList(c, K, UserAlarm.serializer(), l)
        setWake(c, w)
        return true
    }

    /** The soonest ring of every alarm, the wake alarm included: its name and time. Null: none set to ring. */
    fun nextRing(c: Context, now: LocalDateTime = Night.now()): Pair<String, LocalDateTime>? {
        val wake = Scheduler.nextWake(c, now)?.let { "Wake alarm" to it }
        val own = UserAlarmCore.nextOfAll(list(c), now)?.let { (a, t) -> a.label.ifBlank { "Alarm" } to t }
        return listOfNotNull(wake, own).minByOrNull { it.second }
    }

    /** What saving the wake alarm says: also that this morning's stays as it was, when it does. */
    fun wakeToast(c: Context) {
        val now = Night.now()
        val today = Night.wakeOf(c, now.toLocalDate())
        val w = wake(c)
        val stays = today.alarmDay != (today.day.dayOfWeek.value in w.days) || (today.alarmDay && today.min != w.min)
        ringsToast(c, Scheduler.nextWake(c, now), if (stays) "Today stays as it was. " else "")
    }

    /** What a save or a switch-on says: when it rings, or why it won't. */
    fun ringsToast(c: Context, at: LocalDateTime?, first: String = "") {
        val now = Night.now()
        val s = when {
            at == null -> return
            !Alarms.on(c) -> "Saved. Alarms are off, so it won't ring."
            else -> "Rings in ${UserAlarmCore.ringsIn(now, at)}."
        }
        Toast.makeText(c, first + s, if (first.isEmpty()) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
    }

    /** What Android allows on this phone, for alarms to ring on time and show their screen. */
    data class Can(val exact: Boolean, val notify: Boolean, val fullScreen: Boolean)

    fun can(c: Context): Can {
        val am = c.getSystemService(AlarmManager::class.java)
        val nm = c.getSystemService(NotificationManager::class.java)
        return Can(
            exact = runCatching { Scheduler.canExact(am) }.getOrDefault(true),
            notify = runCatching { nm.areNotificationsEnabled() }.getOrDefault(true),
            fullScreen = if (Build.VERSION.SDK_INT >= 34) runCatching { nm.canUseFullScreenIntent() }.getOrDefault(true) else true,
        )
    }

    /** What stops alarms ringing, the first to put right first: the text and its button go by the same one. */
    enum class Block { OFF, NOTIFY, EXACT, FULL_SCREEN }

    fun block(on: Boolean, exact: Boolean, notify: Boolean, fullScreen: Boolean): Block? = when {
        !on -> Block.OFF
        !notify -> Block.NOTIFY
        !exact -> Block.EXACT
        !fullScreen -> Block.FULL_SCREEN
        else -> null
    }

    /** What stops alarms ringing on this phone, in words, or null when nothing does. */
    fun blocker(on: Boolean, exact: Boolean, notify: Boolean, fullScreen: Boolean, whose: String = "your"): String? = when (block(on, exact, notify, fullScreen)) {
        Block.OFF -> "Alarms are off on ${if (whose == "your") "this" else whose} phone, so none of these ring until ${if (whose == "your") "you turn" else "they turn"} Alarms on."
        Block.NOTIFY -> "Notifications are off for de-doom on ${if (whose == "your") "this" else whose} phone: alarms can't show."
        Block.EXACT -> "Android's Alarms & reminders permission is off on ${if (whose == "your") "this" else whose} phone: alarms may ring late."
        Block.FULL_SCREEN -> "Full-screen alarms are off on ${if (whose == "your") "this" else whose} phone: the alarm shows as a notification."
        null -> null
    }
}
