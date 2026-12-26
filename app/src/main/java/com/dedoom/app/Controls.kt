package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.time.LocalDate

/**
 * Partner controls on this phone (rules in ControlsCore.kt). As the owner: what the partner may manage here
 * (nothing until chosen, per area), their changes judged and applied (Change directly) or held for approval
 * (Ask me first), every answer sent back, and a history of who changed what, why and when it applies. As the
 * manager: the changes sent to the partner, until their phone answers. Nothing here is backed up, and a new
 * link starts at the default (Change directly, see [CtlCore.perms]). "Allow app locks" ([AppLockShare]) stands
 * above the areas for every app rule ([CtlCore.APP_RULES]).
 */
object Controls {
    /** Bumped when anything here changes, so open screens redraw. */
    val version = mutableIntStateOf(0)

    private const val K_PERMS = "ctl_perms"
    private const val K_PENDING = "ctl_pending"
    private const val K_ACKS = "ctl_acks"
    private const val K_SENT = "ctl_sent"
    private const val K_HIST = "ctl_hist"
    private val main = Handler(Looper.getMainLooper())

    private fun bump() = main.post { version.intValue++ }

    private fun link(c: Context) = AppShare.linkId(c)

    // ============================== owner: what the partner may manage ==============================

    private fun permsRec(c: Context): CtlPermsRec? = Db.getObj(c, K_PERMS, CtlPermsRec.serializer())

    /** My permissions for the current link (none for another link: a new link starts at the default). */
    fun myPerms(c: Context): List<CtlPerm> {
        val l = link(c) ?: return emptyList()
        return permsRec(c)?.takeIf { it.link == l }?.perms.orEmpty()
    }

    fun myLevel(c: Context, a: Area): Level = CtlCore.level(CtlCore.perms(myPerms(c)), a)

    /** What the partner may change now: my choices, less App limits while "Allow app locks" is off. */
    private fun perms(c: Context) = CtlCore.withAppRules(CtlCore.perms(myPerms(c)), AppLockShare.active(c) != null)

    /** [myLevel] as it counts now: App limits is Off while "Allow app locks" is off. */
    fun levelNow(c: Context, a: Area): Level = CtlCore.level(perms(c), a)

    /** Sets what the partner may do in [a]. Off refuses everything still waiting in it. */
    fun setLevel(c: Context, a: Area, to: Level) {
        val l = link(c) ?: return
        val before = myLevel(c, a)
        if (before == to) return
        val now = Clock.ms()
        val next = CtlCore.setLevel(myPerms(c), a, to, Db.newId(8), now)
        Db.setObj(c, K_PERMS, CtlPermsRec.serializer(), CtlPermsRec(l, next))
        if (to == Level.OFF) revokePending(c, a)
        val words = when (to) {
            Level.OFF -> "You turned off ${Roles.PARTNER_MID}'s access to ${a.title}"
            Level.ASK -> "${Roles.PARTNER} can ask to change ${a.title}; you approve each change"
            Level.DIRECT -> "${Roles.PARTNER} can change ${a.title} directly"
        }
        Store.log(c, "CTL_ACCESS", words)
        hist(c, CtlHist(l, "perm_${a.key}_$now", now, CtlCore.Dir.SELF, a.key, words))
        bump()
        Sync.changed(c)
    }

    /** Turns every area off at once. */
    fun revokeAll(c: Context) = Area.entries.forEach { if (myLevel(c, it) != Level.OFF) setLevel(c, it, Level.OFF) }

    /** "Allow app locks" was turned off: changes to app rules still waiting are refused. */
    fun appRulesOff(c: Context) {
        revokePending(c) { it.op in CtlCore.APP_RULES }
        bump()
    }

    private fun revokePending(c: Context, a: Area) = revokePending(c) { it.area == a.key }

    private fun revokePending(c: Context, which: (CtlEdit) -> Boolean) {
        val (keep, acks) = CtlCore.revoke(pendingAll(c), Clock.ms(), which)
        if (acks.isEmpty()) return
        Db.setList(c, K_PENDING, PendingCtl.serializer(), keep)
        addAcks(c, acks)
        for (r in acks) histStatus(c, r.ack.id, CtlCore.Dir.IN, CtlCore.St.REJ, r.ack.why, "")
    }

    // ============================== owner: waiting changes ==============================

    private fun pendingAll(c: Context) = Db.getList(c, K_PENDING, PendingCtl.serializer())

    /** Changes from this link's partner waiting for my approval, oldest first. */
    fun pending(c: Context): List<PendingCtl> {
        val l = link(c) ?: return emptyList()
        return pendingAll(c).filter { it.link == l }.sortedBy { it.edit.at }
    }

    /** Approves a waiting change. Returns why it could no longer be applied ([CtlCore.ownerReason]), or null. */
    fun approve(c: Context, id: String): String? {
        val p = pending(c).firstOrNull { it.edit.id == id } ?: return null
        Db.setList(c, K_PENDING, PendingCtl.serializer(), pendingAll(c).filter { it.edit.id != id })
        val j = CtlCore.approve(p.edit, perms(c), Clock.ms()) { check(c, it) }
        val why = finish(c, p.link, j, approved = true)
        bump()
        Sync.changed(c)
        return why
    }

