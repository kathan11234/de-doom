package com.dedoom.app

import android.content.Context

/**
 * Heartbeat for the lock guard (build 64). While it runs, the guard notes the time each minute; when it
 * stops cleanly it notes that too. When it starts again, a gap of [GuardGapCore.MIN_GAP_MS] or more in which
 * the phone was actually used (Android's usage records) goes in Logs, which the partner also sees. A phone
 * that simply slept has no app time in the gap, so nothing is logged. Log only: never a break or a penalty.
 */
object GuardGap {
    private const val K_BEAT = "guard_beat"
    private const val K_STOPPED = "guard_stopped_at"

    fun beat(c: Context) {
        Db.setLongSoon(c, K_BEAT, Clock.ms())
        ClockWatch.anchor(c)
    }

    fun stopped(c: Context) = Db.setLong(c, K_STOPPED, Clock.ms())

    /** When the guard last ran, while it is off: its clean stop, else its last heartbeat (0: never noted). */
    fun lastRan(c: Context): Long = Db.long(c, K_STOPPED).takeIf { it > 0 } ?: Db.long(c, K_BEAT)

    /** Called when the guard starts: logs the gap since it last ran, if the phone was used in it. */
    fun started(c: Context) {
        val now = Clock.ms()
        val stoppedAt = Db.long(c, K_STOPPED)
        val beat = Db.long(c, K_BEAT)
        Db.setLong(c, K_STOPPED, 0)
        Db.setLong(c, K_BEAT, now)
        val from = GuardGapCore.from(stoppedAt, beat, now) ?: return
        val used = AppUsage.totals(c, from, now)?.filterKeys { it != c.packageName }?.values?.sum()
        if (!GuardGapCore.worthLogging(stoppedAt > 0, used)) return
        val a = Night.fromMillis(from)
        val b = Night.fromMillis(now)
        val sameDay = a.toLocalDate() == b.toLocalDate()
        Store.logTech(
            c, "GUARD_GAP",
            if (sameDay) GuardGapCore.text(Night.fmtTime(from), Night.fmtTime(now), used) else GuardGapCore.text(Night.fmtDayTime(a), Night.fmtDayTime(b), used),
        )
    }
}

/** The pure part of [GuardGap]. */
object GuardGapCore {
    const val MIN_GAP_MS = 2 * 60_000L
    /** Less app time than this in a gap is the phone waking briefly (a notification, the clock). */
    const val MIN_USED_SEC = 60L

    /** Where the gap starts: the clean stop if there was one, else the last heartbeat. Null: no gap worth a look. */
    fun from(stoppedAt: Long, beat: Long, now: Long): Long? {
        val start = if (stoppedAt > 0) stoppedAt else beat
        if (start <= 0 || start > now) return null
        return if (now - start >= MIN_GAP_MS) start else null
    }

    /**
     * [usedSec]: app time in the gap, null without Usage access. Without it, only a clean stop (the guard was
     * switched off, not a sleeping phone) is logged.
     */
    fun worthLogging(cleanStop: Boolean, usedSec: Long?): Boolean =
        if (usedSec == null) cleanStop else usedSec >= MIN_USED_SEC

    fun text(from: String, to: String, usedSec: Long?): String =
        "Off from $from to $to" + if (usedSec != null) ", phone used for ${(usedSec + 59) / 60} min" else ""
}
