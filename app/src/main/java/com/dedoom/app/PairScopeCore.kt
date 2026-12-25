package com.dedoom.app

import kotlinx.serialization.Serializable
import java.time.LocalDate

/*
 * Link scope (0.3.11). Plain Kotlin (no Android), unit-tested in PairScopeTest.
 *
 * Requests, breaks, penalties, decisions and day history belong to the link they were made under. A new
 * partner never receives what was made with an earlier partner, and the Partner hub lists only this
 * link's requests. Nothing is deleted: Activity, My rules and the stored lists keep everything.
 *
 * A link's own time runs from the moment the previous link ended (so something made while unlinked goes
 * to the next partner, as before) until it is unlinked. Unlinking closes that stretch as a [LinkSeg] under
 * the code's key; linking the same code again reopens its earlier stretches, so an unlink and relink with
 * the same partner hides nothing.
 *
 * Before 0.3.11 no link times were stored. On the first run [migrateOpenFrom] starts the current stretch at
 * the newest Unlink in the activity log: what came before it belongs to an earlier link that can't be
 * identified, so it is never sent again (it stays on this phone). A phone that was never unlinked keeps
 * everything as before.
 */

/** One past link: [k] is the code's mailbox name (never the code), [from] until [to] its time. */
@Serializable
data class LinkSeg(val k: String, val from: Long, val to: Long)

/**
 * The times that belong to one link. [from]: start of the open stretch (the link in use), or null when the
 * link isn't in use now; 0 means everything. [past]: earlier stretches of the same code, [first, second).
 */
data class Scope(val from: Long?, val past: List<Pair<Long, Long>> = emptyList()) {
    val everything get() = from != null && from <= 0L

    fun has(t: Long) = (from != null && t >= from) || past.any { t >= it.first && t < it.second }

    /** A day belongs when any of its activity day is in scope (the link day itself is in). */
    fun hasDay(d: LocalDate, dayOf: (Long) -> LocalDate) =
        (from != null && (from <= 0L || !d.isBefore(dayOf(from)))) ||
            past.any { !d.isBefore(dayOf(it.first)) && !d.isAfter(dayOf(it.second)) }

    fun hasMonth(ym: String, dayOf: (Long) -> LocalDate) =
        (from != null && (from <= 0L || ym >= month(dayOf(from)))) ||
            past.any { ym >= month(dayOf(it.first)) && ym <= month(dayOf(it.second)) }

    /** The same scope [m] ms wider at each edge (another phone's clock may be a little off). */
    fun widen(m: Long) = Scope(from?.let { if (it <= 0L) it else maxOf(1L, it - m) }, past.map { (it.first - m) to (it.second + m) })

    private fun month(d: LocalDate) = d.toString().take(7)

    companion object {
        val ALL = Scope(0L)
    }
}

/** What a phone sends in two special cases, worked out from its whole state. */
object WireCore {
    /**
     * The last state for a link that ended here: only my answers to things of theirs stay. No day, history, plan,
     * phone number, app time, logs or rules; partner controls all Off (an absent area would read as allowed).
     */
    fun farewell(w: Wire): Wire = Wire(
        v = w.v, from = w.from.copy(phone = ""), ts = w.ts,
        decisions = w.decisions, picks = w.picks, endEarly = w.endEarly, grants = w.grants, flags = w.flags,
        ctl = CtlOffer(CtlCore.rows(Area.entries.map { CtlPerm(it.key, Level.OFF.key, CtlCore.DEFAULT_EPOCH) }, appRules = false)),
        histV = w.histV, dev = w.dev,
    )

    /**
     * [w] without what was closed before [keepFrom], for a state too large to send. Whatever still waits for
     * either phone stays: my open breaks, requests and penalties, and my answers to things still open in the
     * partner's newest state [their].
     */
    fun prune(w: Wire, their: Wire?, keepFrom: Long, now: Long): Wire {
        val openTheirs = their?.breaks.orEmpty().filter { !closed(it) }.map { it.id }.toSet() +
            their?.requests.orEmpty().filter { it.status == RStatus.PENDING }.map { it.id } +
            their?.penalties.orEmpty().filter { !over(it, now) }.map { it.id }
        return w.copy(
            breaks = w.breaks.filter { !closed(it) || it.at >= keepFrom },
            requests = w.requests.filter { it.status == RStatus.PENDING || maxOf(it.at, it.decidedAt) >= keepFrom },
            penalties = w.penalties.filter { !over(it, now) || it.pickedAt >= keepFrom },
            decisions = w.decisions.filter { it.at >= keepFrom || it.targetId in openTheirs },
            picks = w.picks.filter { it.at >= keepFrom || it.breakId in openTheirs },
            endEarly = w.endEarly.filter { it.at >= keepFrom || it.penaltyId in openTheirs },
            grants = w.grants.filter { it.at >= keepFrom || it.at + it.minutes * 60_000L > now },
            flags = w.flags.filter { it.at >= keepFrom },
            overrides = w.overrides.filter { it >= keepFrom },
        )
    }

    /** [w] without the app list for the partner's pickers. */
    fun noPickers(w: Wire): Wire = w.copy(ctl = w.ctl?.let { it.copy(view = it.view.copy(apps = emptyList())) })

    /** The last steps for a state too large to send: how many days of closed items stay. */
    val SHRINK = intArrayOf(14, 3, 0)

