package com.dedoom.app

import kotlinx.serialization.Serializable
import java.time.LocalDate

/*
 * Partner Night Lock control. Plain Kotlin (no Android), unit-tested in NightShareCoreTest.
 *
 * Linked phones can each change the other's Night Lock for one night: set tonight's start time, turn it
 * on now, or turn it off for tonight. Being linked is enough; there is no separate opt-in. As with partner
 * app locks ([LockShareCore]), the phone making the change (the manager) keeps a [NightEdit] in its state,
 * sent again with every state until the other phone (the owner) answers it with a [NightAck]; the manager
 * shows it as Pending until then. The owner's phone applies what [judge] accepts without asking, lists it in
 * Activity and never applies the same edit twice.
 *
 * What an accepted edit does is kept per night as a [NightOver] (a night belongs to the morning it ends on,
 * as in [Night]): a start time that replaces the usual cutoff (and the "earlier bedtime" penalty) for that
 * night, or an off time from which that night has no lock. The newest edit wins: an edit made before the
 * one already applied for that night is refused ([Why.OLDER]). The wake check still ends the night as
 * always; Turn on now after the wake check locks again until the night's usual end (the "Lock ends at" time,
 * or without one noon, or the no-alarm unlock time: [NightEnd]). Workout and study deadlines keep the usual cutoff: a partner turning the lock on early never
 * makes a routine late.
 *
 * Refused: an edit for a night other than the owner's current one ([Why.STALE]), Turn on now delivered more
 * than [ON_MAX_AGE_MS] after it was made and any other edit older than [MAX_AGE_MS] ([Why.EXPIRED]), a start
 * outside that night (noon to noon) or an edit that can't be read ([Why.INVALID]).
 *
 * Since build 59 the manager's screen asks for a reason with each change ([NightEdit.reason]); the owner keeps
 * it with that night's [NightOver] and shows it in full. Edits from older phones have none and still apply
 * ("No reason provided"). The owner may also change its own coming night ([own]): a one-night cutoff or back to
 * the weekly plan, kept in the same [NightOver] list ([NightOver.by] = [By.SELF]), never while the lock is on.
 */

/** A partner's change to this phone's Night Lock, in the manager's state until answered. [at]: the manager's clock. */
@Serializable
data class NightEdit(
    val id: String,
    val at: Long,
    /** [NightShareCore.Act]. */
    val act: String,
    /** The night it is for: the morning it ends on (yyyy-MM-dd). Turn on now goes by the owner's own clock instead. */
    val morning: String = "",
    /** Set start time: the new start (epoch ms). */
    val start: Long = 0,
    /** Why the partner made it, as they typed it (build 59+); empty from older phones. */
    val reason: String = "",
)

/** The owner's phone's answer to one edit. [at]: the owner's clock. [why]: empty when applied. */
@Serializable
data class NightAck(val id: String, val at: Long, val act: String = "", val start: Long = 0, val why: String = "")

/** What partner edits set for one night on the owner's phone. */
@Serializable
data class NightOver(
    val morning: String,
    /** The night's start instead of the usual cutoff (epoch ms); 0: the usual one. */
    val start: Long = 0,
    /** No lock from then until the night ends (epoch ms); 0: none. */
    val off: Long = 0,
    /** The manager's time of the edit that set this ([NightShareCore.Why.OLDER]); the owner's own clock for [By.SELF]. */
    val at: Long = 0,
    /** Who set it ([NightShareCore.By]); empty: the partner (before build 59 only partners could). */
    val by: String = "",
    /** The partner's reason for it; empty: none given (older phones). */
    val reason: String = "",
    /** When this phone applied or set it (its own clock, epoch ms); 0 before build 59. */
    val setAt: Long = 0,
)

