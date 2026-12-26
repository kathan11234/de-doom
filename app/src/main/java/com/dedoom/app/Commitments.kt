package com.dedoom.app

/**
 * Pure rules behind Today's commitments, limit peeks and the college check-in window.
 * No Android here, so all of it is covered by plain JUnit tests (CommitmentsTest).
 */
object Plan {
    /** When arrival can't be seen, the check-in stays open this long after the due time. */
    const val CHECK_IN_WINDOW_MS = 10 * 60_000L

    /** A peek at an app whose daily limit is used up: this long, without anyone's approval… */
    const val PEEK_MS = 5 * 60_000L

    /** …and at most once in this span (start to start). */
    const val PEEK_EVERY_MS = 20 * 60_000L

    // ---------------- college arrival ----------------

    /**
     * BEFORE: not due yet. WINDOW: due, still 10 minutes to check in. ON_TIME: checked in by the end
     * of the window. LATE: checked in after it. UNVERIFIED: no check-in, so arrival is unknown. That
     * is not a broken rule and never starts a penalty by itself. [onTime]: how the check-in was judged when it was
     * made; a first lecture moved later that day doesn't change it.
     */
    enum class Arrival { BEFORE, WINDOW, ON_TIME, LATE, UNVERIFIED }

    fun arrival(dueMs: Long, checkInMs: Long, nowMs: Long, onTime: Boolean? = null): Arrival = when {
        checkInMs > 0 && onTime != null -> if (onTime) Arrival.ON_TIME else Arrival.LATE
        checkInMs > 0 && checkInMs <= dueMs + CHECK_IN_WINDOW_MS -> Arrival.ON_TIME
        checkInMs > 0 -> Arrival.LATE
        nowMs < dueMs -> Arrival.BEFORE
        nowMs < dueMs + CHECK_IN_WINDOW_MS -> Arrival.WINDOW
        else -> Arrival.UNVERIFIED
    }

    // ---------------- peeks ----------------

    /** [running]: a peek is open until [untilMs]. [available]: one can start now. Otherwise the next is at [nextMs]. */
    data class PeekState(val running: Boolean, val available: Boolean, val untilMs: Long, val nextMs: Long)

    fun peek(lastStartMs: Long, nowMs: Long): PeekState {
        if (lastStartMs <= 0L || lastStartMs > nowMs) return PeekState(false, true, 0L, nowMs)
        val until = lastStartMs + PEEK_MS
        val next = lastStartMs + PEEK_EVERY_MS
        return when {
            nowMs < until -> PeekState(true, false, until, next)
            nowMs >= next -> PeekState(false, true, 0L, nowMs)
            else -> PeekState(false, false, 0L, next)
        }
    }

    // ---------------- daily limits ----------------

    /** Seconds left today for an app limited to [limitMin], plus [extraMin] approved today. */
    fun limitLeftSec(limitMin: Int, extraMin: Int, usedSec: Int): Int =
        ((limitMin.coerceAtLeast(0) + extraMin.coerceAtLeast(0)) * 60 - usedSec.coerceAtLeast(0)).coerceAtLeast(0)

    // ---------------- commitments ----------------

    /** [settled]: nothing more can happen to it today. */
    enum class State(val settled: Boolean) {
        UPCOMING(false),
        DUE(false),
        CHECK_IN(false),
        RUNNING(false),
        DONE(true),
        LATE(true),
        MISSED(true),
        UNVERIFIED(true),
        /** Adjust today: shown instead of Done or Missed; the rules judge the day as before. */
        EXCUSED(true),
    }

    data class Item(val id: String, val dueMs: Long, val state: State)

    /**
     * The commitment Today leads with, and the rest in the order shown under it. Something open
     * right now (a check-in window, a running session) leads; otherwise the soonest open one. Settled
     * ones go last, most recent first.
     */
    fun <T> order(items: List<T>, key: (T) -> Item): Pair<T?, List<T>> {
        val open = items.filter { !key(it).state.settled }
            .sortedWith(compareBy<T>({ if (key(it).state == State.CHECK_IN || key(it).state == State.RUNNING) 0 else 1 }, { key(it).dueMs }))
        val settled = items.filter { key(it).state.settled }.sortedByDescending { key(it).dueMs }
        val lead = open.firstOrNull()
        return lead to (open.drop(1) + settled)
    }

    /**
     * What Home's Later shows: [rest] (behind the one that leads) and [more] (tomorrow's), up to [endMs], the next first
     * and what goes on now before it. A settled one is no longer ahead: it stays only while it still [acts].
     */
    fun <T> later(rest: List<T>, more: List<T>, endMs: Long, acts: (T) -> Boolean, key: (T) -> Item): List<T> =
        (rest.filter { !key(it).state.settled || acts(it) } + more).filter { key(it).dueMs < endMs }.distinctBy { key(it).id }
            .sortedWith(compareBy<T>({ if (key(it).state == State.CHECK_IN || key(it).state == State.RUNNING) 0 else 1 }, { key(it).dueMs }))

    /** Where a planned routine is in its own time: still ahead, on now, or over (then it is only due by its deadline). */
    enum class Slot { BEFORE, NOW, AFTER }

    /** [endMs] null: no end time planned, so an hour, as the schedule shows it. */
    fun slot(startMs: Long, endMs: Long?, nowMs: Long): Slot = when {
        nowMs < startMs -> Slot.BEFORE
        nowMs < (endMs ?: (startMs + 3600_000L)) -> Slot.NOW
        else -> Slot.AFTER
    }

    /** The same words, but a line never breaks inside a time ("10 h 18 min", "11:00 pm"). For drawing only. */
    fun unbroken(text: String): String =
        text.replace(Regex("(?<=\\d) (?=(h|min|am|pm)\\b)|(?<=\\d h) (?=\\d)"), "\u00A0")

    /** "3 h 5 min", "25 min", "0 min": rounded up to the minute. */
    fun inText(ms: Long): String {
        val mins = ((ms + 59_999) / 60_000).coerceAtLeast(0)
        val h = mins / 60
        val m = mins % 60
        return when {
            h == 0L -> "$m min"
            m == 0L -> "$h h"
            else -> "$h h $m min"
        }
    }
}
