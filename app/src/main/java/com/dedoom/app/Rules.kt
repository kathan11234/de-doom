package com.dedoom.app

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters

/**
 * The six rules, judged on this phone:
 *  1 wake check · 2 at college on time · 3 workout by bedtime · 4 study by bedtime ·
 *  5 no locked apps after the cutoff · 6 the app stays on.
 * A broken rule becomes a [Break]; the partner then picks penalties from my list.
 */
object Rules {
    const val PRACTICE_DAYS = 7L
    const val SICK_FREE_PER_MONTH = 3

    /** Activity before 5 am counts for the day before (a 1 am workout is "yesterday"). */
    fun activityDay(t: LocalDateTime = Night.now()): LocalDate = t.minusHours(5).toLocalDate()

    /** Workout and study for day [d] are due by that night's cutoff (or the one kept by [NightSchedule.keepDue]). */
    fun deadline(c: Context, d: LocalDate): LocalDateTime {
        // The usual cutoff: a partner turning the Night Lock on early never makes a routine late.
        val normal = Night.plannedStart(c, d.plusDays(1))
        // Exam night: the partner chose a later bedtime, so studying until then still counts.
        val due = RulesCore.deadline(d, normal, examFor(c, d.plusDays(1))?.cutoffMin)
        return NightSchedule.keptDue(c, d.plusDays(1))?.let { maxOf(it, due) } ?: due
    }

    /** A workout is due on [d]: with days in the Workout schedule, the others are rest days ([RulesCore.workoutDue]). */
    fun isWorkoutDay(c: Context, d: LocalDate): Boolean = RulesCore.workoutDue(Schedule.workoutDays(c), d)

    /** Alarm days, unless study is paused on that day (partner controls, build 61). */
    fun isStudyDay(c: Context, d: LocalDate) = Night.wakeOf(c, d).alarmDay && !pausedOn(c, RoutineId.STUDY, d)

    /** Paused at any time during activity day [d] (5 am to 5 am). */
    fun pausedOn(c: Context, r: RoutineId, d: LocalDate): Boolean {
        val spans = runCatching { DayPlan.pauses(c) }.getOrDefault(emptyList())
        if (spans.isEmpty()) return false
        val from = Night.millis(d.atTime(5, 0))
        val to = Night.millis(d.plusDays(1).atTime(5, 0))
        return RulesCore.pausedIn(spans, r.key, from, to)
    }

    /** Routines not judged on [d]: excused in Adjust today, or skipped for that day (partner controls). */
    fun excusedOn(c: Context, d: LocalDate): Set<RoutineId> = Excuses.routines(c, d) + DayPlan.skipped(c, d)

    // ---------------- stored lists ----------------

    fun breaks(c: Context) = Db.getList(c, Db.K_BREAKS, Break.serializer())
    fun requests(c: Context) = Db.getList(c, Db.K_REQUESTS, Request.serializer())

    private fun updateBreaks(c: Context, f: (List<Break>) -> List<Break>) =
        Db.update(c, Db.K_BREAKS, Break.serializer(), f)

    private fun updateRequests(c: Context, f: (List<Request>) -> List<Request>) =
        Db.update(c, Db.K_REQUESTS, Request.serializer(), f)

    private fun setBreak(c: Context, id: String, f: (Break) -> Break) =
        updateBreaks(c) { l -> l.map { if (it.id == id) f(it) else it } }

    private const val K_PRACTICE = "practice_at"

    /**
     * When the practice week began: with the partner's first update (0.6.1), or for a link from before, with its code.
     * 0: not yet. "paired_at" and "link_at" are the same moment only on a phone's first link, so until a partner
     * answers that one it still waits; a phone linked before keeps its date.
     */
    private fun practiceFrom(c: Context): Long {
        Db.long(c, K_PRACTICE).takeIf { it > 0 }?.let { return it }
        val paired = Db.long(c, "paired_at")
        val waits = Link.code(c).isNotEmpty() && paired == Db.long(c, "link_at") && Db.str(c, Db.K_PARTNER).isEmpty()
        return if (waits) 0L else paired
    }

    /** The partner's first update on a link arrived ([Sync]; before it is saved): the first ever starts the practice week. */
    fun partnerJoined(c: Context) {
        if (practiceFrom(c) == 0L) Db.setLong(c, K_PRACTICE, Clock.ms())
    }

    /** The end of the practice week; [Long.MAX_VALUE] while it waits for the partner to join. */
    fun practiceUntil(c: Context): Long {
        val from = practiceFrom(c)
        return if (from == 0L) Long.MAX_VALUE else from + PRACTICE_DAYS * Penalties.DAY_MS
    }

    /** Whether [at] (default now) falls in the practice week, or there's no partner to answer. */
    fun inPractice(c: Context, at: Long = Clock.ms()) = !Link.paired(c) || at < practiceUntil(c)

    // ---------------- sick days ----------------

    fun sickFor(c: Context, d: LocalDate): Request? =
        requests(c).lastOrNull { it.kind == RKind.SICK && it.day == d.toString() }

    /**
     * True when [r] stops a second request for the same day: it was taken or approved, or it still waits for
     * this link's partner. One still waiting for an earlier partner can't be answered any more, so it doesn't.
     */
    fun blocksNew(c: Context, r: Request, sc: Scope = Link.scope(c)) =
        r.status == RStatus.AUTO || r.status == RStatus.APPROVED || (r.status == RStatus.PENDING && sc.has(r.at))