/** The owner's tonight, as its state sends it, so the manager's screen shows where it stands. */
@Serializable
data class NightNow(
    /** The night shown: the current one, or the coming one once the last has ended. */
    val morning: String,
    /** When it starts (epoch ms). */
    val start: Long,
    /** Locked right now. */
    val on: Boolean = false,
    /** Turned off for the night from then (epoch ms); 0: not off. */
    val off: Long = 0,
    /** When it ends by itself, without a wake check (epoch ms). */
    val ends: Long = 0,
    /** An edit changed this night (a partner's, or since build 59 the owner's own: see [by]). */
    val changed: Boolean = false,
    /** Who changed it ([NightShareCore.By]); empty: the partner (older phones). */
    val by: String = "",
    /** The partner's reason for the change, if any. */
    val reason: String = "",
)

/** An edit as the manager's phone keeps it. */
@Serializable
data class SentNightEdit(
    val edit: NightEdit,
    /** The link it was made for ([AppShare.linkId]). */
    val link: String,
    val ack: NightAck? = null,
    /** Ended without an answer ([NightShareCore.Why.EXPIRED]). */
    val gone: String = "",
    val doneAt: Long = 0,
) {
    val open get() = ack == null && gone.isEmpty()
}

/** The owner's record of one answered edit, for the link it came from. */
@Serializable
data class NightAckRec(val link: String, val ack: NightAck)

object NightShareCore {
    object Act {
        const val START = "start"
        const val ON = "on"
        const val OFF = "off"
    }

    /** Who set a [NightOver]. */
    object By {
        const val PARTNER = "partner"
        const val SELF = "self"
    }

    /** The longest reason kept (characters). */
    const val MAX_REASON = 300

    /** A reason as typed: trimmed, at most [MAX_REASON] characters, control characters dropped. */
    fun cleanReason(s: String): String =
        s.filter { it == '\n' || !it.isISOControl() }.trim().take(MAX_REASON).trim()

    fun bySelf(o: NightOver?) = o?.by == By.SELF

    /** The night has a change in force: a start other than the plan, or off from some time. */
    fun changes(o: NightOver?) = o != null && (o.start > 0 || o.off > 0)

    object Why {
        const val STALE = "stale"
        const val EXPIRED = "expired"
        const val INVALID = "invalid"
        const val OLDER = "older"
        /** Build 61: the owner hasn't allowed Night Lock changes (Partner controls › Permissions). */
        const val NO_ACCESS = "no_access"
    }

    /** Set start time and Turn off are refused (and no longer sent) after this. */
    const val MAX_AGE_MS = 24 * 3600_000L
    /** Turn on now is only for now: refused when it arrives later than this. */
    const val ON_MAX_AGE_MS = 3 * 3600_000L
    /** The owner keeps its answers (so an edit is never applied twice) this long. */
    const val KEEP_ACKS_MS = 7 * 24 * 3600_000L
    /** Answers sent with each state: recent ones, and any whose edit the manager still sends. */
    const val SEND_ACKS_MS = 2 * 24 * 3600_000L
    const val MAX_SEND = 20

    private val ID = Regex("[A-Za-z0-9]{6,40}")

    fun parse(day: String): LocalDate? = runCatching { LocalDate.parse(day) }.getOrNull()

    /**
     * The owner's view for [judge]. [tonight]: the night [NightNow] shows (current, or the coming one once the
     * last ended). [nowMorning]: the night the present moment belongs to ([Night.morningOf]), for Turn on now.
     * [noon]: noon of a date (epoch ms); a night for morning m runs from noon the day before to noon on m.
     */
    class Owner(
        val tonight: LocalDate,
        val nowMorning: LocalDate,
        val overs: List<NightOver>,
        val noon: (LocalDate) -> Long,
    )

    data class Result(val edit: NightEdit, val ack: NightAck, val over: NightOver?)

