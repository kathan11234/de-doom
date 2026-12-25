package com.dedoom.app

import kotlinx.serialization.Serializable
import java.time.LocalDate

/*
 * App-time history (0.6.0). Plain Kotlin (no Android), unit-tested in AppHistoryCoreTest.
 *
 * Android keeps about a week of usage events, so each shared day is worked out here and kept: on the sharer's
 * phone (their own copy) and, once sent, on the partner's phone. Days run midnight to midnight.
 *
 * What counts: only time inside a [HistSpan], which opens when sharing is confirmed and closes when it is
 * turned off or the phones are unlinked. Nothing before, between or after is ever asked for, so the first
 * day starts at the moment of confirmation and days with sharing off have no row at all.
 *
 * Whose it is: every row belongs to one link (Link.channel of the code). Another partner has another link,
 * so an earlier partner's history is never shown or sent to them. It comes back only with the same code
 * and sharing turned on again.
 *
 * How it travels: both phones send their whole state each time and the relay keeps only the newest, so the
 * history goes as pages in that state. Each row has a revision ([HistDay.rev]); the viewer answers with the
 * newest it has without a gap ([HistAck]), and the sharer sends the rows after that, oldest change first,
 * as many as fit. A lost, repeated or late state changes nothing: rows are kept by day and revision. An
 * older phone doesn't know these fields and keeps getting [Wire.appTime].
 *
 * Missing is never zero: a day with no use is a row with a total of 0, a day never worked out has no row.
 */

/** Sharing was on in [from, to) (epoch ms; [to] 0: still on) for [pkgs], or for every app (null). */
@Serializable
data class HistSpan(val from: Long, val to: Long = 0, val pkgs: List<String>? = null) {
    val open: Boolean get() = to == 0L
}

/** One link's history on the sharer's phone. [src]: a random id of this copy (a reinstall starts a new one). */
@Serializable
data class HistMeta(val src: String, val spans: List<HistSpan> = emptyList())

@Serializable
data class HistApp(val pkg: String, val label: String, val secs: Int)

/** One day (midnight to midnight). */
@Serializable
data class HistDay(
    /** yyyy-mm-dd */
    val day: String,
    /** Seconds in every counted app, also those left out of [apps] to save space. */
    val total: Int = 0,
    /** Most used first. */
    val apps: List<HistApp> = emptyList(),
    /** Apps with time that aren't in [apps]. */
    val more: Int = 0,
    /** Counting began at this moment of the day (epoch ms); 0: at midnight. */
    val from: Long = 0,
    /** Sharing was off for some of the day after [from]. */
    val gaps: Boolean = false,
    /** Counted up to here (epoch ms). */
    val upTo: Long = 0,
    /** The day is over and this is its final count. */
    val done: Boolean = false,
    /** Rises with every change on the sharer's phone; the partner keeps the highest. */
    val rev: Int = 0,
)

/** The sharer's part of one state. Present while sharing is on, absent when it is off (the viewer then hides the history). */
@Serializable
data class HistPage(
    val src: String,
    /** When sharing with this link first began. */
    val since: Long = 0,
    /** [days] are every changed row after this revision ... */
    val after: Int = 0,
    /** ... up to this one. */
    val upTo: Int = 0,
    /** Changed rows that didn't fit: they follow once the viewer has these. */
    val left: Int = 0,
    val days: List<HistDay> = emptyList(),
    /** Today, when it isn't in [days] yet, so today is current while older days still arrive. */
    val now: HistDay? = null,
    val asOf: Long = 0,
    /** Usage access is off on the sharer's phone: nothing can be counted. */
    val noAccess: Boolean = false,
)

/** The viewer's answer: it has every row of [src] up to [rev]. */
@Serializable
data class HistAck(val src: String, val rev: Int)