    fun decline(c: Context, id: String) {
        val p = pending(c).firstOrNull { it.edit.id == id } ?: return
        Db.setList(c, K_PENDING, PendingCtl.serializer(), pendingAll(c).filter { it.edit.id != id })
        val now = Clock.ms()
        addAcks(c, listOf(CtlAckRec(p.link, CtlAck(id, now, CtlCore.St.NO))))
        histStatus(c, id, CtlCore.Dir.IN, CtlCore.St.NO, "", "")
        Store.log(c, "CTL_DECLINED", "You declined: ${whatOf(c, p.edit)}")
        bump()
        Sync.changed(c)
    }

    // ============================== owner: answers and history ==============================

    private fun acks(c: Context) = Db.getList(c, K_ACKS, CtlAckRec.serializer())

    private fun addAcks(c: Context, new: List<CtlAckRec>) {
        if (new.isEmpty()) return
        Db.setList(c, K_ACKS, CtlAckRec.serializer(), CtlCore.keepAcks(acks(c), new, Clock.ms()))
    }

    /** What goes in [Wire.ctlAcks]. */
    fun acksToSend(c: Context): List<CtlAck> {
        val open = Sync.partner(c)?.ctlEdits?.map { it.id }?.toSet().orEmpty()
        return CtlCore.acksToSend(acks(c), link(c), open, Clock.ms())
    }

    private fun histAll(c: Context) = Db.getList(c, K_HIST, CtlHist.serializer())

    private fun hist(c: Context, h: CtlHist) {
        Db.setList(c, K_HIST, CtlHist.serializer(), CtlCore.keepHist(histAll(c), listOf(h)))
    }

    private fun histStatus(c: Context, id: String, dir: String, st: String, why: String, applies: String) {
        val all = histAll(c)
        val h = all.lastOrNull { it.id == id && it.dir == dir } ?: return
        hist(c, h.copy(st = st, why = why, applies = applies.ifEmpty { h.applies }))
    }

    /** This link's history, newest first: changes to this phone, my changes to theirs, my own choices. */
    fun history(c: Context): List<CtlHist> {
        val l = link(c) ?: return emptyList()
        return histAll(c).filter { it.link == l }.sortedByDescending { it.at }
    }

    // ============================== owner: judging the partner's changes ==============================

    private fun whatOf(c: Context, e: CtlEdit) = CtlCore.what(e.op, e.d, Rules.activityDay(), Night::fromMillis)

    /** The partner's newest state [w] (this link's part only): their changes to this phone, and their answers to mine. */
    fun onPartner(c: Context, w: Wire) {
        var dirty = false
        val l = link(c) ?: return
        // Changes that waited too long end unanswered.
        val (keep, expired) = CtlCore.expirePending(pendingAll(c), Clock.ms())
        if (expired.isNotEmpty()) {
            Db.setList(c, K_PENDING, PendingCtl.serializer(), keep)
            addAcks(c, expired)
            expired.forEach { histStatus(c, it.ack.id, CtlCore.Dir.IN, CtlCore.St.REJ, it.ack.why, "") }
            dirty = true
        }
        if (w.ctlEdits.isNotEmpty()) {
            val done = acks(c).filter { it.link == l }.map { it.ack.id }.toSet() + pendingAll(c).map { it.edit.id }
            val own = ownChanges(c)
            val judged = CtlCore.judge(w.ctlEdits, done, perms(c), Clock.ms()) { check(c, it) ?: CtlCore.olderWhy(it, own) }
            for (j in judged) {
                dirty = true
                val e = j.edit
                val what = whatOf(c, e)
                hist(c, CtlHist(l, e.id, Clock.ms(), CtlCore.Dir.IN, e.area, what, CtlCore.cleanReason(e.reason), CtlCore.applies(e.op, e.d, Rules.activityDay(), Night.now())))
                if (j.action == CtlCore.Action.HOLD) {
                    Db.update(c, K_PENDING, PendingCtl.serializer()) { (it + PendingCtl(l, e, Clock.ms())).takeLast(60) }
                    addAcks(c, listOf(CtlAckRec(l, CtlAck(e.id, Clock.ms(), CtlCore.St.WAIT))))
                    histStatus(c, e.id, CtlCore.Dir.IN, CtlCore.St.WAIT, "", "")
                    Store.log(c, "CTL_ASKED", "${Roles.PARTNER} asks: $what" + reasonText(e.reason))
                    Notif.partner(c, "Approval needed", "${Roles.PARTNER} asks: $what." + reasonText(e.reason, sentence = true), needs = setOf("Approval needed"), request = "c:${e.id}")
                } else finish(c, l, j, approved = false)
            }
        }
        // My changes to the partner's phone: their answers.
        val before = sent(c)
        if (before.any { it.open }) {
            val perms = w.ctl?.let { CtlCore.perms(it.perms) }
            val after = CtlCore.resolve(before, l, w.ctlAcks, perms, Clock.ms())
            if (after != before) {
                Db.setList(c, K_SENT, SentCtl.serializer(), after)
                for ((b, a) in before.zip(after)) {
                    if (b == a) continue
                    val st = a.ack?.st ?: CtlCore.St.REJ
                    val why = a.gone.ifEmpty { a.ack?.why.orEmpty() }
                    histStatus(c, a.edit.id, CtlCore.Dir.OUT, if (a.open) CtlCore.St.WAIT else st, why, a.ack?.applies.orEmpty())
                    // Waited for approval and now answered: say so.
                    if (!a.open && b.ack?.st == CtlCore.St.WAIT) {
                        Notif.partner(
                            c, if (st == CtlCore.St.OK) "Change approved" else "Change not applied",
                            a.what + ": " + when (st) {
                                CtlCore.St.OK -> "approved and applied."
                                CtlCore.St.NO -> "declined."
                                else -> "not applied, ${CtlCore.reason(why, a.edit.area)}."
                            },
                            to = LiveNow.Go.PARTNER,
                        )
                    }
                }
                dirty = true
            }
        }
        if (dirty) {
            bump()
            Sync.changed(c)
        }
    }

