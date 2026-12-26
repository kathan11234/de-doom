package com.dedoom.app

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Partner controls. Plain Kotlin (no Android), unit-tested in ControlsCoreTest.
 *
 * Linking is enough: each linked phone (the manager) may change the other's (the owner's) settings directly,
 * every change with a reason. The owner may still choose, per [Area], Ask me first or Off. The choices go out
 * in the owner's state as [CtlPerm]s; an area with no row is Change directly under [DEFAULT_EPOCH], and Off is
 * a row of its own. Turning an area on again gives it a new [CtlPerm.epoch], so a change queued before access
 * was turned off (and on again) is refused ([Why.REVOKED]), as is any change for an area that is Off now
 * ([Why.NO_ACCESS]).
 *
 * The manager's change is a [CtlEdit], kept in its state and sent with every state until the owner's phone
 * answers it with a final [CtlAck] (applied, declined or refused), as partner app locks and Night Lock edits
 * do. The owner's phone judges each edit once ([judge]): Change directly applies it at once; Ask me first holds
 * it (answered [St.WAIT]) until the owner approves or declines it; anything not allowed is refused with a
 * reason. An approval is judged again ([approve]), so access turned off meanwhile still refuses it. Turning an
 * area off refuses everything still waiting in it ([revoke]); unlinking forgets every edit and answer.
 *
 * New Night Lock cutoffs (weekly plan, one night, an exam night) may only be from 9:00 pm through 9:00 am
 * ([CutoffWindow]), on either phone; a time saved earlier outside that window stays as it is.
 */

/** What a partner may manage. [key] is stored and sent. */
enum class Area(val key: String, val title: String) {
    NIGHT("night", "Night Lock"),
    BEDTIME("bedtime", "Bedtime & wake"),
    ALARMS("alarms", "Alarms"),
    WORKOUT("workout", "Workout plans"),
    STUDY("study", "Study & school"),
    LIMITS("limits", "App limits"),
    EXCEPTIONS("exceptions", "Exceptions"),
    UNLOCK("unlock", "Emergency Unlock"),
    ;

    companion object {
        fun of(key: String): Area? = entries.firstOrNull { it.key == key }
    }
}

enum class Level(val key: String, val title: String) {
    OFF("off", "Off"),
    ASK("ask", "Ask first"),
    DIRECT("direct", "Direct"),
    ;

    companion object {
        fun of(key: String?): Level = entries.firstOrNull { it.key == key } ?: OFF
    }
}

/** One area the owner allows, as its state sends it. [at]: when the owner last changed it (owner's clock). */
@Serializable
data class CtlPerm(
    @SerialName("a") val area: String,
    @SerialName("l") val level: String,
    @SerialName("e") val epoch: String,
    @SerialName("t") val at: Long = 0,
)

/** An app and a rule for it: a Night Lock rule ([LockMode] name), or just the app (lock windows). */
@Serializable
data class AppMode(@SerialName("p") val pkg: String, @SerialName("m") val mode: String = "", @SerialName("l") val label: String = "")

/** What one change carries; each [Op] reads only its own fields. */
@Serializable
data class CtlData(
    /** A night: the morning it ends on (yyyy-MM-dd). */
    val morning: String = "",
    /** A day (the activity day, yyyy-MM-dd). */
    val day: String = "",
    /** Tonight's start (epoch ms). */
    val start: Long = 0,
    /** A time of day (minutes after midnight), or -1. */
    val min: Int = -1,
    /** A length of time in minutes (extra app time, unlock, study goal, daily limit). */
    val minutes: Int = 0,
    val on: Boolean = false,
    /** The older weekly plan (a start for each week), from phones before build 75. */
    val ramp: List<Int> = emptyList(),
    /** Build 75: the weekly plan as Mon–Fri and Sat–Sun starts ([NightDays]). */
    val days: List<Int> = emptyList(),
    val apps: List<AppMode> = emptyList(),
    val routine: String = "",
    val groups: List<DayGroup> = emptyList(),
    val alarm: UserAlarm? = null,
    val id: String = "",
    val plan: WorkoutPlan? = null,
    val item: WItem? = null,
    val kind: String = "",
    val pkg: String = "",
    val label: String = "",
    val window: LockWindow? = null,
)

/** A partner's change to this phone, in the manager's state until answered. [at]: the manager's clock. */
@Serializable
data class CtlEdit(
    val id: String,
    val area: String,
    val epoch: String,
    val at: Long,
    val op: String,
    val d: CtlData = CtlData(),
    val reason: String = "",
)

/** The owner's answer. [st]: [St]; [why]: [Why] when refused; [applies]: when it applies, as the owner's phone sees it. */
@Serializable
data class CtlAck(val id: String, val at: Long, val st: String, val why: String = "", val applies: String = "")

/** An edit as the manager's phone keeps it. */
@Serializable
data class SentCtl(
    val edit: CtlEdit,
    val link: String,
    val what: String,
    val ack: CtlAck? = null,
    /** Ended without a final answer ([Why]). */
    val gone: String = "",
    val doneAt: Long = 0,
) {
    val open get() = gone.isEmpty() && (ack == null || ack.st == CtlCore.St.WAIT)
}

/** The owner's record of one answer, for the link it came from. */
@Serializable
data class CtlAckRec(val link: String, val ack: CtlAck)

/** A change waiting for the owner's approval. [at]: when it arrived (owner's clock). */
@Serializable
data class PendingCtl(val link: String, val edit: CtlEdit, val at: Long)