/** Where rows are kept (SQLite on the phone, a map in tests). Calls may come from any thread. */
interface HistStore {
    fun meta(link: String): HistMeta?
    fun setMeta(link: String, m: HistMeta)
    fun links(): List<String>
    fun mine(link: String, day: String): HistDay?
    fun putMine(link: String, d: HistDay)
    /** Rows with a revision above [rev], lowest first. */
    fun mineAfter(link: String, rev: Int): List<HistDay>
    fun mineRev(link: String): Int
    /** What the partner on [link] sent for [day]: one row per copy of theirs (see [HistMeta.src]). */
    fun theirs(link: String, day: String): Map<String, HistDay>
    fun putTheirs(link: String, src: String, days: List<HistDay>)
    fun ack(link: String, src: String): Int
    fun setAck(link: String, src: String, rev: Int)
}

object AppHistoryCore {
    /** This build reads and answers history pages ([Wire.histV]). */
    const val V = 1
    /** Android keeps usage events for about this many days: older days can't be worked out any more. */
    const val REACH_DAYS = 7
    /** Events of a day can still be written shortly after midnight. */
    const val GRACE_MS = 10 * 60_000L
    /** Apps listed per day as sent; the total always has all of them. */
    const val MAX_ROW_APPS = 60
    /** Room for history in one state (JSON bytes); the relay takes 64 KiB in all. */
    const val MAX_PAGE_BYTES = 16_000

    // ---------------- consent to spans ----------------

    /**
     * [spans] made to match [consent] (null: sharing is off) at [now]. Asking twice changes nothing. A
     * consent from before this version is taken at its own start times, never earlier, and a consent for
     * selected apps stays with those apps.
     */
    fun align(spans: List<HistSpan>, consent: AppShareConsent?, now: Long): List<HistSpan> {
        val want = when {
            consent == null -> emptyList()
            consent.all -> listOf(HistSpan(consent.allSince))
            else -> consent.apps.distinctBy { it.pkg }.map { HistSpan(it.since, pkgs = listOf(it.pkg)) }
        }
        val end = if (consent != null && consent.all) consent.allSince else now
        val out = spans.map { if (it.open && it !in want) it.copy(to = maxOf(end, it.from + 1)) else it }.toMutableList()
        // All apps on top of selected ones: those counted from their own start until then.
        if (consent != null && consent.all) consent.apps.distinctBy { it.pkg }.filter { it.since < consent.allSince }.forEach { a ->
            val s = HistSpan(a.since, consent.allSince, listOf(a.pkg))
            if (out.none { it.from == s.from && it.pkgs == s.pkgs }) out += s
        }
        want.forEach { if (it !in out) out += it }
        return out.filter { it.open || it.to > it.from + 1 }.sortedBy { it.from }
    }

    // ---------------- working a day out ----------------

    /** What was counted between two moments, or null when it can't be read (no Usage access). */
    fun interface Totals {
        fun of(from: Long, to: Long): Map<String, Long>?
    }

    /**
     * [day] as it stands at [now], or null: sharing was off all day, or it can't be read. [had]: the row kept
     * so far. Time already counted never goes down (Android forgets old events).
     */
    fun count(day: LocalDate, spans: List<HistSpan>, now: Long, dayStart: (LocalDate) -> Long, had: HistDay?, label: (String) -> String, totals: Totals): HistDay? {
        val start = dayStart(day)
        val end = dayStart(day.plusDays(1))
        val until = minOf(end, now)
        class Win(val from: Long, val to: Long, val pkgs: List<String>?)
        val wins = spans.mapNotNull { s ->
            val a = maxOf(s.from, start)
            val b = minOf(if (s.open) Long.MAX_VALUE else s.to, until)
            if (b > a) Win(a, b, s.pkgs) else null
        }
        if (wins.isEmpty()) return null
        val secs = HashMap<String, Long>()
        // Selected apps of one consent share their window: ask once for them together.
        for ((w, group) in wins.groupBy { it.from to it.to }) {
            val got = totals.of(w.first, w.second) ?: return null
            val all = group.any { it.pkgs == null }
            val only = group.flatMap { it.pkgs.orEmpty() }.toSet()
            got.forEach { (p, s) -> if (s > 0 && (all || p in only)) secs[p] = (secs[p] ?: 0L) + s }
        }
        had?.apps?.forEach { a -> if ((secs[a.pkg] ?: 0L) < a.secs) secs[a.pkg] = a.secs.toLong() }
        val apps = secs.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .map { HistApp(it.key, had?.apps?.firstOrNull { a -> a.pkg == it.key }?.label ?: label(it.key), it.value.coerceAtMost(DAY_S).toInt()) }
        val first = wins.minOf { it.from }
        return HistDay(
            day = day.toString(),
            total = apps.sumOf { it.secs.toLong() }.coerceAtMost(DAY_S).toInt(),
            apps = apps,
            from = if (first > start) first else 0,
            gaps = hasGap(wins.map { it.from to it.to }, first, until),
            upTo = until,
            done = now >= end + GRACE_MS,
            rev = had?.rev ?: 0,
        )
    }