    private fun reasonText(r: String, sentence: Boolean = false): String {
        val x = CtlCore.cleanReason(r)
        return when {
            x.isEmpty() -> ""
            sentence -> " Reason: $x"
            else -> ". Reason: $x"
        }
    }

    /** Applies (or refuses) one judged change, answers it, records it, and tells the owner. Returns why it was refused, or null. */
    private fun finish(c: Context, l: String, j: CtlCore.Judged, approved: Boolean): String? {
        val e = j.edit
        val now = Clock.ms()
        val what = whatOf(c, e)
        val (why, applies) = if (j.action == CtlCore.Action.APPLY) {
            applying = true
            try {
                runCatching { apply(c, e) }.getOrElse { CtlCore.Why.INVALID to "" }
            } finally {
                applying = false
            }
        } else j.why to ""
        if (why == null) {
            addAcks(c, listOf(CtlAckRec(l, CtlAck(e.id, now, CtlCore.St.OK, applies = applies))))
            histStatus(c, e.id, CtlCore.Dir.IN, CtlCore.St.OK, "", applies)
            val line = (if (approved) "You approved: " else "${Roles.PARTNER} changed: ") + what +
                // The answer to the partner calls this phone theirs; here it is this one. What someone typed comes last ([Sides]).
                (if (applies.isNotEmpty()) ". " + ownApplies(c, e, applies).removeSuffix(".") else "") + reasonText(e.reason)
            Store.log(c, "CTL_APPLIED", line)
            if (!approved) Notif.partner(c, "${Area.of(e.area)?.title ?: "Settings"} changed", if (line.last() in ".!?") line else "$line.", to = goOf(Area.of(e.area)))
        } else {
            addAcks(c, listOf(CtlAckRec(l, CtlAck(e.id, now, CtlCore.St.REJ, why))))
            histStatus(c, e.id, CtlCore.Dir.IN, CtlCore.St.REJ, why, "")
            Store.log(c, "CTL_REFUSED", "${Roles.PARTNER}'s change wasn't applied ($what): ${CtlCore.ownerReason(why, e.area)}")
        }
        return why
    }

    /** What [apply] answered, said on this phone. */
    private fun ownApplies(c: Context, e: CtlEdit, applies: String): String {
        if (e.op != CtlCore.Op.ALARM_PUT) return applies
        val can = UserAlarms.can(c)
        val theirs = UserAlarms.blocker(Alarms.on(c), can.exact, can.notify, can.fullScreen, whose = "their") ?: return applies
        return applies.replace(theirs, UserAlarms.blocker(Alarms.on(c), can.exact, can.notify, can.fullScreen).orEmpty())
    }

    /** This phone's page for what the partner changed. */
    private fun goOf(a: Area?): LiveNow.Go = when (a) {
        Area.NIGHT -> LiveNow.Go.NIGHT
        Area.ALARMS -> LiveNow.Go.ALARMS
        Area.WORKOUT -> LiveNow.Go.WORKOUT
        Area.STUDY -> LiveNow.Go.STUDY
        Area.LIMITS -> LiveNow.Go.LIMITS
        Area.UNLOCK -> LiveNow.Go.PROTECT
        Area.BEDTIME, Area.EXCEPTIONS, null -> LiveNow.Go.HOME
    }

    // ============================== owner: my own changes ==============================

    private const val K_OWN = "ctl_own"
    private val ownSer = MapSerializer(String.serializer(), Long.serializer())

    /** While a partner's change is applied (main thread): what it saves isn't my own change. */
    @Volatile private var applying = false

    /** The weekly plan as phones before build 75 read it: tonight's start alone once Mon–Fri and Sat–Sun starts are saved. */
    private fun sentRamp(c: Context): List<Int> =
        if (Store.nightDays(c) != null) listOf(Night.cutoffMin(c, NightShare.tonight(c))) else Store.cutoffRamp(c)

    private fun ownChanges(c: Context): Map<String, Long> = Db.getObj(c, K_OWN, ownSer).orEmpty()

    /**
     * I changed [name] ([CtlCore.Own]) on this phone: a partner's change made before now and arriving later is
     * refused ([CtlCore.olderWhy]). Called where these settings are saved; a partner's change passes through the
     * same places and isn't noted.
     */
    fun ownChange(c: Context, name: String) {
        if (applying || !Link.paired(c)) return
        Db.setObj(c, K_OWN, ownSer, CtlCore.noteOwn(ownChanges(c), name, Clock.ms()))
    }

    // ============================== owner: each area's checks and changes ==============================

    private fun day(s: String): LocalDate? = CtlCore.parseDay(s)

    private fun routine(key: String) = RoutineId.of(key)