/** One line of history: who changed what, why, and when it applies. */
@Serializable
data class CtlHist(
    val link: String,
    val id: String,
    val at: Long,
    /** [CtlCore.Dir]: a change to this phone, or one this phone made to the partner's. */
    val dir: String,
    val area: String,
    val what: String,
    val reason: String = "",
    val applies: String = "",
    val st: String = "",
    val why: String = "",
)

/** Owner's permissions for one link. */
@Serializable
data class CtlPermsRec(val link: String, val perms: List<CtlPerm> = emptyList())

/** What the owner's state carries for partner controls. Only granted areas have a view. */
@Serializable
data class CtlOffer(
    val perms: List<CtlPerm> = emptyList(),
    val view: CtlView = CtlView(),
)

/** The owner's current settings, for the areas the partner may manage (null otherwise). */
@Serializable
data class CtlView(
    val night: NightView? = null,
    val bed: List<DayGroup>? = null,
    val alarms: AlarmsView? = null,
    val workout: WorkoutView? = null,
    val study: StudyView? = null,
    val limits: LimitsView? = null,
    val exceptions: ExceptionsView? = null,
    /** Emergency Unlock: open until (epoch ms), 0: none. */
    val unlockUntil: Long = -1,
    /** Apps on the owner's phone (for the app pickers), within a size limit; sent with Night Lock or App limits. */
    val apps: List<AppMode> = emptyList(),
)

@Serializable
data class NightView(
    /** The older weekly plan. With Mon–Fri and Sat–Sun starts saved ([days]) only tonight's, for older phones. */
    val ramp: List<Int>,
    val rampStart: String,
    /** The week of the ramp tonight (0-based). */
    val week: Int = 0,
    /** Apps with a Night Lock rule of their own ([AppMode.mode] = [LockMode] name). */
    val locked: List<AppMode> = emptyList(),
    /** The morning unlock on days without an alarm (minutes after midnight): shown, never changed. */
    val noAlarmUnlock: Int = 9 * 60,
    /** Build 62: "Lock ends at", every morning (minutes after midnight), -1: not set (older phones send none). */
    val end: Int = -1,
    /** Build 63: this phone takes [CtlCore.Op.NIGHT_END] (older phones send none: the end is shown, never changed). */
    val endEdit: Boolean = false,
    /** 0.6.1: "Allow app locks" is off on this phone, so [CtlCore.Op.NIGHT_APPS] is refused and [locked] is empty. */
    val appsOff: Boolean = false,
    /** Build 75: the Mon–Fri and Sat–Sun starts as they are now ([NightDays]); empty: an older phone, which can't take them. */
    val days: List<Int> = emptyList(),
    /** Those starts aren't saved yet: [ramp] goes on and still moves to this start (minutes after midnight); -1: it doesn't. */
    val movingTo: Int = -1,
)

@Serializable
data class AlarmsView(
    val list: List<UserAlarm> = emptyList(),
    /** The Alarms switch on the owner's phone: off, nothing rings. */
    val on: Boolean = false,
    /** Android's exact alarm permission ("Alarms & reminders"). */
    val exact: Boolean = true,
    /** Android may show notifications (the ringing screen comes with one). */
    val notify: Boolean = true,
    /** Android may show the full-screen ringing screen. */
    val fullScreen: Boolean = true,
    /** Build 75: the wake alarm, to see and never to change (minutes after midnight); -1: an older phone, which sends none. */
    val wakeMin: Int = -1,
    /** Its days (1 = Monday … 7 = Sunday). */
    val wakeDays: List<Int> = emptyList(),
    /** The next days (yyyy-MM-dd) of those it won't ring on: an exam night before it, or its wake check already done. */
    val wakeOff: List<String> = emptyList(),
)

@Serializable
data class WorkoutView(
    val plan: WorkoutPlan,
    /** A plan that starts on a later day, if any. */
    val next: PlanFrom? = null,
    val groups: List<DayGroup> = emptyList(),
    /** One-off changes from today on. */
    val once: List<RoutineOnce> = emptyList(),
    /** The ramp week today (0-based). */
    val week: Int = 0,
    val doneToday: Boolean = false,
)

@Serializable
data class StudyView(
    val goal: Int,
    val nextGoal: GoalFrom? = null,
    val study: List<DayGroup> = emptyList(),
    val school: List<DayGroup> = emptyList(),
    val pausedStudy: Boolean = false,
    val pausedSchool: Boolean = false,
    val collegeMin: Int = -1,
)

@Serializable
data class LimitsView(val limits: List<AppLimit> = emptyList(), val windows: List<LockWindow> = emptyList())

@Serializable
data class ExceptionsView(
    /** Exam nights approved from tonight on: (morning, cutoff minutes). */
    val exams: List<ExamNight> = emptyList(),
    /** Routines excused today (keys). */
    val excusedToday: List<String> = emptyList(),
    val once: List<RoutineOnce> = emptyList(),
    /** Apps with a daily limit today, for Extra app time. */
    val limited: List<AppMode> = emptyList(),
)

@Serializable
data class ExamNight(val morning: String, val cutoff: Int)

object CtlCore {
    /** Answer states. */
    object St {
        const val WAIT = "wait"
        const val OK = "ok"
        const val NO = "no"
        const val REJ = "rej"
    }

    /** History direction. */
    object Dir {
        /** A change to this phone. */
        const val IN = "in"
        /** A change this phone made to the partner's. */
        const val OUT = "out"
        /** The owner's own choice (permissions, approvals). */
        const val SELF = "self"
    }