    /** Step [i] of [SHRINK]. The last one also leaves out what the partner can do without for now. */
    fun shrink(w: Wire, their: Wire?, i: Int, now: Long): Wire {
        val less = prune(noPickers(w), their, now - SHRINK[i] * 86_400_000L, now)
        return if (i < SHRINK.size - 1) less else less.copy(
            days = less.days.take(2), routines = emptyList(), fitness = emptyList(),
            appTime = less.appTime?.copy(days = emptyList()), locks = less.locks?.let { it.copy(apps = emptyList(), more = it.more + it.apps.size) },
        )
    }

    /** The partner's update, or null when this version can't read it (a newer de-doom sent something it doesn't know). */
    fun read(json: String): Wire? = runCatching { JsonCfg.decodeFromString(Wire.serializer(), json) }.getOrNull()

    private fun closed(b: Break) = b.status == BStatus.PRACTICE || b.status == BStatus.PENALIZED || b.status == BStatus.CANCELLED || b.status == BStatus.SKIPPED
    private fun over(p: ActivePenalty, now: Long) = p.endedEarlyAt > 0 || (p.accepted && p.until <= now)

    /**
     * What to use from the server's answer ([got]: each state with the server's time), oldest first. Left out: a
     * state this phone sent before de-doom was installed again ([mine]), and all but the newest of another phone.
     * A phone before 0.6.1 doesn't say which it is ([Wire.dev] empty): its states are all used, as before.
     */
    fun usable(got: List<Pair<Long, Wire>>, mine: String): List<Pair<Long, Wire>> {
        val newest = got.filter { it.second.dev.isNotEmpty() }.groupBy { it.second.dev }.mapValues { (_, l) -> l.maxOf { it.first } }
        return got.filter { (ts, w) -> w.dev.isEmpty() || (w.dev != mine && newest[w.dev] == ts) }.sortedBy { it.first }
    }
}

object PairScope {
    /** Allowed clock difference between the two phones, for a partner on an older version. */
    const val SKEW_MS = 10 * 60_000L
    private const val KEEP_SEGS = 24

    /**
     * Scope of the link with mailbox [key]. [curKey]: the link in use now ("" when unlinked), [openFrom]:
     * where its stretch began. An unlinked phone (key "") gets the stretch since the last unlink: what will
     * go to the next partner.
     */
    fun of(key: String, curKey: String, openFrom: Long, segs: List<LinkSeg>) =
        Scope(if (key == curKey) openFrom else null, if (key.isEmpty()) emptyList() else segs.filter { it.k == key }.map { it.from to it.to })

    /** Unlink at [now]: the open stretch of [key] is closed and kept; the next one starts now. */
    fun close(segs: List<LinkSeg>, key: String, openFrom: Long, now: Long): List<LinkSeg> =
        if (key.isEmpty()) segs else (segs + LinkSeg(key, openFrom, now)).takeLast(KEEP_SEGS)

    /**
     * First run of a version with link scope. [lastUnlink]: the newest Unlink in the log (0: none).
     * Unlinked at least once: the current stretch starts there. Unlinked now after a link whose end isn't
     * logged: it starts now. Otherwise (never unlinked) it covers everything, as before.
     */
    fun migrateOpenFrom(paired: Boolean, pairedAt: Long, lastUnlink: Long, now: Long): Long = when {
        lastUnlink > 0L -> lastUnlink
        !paired && pairedAt > 0L -> now
        else -> 0L
    }

    /** What this phone sends to the link with scope [s]: only that link's items. Live state is unchanged. */
    fun outgoing(w: Wire, s: Scope, dayOf: (Long) -> LocalDate): Wire {
        if (s.everything) return w
        fun day(d: String) = runCatching { LocalDate.parse(d) }.getOrNull()?.let { s.hasDay(it, dayOf) } ?: false
        return w.copy(
            days = w.days.filter { day(it.day) },
            breaks = w.breaks.filter { s.has(it.at) },
            requests = w.requests.filter { s.has(it.at) },
            penalties = w.penalties.filter { s.has(it.pickedAt) },
            decisions = w.decisions.filter { s.has(it.at) },
            picks = w.picks.filter { s.has(it.at) },
            endEarly = w.endEarly.filter { s.has(it.at) },
            grants = w.grants.filter { s.has(it.at) },
            flags = w.flags.filter { s.has(it.at) },
            fitness = w.fitness.filter { s.hasMonth(it.month, dayOf) },
            overrides = w.overrides.filter { s.has(it) },
            routines = w.routines.filter { day(it.day) },
            lockEdits = w.lockEdits.filter { s.has(it.at) },
            lockAcks = w.lockAcks.filter { s.has(it.at) },
            ctlEdits = w.ctlEdits.filter { s.has(it.at) },
            ctlAcks = w.ctlAcks.filter { s.has(it.at) },
            logs = w.logs.filter { s.has(it.at) },
        )
    }

    /** Wire version from which the sender scopes its own state ([outgoing]). */
    const val SCOPED_V = 2

    /**
     * What this phone uses from the partner's state. A partner on 0.3.11 or later already sent only this
     * link's items; from an older version, what predates this link (with [SKEW_MS] to spare) is left out.
     */
    fun incoming(w: Wire, s: Scope, dayOf: (Long) -> LocalDate): Wire =
        if (w.v >= SCOPED_V || s.everything) w else outgoing(w, s.widen(SKEW_MS), dayOf)
}