    /**
     * The owner's answers to [edits] (the partner's newest state), oldest first. [done]: ids already
     * answered; those and repeats are skipped without an answer. Each accepted edit's [NightOver] counts
     * for the next one (the newest wins).
     */
    fun judge(edits: List<NightEdit>, done: Set<String>, owner: Owner, now: Long, max: Int = MAX_SEND): List<Result> {
        val seen = HashSet(done)
        val overs = owner.overs.associateBy { it.morning }.toMutableMap()
        val out = ArrayList<Result>()
        for (e in edits.withIndex().sortedWith(compareBy({ it.value.at }, { it.index })).map { it.value }) {
            if (!ID.matches(e.id) || !seen.add(e.id)) continue
            if (out.size >= max) break
            fun refuse(why: String) = Result(e, NightAck(e.id, now, e.act, e.start, why), null)
            val r: Result = when (e.act) {
                Act.ON -> {
                    val m = owner.nowMorning
                    val cur = overs[m.toString()]
                    when {
                        e.at <= 0 -> refuse(Why.INVALID)
                        now - e.at > ON_MAX_AGE_MS -> refuse(Why.EXPIRED)
                        cur != null && e.at < cur.at -> refuse(Why.OLDER)
                        else -> {
                            // From when it was pressed, never later than now, never before this night began.
                            val start = e.at.coerceAtMost(now).coerceAtLeast(owner.noon(m.minusDays(1)))
                            val o = NightOver(m.toString(), start = start, off = 0, at = e.at, by = By.PARTNER, reason = cleanReason(e.reason), setAt = now)
                            Result(e, NightAck(e.id, now, e.act, start), o)
                        }
                    }
                }
                Act.START, Act.OFF -> {
                    val m = parse(e.morning)
                    val cur = m?.let { overs[it.toString()] }
                    when {
                        m == null || e.at <= 0 -> refuse(Why.INVALID)
                        e.act == Act.START && (e.start < owner.noon(m.minusDays(1)) || e.start >= owner.noon(m)) -> refuse(Why.INVALID)
                        m != owner.tonight && m != owner.nowMorning -> refuse(Why.STALE)
                        now - e.at > MAX_AGE_MS -> refuse(Why.EXPIRED)
                        cur != null && e.at < cur.at -> refuse(Why.OLDER)
                        e.act == Act.START -> Result(
                            e, NightAck(e.id, now, e.act, e.start),
                            NightOver(m.toString(), start = e.start, off = 0, at = e.at, by = By.PARTNER, reason = cleanReason(e.reason), setAt = now),
                        )
                        else -> {
                            val off = e.at.coerceAtMost(now).coerceAtLeast(owner.noon(m.minusDays(1)))
                            Result(e, NightAck(e.id, now, e.act), NightOver(m.toString(), start = cur?.start ?: 0, off = off, at = e.at, by = By.PARTNER, reason = cleanReason(e.reason), setAt = now))
                        }
                    }
                }
                else -> refuse(Why.INVALID)
            }
            r.over?.let { overs[it.morning] = it }
            out += r
        }
        return out
    }

    /**
     * Why [own] refused a change. [WINDOW]: outside 9:00 pm–9:00 am ([CutoffWindow], build 61). [AFTER_END]: at or
     * after the night's own end, so it would never lock ([NightEnd], build 62).
     */
    enum class OwnNo { LOCKED, OUTSIDE, WINDOW, AFTER_END }

    /**
     * The owner's own change to night [m] (its coming or current night), made at [now]: tonight's cutoff
     * becomes [start] (epoch ms), or with [start] 0 the weekly plan again. [lockedNow]: the Night Lock is on
     * right now; then nothing changes ([OwnNo.LOCKED]), so this can never unlock early: the existing ways out
     * (Quick Peek, more time from the partner, an emergency unlock) stay the only ones. A start outside that
     * night (noon to noon) is refused ([OwnNo.OUTSIDE]). It replaces any partner change for that night, newest
     * wins as for partner edits; a partner edit made before it is then refused ([Why.OLDER]). A start at or after
     * the night's automatic end [end] (epoch ms, 0: not checked) is refused ([OwnNo.AFTER_END]).
     */
    fun own(m: LocalDate, start: Long, lockedNow: Boolean, now: Long, noon: (LocalDate) -> Long, startMin: Int = -1, end: Long = 0): Pair<NightOver?, OwnNo?> = when {
        lockedNow -> null to OwnNo.LOCKED
        start != 0L && (start < noon(m.minusDays(1)) || start >= noon(m)) -> null to OwnNo.OUTSIDE
        start != 0L && startMin >= 0 && !CutoffWindow.allowed(startMin) -> null to OwnNo.WINDOW
        start != 0L && end > 0 && start >= end -> null to OwnNo.AFTER_END
        else -> NightOver(m.toString(), start = start, off = 0, at = now, by = By.SELF, setAt = now) to null
    }

