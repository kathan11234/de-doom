package com.dedoom.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val JsonCfg = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
    explicitNulls = false
}

@Serializable
data class Profile(val id: String, val name: String, val phone: String = "")

// ---------------- penalties ----------------

enum class PType(val title: String) {
    BLOCK_CONTACT("Calls with a contact blocked"),
    NO_CALLS_TO_PARTNER("No calls to partner"),
    APP_LIMIT("App limited per day"),
    APP_LOCK("App locked"),
    GAMES_LOCK("All games locked"),
    EARLIER_CUTOFF("Earlier bedtime"),
    EXTRA_WORKOUT("Double workout"),
}

@Serializable
data class PenaltyOption(
    val id: String,
    val type: PType,
    val label: String,
    val pkg: String = "",
    val number: String = "",
    val minutes: Int = 0,
)

@Serializable
data class ActivePenalty(
    val id: String,
    val breakId: String,
    val option: PenaltyOption,
    val pickedAt: Long,
    val from: Long = 0,
    val until: Long = 0,
    val accepted: Boolean = false,
    val endedEarlyAt: Long = 0,
    /** 0.6.1: when the pick reached this phone; the hour before it starts by itself counts from here (0: from [pickedAt]). */
    val gotAt: Long = 0,
    /** 0.6.1: when it really went on here. [from] can lie in the past: a sleeping phone starts it late. 0: at [from]. */
    val onAt: Long = 0,
    /** 0.6.1: an "Earlier bedtime" moves only the night that ends on this morning (empty: started before 0.6.1). */
    val night: String = "",
) {
    /** When it starts by itself if it isn't accepted first. */
    fun autoAt() = (if (gotAt > 0) gotAt else pickedAt) + Penalties.AUTO_ACCEPT_MS
    fun activeAt(t: Long) = accepted && endedEarlyAt == 0L && t in from until until
}

// ---------------- rules and breaks ----------------

enum class Rule(val title: String) {
    WAKE("Wake check"),
    COLLEGE("At college on time"),
    WORKOUT("Workout"),
    STUDY("Study"),
    CUTOFF("Night cutoff"),
    APP_OFF("App turned off"),
}

enum class BStatus(val title: String) {
    PRACTICE("Practice week: no penalty"),
    OPEN("Waiting for partner to pick penalties"),
    ON_HOLD("On hold: waiting for a sick-day answer"),
    APPEALED("Appealed: waiting for partner"),
    DENIED("Appeal denied: partner picks 3"),
    PENALIZED("Penalties picked"),
    CANCELLED("Cancelled"),
    SKIPPED("Skip pass used"),
}

@Serializable
data class Break(
    val id: String,
    val day: String,
    val rule: Rule,
    val at: Long,
    val detail: String = "",
    val status: BStatus = BStatus.OPEN,
    val needed: Int = 2,
    val appeal: String = "",
    val appealAt: Long = 0,
    val holdFor: String = "",
    /** 0.6.1, while [BStatus.ON_HOLD]: what it was before the sick-day request, put back after a no. */
    val heldStatus: BStatus? = null,
    /** 0.6.1: the partner chose "No penalty this time" ([BStatus.PENALIZED] with no penalty; the streak stays lost). */
    val waived: Boolean = false,
    /** 0.6.1: the partner's pick made at this time had nothing left on the list, so they are asked again. */
    val repick: Long = 0,
)

// ---------------- requests ----------------

enum class RKind(val title: String) { SICK("Sick day"), UNLOCK("Emergency unlock"), EXAM("Exam night") }

/** Generic role text: no one's own name is shown on Today, lock screens or partner reviews. */
object Roles {
    /** Starts a sentence. */
    const val PARTNER = "Your partner"
    /** Inside a sentence. */
    const val PARTNER_MID = "your partner"
}

enum class RStatus { AUTO, PENDING, APPROVED, DENIED }

@Serializable
data class Request(
    val id: String,
    val kind: RKind,
    val at: Long,
    val reason: String,
    val day: String = "",
    val minutes: Int = 0,
    /** Emergency unlock that opened straight away (judged later). */
    val instant: Boolean = false,
    val status: RStatus = RStatus.PENDING,
    val decidedAt: Long = 0,
    /** Exam night: bedtime chosen by the partner, minutes after midnight. */
    val cutoffMin: Int = -1,
    /**
     * Set on a request for more time (kind UNLOCK, never [instant]): the app's package whose daily
     * limit is used up, or [MORE_NIGHT] for the night and study locks. It stays pending, and the lock
     * stays on, until the partner approves. Kept on the UNLOCK kind (a new kind would make older
     * versions drop the whole update); they show it as an unlock that needs approval.
     */
    val more: String = "",
    /** App name for a more-time request, shown to both sides. */
    val label: String = "",
    /** 0.6.1: more time approved only after its day or night was over, so nothing opened. */
    val late: Boolean = false,
    /** 0.6.2: an exam night approved too late for its night (its time had passed, or the lock was over), which kept its own times. */
    val begun: Boolean = false,
) {
    val isMoreTime get() = kind == RKind.UNLOCK && more.isNotEmpty() && !instant

    companion object {
        const val MORE_NIGHT = "*night"
    }
}

// ---------------- what the partner does about my things ----------------

@Serializable
data class Decision(val targetId: String, val approve: Boolean, val at: Long, val cutoffMin: Int = -1)

/** What the partner picked for a break. No [optionIds]: "No penalty this time" (before 0.6.1 a phone ignores that one). */
@Serializable
data class Pick(val breakId: String, val optionIds: List<String>, val at: Long)

