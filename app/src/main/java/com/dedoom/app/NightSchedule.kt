package com.dedoom.app

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Night Lock's schedule edits on this phone (build 62): the weekly start plan, "Lock ends at" and the no-alarm
 * unlock in Settings › Routines. Each one first keeps a night that has already begun as it is ([Night.holdTonight]),
 * so it never shortens or stretches a lock that is on (or locks again a morning that already ended), then says in
 * one sentence when it counts. Rules in [NightEnd].
 */
object NightSchedule {
    /** [ok]: saved; [text]: what happened, or why not, for a toast. */
    data class Result(val ok: Boolean, val text: String)

    private fun after(c: Context) {
        runCatching { Scheduler.scheduleAll(c) }
        runCatching { Enforcer.apply(c) }
        Sync.changed(c)
    }

    /** The night the current moment belongs to, whether it has begun, and so the first night an edit counts for. */
    private class First(val now: LocalDateTime, val current: LocalDate, val begun: Boolean) {
        val first: LocalDate get() = if (begun) current.plusDays(1) else current
    }

    private fun first(c: Context): First {
        val now = Night.now()
        val m = Night.morningOf(now)
        val begun = Night.held(c, m) != null || NightEnd.mustHold(Night.millis(now), Night.millis(Night.nightStart(c, m)))
        return First(now, m, begun)
    }

    /** "this morning", "tomorrow morning", or "on Sat 20 Dec". */
    private fun morningWord(m: LocalDate): String {
        val today = Clock.today()
        return when (m) {
            today -> "this morning"
            today.plusDays(1) -> "tomorrow morning"
            else -> "on ${CtlCore.dayShort(m)}"
        }
    }

    private fun lockedNow(c: Context, m: LocalDate, now: LocalDateTime): Boolean = NightShareCore.isNight(
        Night.millis(now), Night.millis(Night.plannedStart(c, m)), Night.millis(Night.autoEnd(c, m)), Store.wakeDoneAt(c, m), NightShare.over(c, m),
    )

    /** The one-night start of the first night [min] would apply to, if any (it has to come before the end too). */
    private fun firstOwn(c: Context) = NightShare.over(c, first(c).first)?.takeIf { it.start > 0 }

    /** Why [min] can't be the end time ([NightEnd.check]), or null when it can (or [min] removes it). */
    fun endNo(c: Context, min: Int): NightEnd.No? {
        if (min < 0) return null
        val ownMin = firstOwn(c)?.let { CutoffWindow.minOf(Night.fromMillis(it.start)) } ?: -1
        return NightEnd.check(min, Store.cutoffRamp(c), ownMin)
    }

    /** Why [min] can't be the end time, said plainly, or null when it can. */
    fun endProblem(c: Context, min: Int): String? = said(endNo(c, min), firstOwn(c))

    private fun said(no: NightEnd.No?, own: NightOver?): String? {
        return when (no) {
            null -> null
            NightEnd.No.Range -> NightEnd.TEXT
            is NightEnd.No.Start ->
                if (no.week > 0) "Week ${no.week} of your plan starts at ${Night.fmtMin(no.startMin)}. The lock has to end after it starts."
                else "Tonight's lock starts at ${Night.fmtMin(no.startMin)} (set by ${if (NightShareCore.bySelf(own)) "you" else Roles.PARTNER_MID} for tonight). The lock has to end after it starts."
        }
    }

    /**
     * Saves "Lock ends at" ([min] minutes after midnight), or with -1 removes it (back to noon / the no-alarm unlock).
     * [partnerReason]: set by the partner (Partner controls, build 63) with this reason; their change is logged by
     * [Controls], so not again here.
     */
    fun setEnd(c: Context, min: Int, partnerReason: String? = null): Result {
        endProblem(c, min)?.let { return Result(false, it) }
        val f = first(c)
        val kept = Night.holdTonight(c, f.now)
        Store.setNightEndMin(c, min)
        Controls.ownChange(c, CtlCore.Own.NIGHT_END)
        Store.setNightEndByPartner(c, if (min >= 0) partnerReason else null)
        val first = f.first
        val firstEnd = Night.fmtTime(Night.millis(Night.autoEnd(c, first)))
        if (partnerReason == null) Store.log(
            c, "NIGHT_PLAN",
            if (min >= 0) "You set Night Lock to end by ${Night.fmtMin(min)} every morning, from ${morningWord(first)}"
            else "You removed Night Lock's end time; from ${morningWord(first)} it ends by $firstEnd",
        )
        after(c)
        val from = if (min >= 0) "From ${morningWord(first)}, Night Lock unlocks by ${Night.fmtMin(min)}, or earlier with the wake check."
        else "From ${morningWord(first)}, Night Lock ends as before: by $firstEnd, or earlier with the wake check."
        val on = kept != null && lockedNow(c, kept, f.now)
        return Result(
            true,
            if (on) "Saved. Night Lock is on now, so it still ends by ${Night.fmtTime(Night.millis(Night.autoEnd(c, kept!!)))}. $from" else "Saved. $from",
        )
    }

