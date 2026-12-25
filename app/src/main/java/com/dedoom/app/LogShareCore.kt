package com.dedoom.app

import kotlinx.serialization.Serializable

/*
 * Partner › Activity | Logs (0.4.1). Plain Kotlin, unit-tested in LogShareCoreTest.
 *
 * Linked phones share their Activity and Logs entries with each other (being linked is the consent):
 * the last [LogShareCore.DAYS] days, only from this link ([PairScope.outgoing]), newest first up to
 * [LogShareCore.MAX_BYTES], so the state stays small enough to send. Not sent: what is about someone or
 * something else than this phone's day ([LogShareCore.NOT_SENT]), sleep and wake times while Sleep isn't
 * shared, and which app a peek was for. Unlinking sends the old link one last state without any.
 */

/** One Activity or Logs entry as the partner receives it. */
@Serializable
data class SharedLog(val at: Long, val type: String, val detail: String = "")

object LogShareCore {
    const val DAYS = 7
    /** Most bytes of entries in one state (JSON); the rest of the state needs room too. */
    const val MAX_BYTES = 12_000
    /** Longer details are cut: the list shows five lines at most. */
    const val MAX_DETAIL = 240

    /**
     * Never sent: gaps in the partner's own updates, the server's backups (only the owner can see to those), and
     * the end of an earlier link (a new partner would read about the last one). Changes of my own goals ("GOAL")
     * stay on this phone too.
     */
    private val NOT_SENT = setOf("PARTNER_GAP", "BACKUP_SERVER", "UNLINK", "SYNC_REVOKED", "LINK_CANCEL", "GOAL")
    /** When I slept and woke: only while Sleep is shared. The wake check's own result is always sent. */
    private val SLEEP = setOf("SLEEP", "WOKE_UP", "WOKE_EARLY")
    /** A peek at a used-up app limit is sent without the app's name: the partner gets the time only. */
    private const val PEEK = "PEEK"

    /**
     * What to send from [events]: the last [DAYS] days (nothing from the future beyond a minute of clock
     * skew), without [NOT_SENT] types ([sleepShared] false: without [SLEEP] either), newest first until [maxBytes] ([size] gives one entry's bytes),
     * returned oldest first.
     */
    fun pick(events: List<SharedLog>, now: Long, maxBytes: Int = MAX_BYTES, sleepShared: Boolean = false, size: (SharedLog) -> Int): List<SharedLog> {
        val from = now - DAYS * 86_400_000L
        val fresh = events
            .filter { it.at in from..(now + 60_000L) && it.type !in NOT_SENT && (sleepShared || it.type !in SLEEP) }
            .map { if (it.type == PEEK) it.copy(detail = "") else it }
            .map { if (it.detail.length > MAX_DETAIL) it.copy(detail = it.detail.take(MAX_DETAIL - 1) + "…") else it }
            .sortedByDescending { it.at }
        var used = 2
        val out = ArrayList<SharedLog>()
        for (e in fresh) {
            val n = size(e) + 1
            if (used + n > maxBytes) break
            used += n
            out += e
        }
        return out.sortedBy { it.at }
    }
}