    object Why {
        const val NO_ACCESS = "no_access"
        const val REVOKED = "revoked"
        const val EXPIRED = "expired"
        const val INVALID = "invalid"
        const val CUTOFF = "cutoff_range"
        const val LOCKED = "locked_now"
        const val COMPLETES = "would_complete"
        const val DONE = "already_done"
        const val NO_LIMIT = "no_limit"
        const val STALE = "stale"
        const val OLDER = "older"
        const val JUDGED = "judged"
        const val PERMISSION = "android_permission"
        const val FULL = "full"
        const val UNLINKED = "unlinked"
        const val NEVER = "never_locked"
        /** Build 62: a start at or after the owner's Night Lock end, or Turn on now after this morning's end. */
        const val AFTER_END = "after_end"
        /** Build 63: an end time outside 4:00 am to 12:00 pm. */
        const val END_RANGE = "end_range"
        /** Build 63: an end time at or before a start it would apply to. */
        const val END_BEFORE_START = "end_before_start"
    }

    /** The changes each area allows. */
    object Op {
        const val NIGHT_TONIGHT = "night.tonight"
        const val NIGHT_ON = "night.on"
        const val NIGHT_OFF = "night.off"
        const val NIGHT_PLAN = "night.plan"
        const val NIGHT_APPS = "night.apps"
        /** Build 63: "Lock ends at" ([CtlData.min], -1 removes it). */
        const val NIGHT_END = "night.end"
        const val BED_GROUPS = "bed.groups"
        const val ALARM_PUT = "alarm.put"
        const val ALARM_DEL = "alarm.del"
        const val ALARM_ON = "alarm.on"
        const val WORKOUT_PLAN = "workout.plan"
        const val WORKOUT_DAYS = "workout.days"
        const val WORKOUT_ONCE = "workout.once"
        const val STUDY_GOAL = "study.goal"
        const val STUDY_DAYS = "study.days"
        const val SCHOOL_DAYS = "school.days"
        const val STUDY_PAUSE = "study.pause"
        const val LIMIT_PUT = "limit.put"
        const val LIMIT_DEL = "limit.del"
        const val WINDOW_PUT = "window.put"
        const val WINDOW_DEL = "window.del"
        const val EXC_EXAM = "exc.exam"
        const val EXC_OUT = "exc.out"
        const val EXC_ONCE = "exc.once"
        const val EXC_EXTRA = "exc.extra"
        const val UNLOCK = "unlock.grant"

        val AREA: Map<String, Area> = mapOf(
            NIGHT_TONIGHT to Area.NIGHT, NIGHT_ON to Area.NIGHT, NIGHT_OFF to Area.NIGHT, NIGHT_PLAN to Area.NIGHT, NIGHT_APPS to Area.NIGHT, NIGHT_END to Area.NIGHT,
            BED_GROUPS to Area.BEDTIME,
            ALARM_PUT to Area.ALARMS, ALARM_DEL to Area.ALARMS, ALARM_ON to Area.ALARMS,
            WORKOUT_PLAN to Area.WORKOUT, WORKOUT_DAYS to Area.WORKOUT, WORKOUT_ONCE to Area.WORKOUT,
            STUDY_GOAL to Area.STUDY, STUDY_DAYS to Area.STUDY, SCHOOL_DAYS to Area.STUDY, STUDY_PAUSE to Area.STUDY,
            LIMIT_PUT to Area.LIMITS, LIMIT_DEL to Area.LIMITS, WINDOW_PUT to Area.LIMITS, WINDOW_DEL to Area.LIMITS,
            EXC_EXAM to Area.EXCEPTIONS, EXC_OUT to Area.EXCEPTIONS, EXC_ONCE to Area.EXCEPTIONS, EXC_EXTRA to Area.EXCEPTIONS,
            UNLOCK to Area.UNLOCK,
        )
    }

    /**
     * The changes to app rules. "Allow app locks" off refuses them all, whatever the areas allow (0.6.1); on for
     * selected apps, only those apps' rules can change. Extra app time ([Op.EXC_EXTRA]) changes no rule.
     */
    val APP_RULES = setOf(Op.NIGHT_APPS, Op.LIMIT_PUT, Op.LIMIT_DEL, Op.WINDOW_PUT, Op.WINDOW_DEL)

    /** Kinds of one-off change ([RoutineOnce.kind], [CtlData.kind]). */
    object Once {
        const val MOVE = "move"
        const val SWAP = "swap"
        const val SKIP = "skip"
    }

    /** Sick day / Out today ([CtlData.kind]). */
    object Out {
        const val SICK = "sick"
        const val OUT = "out"
    }

    /** Most changes are refused when they reach the owner's phone later than this. */
    const val MAX_AGE_MS = 3 * 24 * 3600_000L
    /** Turn on now and an emergency unlock are only for now. */
    const val NOW_MAX_AGE_MS = 3 * 3600_000L
    /** One night's changes. */
    const val NIGHT_MAX_AGE_MS = 24 * 3600_000L
    /** A change waiting for approval ends unanswered after this. */
    const val PENDING_MS = 3 * 24 * 3600_000L
    const val KEEP_ACKS_MS = 14 * 24 * 3600_000L
    const val SEND_ACKS_MS = 3 * 24 * 3600_000L
    const val MAX_SEND = 20
    const val MAX_REASON = 300
    const val KEEP_HIST = 120

    private val ID = Regex("[A-Za-z0-9]{6,40}")
    private val EPOCH = Regex("[A-Za-z0-9]{4,24}")

    fun cleanReason(s: String): String = s.filter { it == '\n' || !it.isISOControl() }.trim().take(MAX_REASON).trim()

    fun areaOf(op: String): Area? = Op.AREA[op]

    fun maxAge(op: String): Long = when (op) {
        Op.NIGHT_ON, Op.UNLOCK -> NOW_MAX_AGE_MS
        Op.NIGHT_TONIGHT, Op.NIGHT_OFF -> NIGHT_MAX_AGE_MS
        else -> MAX_AGE_MS
    }