    private fun sickExcused(r: Request?) = r != null && (r.status == RStatus.AUTO || r.status == RStatus.APPROVED)

    /** [d] is a sick day, taken or approved: nothing about it is judged. */
    fun sickOn(c: Context, d: LocalDate): Boolean = sickExcused(sickFor(c, d))

    fun sickUsedThisMonth(c: Context, d: LocalDate = activityDay()): Int = RulesCore.sickUsedInMonth(requests(c), d)

    /** [d]: the day that doesn't count (one of [RulesCore.excuseDays]). */
    fun requestSick(c: Context, reason: String, d: LocalDate = RulesCore.excuseDays(Night.now()).first()): Request {
        sickFor(c, d)?.let { if (blocksNew(c, it)) return it }
        val free = sickUsedThisMonth(c, d) < SICK_FREE_PER_MONTH
        val r = Request(
            Db.newId(), RKind.SICK, Clock.ms(), reason.trim(), day = d.toString(),
            status = if (free) RStatus.AUTO else RStatus.PENDING,
        )
        updateRequests(c) { it + r }
        // That day's breaks nobody serves a penalty for yet: excused straight away, or held until the partner answers.
        val started = Penalties.all(c).filter { it.accepted }.map { it.breakId }.toSet()
        updateBreaks(c) { l -> l.map { if (it.day == r.day) RulesCore.sickBreak(it, free, r.id, it.id in started) else it } }
        // Held: the waiting penalties stay, paused (Penalties.waiting), so a "no" can put everything back.
        if (free) dropWaiting(c, r.day)
        Store.log(c, "SICK", if (free) "Sick day (${sickUsedThisMonth(c, d)}/$SICK_FREE_PER_MONTH this month)" else "Sick day asked: needs partner's OK")
        Sync.changed(c)
        return r
    }

    /** Removes [day]'s penalties that were picked but haven't started. */
    private fun dropWaiting(c: Context, day: String) {
        val ids = breaks(c).filter { it.day == day }.map { it.id }.toSet()
        Penalties.all(c).filter { !it.accepted && it.breakId in ids }.forEach { removePenalty(c, it.id) }
    }

    // ---------------- emergency unlock and bonus hours ----------------

    /** Bonus hours and emergency unlocks: study and night locks are lifted until this time. */
    fun unlockUntil(c: Context) = maxOf(Db.long(c, "unlock_until"), sosUntil(c))
    fun unlockActive(c: Context) = Deadline.active(c, "unlock_until", Db.long(c, "unlock_until")) || sosActive(c)

    /** Emergency unlock only: lifts every app lock, penalties and daily limits included, and lets every call through. */
    fun sosUntil(c: Context) = Db.long(c, "sos_until")
    fun sosActive(c: Context) = Deadline.active(c, "sos_until", sosUntil(c))
    /** The running emergency unlock came from the partner: nothing to review. One of my own on top makes it mine. */
    fun sosGiven(c: Context) = sosActive(c) && Db.long(c, "sos_given") == sosUntil(c)

    /** New minutes come after an unlock that is still running, so none are lost. */
    private fun extendSos(c: Context, minutes: Int) {
        Deadline.set(c, "sos_until", RulesCore.unlockEnd(Clock.ms(), minutes, if (sosActive(c)) sosUntil(c) else 0L))
        Enforcer.apply(c)
        LiveNow.refresh(c)
    }

    /** [from]: when the minutes were given (never later than now). Returns the new end. */
    private fun extendUnlock(c: Context, minutes: Int, from: Long = Clock.ms()): Long {
        val own = Db.long(c, "unlock_until")
        val running = maxOf(if (sosActive(c)) sosUntil(c) else 0L, if (Deadline.active(c, "unlock_until", own)) own else 0L)
        val end = RulesCore.unlockEnd(minOf(from, Clock.ms()), minutes, running)
        Deadline.set(c, "unlock_until", end)
        Enforcer.apply(c)
        LiveNow.refresh(c)
        return end
    }

    fun unlocksThisWeek(c: Context): Int {
        val monday = Clock.today().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val since = Night.millis(monday.atStartOfDay())
        return requests(c).count { it.kind == RKind.UNLOCK && it.instant && it.at >= since }
    }

    /**
     * An emergency unlock always opens straight away (from the app or from any lock screen) and
     * the partner judges it later: denied = at most one penalty from the agreed list (none if it is
     * empty). No approval is needed first.
     */
    fun requestUnlock(c: Context, reason: String, minutes: Int): Request {
        val r = Request(
            Db.newId(), RKind.UNLOCK, Clock.ms(), reason.trim(),
            day = activityDay().toString(), minutes = minutes, instant = true,
        )
        updateRequests(c) { it + r }
        extendSos(c, minutes)
        Store.log(c, "UNLOCK", "Emergency unlock, $minutes min (judged later)")
        Sync.changed(c)
        return r
    }