    /** Whether [e] can be applied on this phone now; a reason when not ([CtlCore.Why]). */
    private fun check(c: Context, e: CtlEdit): String? {
        val d = e.d
        val today = Rules.activityDay()
        // Every route to an app rule meets "Allow app locks" here: changes applied directly, and approved ones.
        val old = if (e.op == CtlCore.Op.WINDOW_PUT || e.op == CtlCore.Op.WINDOW_DEL) DayPlan.windows(c).firstOrNull { it.id == (d.window?.id ?: d.id) }?.apps.orEmpty().map { it.pkg } else emptyList()
        CtlCore.appRulesWhy(e, AppLockShare.active(c), old)?.let { return it }
        return when (e.op) {
            CtlCore.Op.NIGHT_TONIGHT -> when {
                day(d.morning) == null || d.start <= 0 -> CtlCore.Why.INVALID
                !CutoffWindow.allowed(CutoffWindow.minOf(Night.fromMillis(d.start))) -> CtlCore.Why.CUTOFF
                // Build 62: a start at or after that night's end would never lock.
                d.start >= Night.millis(Night.autoEnd(c, day(d.morning)!!)) -> CtlCore.Why.AFTER_END
                else -> null
            }
            CtlCore.Op.NIGHT_ON -> when {
                !CutoffWindow.allowed(CutoffWindow.minOf(Night.now())) -> CtlCore.Why.CUTOFF
                // This morning's lock has already ended by its end time: turning it on would lock nothing.
                !Night.now().isBefore(Night.autoEnd(c, Night.morningOf(Night.now()))) -> CtlCore.Why.AFTER_END
                else -> null
            }
            CtlCore.Op.NIGHT_OFF -> if (day(d.morning) == null) CtlCore.Why.INVALID else null
            CtlCore.Op.NIGHT_PLAN -> if (d.days.isNotEmpty()) when {
                !NightDays.valid(d.days) -> CtlCore.Why.INVALID
                !CutoffWindow.planOk(Night.weekStarts(c), d.days) -> CtlCore.Why.CUTOFF
                NightEnd.planClash(Store.nightEndMin(c), Night.weekStarts(c), d.days) != null -> CtlCore.Why.AFTER_END
                else -> null
            } else when {
                d.ramp.isEmpty() || d.ramp.size > 8 -> CtlCore.Why.INVALID
                !CutoffWindow.planOk(sentRamp(c), d.ramp) -> CtlCore.Why.CUTOFF
                NightEnd.planClash(Store.nightEndMin(c), sentRamp(c), d.ramp) != null -> CtlCore.Why.AFTER_END
                else -> null
            }
            // Build 63: "Lock ends at", checked as on this phone (range, every start it would apply to); -1 removes it.
            CtlCore.Op.NIGHT_END -> if (d.min < 0) null else CtlCore.endWhy(NightSchedule.endNo(c, d.min))
            CtlCore.Op.NIGHT_APPS -> when {
                d.apps.isEmpty() || d.apps.size > 60 -> CtlCore.Why.INVALID
                d.apps.any { !LimitCore.validPkg(it.pkg) || LockShareCore.mode(it.mode) == null } -> CtlCore.Why.INVALID
                else -> null
            }
            CtlCore.Op.BED_GROUPS, CtlCore.Op.WORKOUT_DAYS, CtlCore.Op.STUDY_DAYS, CtlCore.Op.SCHOOL_DAYS ->
                if (!DayTimes.validGroups(d.groups)) CtlCore.Why.INVALID else null
            CtlCore.Op.ALARM_PUT -> {
                val a = d.alarm
                when {
                    a == null || !UserAlarmCore.valid(a) -> CtlCore.Why.INVALID
                    UserAlarmCore.put(UserAlarms.list(c), a) == null -> CtlCore.Why.FULL
                    else -> null
                }
            }
            CtlCore.Op.ALARM_DEL, CtlCore.Op.ALARM_ON -> if (UserAlarms.list(c).none { it.id == d.id }) CtlCore.Why.STALE else null
            CtlCore.Op.WORKOUT_PLAN -> if (d.plan == null || !WorkoutCore.validPlan(d.plan)) CtlCore.Why.INVALID else null
            CtlCore.Op.WORKOUT_ONCE, CtlCore.Op.EXC_ONCE -> checkOnce(c, e.op, d, today)
            CtlCore.Op.STUDY_GOAL -> if (d.minutes !in 15..600) CtlCore.Why.INVALID else null
            CtlCore.Op.STUDY_PAUSE -> if (d.routine !in PauseCore.PAUSABLE) CtlCore.Why.INVALID else null
            CtlCore.Op.LIMIT_PUT -> {
                val l = AppLimit(d.pkg, d.label, d.minutes)
                when {
                    !LimitCore.valid(l) -> CtlCore.Why.INVALID
                    Locks.never(c, d.pkg) -> CtlCore.Why.NEVER
                    LimitCore.put(DayPlan.limits(c), l) == null -> CtlCore.Why.FULL
                    else -> null
                }
            }
            CtlCore.Op.LIMIT_DEL -> if (DayPlan.limitOf(c, d.pkg) == null) CtlCore.Why.STALE else null
            CtlCore.Op.WINDOW_PUT -> {
                val w = d.window
                when {
                    w == null || !WindowCore.valid(w) -> CtlCore.Why.INVALID
                    w.apps.all { Locks.never(c, it.pkg) } -> CtlCore.Why.NEVER
                    WindowCore.put(DayPlan.windows(c), w) == null -> CtlCore.Why.FULL
                    else -> null
                }
            }
            CtlCore.Op.WINDOW_DEL -> if (DayPlan.windows(c).none { it.id == d.id }) CtlCore.Why.STALE else null
            CtlCore.Op.EXC_EXAM -> {
                val m = day(d.morning)
                val tonight = NightShare.tonight(c)
                when {
                    m == null || m.isBefore(tonight) || m.isAfter(tonight.plusDays(14)) -> CtlCore.Why.STALE
                    !CutoffWindow.allowed(d.min) -> CtlCore.Why.CUTOFF
                    else -> null
                }
            }
            CtlCore.Op.EXC_OUT -> when {
                day(d.day) != today -> CtlCore.Why.STALE
                d.kind != CtlCore.Out.SICK && d.kind != CtlCore.Out.OUT -> CtlCore.Why.INVALID
                else -> null
            }
            CtlCore.Op.EXC_EXTRA -> when {
                d.minutes !in 5..120 || !LimitCore.validPkg(d.pkg) -> CtlCore.Why.INVALID
                // "Today only": one that arrives or is approved after its day (5:00 am) gives nothing.
                (day(d.day) ?: Rules.activityDay(Night.fromMillis(e.at))) != today -> CtlCore.Why.STALE
                Limits.limitFor(c, d.pkg) == null -> CtlCore.Why.NO_LIMIT
                else -> null
            }
            CtlCore.Op.UNLOCK -> if (d.minutes !in 5..240) CtlCore.Why.INVALID else null
            else -> CtlCore.Why.INVALID
        }
    }

