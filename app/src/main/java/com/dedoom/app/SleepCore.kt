package com.dedoom.app

import kotlinx.serialization.Serializable

/*
 * Sleep, worked out from phone use (build 67). Plain Kotlin, unit-tested in SleepCoreTest. A record only:
 * never a rule, a break or a penalty.
 *
 * A "use" is an unlock until the screen goes off. The screen lighting up on the lock screen is not a use.
 * The night is watched from the Night Lock's start:
 *  - fell asleep: the end of the last use before the first SETTLE (60 min) without an unlock;
 *  - after that, a use is a night wake-up ("up at 3:00 am for 2 min"): it doesn't restart the count, and its
 *    minutes are taken off the total;
 *  - woke up: the first unlock at or after the morning (4:00 am, or an earlier wake alarm).
 */

/** One use of the phone: unlocked at [on], screen off at [off] (epoch ms). */
@Serializable
data class UseSpan(val on: Long, val off: Long)

/** One night's sleep: asleep from [asleep] to [woke], [ups] the night wake-ups, [sleptMs] the time asleep. */
@Serializable
data class SleepRec(
    /** The morning the night ends on (yyyy-MM-dd). */
    val morning: String,
    val asleep: Long,
    val woke: Long,
    val sleptMs: Long,
    val ups: List<UseSpan> = emptyList(),
)

object SleepCore {
    /** How long without an unlock counts as asleep. */
    const val SETTLE_MS = 60 * 60_000L
    /** Uses are kept this long on the phone. */
    const val KEEP_MS = 8 * 86_400_000L
    /** Shorter than this, or longer than this, isn't a night's sleep. */
    const val MIN_SLEEP_MS = 30 * 60_000L
    const val MAX_SLEEP_MS = 16 * 3600_000L

    /** [spans] sorted, cut to [from, to], with overlapping or touching ones joined. */
    fun normalize(spans: List<UseSpan>, from: Long, to: Long): List<UseSpan> {
        val out = ArrayList<UseSpan>()
        for (s in spans.filter { it.off >= it.on }.sortedBy { it.on }) {
            val on = maxOf(s.on, from)
            val off = minOf(s.off, to)
            if (off < on || s.on > to || s.off < from) continue
            val last = out.lastOrNull()
            if (last != null && on <= last.off) out[out.size - 1] = UseSpan(last.on, maxOf(last.off, off))
            else out += UseSpan(on, off)
        }
        return out
    }

    /**
     * The night that started at [nightStart] (the Night Lock's start), with the morning from [morningFrom].
     * [now] is how far the phone's record goes. Null until the first unlock of the morning (still asleep, or
     * no record), or when no stretch of [SETTLE_MS] without an unlock was found. [awakeAt]: the person was up for sure
     * then (the wake check, "Woke up early"), also when the phone was unlocked before the morning or not at all.
     */
    fun night(uses: List<UseSpan>, morning: String, nightStart: Long, morningFrom: Long, now: Long, awakeAt: Long? = null): SleepRec? {
        if (now <= nightStart || morningFrom <= nightStart) return null
        val spans = normalize(uses, nightStart, now)
        val wake = listOfNotNull(spans.firstOrNull { it.on >= morningFrom }?.on, awakeAt?.takeIf { it in morningFrom..now }).minOrNull() ?: return null
        val before = spans.filter { it.on < wake }
        var from = nightStart
        var asleep: Long? = null
        for (s in before) {
            if (s.on - from >= SETTLE_MS) {
                asleep = from
                break
            }
            from = maxOf(from, s.off)
        }
        if (asleep == null) {
            if (wake - from < SETTLE_MS) return null
            asleep = from
        }
        val ups = before.filter { it.on >= asleep }
        val upMs = ups.sumOf { minOf(it.off, wake) - it.on }
        val slept = wake - asleep - upMs
        if (slept < MIN_SLEEP_MS || slept > MAX_SLEEP_MS) return null
        return SleepRec(morning, asleep, wake, slept, ups)
    }

    /** "7 h 28 m", "45 m". */
    fun dur(ms: Long): String {
        val min = ms / 60_000L
        val h = min / 60
        val m = min % 60
        return when {
            h == 0L -> "$m m"
            m == 0L -> "$h h"
            else -> "$h h $m m"
        }
    }

    /** "up once at 3:00 am (2 m)", "up 3 times (12 m)", or null. [fmt] gives a clock time. */
    fun upsText(r: SleepRec, fmt: (Long) -> String): String? {
        if (r.ups.isEmpty()) return null
        val ms = r.ups.sumOf { minOf(it.off, r.woke) - it.on }
        val len = if (ms < 60_000L) "under a minute" else dur(ms)
        return if (r.ups.size == 1) "up once at ${fmt(r.ups[0].on)} ($len)" else "up ${r.ups.size} times ($len)"
    }

    /** The phone's list after an unlock at [at]: a use still open (its screen-off was missed) ends where it began. */
    fun unlocked(list: List<UseSpan>, open: Long, at: Long): Pair<List<UseSpan>, Long> {
        val closed = if (open > 0) list + UseSpan(open, open) else list
        return trim(closed, at) to at
    }

    /** The list after the screen went off at [at] (nothing open: unchanged). */
    fun screenOff(list: List<UseSpan>, open: Long, at: Long): List<UseSpan> =
        if (open <= 0 || at < open) list else trim(list + UseSpan(open, at), at)

    /** Only the last [KEEP_MS]. */
    fun trim(list: List<UseSpan>, now: Long): List<UseSpan> = list.filter { it.off >= now - KEEP_MS }
}
