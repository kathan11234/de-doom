package com.dedoom.app

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Time spans for Activity (0.4.0, build 51). Plain Kotlin, unit-tested in SpanCoreTest.
 *
 *  - My connection: one "Sync offline" span per lasting outage ([SyncTrouble]), in Me › Logs.
 *  - Partner update gap: "No updates from partner" once a fresh update ends a long silence while this
 *    phone was online and checking ([PartnerGap]), in Me › Logs and Activity › Partner.
 *  - Shared routine times: first start, last finish and active minutes of a shared Workout or Study
 *    ([RoutineSpan]), shown on the partner's phone.
 *
 * Gap records stay on the phone that saw them ([Store.logTech]: never backed up; only this
 * phone's own outages go to the partner, with Logs). They say
 * when updates stopped and resumed, never why: nothing here claims anyone was offline, active or
 * uninstalled the app, and nothing here notifies, judges or penalises.
 */

/** "9:00 pm–10:31 pm" and "1 h 31 min". */
object SpanFmt {
    private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val DAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
    private val DATE = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)

    /** "Mon 14 Dec". */
    fun date(d: java.time.LocalDate): String = d.format(DATE)

    /** A stored month ("2026-12") as "December 2026"; anything else stays as it is. */
    fun month(m: String): String = runCatching { java.time.YearMonth.parse(m).format(MONTH) }.getOrDefault(m)

    /** Across dates and at least this long, each end carries its weekday. */
    const val NAME_DAYS_MS = 12 * 3600_000L

    fun time(ms: Long, zone: ZoneId): String = at(ms, zone).format(TIME).lowercase()

    /**
     * "9:00 pm–10:31 pm"; just past midnight "11:40 pm–12:35 am"; across dates and 12 h or longer
     * "Mon 9:00 pm–Tue 8:10 am", so a long span never reads as a short one.
     */
    fun range(start: Long, end: Long, zone: ZoneId): String {
        val a = at(start, zone)
        val b = at(end, zone)
        val days = a.toLocalDate() != b.toLocalDate() && end - start >= NAME_DAYS_MS
        fun f(z: ZonedDateTime) = (if (days) z.format(DAY) + " " else "") + z.format(TIME).lowercase()
        return f(a) + "–" + f(b)
    }

    /** Whole minutes: "25 min", "1 h 31 min", "2 h", "1 d 3 h"; under a minute "under 1 min". */
    fun duration(ms: Long): String {
        val m = ms.coerceAtLeast(0) / 60_000L
        if (m < 1) return "under 1 min"
        if (m < 60) return "$m min"
        val h = m / 60
        val r = m % 60
        if (h < 24) return if (r == 0L) "$h h" else "$h h $r min"
        val d = h / 24
        val rh = h % 24
        return if (rh == 0L) "$d d" else "$d d $rh h"
    }

    private fun at(ms: Long, zone: ZoneId) = Instant.ofEpochMilli(ms).atZone(zone)
}

/**
 * One completed span as stored in a log entry's detail: "start,end" or "start,end,counted" (epoch ms;
 * [counted]: the part of it that counts, -1 when all of it does). The entry's own time is [end].
 */
data class SpanRec(val start: Long, val end: Long, val counted: Long = -1) {
    fun encode(): String = if (counted >= 0) "$start,$end,$counted" else "$start,$end"

    /** The length shown: [counted] when set, else the whole span. */
    val shownMs: Long get() = if (counted >= 0) counted.coerceAtMost(end - start) else end - start

    /** Time inside the span that didn't count (this phone couldn't check), 0 when none. */
    val excludedMs: Long get() = (end - start - shownMs).coerceAtLeast(0)

    companion object {
        const val SYNC_OFFLINE = "SYNC_OFFLINE"
        const val PARTNER_GAP = "PARTNER_GAP"

        fun parse(detail: String): SpanRec? {
            val p = detail.split(',').map { it.trim().toLongOrNull() ?: return null }
            if (p.size !in 2..3) return null
            val (s, e) = p
            if (s <= 0 || e <= s) return null
            return SpanRec(s, e, p.getOrNull(2) ?: -1)
        }
    }
}

/**
 * My phone's sync trouble, as one completed span: from the first failed attempt to the first one that
 * worked, written only when the outage lasted more than [LOST_AFTER_MS] (brief drops leave nothing).
 * Nothing is written while it is still going on. Plain state so it is testable; [Sync] keeps it in
 * preferences, so an outage that outlives the app process is still one span.
 */
object SyncTrouble {
    const val LOST_AFTER_MS = 2 * 60_000L

    /** [failSince]: when the current run of failures began (0: none). */
    data class State(val failSince: Long = 0)

    /** An attempt failed at [now]: the run keeps its first failure. */
    fun failed(s: State, now: Long): State = if (s.failSince > 0) s else State(now)

    /** An attempt worked at [now]: the run ends; its span when it lasted more than [LOST_AFTER_MS]. */
    fun worked(s: State, now: Long): Pair<State, SpanRec?> {
        val since = s.failSince
        val span = if (since > 0 && now - since > LOST_AFTER_MS) SpanRec(since, now) else null
        return State() to span
    }
}