    /** Why the weekly plan [next] can't be saved over [old], or null. */
    fun planProblem(c: Context, old: List<Int>, next: List<Int>): String? {
        if (!CutoffWindow.planOk(old, next)) return CutoffWindow.TEXT
        val end = Store.nightEndMin(c)
        return NightEnd.planClash(end, old, next)?.let { i ->
            "Week ${i + 1} would start at ${Night.fmtMin(next[i])}, at or after the time the lock ends (${Night.fmtMin(end)}). Pick an earlier start, or a later end."
        }
    }

    private const val K_DUE = "due_hold"

    /**
     * Makes a [change] to when nights start. When it moves tonight's start to a time already past, the lock follows
     * it, but today's workout and study stay due when they were: nobody is late for a time they never had.
     */
    fun keepDue(c: Context, change: () -> Unit) {
        val m = Night.morningOf(Night.now())
        val day = m.minusDays(1)
        val old = Rules.deadline(c, day)
        change()
        if (NightCore.keepsDue(Night.now(), old, Rules.deadline(c, day))) Db.setStr(c, K_DUE, "$m,${Night.millis(old)}")
    }

    /** The due time kept for the day before night [morning] ends, if any. */
    fun keptDue(c: Context, morning: LocalDate): LocalDateTime? {
        val s = Db.str(c, K_DUE)
        return if (s.substringBefore(',') == morning.toString()) s.substringAfter(',').toLongOrNull()?.let { Night.fromMillis(it) } else null
    }

    /** Saves the weekly start plan. */
    fun setPlan(c: Context, next: List<Int>): Result {
        planProblem(c, Store.cutoffRamp(c), next)?.let { return Result(false, it) }
        return planChange(c, "You changed the Night Lock weekly plan") { Store.setCutoffRamp(c, next) }
    }

    /** Starts the weekly plan again from week 1 today. */
    fun restartPlan(c: Context): Result {
        // The workout plan counted its weeks from the same day: it keeps the old one.
        Store.keepWorkoutStart(c)
        return planChange(c, "You restarted the Night Lock weekly plan from week 1") { Store.setRampStart(c, Clock.today()) }
    }

    private fun planChange(c: Context, log: String, change: () -> Unit): Result {
        val f = first(c)
        val kept = Night.holdTonight(c, f.now)
        val on = kept != null && lockedNow(c, kept, f.now)
        keepDue(c, change)
        Controls.ownChange(c, CtlCore.Own.NIGHT_PLAN)
        Store.log(c, "NIGHT_PLAN", log)
        after(c)
        val first = f.first
        val start = Night.nightStart(c, first)
        val oneNight = NightShareCore.changes(NightShare.over(c, first))
        val stays = if (oneNight) " The change made for that night only stays." else ""
        return Result(
            true,
            when {
                on -> "Saved. Night Lock is on now, so this night keeps its times. The plan counts from the next night: ${Night.fmtDayTime(start)}.$stays"
                !start.isAfter(f.now) && lockedNow(c, first, f.now) -> "Saved. The new start has passed, so Night Lock is on from now." +
                    (keptDue(c, first)?.let { " Today's workout and study stay due at ${Night.fmtTime(Night.millis(it))}." } ?: "")
                else -> "Saved. Tonight's Night Lock starts at ${Night.fmtTime(Night.millis(start))}.$stays"
            },
        )
    }

    /**
     * The lock's end on days without a wake alarm, used only while no end time is saved. It has the same limits as
     * "Lock ends at" ([NightEnd.check]): a time before the lock starts would remove the lock on those nights.
     */
    fun setNoAlarmUnlock(c: Context, min: Int): Result {
        val f = first(c)
        // Tonight's own start only matters when the coming morning is one of those days.
        val own = firstOwn(c)?.takeIf { !Night.isAlarmDay(c, f.first) }
        said(NightEnd.check(min, Store.cutoffRamp(c), own?.let { CutoffWindow.minOf(Night.fromMillis(it.start)) } ?: -1), own)
            ?.let { return Result(false, it) }
        val kept = Night.holdTonight(c, f.now)
        val on = kept != null && lockedNow(c, kept, f.now)
        Store.setNoAlarmUnlockMin(c, min)
        Store.log(c, "NIGHT_PLAN", "You set Night Lock to end at ${Night.fmtMin(min)} on days without a wake alarm")
        after(c)
        return Result(
            true,
            if (on) "Saved. Night Lock is on now, so this night keeps its end. This counts from the next night."
            else "Saved. On days without a wake alarm, Night Lock ends at ${Night.fmtMin(min)}.",
        )
    }

    /** Alarm days decide when a night ends while no end time is saved: keep a night that has begun as it is. */
    fun beforeAlarmDays(c: Context) {
        Night.holdTonight(c)
    }
}
