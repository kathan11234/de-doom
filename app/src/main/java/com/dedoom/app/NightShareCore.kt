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
 * always; Turn on now after the wake check locks again until the night's usual end (noon, or the no-alarm
 * unlock time). Workout and study deadlines keep the usual cutoff: a partner turning the lock on early never
 * makes a routine late.
 *
 * Refused: an edit for a night other than the owner's current one ([Why.STALE]), Turn on now delivered more
 * than [ON_MAX_AGE_MS] after it was made and any other edit older than [MAX_AGE_MS] ([Why.EXPIRED]), a start
 * outside that night (noon to noon) or an edit that can't be read ([Why.INVALID]).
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
    /** The manager's time of the edit that set this ([NightShareCore.Why.OLDER]). */
    val at: Long = 0,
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
    /** A partner edit changed this night. */
    val changed: Boolean = false,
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

    object Why {
        const val STALE = "stale"
        const val EXPIRED = "expired"
        const val INVALID = "invalid"
        const val OLDER = "older"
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
                            val o = NightOver(m.toString(), start = start, off = 0, at = e.at)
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
                        e.act == Act.START -> Result(e, NightAck(e.id, now, e.act, e.start), NightOver(m.toString(), start = e.start, off = 0, at = e.at))
                        else -> {
                            val off = e.at.coerceAtMost(now).coerceAtLeast(owner.noon(m.minusDays(1)))
                            Result(e, NightAck(e.id, now, e.act), NightOver(m.toString(), start = cur?.start ?: 0, off = off, at = e.at))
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

    /** The owner's Activity line for one answered edit. */
    fun activityLine(who: String, a: NightAck, time: (Long) -> String): String = when {
        a.why.isNotEmpty() -> "$who's change (${what(a.act, a.start, time).lowercase()}) wasn't applied: ${ownerReason(a.why)}"
        a.act == Act.ON -> "$who turned your Night Lock on at ${time(a.start)}"
        a.act == Act.OFF -> "$who turned your Night Lock off for tonight"
        else -> "$who set tonight's Night Lock to start at ${time(a.start)}"
    }

    fun ownerReason(why: String): String = when (why) {
        Why.STALE -> "it was for another night"
        Why.EXPIRED -> "it arrived too late"
        Why.INVALID -> "it couldn't be read"
        Why.OLDER -> "a newer change was already applied"
        else -> "not applied"
    }

    /** Why it wasn't applied, said to the manager. */
    fun reason(why: String): String = when (why) {
        Why.STALE -> "it was for another night"
        Why.EXPIRED -> "it reached their phone too late"
        Why.INVALID -> "their phone couldn't read it"
        Why.OLDER -> "a newer change was applied"
        else -> "not applied"
    }
}