    /**
     * Asks the partner for [minutes] more: for one app whose daily limit is used up ([target] = its
     * package), or for the night and study locks ([target] = Request.MORE_NIGHT). Nothing opens now:
     * the request stays pending and the lock stays on until the partner approves. One open request
     * per target and day; asking again returns the open one.
     */
    fun requestMoreTime(c: Context, target: String, label: String, minutes: Int, reason: String = ""): Request {
        Limits.pendingMore(c, target)?.let { return it }
        val r = Request(
            Db.newId(), RKind.UNLOCK, Clock.ms(), reason.trim(),
            day = activityDay().toString(), minutes = minutes.coerceIn(5, 120), instant = false,
            more = target, label = label,
        )
        updateRequests(c) { it + r }
        Store.log(c, "MORE_ASKED", "Asked for ${r.minutes} more min: $label (stays locked until approved)")
        Sync.changed(c)
        return r
    }

    /** Extra time from the partner, if running. */
    fun extraUntil(c: Context) = Db.long(c, "extra_until")
    fun extraActive(c: Context) = Deadline.active(c, "extra_until", extraUntil(c))

    fun bonusHours(c: Context) = Db.int(c, "bonus_hours")
    fun skipPasses(c: Context) = Db.int(c, "skip_passes")

    fun useBonusHour(c: Context): Boolean {
        if (bonusHours(c) <= 0) return false
        Db.setInt(c, "bonus_hours", bonusHours(c) - 1)
        extendUnlock(c, 60)
        Store.log(c, "BONUS", "Used a bonus hour")
        Sync.changed(c)
        return true
    }

    fun useSkip(c: Context, breakId: String): Boolean {
        if (skipPasses(c) <= 0) return false
        val b = breaks(c).firstOrNull { it.id == breakId } ?: return false
        if (b.status != BStatus.OPEN) return false
        Db.setInt(c, "skip_passes", skipPasses(c) - 1)
        setBreak(c, breakId) { it.copy(status = BStatus.SKIPPED) }
        Store.log(c, "SKIP", "Skip pass used: ${b.rule.title}")
        Sync.changed(c)
        return true
    }

    // ---------------- exam nights ----------------

    /** Asked in advance. [morning] is the morning after the exam night. */
    fun requestExam(c: Context, reason: String, morning: LocalDate): Request {
        // One request per night: asking again returns the open (or approved) one, never a second.
        requests(c).lastOrNull { it.kind == RKind.EXAM && it.day == morning.toString() && blocksNew(c, it) }?.let { return it }
        val r =Request(Db.newId(), RKind.EXAM, Clock.ms(), reason.trim(), day = morning.toString())
        updateRequests(c) { it + r }
        Store.log(c, "EXAM", "Exam night asked for the night before ${morning.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }}")
        Sync.changed(c)
        return r
    }

    /**
     * An exam night set by the partner through partner controls (build 61): approved at once (the owner allowed
     * it, or approved the change), with the partner's cutoff. One per night: a newer one replaces the cutoff.
     */
    fun examFromPartner(c: Context, morning: LocalDate, cutoffMin: Int, reason: String) {
        val now = Clock.ms()
        val old = examFor(c, morning)
        val applied = NightShare.approveExam(c, morning) {
            if (old != null) updateRequests(c) { l -> l.map { if (it.id == old.id) it.copy(cutoffMin = cutoffMin, decidedAt = now) else it } }
            else updateRequests(c) { it + Request(Db.newId(), RKind.EXAM, now, reason.ifBlank { "Set by your partner" }, day = morning.toString(), status = RStatus.APPROVED, decidedAt = now, cutoffMin = cutoffMin) }
        }
        noteLate(c, examFor(c, morning)!!.id, !applied)
        Store.log(c, "EXAM", "Exam night set by ${Roles.PARTNER_MID}: ${if (applied) "study until " + Night.fmtMin(cutoffMin) else RulesCore.EXAM_LATE}")
        Sync.changed(c)
    }

    private fun noteLate(c: Context, id: String, late: Boolean) = updateRequests(c) { l -> l.map { if (it.id == id) it.copy(begun = late) else it } }

    /**
     * An emergency unlock the partner gave (partner controls, build 61): every lock opens for [minutes], as the
     * local emergency unlock does, and the locks come back by themselves after. The partner gave it, so it isn't
     * reviewed and carries no penalty; the local "Unlock now" and its review are unchanged. Returns its end.
     */
    fun partnerUnlock(c: Context, minutes: Int, reason: String): Long {
        extendSos(c, minutes.coerceIn(5, 240))
        Db.setLong(c, "sos_given", sosUntil(c))
        Store.log(c, "UNLOCK_GIVEN", "${Roles.PARTNER} unlocked your phone for $minutes min, until ${Night.fmtTime(sosUntil(c))}" + if (reason.isNotBlank()) ". Reason: $reason" else "")
        Sync.changed(c)
        return sosUntil(c)
    }

    /** The approved exam night that ends on [morning], if any. */
    fun examFor(c: Context, morning: LocalDate): Request? =
        requests(c).lastOrNull { it.kind == RKind.EXAM && it.day == morning.toString() && it.status == RStatus.APPROVED }

    // ---------------- appeals ----------------

    fun canAppeal(c: Context, b: Break): Boolean = RulesCore.canAppeal(b, Penalties.all(c).any { it.breakId == b.id && it.accepted })

    /** What My rules lists: this link's breaks of the last two weeks, newest first. */
    fun recent(c: Context): List<Break> {
        val since = Clock.ms() - 14 * Penalties.DAY_MS
        val sc = Link.scope(c)
        return breaks(c).filter { it.at > since && sc.has(it.at) }.sortedByDescending { it.at }
    }