@Serializable
data class EndEarly(val penaltyId: String, val at: Long)

/** Extra time the partner gives: night and study locks open for [minutes] from [at] (never penalties). */
@Serializable
data class Grant(val id: String, val minutes: Int, val at: Long)

@Serializable
/** The partner reports a break the app couldn't see (e.g. the app was off or uninstalled). */
data class Flag(val id: String, val day: String, val note: String, val at: Long, val rule: Rule = Rule.APP_OFF)

// ---------------- day summary ----------------

@Serializable
data class DayResult(
    val day: String,
    val wake: String = "",
    val college: String = "",
    val workout: String = "",
    val study: String = "",
    val sick: Boolean = false,
    val exam: Boolean = false,
)

@Serializable
data class FitnessEntry(val month: String, val pushups: Int = 0, val squats: Int = 0, val jogMin: Int = 0)

@Serializable
data class Live(
    val night: Boolean = false,
    val passesUsed: Int = 0,
    val studying: Boolean = false,
    val workoutDone: Boolean = false,
    val studyDone: Boolean = false,
    val wake: String = "",
    val college: String = "",
    val workoutText: String = "",
    val studyMin: Int = 0,
    val penaltiesOn: Int = 0,
)

/** Everything one phone tells the other. Sent encrypted as a whole every time. */
@Serializable
data class Wire(
    val v: Int = 1,
    val from: Profile,
    val ts: Long,
    val guardOn: Boolean = true,
    val streak: Int = 0,
    val live: Live = Live(),
    val days: List<DayResult> = emptyList(),
    val options: List<PenaltyOption> = emptyList(),
    val breaks: List<Break> = emptyList(),
    val requests: List<Request> = emptyList(),
    val penalties: List<ActivePenalty> = emptyList(),
    val decisions: List<Decision> = emptyList(),
    val picks: List<Pick> = emptyList(),
    val endEarly: List<EndEarly> = emptyList(),
    val grants: List<Grant> = emptyList(),
    val flags: List<Flag> = emptyList(),
    val fitness: List<FitnessEntry> = emptyList(),
    val overrides: List<Long> = emptyList(),
    val milestone: Int = 0,
    val plan: WorkoutPlan? = null,
    val unlockUntil: Long = 0,
    val examTonight: Int = -1,
    /** 0.3.9: the routines this phone chose to share (keys), and how each went on each day. Empty unless chosen. */
    val sharing: List<String> = emptyList(),
    val routines: List<SharedRoutine> = emptyList(),
    /** 0.3.11: daily totals while this phone shares app time (AppShare), as phones before 0.6.0 read them. */
    val appTime: AppTimeShare? = null,
    /** 0.4.1: this phone's Activity and Logs entries for the partner (LogShareCore.kt): the last week, this link only. */
    val logs: List<SharedLog> = emptyList(),
    /** App locks this phone allows the partner to change (LockShareCore.kt); absent unless allowed. */
    val locks: LockGrant? = null,
    /** This phone's changes to the partner's app locks, until the partner's phone answers them. */
    val lockEdits: List<LockEdit> = emptyList(),
    /** This phone's answers to the partner's changes to its app locks. */
    val lockAcks: List<LockAck> = emptyList(),
    /** This phone's Night Lock tonight (NightShareCore.kt), so the partner can see and change it. */
    val nightNow: NightNow? = null,
    /** Build 61: what this phone lets the partner manage, and its settings for those areas (ControlsCore.kt). */
    val ctl: CtlOffer? = null,
    /** This phone's changes to the partner's phone (partner controls), until answered. */
    val ctlEdits: List<CtlEdit> = emptyList(),
    /** This phone's answers to the partner's changes. */
    val ctlAcks: List<CtlAck> = emptyList(),
    /** 0.6.0: app-time history (AppHistoryCore.kt). [histV]: this phone reads and answers it. */
    val histV: Int = 0,
    /** This phone's days for the partner, a page at a time; absent while sharing is off. */
    val hist: HistPage? = null,
    /** How much of the partner's days this phone has. */
    val histAck: HistAck? = null,
    /** 0.6.1: when this phone's practice week ends (0: not sent, or not started). */
    val practiceUntil: Long = 0,
    /** 0.6.1: proves the sender's account to this partner (PartnerId.kt); absent while signed out. */
    val who: LinkWho? = null,
    /** 0.6.1: the sending phone, scrambled per link, the same after a reinstall ([Link.phoneId]). */
    val dev: String = "",
    /** This phone's last unlock, only while Partner link › Share my phone unlocks is on ([UnlockShare]). */
    val unlock: LastUnlock? = null,
    /** This phone's battery, 0 to 100, for the partner's dashboard; -1: not sent (older phones) or not known. */
    val battery: Int = -1,
)

// ---------------- workouts ----------------

enum class WType(val title: String, val unit: String) {
    PUSHUPS("Push-ups", "reps"),
    SQUATS("Squats", "reps"),
    JOG("Jog", "min"),
    ROPE("Rope skipping", "skips"),
    PLANK("Plank", "sec"),
    /** Build 67: counted all day by the step sensor, no session. */
    STEPS("Steps", "steps"),
}

@Serializable
/**
 * [ramp]: the minimum per week (penalty if missed), per set. [stretch]: the no-penalty goal per week.
 * [sets]: how many sets a day (build 61); the day's minimum is [sets] × that week's [ramp]. 1 before build 61.
 */
data class WItem(val type: WType, val ramp: List<Int>, val stretch: List<Int> = emptyList(), val sets: Int = 1)

@Serializable
data class WorkoutPlan(val all: Boolean = false, val items: List<WItem>)
