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

    /** Workout and study for day [d] are due by that night's cutoff. */
    fun deadline(c: Context, d: LocalDate): LocalDateTime {
        // The usual cutoff: a partner turning the Night Lock on early never makes a routine late.
        val normal = Night.plannedStart(c, d.plusDays(1))
        // Exam night: the partner chose a later bedtime, so studying until then still counts.
        return RulesCore.deadline(d, normal, examFor(c, d.plusDays(1))?.cutoffMin)
    }

    /** Alarm days, unless study is paused on that day (partner controls, build 61). */
    fun isStudyDay(c: Context, d: LocalDate) = d.dayOfWeek.value in Store.alarmDays(c) && !pausedOn(c, RoutineId.STUDY, d)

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

    fun practiceUntil(c: Context): Long {
        val paired = Db.long(c, "paired_at")
        return if (paired == 0L) Long.MAX_VALUE else paired + PRACTICE_DAYS * Penalties.DAY_MS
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

    fun requestSick(c: Context, reason: String): Request {
        val d = activityDay()
        sickFor(c, d)?.let { if (blocksNew(c, it)) return it }
        val free = sickUsedThisMonth(c, d) < SICK_FREE_PER_MONTH
        val r = Request(
            Db.newId(), RKind.SICK, Clock.ms(), reason.trim(), day = d.toString(),
            status = if (free) RStatus.AUTO else RStatus.PENDING,
        )
        updateRequests(c) { it + r }
        // Today's open breaks: excused straight away, or held until the partner answers.
        updateBreaks(c) { l ->
            l.map {
                if (it.day == r.day && it.status in setOf(BStatus.OPEN, BStatus.APPEALED, BStatus.PRACTICE)) {
                    if (free) it.copy(status = BStatus.CANCELLED, detail = it.detail + " · sick day")
                    // A practice break carries no penalty: holding it (and a "no" later reopening it) would add one.
                    else if (it.status == BStatus.PRACTICE) it
                    else it.copy(status = BStatus.ON_HOLD, holdFor = r.id)
                } else it
            }
        }
        Penalties.all(c).filter { !it.accepted }.forEach { p ->
            if (breaks(c).any { it.id == p.breakId && it.status in setOf(BStatus.CANCELLED, BStatus.ON_HOLD) }) removePenalty(c, p.id)
        }
        Store.log(c, "SICK", if (free) "Sick day (${sickUsedThisMonth(c, d)}/$SICK_FREE_PER_MONTH this month)" else "Sick day asked: needs partner's OK")
        Sync.changed(c)
        return r
    }

    // ---------------- emergency unlock and bonus hours ----------------

    /** Bonus hours and emergency unlocks: study and night locks are lifted until this time. */
    fun unlockUntil(c: Context) = maxOf(Db.long(c, "unlock_until"), sosUntil(c))
    fun unlockActive(c: Context) = Deadline.active(c, "unlock_until", Db.long(c, "unlock_until")) || sosActive(c)

    /** Emergency unlock only: lifts every app lock, penalties and daily limits included, and lets every call through. */
    fun sosUntil(c: Context) = Db.long(c, "sos_until")
    fun sosActive(c: Context) = Deadline.active(c, "sos_until", sosUntil(c))
    private fun extendSos(c: Context, minutes: Int, from: Long = Clock.ms()) {
        Deadline.set(c, "sos_until", maxOf(sosUntil(c), from + minutes * 60_000L))
        Enforcer.apply(c)
        LiveNow.refresh(c)
    }
    private fun extendUnlock(c: Context, minutes: Int, from: Long = Clock.ms()) {
        Deadline.set(c, "unlock_until", maxOf(Db.long(c, "unlock_until"), from + minutes * 60_000L))
        Enforcer.apply(c)
        LiveNow.refresh(c)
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
        if (old != null) updateRequests(c) { l -> l.map { if (it.id == old.id) it.copy(cutoffMin = cutoffMin, decidedAt = now) else it } }
        else updateRequests(c) { it + Request(Db.newId(), RKind.EXAM, now, reason.ifBlank { "Set by your partner" }, day = morning.toString(), status = RStatus.APPROVED, decidedAt = now, cutoffMin = cutoffMin) }
        Store.log(c, "EXAM", "Exam night set by ${Roles.PARTNER_MID}: study until ${Night.fmtMin(cutoffMin)}")
        Scheduler.scheduleAll(c)
        Sync.changed(c)
    }

    /**
     * An emergency unlock the partner gave (partner controls, build 61): every lock opens for [minutes], as the
     * local emergency unlock does, and the locks come back by themselves after. The partner gave it, so it isn't
     * reviewed and carries no penalty; the local "Unlock now" and its review are unchanged. Returns its end.
     */
    fun partnerUnlock(c: Context, minutes: Int, reason: String): Long {
        extendSos(c, minutes.coerceIn(5, 240))
        Store.log(c, "UNLOCK_GIVEN", "${Roles.PARTNER} unlocked your phone for $minutes min, until ${Night.fmtTime(sosUntil(c))}" + if (reason.isNotBlank()) ". Reason: $reason" else "")
        Sync.changed(c)
        return sosUntil(c)
    }

    /** The approved exam night that ends on [morning], if any. */
    fun examFor(c: Context, morning: LocalDate): Request? =
        requests(c).lastOrNull { it.kind == RKind.EXAM && it.day == morning.toString() && it.status == RStatus.APPROVED }

    // ---------------- appeals ----------------

    fun canAppeal(c: Context, b: Break): Boolean = when (b.status) {
        BStatus.OPEN -> true
        BStatus.PENALIZED -> Penalties.all(c).none { it.breakId == b.id && it.accepted }
        else -> false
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
                c, Notif.ID_ME, Notif.CH_PARTNER, "❌ ${rule.title} missed",
                "$detail. You can appeal with a reason.", tap = Notif.openApp(c),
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
        Penalties.autoAccept(c)
        Study.finishIfDue(c)
        runCatching { Workout.promote(c) }
        runCatching { Study.promote(c) }
        // A day still waiting for its last steps isn't a clean one yet.
        if (!AutoSteps.judging) rewards(c)
    }

    private fun judge(c: Context, d: LocalDate, now: LocalDateTime, install: LocalDate) {
        Night.noteWake(c, d)
        if (sickExcused(sickFor(c, d))) return
        // Its last steps may still be in the sensor: then the workout is judged moments later.
        val counting = d.isAfter(install) && !now.isBefore(deadline(c, d)) &&
            Rule.WORKOUT !in JudgeCore.decodeSettled(Db.str(c, "judged_$d")) && AutoSteps.waiting(c, d, Night.millis(deadline(c, d)))
        val wake = Night.wakeStatus(c, d) // alarm days; an approved exam night turns the alarm off
        val facts = DayFacts(
            wakeLate = wake == Night.Wake.LATE,
            wakeMissed = wake == Night.Wake.MISSED,
            // A check-in after the 10-minute window is late. No check-in at all means arrival is
            // unverified: not a broken rule and no penalty by itself (the partner can still report one).
            collegeLate = College.judgedOn(c, d) && College.status(c, d) == College.Status.LATE,
            // Workout and study: the install day itself isn't judged.
            bedtimePassed = d.isAfter(install) && !now.isBefore(deadline(c, d)),
            workoutDone = Workout.done(c, d),
            studyDay = isStudyDay(c, d),
            studyDone = Study.done(c, d),
        )
        // A rule already judged after its window closed stays as judged then (see JudgeCore.closed).
        val settled = JudgeCore.decodeSettled(Db.str(c, "judged_$d"))
        // Routines excused in Adjust today for [d] are not judged (no break, so no penalty).
        // A study session for [d] still running at bedtime is judged once it ends and its minutes count.
        val studying = Study.startedAt(c) > 0 && Db.str(c, "study_day") == d.toString()
        val broken = JudgeCore.broken(facts, sickDay = false, excused = excusedOn(c, d))
            .filter { it !in settled && !(studying && it == Rule.STUDY) && !(counting && it == Rule.WORKOUT) }
        for (rule in broken) when (rule) {
            Rule.WAKE -> addBreak(
                c, "WAKE_$d", Rule.WAKE, d,
                if (facts.wakeLate) "Wake check late (${Night.fmtTime(Store.wakeDoneAt(c, d) ?: 0)})" else "No wake check",
            )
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

    /** Called when the app sees the guard was switched off. */
    fun guardWasOff(c: Context) {
        val now = Night.now()
        val d = activityDay(now)
        val rule = if (Night.isNight(c)) Rule.CUTOFF else Rule.APP_OFF
        addBreak(c, "${rule}_${d}_off", rule, d, "Lock guard was switched off")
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
            Notif.show(c, Notif.ID_REWARD, Notif.CH_PARTNER, "🏆 $s days in a row", "You earned a bonus hour of any app.", tap = Notif.openApp(c))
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
        for (d in w.decisions) {
            val key = "d:${d.targetId}:${d.at}"
            if (key in done) continue
            val b = breaks(c).firstOrNull { it.id == d.targetId }
            val target = b?.at ?: requests(c).firstOrNull { it.id == d.targetId }?.at
            if (target != null && !scope.has(target)) continue
            done += key
            if (b != null) {
                if (b.status != BStatus.APPEALED) continue
                if (d.approve) {
                    setBreak(c, b.id) { it.copy(status = BStatus.CANCELLED) }
                    Store.log(c, "APPEAL_OK", "${b.rule.title}: appeal accepted")
                    Notif.partner(c, "✅ Appeal accepted", "$partner accepted your appeal: no penalty.")
                } else {
                    setBreak(c, b.id) { it.copy(status = BStatus.DENIED, needed = 3) }
                    Store.log(c, "APPEAL_NO", "${b.rule.title}: appeal denied, 3 penalties")
                    Notif.partner(c, "❌ Appeal denied", "Streak lost. $partner picks up to 3 penalties from your own list.")
                }
                continue
            }
            val r = requests(c).firstOrNull { it.id == d.targetId } ?: continue
            if (r.status != RStatus.PENDING) continue
            decideRequest(c, r, d, partner)
        }

        for (p in w.picks) {
            val key = "p:${p.breakId}:${p.at}"
            if (key in done) continue
            val b = breaks(c).firstOrNull { it.id == p.breakId }
            if (b != null && !scope.has(b.at)) continue
            done += key
            b ?: continue
            if (b.status != BStatus.OPEN && b.status != BStatus.DENIED) continue
            val mine = Penalties.options(c)
            // Only options on my own list, up to the break's limit (a denied emergency unlock: one, also
            // for older breaks stored with 3, and a repeated or resent pick never adds another).
            val picked = EmergencyPenalty.allowed(b.id, b.needed, p.optionIds, mine.map { it.id })
                .mapNotNull { id -> mine.firstOrNull { it.id == id } }
            if (picked.isEmpty()) continue
            Db.update(c, Db.K_PENALTIES, ActivePenalty.serializer()) { l ->
                l + picked.map { ActivePenalty(Db.newId(), b.id, it, pickedAt = p.at) }
            }
            setBreak(c, b.id) { it.copy(status = BStatus.PENALIZED) }
            Store.log(c, "PENALTY_PICKED", picked.joinToString(" + ") { it.label })
            Notif.partner(c, "⚖️ Penalty picked", picked.joinToString(" + ") { it.label } + ". Accept within 1 hour, or it starts by itself.", needs = setOf("⚖️ Penalty picked"))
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
            Notif.partner(c, "🕊️ Penalty ended early", "$partner ended one of your penalties.")
        }

        for (g in w.grants) {
            val key = "g:${g.id}"
            if (key in done) continue
            done += key
            val end = g.at + g.minutes * 60_000L
            if (end <= Clock.ms()) continue // arrived after it would have ended
            extendUnlock(c, g.minutes, from = g.at)
            Deadline.set(c, "extra_until", maxOf(Db.long(c, "extra_until"), end))
            Store.log(c, "EXTRA_TIME", "${g.minutes} min of extra time, until ${Night.fmtTime(end)}")
            Notif.partner(c, "⏳ Extra time", "$partner gave you ${g.minutes} min (until ${Night.fmtTime(end)}).")
        }

        for (f in w.flags) {
            val key = "f:${f.id}"
            if (key in done) continue
            done += key
            val d = runCatching { LocalDate.parse(f.day) }.getOrNull() ?: continue
            addBreak(c, "F_${f.id}", f.rule, d, "Reported by $partner: ${f.note}")
        }

        if (done.size != before) {
            markApplied(c, done)
            Enforcer.apply(c)
            Sync.changed(c)
        }

        // Both on a 7-day streak: plan something together (once per milestone).
        val mine = streak(c)
        val both = minOf(mine, w.streak)
        if (both >= 7 && both / 7 > Db.int(c, "both_milestone")) {
            Db.setInt(c, "both_milestone", both / 7)
            Notif.partner(c, "💛 Both of you: ${both / 7 * 7} days", "Plan something together this week.")
        }
    }

    private fun decideRequest(c: Context, r: Request, d: Decision, partner: String) {
        val now = Clock.ms()
        updateRequests(c) { l ->
            l.map {
                if (it.id == r.id) it.copy(
                    status = if (d.approve) RStatus.APPROVED else RStatus.DENIED,
                    decidedAt = d.at,
                    cutoffMin = if (r.kind == RKind.EXAM) d.cutoffMin else it.cutoffMin,
                ) else it
            }
        }
        val yes = if (d.approve) "✅" else "❌"
        when (r.kind) {
            RKind.SICK -> {
                updateBreaks(c) { l ->
                    l.map {
                        if (it.holdFor == r.id && it.status == BStatus.ON_HOLD) {
                            it.copy(status = if (d.approve) BStatus.CANCELLED else BStatus.OPEN, holdFor = "")
                        } else it
                    }
                }
                Notif.partner(c, "$yes Sick day", if (d.approve) "$partner said OK. Rest well." else "$partner said no: today's rules count.")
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
                    )
                } else if (r.isMoreTime) {
                    // Approved: the minutes start now. Denied: it simply stays locked (no penalty).
                    if (d.approve) {
                        if (r.more == Request.MORE_NIGHT) {
                            extendUnlock(c, r.minutes, now)
                            Deadline.set(c, "extra_until", maxOf(Db.long(c, "extra_until"), now + r.minutes * 60_000L))
                        } else {
                            Limits.addExtra(c, r.more, r.minutes)
                            Enforcer.apply(c)
                        }
                    }
                    Store.log(c, "MORE_${if (d.approve) "OK" else "NO"}", "${r.minutes} more min for ${r.label}")
                    Notif.partner(
                        c, "$yes More time",
                        if (d.approve) "${r.minutes} more min for ${r.label}, starting now." else "$partner said no: ${r.label} stays locked. No penalty.",
                    )
                } else {
                    if (d.approve) extendSos(c, r.minutes, now)
                    Notif.partner(c, "$yes Emergency unlock", if (d.approve) "Unlocked for ${r.minutes} min." else "$partner said no.")
                }
            }
            RKind.EXAM -> {
                Notif.partner(
                    c, "$yes Exam night",
                    if (d.approve) "Approved: study until ${Night.fmtMin(d.cutoffMin)}. No alarm or college check the next morning."
                    else "$partner said no: normal night.",
                )
                Scheduler.scheduleAll(c)
            }
        }
        if (!r.isMoreTime) Store.log(c, "REQUEST_${if (d.approve) "OK" else "NO"}", r.kind.title)
    }
}