    fun appeal(c: Context, breakId: String, reason: String) {
        val b = breaks(c).firstOrNull { it.id == breakId } ?: return
        if (!canAppeal(c, b)) return
        Penalties.all(c).filter { it.breakId == breakId && !it.accepted }.forEach { removePenalty(c, it.id) }
        setBreak(c, breakId) {
            it.copy(status = BStatus.APPEALED, appeal = reason.trim(), appealAt = Clock.ms())
        }
        Store.log(c, "APPEAL", "${b.rule.title}: ${reason.trim()}")
        Sync.changed(c)
    }

    private fun removePenalty(c: Context, id: String) =
        Db.update(c, Db.K_PENALTIES, ActivePenalty.serializer()) { l -> l.filter { it.id != id } }

    // ---------------- judging the days ----------------

    private fun addBreak(c: Context, id: String, rule: Rule, d: LocalDate, detail: String, needed: Int = 2, denied: Boolean = needed >= 3, at: Long = Clock.ms()) {
        if (breaks(c).any { it.id == id }) return
        val sick = sickFor(c, d)
        if (sickExcused(sick) && rule != Rule.APP_OFF) return
        val status = when {
            // Judged by when it happened: an unlock from the practice week stays practice when answered later.
            inPractice(c, at) -> BStatus.PRACTICE
            sick?.status == RStatus.PENDING -> BStatus.ON_HOLD
            denied -> BStatus.DENIED
            else -> BStatus.OPEN
        }
        val b = Break(
            id, d.toString(), rule, Clock.ms(), detail, status, needed,
            holdFor = if (status == BStatus.ON_HOLD) sick!!.id else "",
        )
        updateBreaks(c) { it + b }
        Store.log(c, "BREAK", "${rule.title}: $detail" + if (status == BStatus.PRACTICE) " (practice)" else "")
        if (status != BStatus.PRACTICE) {
            Notif.show(
                c, Notif.ID_ME, Notif.CH_PARTNER, "❌ ${RulesCore.headline(b)}",
                "$detail." + if (canAppeal(c, b)) " You can appeal with a reason." else "", tap = Notif.openApp(c, LiveNow.Go.RULES),
                discreet = "Something on today's plan needs a look.",
            )
        }
        Sync.changed(c)
    }

    /** Looks at the last week and records any rule that was broken. Safe to call often. */
    fun evaluate(c: Context) {
        val now = Night.now()
        val install = Store.installDay(c)
        val today = now.toLocalDate()
        // Steps still held in memory count before the day is judged.
        runCatching { AutoSteps.save(c) }
        var d = maxOf(install, today.minusDays(7))
        while (!d.isAfter(today)) {
            judge(c, d, now, install)
            d = d.plusDays(1)
        }
        runCatching { Schedule.noteWorkoutDays(c) }
        Penalties.autoAccept(c)
        Study.finishIfDue(c)
        runCatching { Workout.promote(c) }
        runCatching { Study.promote(c) }
        // A day still waiting for its last steps isn't a clean one yet.
        if (!AutoSteps.judging) rewards(c)
    }

    private fun facts(c: Context, d: LocalDate, now: LocalDateTime, install: LocalDate): DayFacts {
        val wake = Night.wakeStatus(c, d) // alarm days; an approved exam night turns the alarm off
        return DayFacts(
            wakeLate = wake == Night.Wake.LATE,
            wakeMissed = wake == Night.Wake.MISSED,
            // A check-in after the 10-minute window is late. No check-in at all means arrival is
            // unverified: not a broken rule and no penalty by itself (the partner can still report one).
            collegeLate = College.judgedOn(c, d) && College.status(c, d) == College.Status.LATE,
            // Workout and study: the install day itself isn't judged.
            bedtimePassed = d.isAfter(install) && !now.isBefore(deadline(c, d)),
            workoutDay = isWorkoutDay(c, d),
            workoutDone = Workout.done(c, d),
            studyDay = isStudyDay(c, d),
            studyDone = Study.done(c, d),
        )
    }

    /** The routines that would count as broken on [d] at once without an excuse: their time has passed. */
    fun wouldBreak(c: Context, d: LocalDate): Set<RoutineId> {
        if (sickExcused(sickFor(c, d))) return emptySet()
        val broken = JudgeCore.broken(facts(c, d, Night.now(), Store.installDay(c)), sickDay = false, excused = emptySet())
        return RoutineId.entries.filter { JudgeCore.ruleOf(it) in broken }.toSet()
    }