    /** Access for an area the owner never changed: linking is enough (Change directly). */
    const val DEFAULT_EPOCH = "link"

    fun defaultPerm(a: Area) = CtlPerm(a.key, Level.DIRECT.key, DEFAULT_EPOCH)

    /**
     * The areas the partner may change now, by area key: the owner's row for an area, or Change directly for an
     * area without one. An area turned Off (or a row that can't be read) is absent.
     */
    fun perms(list: List<CtlPerm>): Map<String, CtlPerm> = Area.entries.mapNotNull { a ->
        val row = list.lastOrNull { it.area == a.key }
        val p = row ?: defaultPerm(a)
        p.takeIf { Level.of(it.level) != Level.OFF && EPOCH.matches(it.epoch) && Level.entries.any { l -> l.key == it.level } }
    }.associateBy { it.area }

    /** [perms] while "Allow app locks" is off: App limits has nothing but app rules, so it is Off too. */
    fun withAppRules(perms: Map<String, CtlPerm>, on: Boolean): Map<String, CtlPerm> = if (on) perms else perms - Area.LIMITS.key

    /**
     * The owner's choices as sent: a row for every area, Off ones too. A missing row would read as Change directly
     * on the partner's phone, for an area this phone refuses.
     */
    fun rows(list: List<CtlPerm>, appRules: Boolean): List<CtlPerm> {
        val on = withAppRules(perms(list), appRules)
        return Area.entries.map { a ->
            on[a.key] ?: list.lastOrNull { it.area == a.key }.let { r ->
                CtlPerm(a.key, Level.OFF.key, r?.epoch?.takeIf { EPOCH.matches(it) } ?: DEFAULT_EPOCH, r?.at ?: 0)
            }
        }
    }

    /**
     * Why [e] may not change an app rule, or null (also for every other change). [locks]: "Allow app locks" in
     * force, or null when off. [old]: the apps of the rule it changes or removes now. A change made before app locks
     * were allowed was queued under an earlier choice: refused, also when they are on again.
     */
    fun appRulesWhy(e: CtlEdit, locks: AppLockConsent?, old: List<String> = emptyList()): String? = when {
        e.op !in APP_RULES -> null
        locks == null -> Why.NO_ACCESS
        e.at < locks.at -> Why.REVOKED
        locks.all -> null
        else -> {
            val apps = e.d.apps.map { it.pkg } + e.d.window?.apps.orEmpty().map { it.pkg } + listOf(e.d.pkg).filter { it.isNotEmpty() } + old
            if (apps.all { it in locks.apps }) null else Why.NO_ACCESS
        }
    }

    /** What [e] replaces: the names under which the owner's own changes are noted ([Controls.ownChange]). */
    fun touches(op: String, d: CtlData): List<String> = when (op) {
        Op.NIGHT_PLAN -> listOf(Own.NIGHT_PLAN)
        Op.NIGHT_END -> listOf(Own.NIGHT_END)
        Op.NIGHT_APPS -> d.apps.map { Own.app(it.pkg) }
        Op.BED_GROUPS -> listOf(Own.schedule(RoutineId.SLEEP.key))
        Op.WORKOUT_DAYS -> listOf(Own.schedule(RoutineId.WORKOUT.key))
        Op.STUDY_DAYS -> listOf(Own.schedule(RoutineId.STUDY.key))
        Op.SCHOOL_DAYS -> listOf(Own.schedule(RoutineId.SCHOOL.key))
        Op.ALARM_PUT -> listOfNotNull(d.alarm?.let { Own.alarm(it.id) })
        Op.ALARM_DEL, Op.ALARM_ON -> listOf(Own.alarm(d.id))
        Op.WORKOUT_PLAN -> listOf(Own.WORKOUT_PLAN)
        Op.STUDY_GOAL -> listOf(Own.STUDY_GOAL)
        Op.LIMIT_PUT, Op.LIMIT_DEL -> listOf(Own.limit(d.pkg))
        Op.WINDOW_PUT -> listOfNotNull(d.window?.let { Own.window(it.id) })
        Op.WINDOW_DEL -> listOf(Own.window(d.id))
        else -> emptyList()
    }

    /** Names of what the owner changed themself, for [touches]. */
    object Own {
        const val NIGHT_PLAN = "night.plan"
        const val NIGHT_END = "night.end"
        const val WORKOUT_PLAN = "workout.plan"
        const val STUDY_GOAL = "study.goal"
        fun schedule(routine: String) = "sched:$routine"
        fun app(pkg: String) = "app:$pkg"
        fun alarm(id: String) = "alarm:$id"
        fun limit(pkg: String) = "limit:$pkg"
        fun window(id: String) = "window:$id"
    }

    /** [Why.OLDER] when the owner changed the same thing themself ([own]: name to time) after [e] was made. */
    fun olderWhy(e: CtlEdit, own: Map<String, Long>): String? = if (touches(e.op, e.d).any { (own[it] ?: 0L) > e.at }) Why.OLDER else null

    /** [own] with [name] changed at [now]; ones no queued change can be older than any more go. */
    fun noteOwn(own: Map<String, Long>, name: String, now: Long): Map<String, Long> = own.filterValues { now - it <= MAX_AGE_MS } + (name to now)

    fun level(perms: Map<String, CtlPerm>, a: Area): Level = Level.of(perms[a.key]?.level)