    private const val DAY_S = 25 * 3600L // the longest day (clocks going back)

    private fun hasGap(wins: List<Pair<Long, Long>>, from: Long, to: Long): Boolean {
        var at = from
        for ((a, b) in wins.sortedBy { it.first }) {
            if (a > at + 1) return true
            at = maxOf(at, b)
        }
        return at < to
    }

    /**
     * Works out every day of [link] that isn't final yet, as far back as Android can say, and keeps what
     * changed. Safe to call at any time, online or not.
     */
    fun record(store: HistStore, link: String, today: LocalDate, now: Long, dayStart: (LocalDate) -> Long, label: (String) -> String, totals: Totals) {
        val spans = store.meta(link)?.spans.orEmpty()
        if (spans.isEmpty()) return
        var rev = store.mineRev(link)
        for (i in (REACH_DAYS - 1) downTo 0) {
            val d = today.minusDays(i.toLong())
            val had = store.mine(link, d.toString())
            if (had?.done == true) continue
            val next = count(d, spans, now, dayStart, had, label, totals) ?: continue
            // A row that only got older isn't sent again: the page says when it was last worked out.
            val same = had != null && had.copy(upTo = 0) == next.copy(upTo = 0)
            store.putMine(link, if (same) next else next.copy(rev = ++rev))
        }
    }

    // ---------------- sending ----------------

    private fun trim(d: HistDay) = if (d.apps.size <= MAX_ROW_APPS) d else d.copy(apps = d.apps.take(MAX_ROW_APPS), more = d.more + d.apps.size - MAX_ROW_APPS)

    fun bytes(d: HistDay): Int = JsonCfg.encodeToString(HistDay.serializer(), d).toByteArray(Charsets.UTF_8).size

    /**
     * The next page for [link]. [ack]: the partner's newest answer. [maxBytes] 0: no rows (an older partner,
     * or a state that is too large), the rest of the page still says sharing is on.
     */
    fun page(store: HistStore, link: String, ack: HistAck?, today: LocalDate, now: Long, maxBytes: Int = MAX_PAGE_BYTES, noAccess: Boolean = false): HistPage? {
        val m = store.meta(link) ?: return null
        // An answer about another copy, or beyond what this one has: from the start.
        val after = ack?.takeIf { it.src == m.src && it.rev <= store.mineRev(link) }?.rev?.coerceAtLeast(0) ?: 0
        val rows = store.mineAfter(link, after)
        val days = mutableListOf<HistDay>()
        var room = maxBytes
        if (maxBytes > 0) for (r in rows) {
            val t = trim(r)
            val n = bytes(t) + 1
            // Always at least one, so a large day can't stop everything behind it.
            if (days.isNotEmpty() && n > room) break
            days += t
            room -= n
        }
        val left = rows.size - days.size
        val nowRow = if (left == 0 || maxBytes <= 0) null else store.mine(link, today.toString())?.takeIf { t -> t.rev > after && days.none { it.day == t.day } }?.let(::trim)
        return HistPage(
            src = m.src, since = m.spans.minOfOrNull { it.from } ?: 0, after = after, upTo = days.lastOrNull()?.rev ?: after,
            left = left, days = days, now = nowRow, asOf = now, noAccess = noAccess,
        )
    }

    // ---------------- receiving ----------------