    private fun judge(c: Context, d: LocalDate, now: LocalDateTime, install: LocalDate) {
        Night.noteWake(c, d)
        if (sickExcused(sickFor(c, d))) return
        // Its last steps may still be in the sensor: then the workout is judged moments later.
        val counting = d.isAfter(install) && !now.isBefore(deadline(c, d)) &&
            Rule.WORKOUT !in JudgeCore.decodeSettled(Db.str(c, "judged_$d")) && AutoSteps.waiting(c, d, Night.millis(deadline(c, d)))
        val facts = facts(c, d, now, install)
        // A rule already judged after its window closed stays as judged then (see JudgeCore.closed).
        val settled = JudgeCore.decodeSettled(Db.str(c, "judged_$d"))
        // Routines excused in Adjust today for [d] are not judged (no break, so no penalty).
        // A study session for [d] still running at bedtime is judged once it ends and its minutes count.
        val studying = Study.startedAt(c) > 0 && Db.str(c, "study_day") == d.toString()
        val broken = JudgeCore.broken(facts, sickDay = false, excused = excusedOn(c, d))
            .filter { it !in settled && !(studying && it == Rule.STUDY) && !(counting && it == Rule.WORKOUT) }
        for (rule in broken) when (rule) {
            Rule.WAKE -> {
                val text = if (facts.wakeLate) "${RulesCore.WAKE_LATE} (${Night.fmtTime(Store.wakeDoneAt(c, d) ?: 0)})" else RulesCore.NO_WAKE
                addBreak(c, "WAKE_$d", Rule.WAKE, d, text)
                // Missed at first, then done late after all: the same break, said right.
                if (facts.wakeLate && breaks(c).any { it.id == "WAKE_$d" && it.detail == RulesCore.NO_WAKE }) {
                    setBreak(c, "WAKE_$d") { it.copy(detail = text) }
                    Sync.changed(c)
                }
            }
            Rule.COLLEGE -> addBreak(c, "COLLEGE_$d", Rule.COLLEGE, d, "Checked in late (${College.checkInText(c, d)})")
            Rule.WORKOUT -> addBreak(c, "WORKOUT_$d", Rule.WORKOUT, d, "Workout not done (${Workout.summary(c, d)})")
            Rule.STUDY -> addBreak(c, "STUDY_$d", Rule.STUDY, d, "Study ${Study.minutes(c, d)} of ${Study.goalFor(c, d)} min")
            else -> {}
        }
        val closed = JudgeCore.closed(d, now, deadline(c, d)).let { if (studying) it - Rule.STUDY else it }.let { if (counting) it - Rule.WORKOUT else it }
        if (!settled.containsAll(closed)) Db.setStr(c, "judged_$d", JudgeCore.encodeSettled(settled + closed))
    }

    /** Whether [rule] already has a break recorded on [d] (an excuse added later doesn't remove it). */
    fun counted(c: Context, rule: Rule, d: LocalDate): Boolean = breaks(c).any { it.id == "${rule}_$d" }

    /**
     * Called when the app sees the guard was switched off, which can be much later: the rule and the day go by when
     * the guard last ran ([GuardGap.lastRan]).
     */
    fun guardWasOff(c: Context) {
        val now = Clock.ms()
        val at = GuardGap.lastRan(c).takeIf { it in 1..now } ?: now
        val t = Night.fromMillis(at)
        val m = Night.morningOf(t)
        val night = NightShareCore.isNight(
            at, Night.millis(Night.plannedStart(c, m)), Night.millis(Night.autoEnd(c, m)),
            Store.wakeDoneAt(c, m)?.takeIf { it <= at }, NightShare.over(c, m),
        )
        val d = activityDay(t)
        val rule = if (night) Rule.CUTOFF else Rule.APP_OFF
        addBreak(c, "${rule}_${d}_off", rule, d, "Lock guard was switched off at ${Night.fmtTime(at)}", at = at)
    }

    /**
     * The clock was set back to the right time after it had been set ahead at [ahead] ([ClockWatch]): the breaks and
     * "already judged" marks made in between are about days that haven't happened.
     */
    fun clockCorrected(c: Context, ahead: Long) {
        val now = Clock.ms()
        val gone = breaks(c).filter { it.at >= ahead && it.at > now }.map { it.id }.toSet()
        if (gone.isNotEmpty()) {
            updateBreaks(c) { l -> l.filter { it.id !in gone } }
            Penalties.all(c).filter { it.breakId in gone && !it.accepted }.forEach { removePenalty(c, it.id) }
            Store.log(c, "CLOCK_CHANGED", "Clock corrected: ${gone.size} broken rule${if (gone.size == 1) "" else "s"} from days that haven't happened removed")
        }
        // Judged a week back from the wrong date at most; a decade ahead is as far as this looks.
        var d = activityDay()
        repeat(3700) {
            if (Db.str(c, "judged_$d").isNotEmpty()) Db.setStr(c, "judged_$d", "")
            d = d.plusDays(1)
        }
        Sync.changed(c)
    }

    // ---------------- streak and rewards ----------------

    /** A day is over once its bedtime has passed. */
    private fun dayOver(c: Context, d: LocalDate) = !Night.now().isBefore(deadline(c, d))

    /** Days in a row with no broken rule. Sick days and excused days pause the streak; they don't break it. */
    fun streak(c: Context): Int {
        val all = breaks(c)
        val install = Store.installDay(c)
        val today = activityDay()
        val last = if (dayOver(c, today)) today else today.minusDays(1)
        val clean = { d: LocalDate -> RulesCore.clean(d, all) }
        // Sick days, and clean days with an excused routine, pause the streak: nothing was
        // broken, but an excused routine doesn't count as done either.
        val paused = { d: LocalDate ->
            sickExcused(sickFor(c, d)) || ((Excuses.get(c, d) != null || DayPlan.skipped(c, d).isNotEmpty()) && clean(d))
        }
        return RulesCore.streak(last, install, paused, clean)
    }