    /**
     * The owner's permissions after setting [a] to [to] at [now]. Off is kept as a row (no row means Change
     * directly); turning it on from Off gets [newEpoch], so changes made under the earlier access are refused;
     * Ask ⇄ Direct keeps the epoch.
     */
    fun setLevel(list: List<CtlPerm>, a: Area, to: Level, newEpoch: String, now: Long): List<CtlPerm> {
        val cur = list.lastOrNull { it.area == a.key } ?: defaultPerm(a)
        val rest = list.filter { it.area != a.key }
        val wasOn = Level.of(cur.level) != Level.OFF && EPOCH.matches(cur.epoch)
        val epoch = if (to == Level.OFF || wasOn) cur.epoch.takeIf { EPOCH.matches(it) } ?: newEpoch else newEpoch
        return (rest + CtlPerm(a.key, to.key, epoch, now)).sortedBy { Area.of(it.area)?.ordinal ?: 99 }
    }

    enum class Action { APPLY, HOLD, REFUSE }

    data class Judged(val edit: CtlEdit, val action: Action, val why: String = "")

    /**
     * Whether one edit may go ahead, before its own checks: allowed now ([level]), under the same access it was
     * made under (epoch), and not too old.
     */
    private fun gate(e: CtlEdit, perms: Map<String, CtlPerm>, now: Long, approving: Boolean): String? {
        val a = Area.of(e.area) ?: return Why.INVALID
        if (areaOf(e.op) != a) return Why.INVALID
        val p = perms[a.key] ?: return Why.NO_ACCESS
        if (Level.of(p.level) == Level.OFF) return Why.NO_ACCESS
        if (p.epoch != e.epoch) return Why.REVOKED
        if (e.at <= 0) return Why.INVALID
        // An approval comes later by design: it may be as old as a pending change may be, except "now" changes.
        val age = if (approving && e.op != Op.NIGHT_ON) PENDING_MS else maxAge(e.op)
        if (now - e.at > age) return Why.EXPIRED
        return null
    }

    /**
     * The owner's answers to [edits] (the partner's newest state), oldest first. [done]: ids already answered
     * (also those waiting for approval); those and repeats get no new answer. [check]: the area's own checks
     * (a cutoff outside 9 pm–9 am, a workout swap that would count as done, an unknown app…): a reason refuses it.
     */
    fun judge(
        edits: List<CtlEdit>,
        done: Set<String>,
        perms: Map<String, CtlPerm>,
        now: Long,
        max: Int = MAX_SEND,
        check: (CtlEdit) -> String?,
    ): List<Judged> {
        val seen = HashSet(done)
        val out = ArrayList<Judged>()
        for (e in edits.withIndex().sortedWith(compareBy({ it.value.at }, { it.index })).map { it.value }) {
            if (!ID.matches(e.id) || !seen.add(e.id)) continue
            if (out.size >= max) break
            val why = gate(e, perms, now, approving = false) ?: runCatching { check(e) }.getOrElse { Why.INVALID }
            out += when {
                why != null -> Judged(e, Action.REFUSE, why)
                level(perms, Area.of(e.area)!!) == Level.DIRECT -> Judged(e, Action.APPLY)
                else -> Judged(e, Action.HOLD)
            }
        }
        return out
    }

    /** The owner approves a waiting change: judged again now (access may have been turned off since). */
    fun approve(e: CtlEdit, perms: Map<String, CtlPerm>, now: Long, check: (CtlEdit) -> String?): Judged {
        val why = gate(e, perms, now, approving = true) ?: runCatching { check(e) }.getOrElse { Why.INVALID }
        return if (why != null) Judged(e, Action.REFUSE, why) else Judged(e, Action.APPLY)
    }

    /** Waiting changes in [a] when it is turned off: each refused. */
    fun revoke(pending: List<PendingCtl>, a: Area?, now: Long) = revoke(pending, now) { a == null || it.area == a.key }

    /** Waiting changes that match [which]: each refused. */
    fun revoke(pending: List<PendingCtl>, now: Long, which: (CtlEdit) -> Boolean): Pair<List<PendingCtl>, List<CtlAckRec>> {
        val (gone, keep) = pending.partition { which(it.edit) }
        return keep to gone.map { CtlAckRec(it.link, CtlAck(it.edit.id, now, St.REJ, Why.REVOKED)) }
    }

    /** Waiting changes older than [PENDING_MS]: they end unanswered. */
    fun expirePending(pending: List<PendingCtl>, now: Long): Pair<List<PendingCtl>, List<CtlAckRec>> {
        val (gone, keep) = pending.partition { now - it.edit.at > PENDING_MS }
        return keep to gone.map { CtlAckRec(it.link, CtlAck(it.edit.id, now, St.REJ, Why.EXPIRED)) }
    }

    // ---------------- manager ----------------

    /** The manager's open edits still sent with each state (this link, not too old), oldest first. */
    fun toSend(sent: List<SentCtl>, link: String?, now: Long, max: Int = MAX_SEND): List<CtlEdit> {
        if (link == null) return emptyList()
        return sent.filter { it.open && it.link == link && now - it.edit.at <= PENDING_MS }
            .sortedBy { it.edit.at }.takeLast(max).map { it.edit }
    }

    /**
     * The manager's edits after an update from the owner. A final answer ends an edit; a waiting one stays open.
     * One whose access is gone ([perms] lacks its area, or has another epoch) can never be applied: it ends as
     * [Why.REVOKED] unless the owner already said why. [perms] null: the owner's phone doesn't support partner
     * controls (an older version); edits then only expire.
     */
    fun resolve(sent: List<SentCtl>, link: String?, acks: List<CtlAck>, perms: Map<String, CtlPerm>?, now: Long): List<SentCtl> {
        val byId = acks.associateBy { it.id }
        return sent.map { s ->
            if (!s.open || s.link != link) return@map s
            val a = byId[s.edit.id]
            when {
                a != null && a.st != St.WAIT -> s.copy(ack = a, doneAt = now)
                perms != null && perms[s.edit.area]?.epoch != s.edit.epoch -> s.copy(ack = a ?: s.ack, gone = Why.REVOKED, doneAt = now)
                now - s.edit.at > PENDING_MS -> s.copy(ack = a ?: s.ack, gone = Why.EXPIRED, doneAt = now)
                a != null && a != s.ack -> s.copy(ack = a)
                else -> s
            }
        }
    }