    private fun onceOf(op: String, d: CtlData, reason: String) = RoutineOnce(
        d.day, if (op == CtlCore.Op.WORKOUT_ONCE) RoutineId.WORKOUT.key else d.routine, d.kind, d.min, d.item, ByWho.PARTNER, CtlCore.cleanReason(reason), Clock.ms(),
    )

    private fun checkOnce(c: Context, op: String, d: CtlData, today: LocalDate): String? {
        val o = onceOf(op, d, "")
        if (!OnceCore.valid(o, today)) return CtlCore.Why.INVALID
        val r = routine(o.routine) ?: return CtlCore.Why.INVALID
        val day = day(o.day)!!
        // A day already judged for this routine can't be skipped any more (the break stays).
        if (o.kind == CtlCore.Once.SKIP && r != RoutineId.SCHOOL && Rules.counted(c, JudgeCore.ruleOf(r), day)) return CtlCore.Why.JUDGED
        if (o.kind == CtlCore.Once.SWAP) {
            // A workout already done that day stays done.
            if (Workout.done(c, day)) return CtlCore.Why.DONE
            val week = Workout.week(c, day)
            val f = Penalties.workoutFactor(c, day)
            if (WorkoutCore.swapCompletes(Workout.done(c, day), o.item!!, { Workout.progress(c, day, it) }, week, f)) return CtlCore.Why.COMPLETES
        }
        return null
    }

    private fun nightAck(c: Context, e: CtlEdit, act: String): Pair<String?, String> {
        val ne = NightEdit(e.id, e.at, act, e.d.morning, e.d.start, CtlCore.cleanReason(e.reason))
        val a = NightShare.applyOne(c, ne)
        if (a.why.isNotEmpty()) return a.why to ""
        val m = day(e.d.morning)
        return null to when (act) {
            NightShareCore.Act.START -> (m?.let { CtlCore.nightText(it, Rules.activityDay()) } ?: "Tonight") + " only: starts ${Night.fmtTime(a.start)}. The weekly plan stays."
            NightShareCore.Act.ON -> "On since ${Night.fmtTime(a.start)}, until the morning check"
            else -> "Off for the rest of tonight. Back tomorrow night."
        }
    }