    private fun rewards(c: Context) {
        val s = streak(c)
        val last = Db.int(c, "reward_streak")
        if (s < last) {
            Db.setInt(c, "reward_streak", s)
            return
        }
        val got = RulesCore.reward(s, last) ?: return
        Db.setInt(c, "reward_streak", s)
        if (got.bonusHour) {
            Db.setInt(c, "bonus_hours", bonusHours(c) + 1)
            Store.log(c, "REWARD", "$s days clean: +1 bonus hour")
            Notif.show(c, Notif.ID_REWARD, Notif.CH_PARTNER, "🏆 $s days in a row", "You earned a bonus hour of any app" + if (got.skipPass) " and a skip pass." else ".", tap = Notif.openApp(c, LiveNow.Go.RULES))
        }
        if (got.skipPass) {
            Db.setInt(c, "skip_passes", skipPasses(c) + 1)
            Store.log(c, "REWARD", "$s days clean: +1 skip pass")
        }
        Sync.changed(c)
    }

    // ---------------- what my partner decided about me ----------------

    private fun applied(c: Context) = Db.str(c, "applied").split(',').toMutableSet()
    private fun markApplied(c: Context, set: MutableSet<String>) =
        Db.setStr(c, "applied", set.filter { it.isNotBlank() }.takeLast(600).joinToString(","))

    fun applyPartner(c: Context, w: Wire) {
        val done = applied(c)
        val before = done.size
        // Generic role text: notifications and the log never show anyone's name.
        val partner = Roles.PARTNER

        // Only what was sent to this link can be answered by it (an earlier partner's items never are).
        val scope = Link.scope(c)
        // Requests first: a sick day's answer puts a held break back, and its own answer below then finds it.
        val requestIds = requests(c).map { it.id }.toSet()
        for (d in w.decisions.sortedBy { it.targetId !in requestIds }) {
            val key = "d:${d.targetId}:${d.at}"
            if (key in done) continue
            val b = breaks(c).firstOrNull { it.id == d.targetId }
            // Held for a sick-day answer: looked at again once that is known.
            if (b?.status == BStatus.ON_HOLD) continue
            val target = b?.at ?: requests(c).firstOrNull { it.id == d.targetId }?.at
            if (target != null && !scope.has(target)) continue
            done += key
            if (b != null) {
                if (b.status != BStatus.APPEALED) continue
                if (d.approve) {
                    setBreak(c, b.id) { it.copy(status = BStatus.CANCELLED) }
                    Store.log(c, "APPEAL_OK", "${b.rule.title}: appeal accepted")
                    Notif.partner(c, "✅ Appeal accepted", "$partner accepted your appeal: no penalty.", to = LiveNow.Go.RULES)
                } else {
                    setBreak(c, b.id) { it.copy(status = BStatus.DENIED, needed = 3) }
                    val n = EmergencyPenalty.limit(b.id, 3)
                    Store.log(c, "APPEAL_NO", "${b.rule.title}: appeal denied, up to $n ${if (n == 1) "penalty" else "penalties"}")
                    Notif.partner(c, "❌ Appeal denied", "Streak lost. $partner picks up to $n ${if (n == 1) "penalty" else "penalties"} from your own list.", to = LiveNow.Go.RULES)
                }
                continue
            }
            val r = requests(c).firstOrNull { it.id == d.targetId } ?: continue
            if (r.status != RStatus.PENDING) continue
            // An exam night approved after its day: nothing changes, the request reads Expired. (Late minutes: [decideRequest].)
            if (d.approve && r.kind == RKind.EXAM && RequestCore.tooLate(r, activityDay(Night.fromMillis(d.at)), activityDay())) continue
            decideRequest(c, r, d, partner)
        }

        for (p in w.picks) {
            // "No penalty this time" has its own key: a phone on an older version marked it done without acting on it.
            val key = (if (p.optionIds.isEmpty()) "n:" else "p:") + "${p.breakId}:${p.at}"
            if (key in done) continue
            val b = breaks(c).firstOrNull { it.id == p.breakId }
            if (b?.status == BStatus.ON_HOLD) continue
            if (b != null && !scope.has(b.at)) continue
            done += key
            b ?: continue
            if (b.status != BStatus.OPEN && b.status != BStatus.DENIED) continue
            if (p.optionIds.isEmpty()) {
                setBreak(c, b.id) { it.copy(status = BStatus.PENALIZED, waived = true) }
                Store.log(c, "PENALTY_PICKED", "${RulesCore.headline(b)}: no penalty this time")
                Notif.partner(c, "🕊️ No penalty this time", "$partner let it go: ${RulesCore.headline(b).lowercase()}. The streak stays lost.", to = LiveNow.Go.RULES)
                continue
            }
            val mine = Penalties.options(c)
            // Only options on my own list, up to the break's limit (a denied emergency unlock: one, also
            // for older breaks stored with 3, and a repeated or resent pick never adds another).
            val picked = EmergencyPenalty.allowed(b.id, b.needed, p.optionIds, mine.map { it.id })
                .mapNotNull { id -> mine.firstOrNull { it.id == id } }
            if (picked.isEmpty()) {
                // Everything picked has left the list since: the partner is asked again.
                setBreak(c, b.id) { it.copy(repick = p.at) }
                continue
            }
            val got = Clock.ms()
            Db.update(c, Db.K_PENALTIES, ActivePenalty.serializer()) { l ->
                l + picked.map { ActivePenalty(Db.newId(), b.id, it, pickedAt = p.at, gotAt = got) }
            }
            setBreak(c, b.id) { it.copy(status = BStatus.PENALIZED) }
            Store.log(c, "PENALTY_PICKED", picked.joinToString(" + ") { it.label })
            Notif.partner(
                c, "⚖️ Penalty picked", picked.joinToString(" + ") { it.label } + ". Accept it, or it starts by itself at ${Night.fmtTime(got + Penalties.AUTO_ACCEPT_MS)}.",
                needs = setOf("⚖️ Penalty picked"), to = LiveNow.Go.RULES, request = Needs.penalty(b.id),
            )
        }

        for (e in w.endEarly) {
            val key = "e:${e.penaltyId}"
            if (key in done) continue
            val pen = Penalties.all(c).firstOrNull { it.id == e.penaltyId }
            if (pen != null && !scope.has(pen.pickedAt)) continue
            done += key
            Db.update(c, Db.K_PENALTIES, ActivePenalty.serializer()) { l ->
                l.map { if (it.id == e.penaltyId && it.endedEarlyAt == 0L) it.copy(endedEarlyAt = e.at) else it }
            }
            Store.log(c, "PENALTY_ENDED", "Ended early by ${Roles.PARTNER_MID}")
            Notif.partner(c, "🕊️ Penalty ended early", "$partner ended one of your penalties.", to = LiveNow.Go.RULES)
        }

        for (g in w.grants) {
            val key = "g:${g.id}"
            if (key in done) continue
            done += key
            val end = g.at + g.minutes * 60_000L
            if (end <= Clock.ms()) {
                // Arrived after it would have ended. The log line reaches the partner too.
                if (Clock.ms() - end < Penalties.DAY_MS) {
                    Store.log(c, "EXTRA_TIME", "${g.minutes} min came too late: over at ${Night.fmtTime(end)}, so nothing opened")
                    Notif.partner(c, "⏳ Extra time came too late", "$partner gave you ${g.minutes} min, but they were over at ${Night.fmtTime(end)}, before this phone heard of them.", to = LiveNow.Go.PROTECT)
                }
                continue
            }
            val until = extendUnlock(c, g.minutes, from = g.at)
            Deadline.set(c, "extra_until", until)
            Store.log(c, "EXTRA_TIME", "${g.minutes} min of extra time, until ${Night.fmtTime(until)}")
            Notif.partner(c, "⏳ Extra time", "$partner gave you ${g.minutes} min (until ${Night.fmtTime(until)}).", to = LiveNow.Go.PROTECT)
        }

        for (f in w.flags) {
            val key = "f:${f.id}"
            if (key in done) continue
            done += key
            val d = runCatching { LocalDate.parse(f.day) }.getOrNull() ?: continue
            val old = RulesCore.reported(breaks(c), f.rule, d.toString())
            // Checked here too, whatever the other phone knew when it was sent: a day off, an excuse or a routine
            // not due yet can't be broken. Both phones read why in Activity.
            val no = reportNo(c, f.rule, d)
            if (no == RulesCore.ReportNo.EXCUSED || no != null && old == null) {
                Store.log(c, "REPORT_NO", "${Roles.PARTNER} reported ${f.rule.title.lowercase()} for ${CtlCore.dayShort(d)}, but ${no!!.why}")
                continue
            }
            // Already recorded: the note goes with that one, never a second break for the same thing.
            if (old != null) setBreak(c, old.id) { it.copy(detail = it.detail + " · Reported by ${Roles.PARTNER_MID}: ${f.note}") }
            else addBreak(c, "F_${f.id}", f.rule, d, "Reported by ${Roles.PARTNER_MID}: ${f.note}")
        }

        if (done.size != before) {
            markApplied(c, done)
            Enforcer.apply(c)
            Sync.changed(c)
        }

        // Both on a 7-day streak: plan something together (once per milestone).
        val mine = streak(c)
        val both = minOf(mine, w.streak)
        // A shared streak that broke starts again, so its next full week counts as new.
        if (both / 7 < Db.int(c, "both_milestone")) Db.setInt(c, "both_milestone", both / 7)
        if (both >= 7 && both / 7 > Db.int(c, "both_milestone")) {
            Db.setInt(c, "both_milestone", both / 7)
            Notif.partner(c, "💛 Both of you: ${both / 7 * 7} days", "Plan something together this week.", to = LiveNow.Go.PARTNER)
        }
    }