    /** Where tonight's cutoff comes from, for the owner's screen. */
    enum class Source { PLAN, SELF, PARTNER }

    enum class State { SCHEDULED, ACTIVE, OFF }

    /**
     * Tonight's Night Lock as this phone enforces it: [start] is the cutoff the lock actually uses ([Night.nightStart]),
     * [state] comes from the same [isNight] check the lock uses. [reason]: the partner's, null when they gave none.
     * [since]: while [State.ACTIVE], when this lock actually began: [start], or for a change applied after its own
     * start time, the moment it was applied (or the planned start, if the plan had already locked by then).
     */
    data class Tonight(
        val state: State,
        val start: Long,
        val since: Long,
        val planned: Long,
        val source: Source,
        val reason: String?,
        val setAt: Long,
        val off: Long,
    )

    /** [locked]: [isNight] for this night right now. [over]: the night's override, if any. */
    fun tonight(planned: Long, over: NightOver?, locked: Boolean, now: Long): Tonight {
        val o = over?.takeIf { changes(it) }
        val start = o?.start?.takeIf { it > 0 } ?: planned
        val source = when {
            o == null -> Source.PLAN
            bySelf(o) -> Source.SELF
            else -> Source.PARTNER
        }
        val off = o?.off ?: 0
        val state = when {
            locked -> State.ACTIVE
            off > 0 && now >= off -> State.OFF
            else -> State.SCHEDULED
        }
        val reason = if (source == Source.PARTNER) o?.reason?.ifBlank { null } else null
        val setAt = o?.setAt ?: 0
        val since = when {
            o == null || setAt <= start -> start
            // The plan had already locked when the change came: that lock simply went on.
            planned <= setAt -> planned
            else -> setAt
        }
        return Tonight(state, start, since, planned, source, reason, setAt, off)
    }

    /**
     * Phone-free minutes between tonight's cutoff and a planned [bedMin] (minutes after midnight), within night
     * [m]: a bedtime from noon on is the evening before m, earlier ones are on m (12:30 am after an 11:30 pm
     * cutoff is 60). Null when bedtime is at or before the cutoff: there is no phone-free time then.
     */
    fun gapMin(m: LocalDate, cutoff: java.time.LocalDateTime, bedMin: Int): Long? {
        val day = if (bedMin >= 12 * 60) m.minusDays(1) else m
        val bed = day.atStartOfDay().plusMinutes(bedMin.toLong())
        // Whole minutes, as both times are shown: a start at 12:37:05 counts from 12:37.
        val gap = java.time.Duration.between(cutoff.truncatedTo(java.time.temporal.ChronoUnit.MINUTES), bed).toMinutes()
        return gap.takeIf { it > 0 }
    }

    /** "1 hr", "39 min", "1 hr 21 min". */
    fun fmtGap(min: Long): String {
        val h = min / 60
        val m = min % 60
        return when {
            h == 0L -> "$m min"
            m == 0L -> "$h hr"
            else -> "$h hr $m min"
        }
    }

    /** The owner's overrides after [new]: the newest per night, the last [keep] nights. */
    fun keepOvers(overs: List<NightOver>, new: List<NightOver>, keep: Int = 14): List<NightOver> {
        val m = LinkedHashMap<String, NightOver>()
        for (o in overs + new) m[o.morning] = o
        return m.values.sortedBy { it.morning }.takeLast(keep)
    }

    /**
     * Whether night [morning] is locked at [t], given its usual [plannedStart], the night's [autoEnd], the
     * wake check time [wakeDone] (null: not done) and the partner override [over]. The wake check ends the
     * night unless a partner turned it on (or set it to start) after the check.
     */
    fun isNight(t: Long, plannedStart: Long, autoEnd: Long, wakeDone: Long?, over: NightOver?): Boolean {
        if (over != null && over.off > 0 && t >= over.off) return false
        val start = over?.start?.takeIf { it > 0 } ?: plannedStart
        if (wakeDone != null && start <= wakeDone) return false
        return t >= start && t < autoEnd
    }