    /**
     * Keeps [page] for [link]. True when it brought the answer forward and more is waiting on their phone:
     * then answer soon, so a long history doesn't take one heartbeat per page.
     */
    fun receive(store: HistStore, link: String, page: HistPage): Boolean {
        val rows = page.days + listOfNotNull(page.now)
        val fresh = rows.filter { r -> valid(r) && (store.theirs(link, r.day)[page.src]?.rev ?: -1) < r.rev }
        if (fresh.isNotEmpty()) store.putTheirs(link, page.src, fresh.distinctBy { it.day })
        val had = store.ack(link, page.src)
        // Rows after something this phone doesn't have: kept, but the answer stays, and the gap is sent again.
        if (page.after > had || page.upTo <= had) return false
        store.setAck(link, page.src, page.upTo)
        return page.left > 0
    }

    private fun valid(d: HistDay) = d.rev > 0 && d.total >= 0 && runCatching { LocalDate.parse(d.day) }.isSuccess

    /** [page] without its rows (they are in the store), for the partner's saved state. */
    fun slim(page: HistPage?): HistPage? = page?.copy(days = emptyList(), now = null)

    /** The partner's answer moved from [before] to [now] and rows still wait here: send the next page soon. */
    fun sendNext(store: HistStore, link: String, before: HistAck?, now: HistAck?): Boolean {
        val m = store.meta(link) ?: return false
        if (now == null || now.src != m.src) return false
        val was = before?.takeIf { it.src == m.src }?.rev ?: 0
        // One row is just today still counting: that waits for the normal rhythm.
        return now.rev > was && store.mineAfter(link, now.rev).size > 1
    }
}

/** How one day of the partner's history reads. */
object HistView {
    enum class State {
        /** Over before sharing began. */
        BEFORE,
        /** Older days are still on their way. */
        SYNCING,
        /** Today, and nothing has arrived yet. */
        NOT_YET,
        /** A day after today. */
        FUTURE,
        /** Nothing known about this day: never a zero. */
        MISSING,
        /** Counted, and no app was used. */
        ZERO,
        USED,
    }

    data class Day(
        val state: State,
        val total: Long = 0,
        val apps: List<HistApp> = emptyList(),
        val more: Int = 0,
        val from: Long = 0,
        val gaps: Boolean = false,
        /** A past day whose end hasn't arrived: counted up to here. 0: complete, or today. */
        val upTo: Long = 0,
    )

    /**
     * [rows]: what was kept for [day] (more than one after the partner reinstalled: each copy counted its
     * own part of the day). [older]: the day as an older-style update has it, used when there is no row.
     */
    fun of(day: LocalDate, today: LocalDate, rows: Collection<HistDay>, page: HistPage?, older: AppTimeShare?, dayStart: (LocalDate) -> Long): Day {
        if (rows.isNotEmpty()) {
            val apps = rows.flatMap { it.apps }.groupBy { it.pkg }
                .map { (p, l) -> HistApp(p, l.last().label, l.sumOf { it.secs }) }.sortedWith(compareByDescending<HistApp> { it.secs }.thenBy { it.pkg })
            val total = rows.sumOf { it.total.toLong() }
            return Day(
                if (total == 0L) State.ZERO else State.USED, total, apps, rows.sumOf { it.more },
                from = if (rows.any { it.from == 0L }) 0 else rows.minOf { it.from },
                gaps = rows.size > 1 || rows.any { it.gaps },
                upTo = if (day < today && rows.none { it.done }) rows.maxOf { it.upTo } else 0,
            )
        }
        val sent = older?.takeIf { it.whole }?.days?.firstOrNull { it.day == day.toString() }
        if (sent != null) {
            val labels = older.apps.associate { it.pkg to it.label }
            val apps = sent.secs.filterValues { it > 0 }.map { (p, s) -> HistApp(p, labels[p] ?: p, s) }.sortedByDescending { it.secs }
            val total = apps.sumOf { it.secs.toLong() }
            return Day(if (total == 0L) State.ZERO else State.USED, total, apps, older.more)
        }
        val since = page?.since ?: 0
        return Day(
            when {
                day > today -> State.FUTURE
                since > 0 && dayStart(day.plusDays(1)) <= since -> State.BEFORE
                day == today -> State.NOT_YET
                (page?.left ?: 0) > 0 -> State.SYNCING
                else -> State.MISSING
            },
        )
    }
}
