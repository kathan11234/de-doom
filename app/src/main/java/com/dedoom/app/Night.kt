package com.dedoom.app

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The rules of the night and the morning.
 *
 * A "night" belongs to the morning it ends on. The night for Tuesday morning
 * starts at Monday's cutoff (11:00 pm Monday, or 12:30 am Tuesday) and ends
 * when the Tuesday wake check is done. If the check never happens, it ends by
 * itself at the "Lock ends at" time, or without one at noon (alarm days) or at
 * the no-alarm unlock time (Sunday) ([NightEnd]). A schedule edit made after a
 * night began counts from the next night ([holdTonight]).
 */
object Night {
    const val PASS_MS = 5 * 60_000L
    const val COOLDOWN_MS = 20 * 60_000L
    const val MAX_PASSES = 5
    const val WAKE_WINDOW_MS = 3 * 60_000L
    const val RING_MAX_MS = 10 * 60_000L
    const val STEPS_NEEDED = 60
    /** The wake check can't be done before 4:00 am, so it can't be "pre-done" at night. */
    const val EARLIEST_CHECK_MIN = 4 * 60

    fun now(): LocalDateTime = Clock.now()
    fun millis(t: LocalDateTime): Long = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    fun fromMillis(ms: Long): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault())

    fun morningOf(t: LocalDateTime): LocalDate =
        if (t.hour < 12) t.toLocalDate() else t.toLocalDate().plusDays(1)

    // ---------- cutoff ramp ----------
    fun rampWeek(c: Context, morning: LocalDate): Int = NightCore.rampWeek(morning, Store.rampStart(c), Store.cutoffRamp(c).size)

    /** The weekly plan's start for night [morning]: Mon–Fri or Sat–Sun ([NightDays]), or the older plan's week. */
    fun cutoffMin(c: Context, morning: LocalDate): Int =
        Store.nightDays(c)?.get(NightDays.of(morning)) ?: Store.cutoffRamp(c)[rampWeek(c, morning)]

    /** The Mon–Fri and Sat–Sun starts as they are now: the saved ones, or this week's of the older plan for both. */
    fun weekStarts(c: Context, morning: LocalDate = morningOf(now())): List<Int> =
        Store.nightDays(c) ?: cutoffMin(c, morning).let { listOf(it, it) }

    /** Every start the weekly plan can still have: an end time has to come after all of them. */
    fun planStarts(c: Context): List<Int> = Store.nightDays(c) ?: Store.cutoffRamp(c)

    /** The older plan's last start while it still moves there week by week, or null. */
    fun movingTo(c: Context, morning: LocalDate = morningOf(now())): Int? {
        if (Store.nightDays(c) != null) return null
        val left = Store.cutoffRamp(c).drop(rampWeek(c, morning))
        return left.last().takeIf { left.distinct().size > 1 }
    }

    /** The bedtime the partner picked when approving an exam for [morning], or null on other nights. */
    fun examMin(c: Context, morning: LocalDate): Int? = Rules.examFor(c, morning)?.cutoffMin?.takeIf { it >= 0 }

    /** An exam night is approved for [morning] and the lock really starts at its time (it doesn't when that came too late). */
    fun examStart(c: Context, morning: LocalDate): Boolean =
        examMin(c, morning)?.let { RulesCore.startAt(morning, it) == nightStart(c, morning) } ?: false

    /**
     * When night [morning] starts: a start a partner set for that night ([NightShare]), or else the usual
     * [plannedStart].
     */
    fun nightStart(c: Context, morning: LocalDate): LocalDateTime =
        NightShare.over(c, morning)?.start?.takeIf { it > 0 }?.let { fromMillis(it) } ?: plannedStart(c, morning)

    /**
     * The usual start of night [morning]: the weekly plan's, earlier with the "Bedtime 1 hour earlier"
     * penalty; on an approved exam night, the time the partner picked (no penalty). Workout and study
     * deadlines keep it even when a partner moved tonight's start.
     */
    fun plannedStart(c: Context, morning: LocalDate): LocalDateTime =
        held(c, morning)?.let { fromMillis(it.start) } ?: planStart(c, morning)

    /** [plannedStart] from the settings as they are now, ignoring a night kept by [holdTonight]. */
    fun planStart(c: Context, morning: LocalDate): LocalDateTime {
        examMin(c, morning)?.let { return RulesCore.startAt(morning, it) }
        val base = RulesCore.startAt(morning, cutoffMin(c, morning))
        // "Bedtime 1 hour earlier" penalty.
        return base.minusMinutes(Penalties.earlierMin(c, morning, millis(base)).toLong())
    }

    /** Alarm days, except the morning after an approved exam night (sleep in, no college check). */
    fun isAlarmDay(c: Context, d: LocalDate) = wakeOf(c, d).alarmDay && Rules.examFor(c, d) == null

    /** Day [d]'s wake alarm: as it was when that day's alarm was over ([WakeDays]), else as it is set now. */
    fun wakeOf(c: Context, d: LocalDate): DayWake =
        WakeDays.find(WakeDays.decode(Store.wakeKept(c)), d) ?: DayWake(d, Store.wakeMin(c), d.dayOfWeek.value in Store.alarmDays(c))

    /** Changes the wake alarm's time or days in [edit]; a morning whose alarm has already passed keeps its own ([WakeDays]). */
    fun editWake(c: Context, t: LocalDateTime = now(), edit: () -> Unit) {
        val old = UserAlarms.wake(c)
        edit()
        val new = UserAlarms.wake(c)
        if (new != old) Store.setWakeKept(c, WakeDays.encode(WakeDays.after(t, WakeDays.decode(Store.wakeKept(c)), old, new)))
    }

    fun examNight(c: Context, t: LocalDateTime = now()) = Rules.examFor(c, morningOf(t)) != null

    /** When night [morning] ends by itself, without a wake check ([NightEnd.autoEnd]), or as it was kept ([holdTonight]). */
    fun autoEnd(c: Context, morning: LocalDate): LocalDateTime =
        held(c, morning)?.let { fromMillis(it.end) } ?: settingsEnd(c, morning)

    /** [autoEnd] from the settings as they are now, ignoring a night kept by [holdTonight]. */
    fun settingsEnd(c: Context, morning: LocalDate): LocalDateTime =
        NightEnd.autoEnd(morning, Store.nightEndMin(c), isAlarmDay(c, morning), Store.noAlarmUnlockMin(c))

    /** Night [morning] as it was kept by [holdTonight], or null when it follows the settings or hasn't begun. */
    fun held(c: Context, morning: LocalDate): NightEnd.Hold? =
        NightEnd.Hold.decode(Store.nightHold(c))?.takeIf { it.morning == morning && NightEnd.holds(it, NightShare.over(c, morning)?.start ?: 0, Clock.ms()) }

    /**
     * Forgets a kept night that hasn't begun: it was kept while the clock was ahead. Left there, it would come back
     * at its old start, over a later exam night or plan.
     */
    fun dropEarlyHold(c: Context) {
        val h = NightEnd.Hold.decode(Store.nightHold(c)) ?: return
        if (held(c, h.morning) == null) Store.clearNightHold(c)
    }

    /**
     * Call before any schedule edit (weekly plan, end time, no-alarm unlock, alarm days): when the current night has
     * begun (locked now, or already ended this morning), it keeps the start and end it has, so the edit can neither
     * shorten nor stretch it, nor lock again a morning that already ended; the edit then counts from the next night.
     * Returns the night kept, or null when the edit counts from tonight.
     */
    fun holdTonight(c: Context, t: LocalDateTime = now()): LocalDate? {
        val m = morningOf(t)
        if (held(c, m) != null) return m
        if (!NightEnd.mustHold(millis(t), millis(nightStart(c, m)))) return null
        Store.setNightHold(c, NightEnd.Hold(m, millis(plannedStart(c, m)), millis(autoEnd(c, m))).encode())
        return m
    }

    fun isNight(c: Context, t: LocalDateTime = now()): Boolean = Clock.ms() < Store.testNightUntil(c) || lockOn(c, t)

    /** Only the 3-minute test lock is on, not a real night: it counts and logs nothing. */
    fun testing(c: Context): Boolean = Clock.ms() < Store.testNightUntil(c) && !lockOn(c)

    /** The Night Lock itself is on at [t] (without the Test tools lock). */
    fun lockOn(c: Context, t: LocalDateTime = now()): Boolean {
        val m = morningOf(t)
        // A partner may have moved tonight's start, turned it on now (even after the wake check) or off.
        return NightShareCore.isNight(
            millis(t), millis(plannedStart(c, m)), millis(autoEnd(c, m)), Store.wakeDoneAt(c, m), NightShare.over(c, m),
        )
    }

    /** The night now or coming up was turned off before it started; the next start is another night's. */
    fun offTonight(c: Context, t: LocalDateTime = now()): Boolean {
        val m = NightShare.tonight(c, t)
        return NightShareCore.offBefore(NightShare.over(c, m), millis(nightStart(c, m)))
    }

    // ---------- morning ----------
    fun alarmTime(c: Context, d: LocalDate): LocalDateTime =
        d.atStartOfDay().plusMinutes(wakeOf(c, d).min.toLong())

    /** 3 minutes after the alarm was stopped (or after it gave up ringing). */
    fun wakeDeadline(c: Context, d: LocalDate): Long =
        NightCore.wakeDeadline(millis(alarmTime(c, d)), Store.alarmStopAt(c, d), Store.alarmRangAt(c, d))

    /** The morning's window for a wake check: from 4 am (or that day's earlier alarm) until noon. */
    fun wakeCheckOpen(c: Context, t: LocalDateTime = now()): Boolean =
        NightCore.wakeCheckOpen(t, t.toLocalDate().let { if (isAlarmDay(c, it)) wakeOf(c, it).min else EARLIEST_CHECK_MIN })

    /** The morning alarm rings now. A morning already counted as missed stays missed, however late it rang. */
    fun noteRang(c: Context, at: Long = Clock.ms()) {
        val d = fromMillis(at).toLocalDate()
        if (Store.alarmRangAt(c, d) == null && !Store.flag(c, "missed_logged_${d.toEpochDay()}")) Store.setAlarmRang(c, d, at)
    }

    /**
     * An alarm of one's own was stopped. While this morning's wake check waits and the wake alarm was never stopped
     * (both share one screen, so the later alarm hid it), this Stop counts for the wake alarm: true opens the check.
     */
    fun ownAlarmStopped(c: Context, at: Long = Clock.ms()): Boolean {
        val d = fromMillis(at).toLocalDate()
        if (Store.alarmStopAt(c, d) != null || !canDoWakeCheck(c) || wakeStatus(c, d) != Wake.WAITING) return false
        Store.setAlarmStop(c, d, at)
        return true
    }

    /** This morning's alarm when a finished wake check keeps it from ringing (still ahead, Alarms on); else null. */
    fun skippedAlarm(c: Context, t: LocalDateTime = now()): LocalDateTime? {
        val d = t.toLocalDate()
        return alarmTime(c, d).takeIf { Alarms.on(c) && isAlarmDay(c, d) && Store.wakeDoneAt(c, d) != null && it.isAfter(t) }
    }

    /** Why "Woke up early" doesn't count now, or null when it does ([NightCore.earlyNo]). */
    fun earlyNo(c: Context, t: LocalDateTime = now()): NightCore.EarlyNo? {
        val d = t.toLocalDate()
        return NightCore.earlyNo(t, isAlarmDay(c, d), Store.wakeDoneAt(c, d) != null, lockOn(c, t))
    }

    /**
     * "Woke up early": on a morning without an alarm (also after an exam night) one tap from 4:00 am records the wake
     * time and ends the Night Lock at once, without the 60 steps. Only the Night Lock: limits, lock windows, study and
     * penalties stay, and a partner's "Turn on now" after it locks again, as after a wake check. False: refused.
     */
    fun wakeEarly(c: Context): Boolean {
        val t = now()
        if (earlyNo(c, t) != null) return false
        val at = millis(t)
        Store.setWakeDone(c, t.toLocalDate(), at, onTime = true, early = true)
        Store.log(c, "WOKE_EARLY", "At ${fmtTime(at)}. Night Lock ended.")
        runCatching { Sleep.settle(c) }
        runCatching { Enforcer.apply(c) }
        runCatching { Scheduler.scheduleAll(c) }
        runCatching { LiveNow.refresh(c) }
        Schedule.version.intValue++
        runCatching { Sync.changed(c) }
        return true
    }

    fun canDoWakeCheck(c: Context, t: LocalDateTime = now()): Boolean =
        wakeCheckOpen(c, t) && Store.wakeDoneAt(c, t.toLocalDate()) == null

    fun completeWakeCheck(c: Context, at: Long = Clock.ms()) {
        val d = fromMillis(at).toLocalDate()
        if (Store.wakeDoneAt(c, d) != null) return
        // Outside the morning (an old alarm or wake check screen opened at night) it counts for nothing.
        if (!wakeCheckOpen(c, fromMillis(at))) return
        val alarmDay = isAlarmDay(c, d)
        val onTime = !alarmDay || at <= wakeDeadline(c, d)
        Store.setWakeDone(c, d, at, onTime)
        val type = when {
            !alarmDay -> "WAKE_DONE"
            onTime -> "WAKE_ON_TIME"
            else -> "WAKE_LATE"
        }
        Store.log(c, type, "Wake check at ${fmtTime(at)}")
        runCatching { WakeNote.cancel(c) }
        runCatching { Enforcer.apply(c) }
    }

    enum class Wake { NOT_TODAY, UPCOMING, WAITING, ON_TIME, LATE, MISSED }

    /** Day [d]'s wake check as it stands. Only reads: [noteWake] records what it implies. */
    fun wakeStatus(c: Context, d: LocalDate = Clock.today()): Wake {
        if (!isAlarmDay(c, d) || d.isBefore(Store.installDay(c))) return Wake.NOT_TODAY
        if (Store.wakeDoneAt(c, d) != null) return if (Store.wakeOnTime(c, d)) Wake.ON_TIME else Wake.LATE
        val nowMs = Clock.ms()
        val alarmMs = millis(alarmTime(c, d))
        // Installed after this morning's alarm: don't judge today.
        if (d == Store.installDay(c) && !Store.flag(c, "seen_before_alarm") && nowMs >= alarmMs) {
            return Wake.NOT_TODAY
        }
        if (nowMs < alarmMs) return Wake.UPCOMING
        if (nowMs <= wakeDeadline(c, d)) return Wake.WAITING
        return Wake.MISSED
    }

    /**
     * Records what day [d]'s wake check status implies (from [Rules.evaluate], before judging): the app was
     * open before the install day's own alarm (so that morning is judged), and a missed check, logged once.
     */
    fun noteWake(c: Context, d: LocalDate) {
        if (!isAlarmDay(c, d) || d.isBefore(Store.installDay(c)) || Store.wakeDoneAt(c, d) != null) return
        // Only the install day's own alarm counts here (a later morning's must not mark the install day).
        if (d == Store.installDay(c) && Clock.ms() < millis(alarmTime(c, d))) Store.setFlag(c, "seen_before_alarm")
        if (wakeStatus(c, d) != Wake.MISSED) return
        val key = "missed_logged_${d.toEpochDay()}"
        if (!Store.flag(c, key)) {
            Store.setFlag(c, key)
            Store.log(c, "WAKE_MISSED", "No wake check by ${fmtTime(wakeDeadline(c, d))}")
        }
    }

    // ---------- quick passes ----------
    /** Never longer than one pass from now: setting the clock back doesn't stretch it. */
    fun passActive(c: Context): Boolean {
        val until = Store.passUntil(c)
        val now = Clock.ms()
        return Deadline.active(c, "pass_until", until) && until - now <= PASS_MS
    }

    data class PassInfo(val allowed: Boolean, val reason: String, val used: Int, val waitMs: Long)

    fun passInfo(c: Context): PassInfo {
        val nowMs = Clock.ms()
        val used = Store.passesUsed(c, morningOf(now()))
        if (passActive(c)) return PassInfo(false, "A Quick Peek is running", used, Store.passUntil(c) - nowMs)
        if (testing(c)) return PassInfo(true, "", used, 0)
        if (examNight(c)) return PassInfo(false, "Exam night: study only, no Quick Peek", used, 0)
        if (used >= MAX_PASSES) return PassInfo(false, "All $MAX_PASSES Quick Peeks used tonight", used, 0)
        val next = Store.lastPassStart(c) + PASS_MS + COOLDOWN_MS
        if (nowMs < next) return PassInfo(false, "Next Quick Peek in", used, next - nowMs)
        return PassInfo(true, "", used, 0)
    }

    fun startPass(c: Context): Boolean {
        val info = passInfo(c)
        if (!info.allowed) return false
        val nowMs = Clock.ms()
        if (testing(c)) {
            val until = minOf(nowMs + PASS_MS, Store.testNightUntil(c))
            Store.setPassUntil(c, until)
            Deadline.note(c, "pass_until", until)
            LiveNow.refresh(c)
            return true
        }
        Store.recordPass(c, morningOf(now()), nowMs, PASS_MS)
        Deadline.note(c, "pass_until", nowMs + PASS_MS)
        Store.log(c, "QUICK_PASS", "Pass ${info.used + 1}/$MAX_PASSES at ${fmtTime(nowMs)}")
        LiveNow.refresh(c)
        return true
    }

    // ---------- formatting ----------
    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val dayTimeFmt = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", Locale.ENGLISH)

    fun fmtMin(min: Int): String =
        Clock.today().atStartOfDay().plusMinutes(min.toLong()).format(timeFmt).lowercase()
    fun fmtTime(ms: Long): String = fromMillis(ms).format(timeFmt).lowercase()
    fun fmtDayTime(t: LocalDateTime): String = t.format(dayTimeFmt).replace("AM", "am").replace("PM", "pm")
    fun fmtWait(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }
}