/**
 * How long the partner's phone was silent while this phone was online and checking.
 *
 * [State.since]: the last known good partner update (its last-sync time, 0: none yet). [State.checked]:
 * how much of the time since then this phone was actually checking: the time between two successful
 * checks [STEP_MS] or less apart. A failed check, a sleeping phone or a stopped app breaks the chain,
 * so that time never counts against the partner.
 *
 * When a fresh update arrives (newer than the one stored, [isFresh]) after more than [MIN_MS] of
 * checked silence, one span is recorded: from the last good update to the arrival, its length the
 * checked time. A duplicate or older update changes nothing, and nothing is recorded while the silence
 * still goes on (the "Not current" label covers that).
 */
object PartnerGap {
    const val MIN_MS = AppTimeView.STALE_MS
    /** A long poll waits up to 50 s; two good checks further apart than this were not one watch. */
    const val STEP_MS = 3 * 60_000L

    data class State(val since: Long = 0, val checked: Long = 0)

    /** Newer than what is stored (or the first): only that ends a gap or counts as heard. */
    fun isFresh(prevTs: Long?, ts: Long): Boolean = prevTs == null || ts > prevTs

    /** A check worked [stepMs] after the previous good one (null: none before it in this chain). */
    fun checked(s: State, stepMs: Long?): State =
        if (s.since <= 0 || stepMs == null || stepMs < 0 || stepMs > STEP_MS) s else s.copy(checked = s.checked + stepMs)

    /**
     * A fresh update arrived at [now]; [good] is the new last-sync time. Returns the next state and the
     * span to record, if any. [first]: the first update on this link (nothing to compare with).
     */
    fun fresh(s: State, now: Long, good: Long, first: Boolean): Pair<State, SpanRec?> {
        val span = if (!first && s.since in 1 until now && s.checked > MIN_MS) {
            SpanRec(s.since, now, s.checked.coerceAtMost(now - s.since))
        } else null
        return State(since = good.coerceAtMost(now), checked = 0) to span
    }

    /** "linkId;since;checked": a state belongs to one link, so a new link starts clean. */
    fun encode(link: String, s: State) = "$link;${s.since};${s.checked}"

    fun decode(link: String, v: String): State {
        val p = v.split(';')
        if (p.size != 3 || p[0] != link) return State()
        return State(p[1].toLongOrNull() ?: 0, p[2].toLongOrNull() ?: 0)
    }
}

/**
 * A routine's sessions on one day, kept on the phone that did them: the first start, the last finish
 * and the time actually spent (breaks between sessions excluded). Sent to the partner only for routines
 * already shared ([SharedRoutines]).
 */
data class RoutineSpan(val start: Long, val end: Long, val activeMs: Long) {
    fun encode() = "$start,$end,$activeMs"

    companion object {
        /** A session longer than this isn't believed (a clock change, a stuck session). */
        const val MAX_SESSION_MS = 12 * 3600_000L

        fun parse(v: String): RoutineSpan? {
            val p = v.split(',').map { it.toLongOrNull() ?: return null }
            if (p.size != 3 || p[0] <= 0 || p[1] <= p[0]) return null
            return RoutineSpan(p[0], p[1], p[2].coerceAtLeast(0))
        }

        /**
         * [cur] with one more session from [start] to [end], of which [counted] ms counted (default: all of
         * it; Study passes the minutes it credited). A session that makes no sense is left out.
         */
        fun add(cur: RoutineSpan?, start: Long, end: Long, counted: Long = end - start): RoutineSpan? {
            if (start <= 0 || end <= start || end - start > MAX_SESSION_MS) return cur
            val c = counted.coerceIn(0L, end - start)
            if (cur == null) return RoutineSpan(start, end, c)
            return RoutineSpan(minOf(cur.start, start), maxOf(cur.end, end), cur.activeMs + c)
        }
    }
}

/** How the partner's phone shows a shared routine's times ([SharedRoutine.startAt] and friends). */
object RoutineTimes {
    /** Longer than this from first start to last finish isn't shown as a span. */
    const val MAX_SPAN_MS = 18 * 3600_000L

    /** First start and last finish when both are there and make sense, else null (the single time shows). */
    fun span(r: SharedRoutine): Pair<Long, Long>? {
        if (r.startAt <= 0 || r.endAt <= r.startAt || r.endAt - r.startAt > MAX_SPAN_MS) return null
        // Under a minute would read "2:40 pm–2:40 pm": the single time says it better.
        if (r.endAt - r.startAt < 60_000L) return null
        return r.startAt to r.endAt
    }

    /** The time spent, for the pill: the minutes sent (breaks excluded), else the whole span. */
    fun activeMs(r: SharedRoutine): Long? {
        val (s, e) = span(r) ?: return null
        val whole = e - s
        val sent = r.activeMin.takeIf { it >= 0 }?.let { it * 60_000L }
        // Never more than the span itself: a bad number falls back to the span.
        return if (sent != null && sent <= whole + 60_000L) sent else whole
    }
}