    /** What a change is about: two open changes with the same target replace each other on the owner's phone. */
    private fun target(op: String, d: CtlData): String = when (op) {
        Op.NIGHT_TONIGHT, Op.NIGHT_ON, Op.NIGHT_OFF -> "tonight:" + d.morning
        Op.NIGHT_APPS -> "apps:" + d.apps.map { it.pkg }.sorted()
        Op.ALARM_PUT, Op.ALARM_ON, Op.ALARM_DEL -> "alarm:" + (d.alarm?.id ?: d.id)
        Op.LIMIT_PUT, Op.LIMIT_DEL -> "limit:" + d.pkg
        Op.WINDOW_PUT, Op.WINDOW_DEL -> "window:" + (d.window?.id ?: d.id)
        Op.WORKOUT_ONCE, Op.EXC_ONCE -> "once:" + d.routine + d.day
        Op.STUDY_PAUSE, Op.EXC_EXTRA -> op + d.routine + d.pkg
        else -> op + d.morning
    }

    /**
     * My unanswered change that already says exactly this, so a second tap sends no copy; null when there is none,
     * when a newer change to the same thing came after it, or when it is too old to be applied any more.
     */
    fun sameOpen(sent: List<SentCtl>, op: String, d: CtlData, now: Long): SentCtl? {
        val t = target(op, d)
        val last = sent.filter { target(it.edit.op, it.edit.d) == t }.maxByOrNull { it.edit.at } ?: return null
        return last.takeIf { it.open && it.edit.op == op && it.edit.d == d && now - it.edit.at <= maxAge(op) }
    }

    /** The rule a picker starts on for an app whose rule is [now]: an open app is picked to be locked. */
    fun startMode(now: String): String = if (now.isEmpty() || now == LockMode.OFF.name) LockMode.HARD.name else now

    /** Answers sent with each state: recent ones, and any whose edit the manager still sends; newest kept. */
    fun acksToSend(acks: List<CtlAckRec>, link: String?, partnerOpen: Set<String>, now: Long, max: Int = 30): List<CtlAck> {
        if (link == null) return emptyList()
        // The newest answer per edit (a waiting one is followed by the final one).
        val newest = LinkedHashMap<String, CtlAck>()
        for (r in acks.filter { it.link == link }.sortedBy { it.ack.at }) newest[r.ack.id] = r.ack
        return newest.values.filter { now - it.at <= SEND_ACKS_MS || it.id in partnerOpen }
            .sortedByDescending { it.at }.take(max).sortedBy { it.at }
    }

    fun keepAcks(acks: List<CtlAckRec>, new: List<CtlAckRec>, now: Long, max: Int = 400): List<CtlAckRec> =
        (acks + new).filter { now - it.ack.at <= KEEP_ACKS_MS }.takeLast(max)

    fun keepHist(h: List<CtlHist>, new: List<CtlHist>): List<CtlHist> {
        val m = LinkedHashMap<String, CtlHist>()
        // One line per change and direction: its newest state.
        for (x in h + new) {
            val k = x.dir + ":" + x.id
            m.remove(k)
            m[k] = x
        }
        return m.values.toList().takeLast(KEEP_HIST)
    }

    /** Where one of the manager's edits stands. */
    enum class State(val title: String) {
        SENDING("Sending"),
        DELIVERING("Waiting for their phone"),
        WAITING("Waiting for approval"),
        APPLIED("Applied"),
        DECLINED("Declined"),
        NOT_APPLIED("Not applied"),
    }

    fun state(s: SentCtl, deliveredUpTo: Long): State {
        val a = s.ack
        return when {
            s.gone.isNotEmpty() -> State.NOT_APPLIED
            a == null -> if (s.edit.at > deliveredUpTo) State.SENDING else State.DELIVERING
            a.st == St.WAIT -> State.WAITING
            a.st == St.OK -> State.APPLIED
            a.st == St.NO -> State.DECLINED
            else -> State.NOT_APPLIED
        }
    }

    /** [Why.STALE] in the words of its [area]: what it was about is gone. */
    private fun stale(area: String) = when (area) {
        Area.ALARMS.key -> "that alarm no longer exists"
        Area.LIMITS.key -> "that limit or lock window no longer exists"
        Area.EXCEPTIONS.key -> "its day had already passed"
        else -> "it was for another night"
    }

    /** Why, said to the manager. [area]: the change's area. */
    fun reason(why: String, area: String = ""): String = when (why) {
        Why.NO_ACCESS -> "they haven't allowed this"
        Why.REVOKED -> "they turned this access off"
        Why.EXPIRED -> "it wasn't answered in time"
        Why.INVALID -> "their phone couldn't read it"
        Why.CUTOFF -> "cutoffs must be from 9:00 pm to 9:00 am"
        Why.AFTER_END -> "it's at or after the time their Night Lock ends"
        Why.END_RANGE -> "the lock can end from 4:00 am to 12:00 pm"
        Why.END_BEFORE_START -> "it's at or before a time their Night Lock starts"
        Why.LOCKED -> "Night Lock is on now"
        Why.COMPLETES -> "it would count today's workout as done"
        Why.DONE -> "that workout is already done"
        Why.NO_LIMIT -> "that app has no daily limit today"
        Why.STALE -> stale(area)
        Why.OLDER -> "a newer change was already applied"
        Why.JUDGED -> "that day was already judged"
        Why.PERMISSION -> "an Android permission is off on their phone"
        Why.FULL -> "they have too many"
        Why.UNLINKED -> "you unlinked"
        Why.NEVER -> "that app is never locked"
        else -> "not applied"
    }