    /** The manager's open edits still sent with each state (this link only, not too old), oldest first. */
    fun toSend(sent: List<SentNightEdit>, link: String?, now: Long, max: Int = MAX_SEND): List<NightEdit> {
        if (link == null) return emptyList()
        return sent.filter { it.open && it.link == link && now - it.edit.at <= MAX_AGE_MS }
            .sortedBy { it.edit.at }.takeLast(max).map { it.edit }
    }

    /** The manager's edits after an update from the owner: answered ones end; one never answered in time expires. */
    fun resolve(sent: List<SentNightEdit>, link: String?, acks: List<NightAck>, now: Long): List<SentNightEdit> {
        val byId = acks.associateBy { it.id }
        return sent.map { s ->
            when {
                !s.open || s.link != link -> s
                byId[s.edit.id] != null -> s.copy(ack = byId[s.edit.id], doneAt = now)
                now - s.edit.at > MAX_AGE_MS -> s.copy(gone = Why.EXPIRED, doneAt = now)
                else -> s
            }
        }
    }

    /** Answers sent with each state: recent ones and any whose edit the manager still sends; newest kept. */
    fun acksToSend(acks: List<NightAckRec>, link: String?, partnerOpen: Set<String>, now: Long, max: Int = MAX_SEND): List<NightAck> {
        if (link == null) return emptyList()
        return acks.filter { it.link == link && (now - it.ack.at <= SEND_ACKS_MS || it.ack.id in partnerOpen) }
            .map { it.ack }.sortedByDescending { it.at }.take(max).sortedBy { it.at }
    }

    fun keepAcks(acks: List<NightAckRec>, new: List<NightAckRec>, now: Long, max: Int = 200): List<NightAckRec> =
        (acks + new).filter { now - it.ack.at <= KEEP_ACKS_MS }.takeLast(max)

    /** What the edit does, said in a few words ("Turn on now", "Start at 12:30 am", "Turn off tonight"). */
    fun what(act: String, start: Long, time: (Long) -> String): String = when (act) {
        Act.ON -> "Turn on now"
        Act.OFF -> "Turn off tonight"
        Act.START -> "Start at ${time(start)}"
        else -> "Change"
    }

    /** The owner's Activity line for one answered edit, with the partner's [reason] when it was applied. */
    fun activityLine(who: String, a: NightAck, time: (Long) -> String, reason: String = ""): String {
        val base = when {
            a.why.isNotEmpty() -> return "$who's change (${what(a.act, a.start, time).lowercase()}) wasn't applied: ${ownerReason(a.why)}"
            a.act == Act.ON -> "$who turned your Night Lock on at ${time(a.start)}"
            a.act == Act.OFF -> "$who turned your Night Lock off for tonight"
            else -> "$who set tonight's Night Lock to start at ${time(a.start)}"
        }
        val r = cleanReason(reason)
        return if (r.isEmpty()) "$base. No reason provided" else "$base. Reason: $r"
    }

    fun ownerReason(why: String): String = when (why) {
        Why.NO_ACCESS -> "you haven't allowed Night Lock changes"
        Why.STALE -> "it was for another night"
        Why.EXPIRED -> "it arrived too late"
        Why.INVALID -> "it couldn't be read"
        Why.OLDER -> "a newer change was already applied"
        else -> "not applied"
    }

    /** Why it wasn't applied, said to the manager. */
    fun reason(why: String): String = when (why) {
        Why.NO_ACCESS -> "they haven't allowed Night Lock changes"
        Why.STALE -> "it was for another night"
        Why.EXPIRED -> "it reached their phone too late"
        Why.INVALID -> "their phone couldn't read it"
        Why.OLDER -> "a newer change was applied"
        else -> "not applied"
    }
}
