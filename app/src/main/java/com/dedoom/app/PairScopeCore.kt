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
            nightEdits = w.nightEdits.filter { s.has(it.at) },
            nightAcks = w.nightAcks.filter { s.has(it.at) },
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