    /** Why, said to the owner. */
    fun ownerReason(why: String, area: String = ""): String = when (why) {
        Why.NO_ACCESS -> "you haven't allowed this"
        Why.REVOKED -> "made before you turned this access off"
        Why.EXPIRED -> "too old"
        Why.INVALID -> "couldn't be read"
        Why.CUTOFF -> "cutoffs must be from 9:00 pm to 9:00 am"
        Why.AFTER_END -> "it's at or after the time your Night Lock ends"
        Why.END_RANGE -> "the lock can end from 4:00 am to 12:00 pm"
        Why.END_BEFORE_START -> "it's at or before a time your Night Lock starts"
        Why.LOCKED -> "Night Lock is on now"
        Why.COMPLETES -> "it would count today's workout as done"
        Why.DONE -> "that workout is already done"
        Why.NO_LIMIT -> "that app has no daily limit today"
        Why.STALE -> stale(area)
        Why.OLDER -> "a newer change was already applied"
        Why.JUDGED -> "that day was already judged"
        Why.PERMISSION -> "an Android permission is off"
        Why.FULL -> "you have too many"
        Why.NEVER -> "that app is never locked"
        else -> "not applied"
    }

    /** Why an end time can't be saved ([NightEnd.check]), as a [Why], or null. */
    fun endWhy(no: NightEnd.No?): String? = when (no) {
        null -> null
        NightEnd.No.Range -> Why.END_RANGE
        is NightEnd.No.Start -> Why.END_BEFORE_START
    }

    // ---------------- words ----------------

    /** "Mon – Fri 9:30 pm, Sat – Sun 10:30 pm". */
    fun nightDaysText(days: List<Int>): String = days.mapIndexed { i, m -> "${NightDays.name(i)} ${SchedCore.fmt(m)}" }.joinToString(", ")

    private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    fun parseDay(s: String): LocalDate? = runCatching { LocalDate.parse(s) }.getOrNull()