    /** Applies [e] (already checked). Returns (refusal, when it applies). */
    private fun apply(c: Context, e: CtlEdit): Pair<String?, String> {
        val d = e.d
        val today = Rules.activityDay()
        val tomorrow = today.plusDays(1)
        return when (e.op) {
            CtlCore.Op.NIGHT_TONIGHT -> nightAck(c, e, NightShareCore.Act.START)
            CtlCore.Op.NIGHT_ON -> nightAck(c, e, NightShareCore.Act.ON)
            CtlCore.Op.NIGHT_OFF -> nightAck(c, e, NightShareCore.Act.OFF)
            CtlCore.Op.NIGHT_PLAN -> {
                // Build 62: a night that has already begun keeps its times; the plan counts from the next one.
                val kept = Night.holdTonight(c)
                NightSchedule.keepDue(c) {
                    if (d.days.isNotEmpty()) Store.setNightDays(c, d.days)
                    // From a phone before build 75: one start is every night's; more are its week by week plan.
                    else if (d.ramp.size == 1) Store.setNightDays(c, listOf(d.ramp[0], d.ramp[0]))
                    else {
                        Store.setCutoffRamp(c, d.ramp)
                        Store.setNightDays(c, null)
                    }
                }
                Scheduler.scheduleAll(c)
                Enforcer.apply(c)
                val m = kept?.plusDays(1) ?: NightShare.tonight(c)
                null to "From ${CtlCore.nightText(m, today).lowercase()} (cutoff ${Night.fmtMin(Night.cutoffMin(c, m))})"
            }
            CtlCore.Op.NIGHT_END -> {
                // A night that has already begun keeps its end; the new one counts from the next night.
                val r = NightSchedule.setEnd(c, if (d.min < 0) NightEnd.NOT_SET else d.min, CtlCore.cleanReason(e.reason))
                if (!r.ok) (CtlCore.endWhy(NightSchedule.endNo(c, d.min)) ?: CtlCore.Why.INVALID) to ""
                else null to r.text.removePrefix("Saved. ")
            }
            CtlCore.Op.NIGHT_APPS -> {
                var n = 0
                for (a in d.apps) {
                    val mode = LockShareCore.mode(a.mode) ?: continue
                    if (Locks.never(c, a.pkg)) continue
                    Store.setAppMode(c, a.pkg, mode, own = false)
                    n++
                }
                appRulesVersion.intValue++
                Enforcer.apply(c)
                if (n == 0) CtlCore.Why.NEVER to "" else null to "Every night, from now"
            }
            CtlCore.Op.BED_GROUPS -> {
                // A plan only: no alarm is set or changed, and the wake check stays as it is.
                Schedule.save(c, RoutineId.SLEEP, d.groups)
                null to "Every week, from now. Alarms and the wake check stay as they are."
            }
            CtlCore.Op.WORKOUT_DAYS -> { Schedule.save(c, RoutineId.WORKOUT, d.groups); null to "Every week. Days left out are rest days, from tomorrow." }
            CtlCore.Op.STUDY_DAYS -> { Schedule.save(c, RoutineId.STUDY, d.groups); null to "Every week, from now" }
            CtlCore.Op.SCHOOL_DAYS -> { Schedule.save(c, RoutineId.SCHOOL, d.groups); null to "Every week, from now" }
            CtlCore.Op.ALARM_PUT -> {
                val a = d.alarm!!.copy(by = ByWho.PARTNER, setAt = Clock.ms())
                if (!UserAlarms.put(c, a)) return CtlCore.Why.FULL to ""
                val can = UserAlarms.can(c)
                val block = UserAlarms.blocker(Alarms.on(c), can.exact, can.notify, can.fullScreen, whose = "their")
                null to (UserAlarmCore.next(a, Night.now())?.let { "Next ring: ${CtlCore.dayText(it.toLocalDate(), Clock.today())}, ${Night.fmtMin(it.hour * 60 + it.minute)}" } ?: "Won't ring") +
                    (block?.let { ". $it" } ?: "")
            }
            CtlCore.Op.ALARM_DEL -> { UserAlarms.delete(c, d.id, ByWho.PARTNER); null to "Now" }
            CtlCore.Op.ALARM_ON -> {
                UserAlarms.setOn(c, d.id, d.on, ByWho.PARTNER)
                val a = UserAlarms.list(c).firstOrNull { it.id == d.id }
                null to (if (d.on) a?.let { UserAlarmCore.next(it, Night.now()) }?.let { "Next ring: ${CtlCore.dayText(it.toLocalDate(), Clock.today())}, ${Night.fmtMin(it.hour * 60 + it.minute)}" } ?: "On" else "Off from now")
            }
            CtlCore.Op.WORKOUT_PLAN -> {
                // From tomorrow: a change today can never count today's workout as done.
                Workout.setPlanFrom(c, tomorrow, d.plan!!)
                null to "Every week, from ${CtlCore.dayShort(tomorrow)}. Today stays as it was."
            }
            CtlCore.Op.WORKOUT_ONCE, CtlCore.Op.EXC_ONCE -> {
                val o = onceOf(e.op, d, e.reason)
                DayPlan.putOnce(c, o)
                null to "${CtlCore.dayText(day(o.day)!!, today)} only. The weekly plan stays."
            }
            CtlCore.Op.STUDY_GOAL -> {
                Study.setGoalFrom(c, tomorrow, d.minutes)
                Sync.changed(c)
                null to "From ${CtlCore.dayShort(tomorrow)}. Today's goal stays."
            }
            CtlCore.Op.STUDY_PAUSE -> {
                val r = routine(d.routine)!!
                DayPlan.setPaused(c, r, d.on, ByWho.PARTNER)
                null to if (d.on) "From now until resumed. Not judged while paused." else "From now"
            }
            CtlCore.Op.LIMIT_PUT -> {
                val l = AppLimit(d.pkg, d.label, d.minutes, ByWho.PARTNER, Clock.ms())
                if (!DayPlan.putLimit(c, l)) CtlCore.Why.FULL to "" else null to "Every day from now; resets at ${Limits.resetText()}"
            }
            CtlCore.Op.LIMIT_DEL -> { DayPlan.removeLimit(c, d.pkg, ByWho.PARTNER); null to "Now" }
            CtlCore.Op.WINDOW_PUT -> {
                val w = d.window!!.copy(apps = d.window.apps.filter { !Locks.never(c, it.pkg) }, by = ByWho.PARTNER, setAt = Clock.ms())
                if (!DayPlan.putWindow(c, w)) CtlCore.Why.FULL to "" else null to "Every week, from now"
            }
            CtlCore.Op.WINDOW_DEL -> { DayPlan.removeWindow(c, d.id, ByWho.PARTNER); null to "Now" }
            CtlCore.Op.EXC_EXAM -> {
                val m = day(d.morning)!!
                Rules.examFromPartner(c, m, d.min, CtlCore.cleanReason(e.reason))
                null to "${CtlCore.nightText(m, today)} only: ${if (Night.examStart(c, m)) "study until ${Night.fmtMin(d.min)}" else RulesCore.EXAM_LATE}, no Quick Peek, no alarm or college check that morning. Ends ${Night.fmtDayTime(Night.autoEnd(c, m))}."
            }
            CtlCore.Op.EXC_OUT -> {
                val before = Excuses.routines(c, today)
                Excuses.setToday(c, if (d.kind == CtlCore.Out.SICK) ExcuseReason.SICK else ExcuseReason.OUT, before + RoutineId.entries.filter { !Excuses.done(c, it, today) })
                null to "Today only, until ${Limits.resetText()}. Today's routines aren't judged; ones already counted stay."
            }
            CtlCore.Op.EXC_EXTRA -> {
                Limits.addExtra(c, d.pkg, d.minutes)
                Enforcer.apply(c)
                Sync.changed(c)
                null to "Today only, until ${Limits.resetText()}"
            }
            CtlCore.Op.UNLOCK -> {
                val until = Rules.partnerUnlock(c, d.minutes, CtlCore.cleanReason(e.reason))
                null to "Now until ${Night.fmtTime(until)}; locks come back after"
            }
            else -> CtlCore.Why.INVALID to ""
        }
    }