    /** [RulesCore.reportNo] for [rule] on day [d], from this phone's own schedule. */
    private fun reportNo(c: Context, rule: Rule, d: LocalDate): RulesCore.ReportNo? {
        val excused = sickOn(c, d) || excusedOn(c, d).any { JudgeCore.ruleOf(it) == rule }
        val install = Store.installDay(c)
        return when (rule) {
            Rule.WAKE -> {
                val s = Night.wakeStatus(c, d)
                RulesCore.reportNo(rule, excused, s != Night.Wake.NOT_TODAY, s == Night.Wake.ON_TIME, s == Night.Wake.LATE || s == Night.Wake.MISSED)
            }
            Rule.COLLEGE -> {
                val a = College.arrival(c, d)
                RulesCore.reportNo(
                    rule, excused, !d.isBefore(install) && Night.isAlarmDay(c, d) && !College.holiday(c, d) && !pausedOn(c, RoutineId.SCHOOL, d),
                    done = a == Plan.Arrival.ON_TIME, due = a == Plan.Arrival.LATE || a == Plan.Arrival.UNVERIFIED,
                )
            }
            // The install day itself isn't judged ([facts]).
            Rule.WORKOUT, Rule.STUDY -> {
                val work = rule == Rule.WORKOUT
                RulesCore.reportNo(
                    rule, excused, d.isAfter(install) && if (work) isWorkoutDay(c, d) else isStudyDay(c, d),
                    done = if (work) Workout.done(c, d) else Study.done(c, d), due = !Night.now().isBefore(deadline(c, d)),
                )
            }
            Rule.CUTOFF, Rule.APP_OFF -> RulesCore.reportNo(rule, excused, scheduled = true, done = false, due = true)
        }
    }