    /** "Today", "Tomorrow", "Sat 19 Dec". */
    fun dayText(d: LocalDate, today: LocalDate): String = when (d) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        today.minusDays(1) -> "Yesterday"
        else -> d.format(dayFmt)
    }

    fun dayShort(d: LocalDate): String = d.format(dayFmt)

    /** "Tonight", "Tomorrow night", "Night before Mon 21 Dec" for a night ending on [morning]. */
    fun nightText(morning: LocalDate, today: LocalDate): String = when (morning) {
        today.plusDays(1) -> "Tonight"
        today.plusDays(2) -> "Tomorrow night"
        today -> "Last night"
        else -> "Night before ${morning.format(dayFmt)}"
    }

    private fun lockTitle(mode: String) = when (mode) {
        LockMode.OFF.name -> "Always open"
        LockMode.SOFT.name -> "Quick Peek allowed"
        LockMode.HARD.name -> "Locked at night"
        else -> "Unknown rule"
    }

    private fun appName(a: AppMode) = a.label.ifBlank { a.pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() } }

    fun routineTitle(key: String) = RoutineId.of(key)?.title ?: key

    /** What a change does, in a few words. [fromMs]: epoch ms to local time. */
    fun what(op: String, d: CtlData, today: LocalDate, fromMs: (Long) -> LocalDateTime): String {
        fun time(ms: Long) = fromMs(ms).let { SchedCore.fmt(it.hour * 60 + it.minute) }
        // "today's workout", "the workout on Sat 27 Dec"
        fun whose(s: String, r: String) = parseDay(s).let { d ->
            if (d != null && d in today.minusDays(1)..today.plusDays(1)) "${dayText(d, today).lowercase()}'s $r" else "the $r on ${d?.format(dayFmt) ?: s}"
        }
        return when (op) {
            Op.NIGHT_TONIGHT -> "Night Lock start: ${time(d.start)}, " + (parseDay(d.morning)?.let { nightText(it, today).lowercase() } ?: "one night")
            Op.NIGHT_ON -> "Turn Night Lock on now"
            Op.NIGHT_OFF -> "Turn Night Lock off tonight"
            Op.NIGHT_PLAN -> "Night Lock weekly plan: " + if (NightDays.valid(d.days)) nightDaysText(d.days) else d.ramp.mapIndexed { i, m -> "week ${i + 1}${if (i == d.ramp.size - 1) "+" else ""} ${SchedCore.fmt(m)}" }.joinToString(", ")
            Op.NIGHT_END -> if (d.min >= 0) "Night Lock ends by ${SchedCore.fmt(d.min)} every morning" else "Remove Night Lock's end time"
            Op.NIGHT_APPS -> "Locked apps: " + d.apps.joinToString(", ") { "${appName(it)} ${lockTitle(it.mode).lowercase()}" }
            Op.BED_GROUPS -> "Bedtime & wake: " + SchedCore.summary(d.groups)
            Op.ALARM_PUT -> d.alarm?.let { "Alarm " + UserAlarmCore.text(it, today) + (if (it.label.isNotBlank()) " · ${it.label}" else "") + if (!it.on) " (off)" else "" } ?: "Alarm"
            Op.ALARM_DEL -> "Delete alarm ${d.label}".trim()
            Op.ALARM_ON -> (if (d.on) "Turn on alarm " else "Turn off alarm ") + d.label
            Op.WORKOUT_PLAN -> "Workout: " + (d.plan?.let { WorkoutCore.planText(it, 0) } ?: "")
            Op.WORKOUT_DAYS -> "Workout days: " + SchedCore.summary(d.groups)
            Op.WORKOUT_ONCE, Op.EXC_ONCE -> {
                val r = routineTitle(d.routine.ifEmpty { RoutineId.WORKOUT.key }).lowercase()
                when (d.kind) {
                    Once.MOVE -> "Move ${whose(d.day, r)} to ${SchedCore.fmt(d.min)}"
                    Once.SWAP -> "Swap ${whose(d.day, r)} for " + (d.item?.let { WorkoutCore.itemText(it, 0) } ?: "another")
                    else -> "Skip ${whose(d.day, r)}"
                }
            }
            Op.STUDY_GOAL -> "Study goal: ${d.minutes} min a day"
            Op.STUDY_DAYS -> "Study times: " + SchedCore.summary(d.groups)
            Op.SCHOOL_DAYS -> "School times: " + SchedCore.summary(d.groups)
            Op.STUDY_PAUSE -> (if (d.on) "Pause " else "Resume ") + routineTitle(d.routine).lowercase()
            Op.LIMIT_PUT -> "Daily limit: ${d.label.ifBlank { d.pkg }} ${d.minutes} min"
            Op.LIMIT_DEL -> "Remove ${d.label.ifBlank { d.pkg }}'s daily limit"
            Op.WINDOW_PUT -> d.window?.let { "Lock window: " + WindowCore.text(it) } ?: "Lock window"
            Op.WINDOW_DEL -> "Remove lock window ${d.label}".trim()
            Op.EXC_EXAM -> "Exam night, " + (parseDay(d.morning)?.let { nightText(it, today).lowercase() } ?: "") + ": study until ${SchedCore.fmt(d.min)}"
            Op.EXC_OUT -> if (d.kind == Out.SICK) "Sick day today" else "Out today"
            Op.EXC_EXTRA -> "Extra app time: ${d.label.ifBlank { d.pkg }} +${d.minutes} min"
            Op.UNLOCK -> "Emergency unlock for ${d.minutes} min"
            else -> "Change"
        }
    }

    /**
     * When a change applies, as said before it is applied (the manager's view). The owner's phone sends its
     * own words with the answer ([CtlAck.applies]), which then replace these.
     */
    fun applies(op: String, d: CtlData, today: LocalDate, now: LocalDateTime): String {
        fun day(s: String) = parseDay(s)?.let { dayText(it, today) } ?: s
        return when (op) {
            Op.NIGHT_TONIGHT -> (parseDay(d.morning)?.let { nightText(it, today) } ?: "One night") + " only. The weekly plan stays."
            Op.NIGHT_ON -> "Now, until the morning check"
            Op.NIGHT_OFF -> "Rest of tonight. Back tomorrow night."
            Op.NIGHT_PLAN -> "Every night, from the next one"
            Op.NIGHT_APPS -> "Every night, from now"
            Op.NIGHT_END -> "Every morning, from the next night that hasn't begun"
            Op.WORKOUT_DAYS -> "Every week, from the day after it's applied. Days left out are rest days"
            Op.BED_GROUPS, Op.STUDY_DAYS, Op.SCHOOL_DAYS -> "Every week, from now"
            Op.ALARM_PUT -> d.alarm?.let { a -> UserAlarmCore.next(a, now)?.let { "Next ring: " + dayText(it.toLocalDate(), today) + ", " + SchedCore.fmt(it.hour * 60 + it.minute) } ?: "Won't ring" } ?: ""
            Op.ALARM_DEL -> "Now"
            Op.ALARM_ON -> if (d.on) "From its next ring" else "Now"
            Op.WORKOUT_PLAN -> "Every week, from the day after it's applied"
            Op.WORKOUT_ONCE, Op.EXC_ONCE -> "${day(d.day)} only. The weekly plan stays."
            Op.STUDY_GOAL -> "From the day after it's applied"
            Op.STUDY_PAUSE -> if (d.on) "From now until resumed" else "From now"
            Op.LIMIT_PUT -> "Every day from now; resets at 5:00 am"
            Op.LIMIT_DEL, Op.WINDOW_DEL -> "Now"
            Op.WINDOW_PUT -> "Every week, from now"
            Op.EXC_EXAM -> parseDay(d.morning)?.let { "${nightText(it, today)} only; ends ${dayShort(it)} in the morning" } ?: "One night"
            Op.EXC_OUT, Op.EXC_EXTRA -> "Today only; ends at 5:00 am"
            Op.UNLOCK -> "Now, for ${d.minutes} min"
            else -> ""
        }
    }
}

/**
 * New Night Lock cutoffs: from 9:00 pm through 9:00 am (after midnight included), for the weekly plan and for
 * one night, on either phone. A time saved before this rule stays as it is until it is changed.
 */
object CutoffWindow {
    const val FROM = 21 * 60
    const val TO = 9 * 60
    const val TEXT = "Night Lock can start from 9:00 pm to 9:00 am."

    fun allowed(min: Int): Boolean = min in 0 until 24 * 60 && (min >= FROM || min <= TO)

    /** A weekly plan: every start changed from [old] must be allowed. Starts left as saved always pass. */
    fun planOk(old: List<Int>, new: List<Int>): Boolean =
        new.isNotEmpty() && new.size <= 8 && new.indices.all { i -> new[i] in 0 until 24 * 60 && (allowed(new[i]) || old.getOrNull(i) == new[i]) }

    /** The time of day of [t], for [allowed]. */
    fun minOf(t: LocalDateTime): Int = t.hour * 60 + t.minute
}