    // ============================== owner: what the partner sees ==============================

    @Volatile private var appsCache: Pair<Long, List<AppMode>>? = null

    /** Apps with a launcher icon (except de-doom and never-locked apps), with their labels; kept 10 minutes. */
    private fun launcherApps(c: Context): List<AppMode> {
        val now = android.os.SystemClock.elapsedRealtime()
        appsCache?.takeIf { now - it.first < 10 * 60_000L }?.let { return it.second }
        val list = runCatching {
            val pm = c.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName }.distinct()
                .filter { it != c.packageName && !Locks.never(c, it) }
                .map { AppMode(it, label = Limits.appLabel(c, it)) }
                .sortedBy { it.label.lowercase() }
        }.getOrDefault(emptyList())
        appsCache = now to list
        return list
    }

    /** The app list for the partner's pickers, within a size (apps with a rule first): only apps whose rules they may set. */
    private fun appsFor(c: Context, locks: AppLockConsent?): List<AppMode> {
        locks ?: return emptyList()
        val all = launcherApps(c).filter { locks.all || it.pkg in locks.apps }.map { it.copy(mode = Locks.chosenMode(c, it.pkg).name) }
        val sorted = all.sortedWith(compareBy<AppMode>({ it.mode == LockMode.OFF.name }, { it.label.lowercase() }))
        var bytes = 0
        return sorted.takeWhile { bytes += it.pkg.length + it.label.length + 24; bytes <= 7_000 }
    }

    /**
     * What goes in [Wire.ctl]: my choice for every area, and my settings for the areas allowed (nothing else).
     * App names only as far as "Allow app locks" goes, except in Extra app time (apps with a limit today).
     */
    fun offer(c: Context): CtlOffer? {
        link(c) ?: return null
        val locks = AppLockShare.active(c)
        val perms = perms(c)
        fun on(a: Area) = CtlCore.level(perms, a) != Level.OFF
        fun rules(pkg: String) = locks != null && (locks.all || pkg in locks.apps)
        val rows = CtlCore.rows(myPerms(c), locks != null)
        if (perms.isEmpty()) return CtlOffer(rows)
        val today = Rules.activityDay()
        val night = if (on(Area.NIGHT)) runCatching {
            val m = NightShare.tonight(c)
            val locked = (Store.softApps(c).map { AppMode(it, LockMode.SOFT.name, Limits.appLabel(c, it)) } +
                Store.hardApps(c).map { AppMode(it, LockMode.HARD.name, Limits.appLabel(c, it)) }).filter { rules(it.pkg) && Locks.canOpen(c, it.pkg) }.sortedBy { it.label.lowercase() }
            NightView(
                sentRamp(c), Store.rampStart(c).toString(), if (Store.nightDays(c) != null) 0 else Night.rampWeek(c, m), locked, Store.noAlarmUnlockMin(c), Store.nightEndMin(c), endEdit = true, appsOff = locks == null,
                days = Night.weekStarts(c, m), movingTo = Night.movingTo(c, m) ?: -1,
            )
        }.getOrNull() else null
        val alarms = if (on(Area.ALARMS)) {
            val can = UserAlarms.can(c)
            val wake = UserAlarms.wake(c)
            val now = Night.now()
            AlarmsView(
                UserAlarms.list(c), Alarms.on(c), can.exact, can.notify, can.fullScreen,
                wakeMin = wake.min, wakeDays = wake.days.sorted(),
                wakeOff = (0L..7L).map { now.toLocalDate().plusDays(it) }.filter { d ->
                    d.dayOfWeek.value in wake.days && (!Night.isAlarmDay(c, d) || Store.wakeDoneAt(c, d) != null || Night.wakeOf(c, d).min != wake.min)
                }.map { it.toString() },
            )
        } else null
        val workout = if (on(Area.WORKOUT)) runCatching {
            WorkoutView(
                Workout.plan(c), Workout.nextPlan(c), Schedule.groups(c, RoutineId.WORKOUT),
                DayPlan.onces(c).filter { it.routine == RoutineId.WORKOUT.key && it.day >= today.toString() },
                Workout.week(c, today), Workout.done(c, today),
            )
        }.getOrNull() else null
        val study = if (on(Area.STUDY)) StudyView(
            Study.goalMin(c), Study.nextGoal(c), Schedule.groups(c, RoutineId.STUDY), Schedule.groups(c, RoutineId.SCHOOL),
            DayPlan.paused(c, RoutineId.STUDY) != null, DayPlan.paused(c, RoutineId.SCHOOL) != null,
            if (College.configured(c) || Db.int(c, "college_min", -1) >= 0) College.startMin(c) else -1,
        ) else null
        val limits = if (on(Area.LIMITS)) LimitsView(DayPlan.limits(c).filter { rules(it.pkg) }, DayPlan.windows(c).filter { w -> w.apps.all { rules(it.pkg) } }) else null
        val exceptions = if (on(Area.EXCEPTIONS)) runCatching {
            val tonight = NightShare.tonight(c)
            ExceptionsView(
                Rules.requests(c).filter { it.kind == RKind.EXAM && it.status == RStatus.APPROVED && it.day >= tonight.toString() }
                    .map { ExamNight(it.day, it.cutoffMin) },
                Rules.excusedOn(c, today).map { it.key },
                DayPlan.onces(c).filter { it.day >= today.toString() },
                Limits.rows(c).map { AppMode(it.pkg, label = it.label) },
            )
        }.getOrNull() else null
        return CtlOffer(
            perms = rows,
            view = CtlView(
                night = night,
                bed = if (on(Area.BEDTIME)) Schedule.groups(c, RoutineId.SLEEP) else null,
                alarms = alarms,
                workout = workout,
                study = study,
                limits = limits,
                exceptions = exceptions,
                unlockUntil = if (on(Area.UNLOCK)) Rules.sosUntil(c) else -1,
                apps = if (on(Area.NIGHT) || on(Area.LIMITS)) appsFor(c, locks) else emptyList(),
            ),
        )
    }

    // ============================== manager: my changes to the partner's phone ==============================

    fun sent(c: Context): List<SentCtl> = Db.getList(c, K_SENT, SentCtl.serializer())

    /** This link's changes, newest first. */
    fun sentHere(c: Context): List<SentCtl> {
        val l = link(c) ?: return emptyList()
        return sent(c).filter { it.link == l }.sortedByDescending { it.edit.at }
    }

    /** What goes in [Wire.ctlEdits]. */
    fun toSend(c: Context): List<CtlEdit> = CtlCore.toSend(sent(c), link(c), Clock.ms())

    /** What the partner allows me, from their newest state; null when their phone doesn't support it yet. */
    fun partnerOffer(c: Context, w: Wire? = Sync.partner(c)): CtlOffer? = w?.ctl

    /**
     * Sends a change to the partner's phone, under the access their phone sent. Null when they don't allow it
     * (nothing is sent). [reason] is required by the screens and shown on their phone. The same change still
     * unanswered is returned as it is: a second tap never sends a copy.
     */
    fun send(c: Context, op: String, d: CtlData, reason: String): SentCtl? {
        val l = link(c) ?: return null
        val a = CtlCore.areaOf(op) ?: return null
        val p = partnerOffer(c)?.let { CtlCore.perms(it.perms)[a.key] } ?: return null
        if (op == CtlCore.Op.NIGHT_APPS && partnerOffer(c)?.view?.night?.appsOff == true) return null
        CtlCore.sameOpen(sentHere(c), op, d, Clock.ms())?.takeIf { it.edit.epoch == p.epoch }?.let { return it }
        val e = CtlEdit(Db.newId(12), a.key, p.epoch, Clock.ms(), op, d, CtlCore.cleanReason(reason))
        val today = Rules.activityDay()
        val what = CtlCore.what(op, d, today, Night::fromMillis)
        val s = SentCtl(e, l, what)
        Db.update(c, K_SENT, SentCtl.serializer()) { (it + s).takeLast(80) }
        hist(c, CtlHist(l, e.id, e.at, CtlCore.Dir.OUT, a.key, what, e.reason, CtlCore.applies(op, d, today, Night.now())))
        Store.log(c, "CTL_SENT", "You sent ${Roles.PARTNER_MID} a change: $what" + reasonText(e.reason))
        bump()
        Sync.changed(c)
        return s
    }

    /**
     * Unlink: waiting changes, answers and my changes belonged to that link. History stays, per link, and so do my
     * choices under Permissions: they count for the same code only ([myPerms]), so an Off is still Off after linking
     * with it again. A pause of theirs ends: nobody could resume it any more.
     */
    fun forget(c: Context) {
        Db.setList(c, K_PENDING, PendingCtl.serializer(), emptyList())
        Db.setList(c, K_ACKS, CtlAckRec.serializer(), emptyList())
        val open = sent(c).filter { it.open }
        for (s in open) histStatus(c, s.edit.id, CtlCore.Dir.OUT, CtlCore.St.REJ, CtlCore.Why.UNLINKED, "")
        Db.setList(c, K_SENT, SentCtl.serializer(), emptyList())
        Db.setObj(c, K_OWN, ownSer, null)
        for (r in RoutineId.entries) if (DayPlan.paused(c, r)?.by == ByWho.PARTNER) DayPlan.setPaused(c, r, on = false)
        bump()
    }
}