    private fun decideRequest(c: Context, r: Request, d: Decision, partner: String) {
        val now = Clock.ms()
        // More time is for the day (an app limit) or the night it was asked in: over by now, nothing opens.
        val asked = Night.fromMillis(r.at)
        val late = d.approve && r.isMoreTime &&
            if (r.more == Request.MORE_NIGHT) Night.morningOf(asked) != Night.morningOf(Night.now()) else Limits.day(c, asked) != Limits.day(c)
        val save = { updateRequests(c) { l ->
            l.map {
                if (it.id == r.id) it.copy(
                    status = if (d.approve) RStatus.APPROVED else RStatus.DENIED,
                    decidedAt = d.at,
                    late = late,
                    cutoffMin = if (r.kind == RKind.EXAM) d.cutoffMin else it.cutoffMin,
                ) else it
            }
        } }
        val morning = if (d.approve && r.kind == RKind.EXAM) runCatching { LocalDate.parse(r.day) }.getOrNull() else null
        var examApplied = true
        if (morning != null) {
            examApplied = NightShare.approveExam(c, morning) { save() }
            noteLate(c, r.id, !examApplied)
        } else NightSchedule.keepDue(c) { save() }
        val yes = if (d.approve) "✅" else "❌"
        when (r.kind) {
            RKind.SICK -> {
                updateBreaks(c) { l -> l.map { if (it.holdFor == r.id && it.status == BStatus.ON_HOLD) RulesCore.sickAnswer(it, d.approve) else it } }
                if (d.approve) dropWaiting(c, r.day)
                else {
                    // Paused since the request: what was left of their hour goes on from now.
                    val ids = breaks(c).filter { it.day == r.day }.map { it.id }.toSet()
                    Db.update(c, Db.K_PENALTIES, ActivePenalty.serializer()) { l ->
                        l.map {
                            if (it.accepted || it.breakId !in ids) it
                            else it.copy(gotAt = (if (it.gotAt > 0) it.gotAt else it.pickedAt) + (now - r.at).coerceAtLeast(0))
                        }
                    }
                }
                Notif.partner(c, "$yes Sick day", if (d.approve) "$partner said OK. Rest well." else "$partner said no: today's rules count.", to = LiveNow.Go.REQUEST, about = r.id)
            }
            RKind.UNLOCK -> {
                if (r.instant) {
                    if (!d.approve) {
                        addBreak(c, "${EmergencyPenalty.PREFIX}${r.id}", Rule.CUTOFF, LocalDate.parse(r.day.ifEmpty { Db.today() }), "Emergency unlock judged not an emergency", needed = EmergencyPenalty.MAX, denied = true, at = r.at)
                    }
                    Notif.partner(
                        c, "$yes Emergency unlock judged",
                        when {
                            d.approve -> "$partner agreed it was an emergency."
                            inPractice(c, r.at) -> "$partner said it wasn't. Practice week: no penalty this time."
                            Penalties.options(c).isEmpty() -> "$partner said it wasn't: streak lost. Your penalty list is empty, so no penalty."
                            else -> "$partner said it wasn't: streak lost, and they may pick one penalty from your own list."
                        },
                        to = LiveNow.Go.RULES,
                    )
                } else if (r.isMoreTime) {
                    // Approved: the minutes start now. Denied: it simply stays locked (no penalty).
                    if (d.approve && !late) {
                        if (r.more == Request.MORE_NIGHT) {
                            Deadline.set(c, "extra_until", extendUnlock(c, r.minutes))
                        } else {
                            Limits.addExtra(c, r.more, r.minutes)
                            Enforcer.apply(c)
                        }
                    }
                    Store.log(c, "MORE_${if (d.approve) "OK" else "NO"}", "${r.minutes} more min for ${r.label}" + if (late) ": approved too late, so nothing opened" else "")
                    Notif.partner(
                        c, "$yes More time",
                        if (late) "$partner approved ${r.minutes} more min for ${r.label}, but that ${if (r.more == Request.MORE_NIGHT) "night" else "day"} is over. Nothing opened."
                        else if (d.approve) "${r.minutes} more min for ${r.label}, starting now." else "$partner said no: ${r.label} stays locked. No penalty.",
                        to = LiveNow.Go.REQUEST, about = r.id,
                    )
                } else {
                    if (d.approve) extendSos(c, r.minutes)
                    Notif.partner(c, "$yes Emergency unlock", if (d.approve) "Unlocked for ${r.minutes} min." else "$partner said no.", to = LiveNow.Go.REQUEST, about = r.id)
                }
            }
            RKind.EXAM -> {
                Notif.partner(
                    c, "$yes Exam night",
                    if (d.approve) RulesCore.examText(examApplied, Night.fmtMin(d.cutoffMin))
                    else "$partner said no: normal night.",
                    to = LiveNow.Go.REQUEST, about = r.id,
                )
                Scheduler.scheduleAll(c)
            }
        }
        if (!r.isMoreTime) Store.log(c, "REQUEST_${if (d.approve) "OK" else "NO"}", r.kind.title)
    }
}
