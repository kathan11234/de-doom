package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogShareCoreTest {
    private val day = 86_400_000L
    private val now = 100 * day
    private val size: (SharedLog) -> Int = { JsonCfg.encodeToString(SharedLog.serializer(), it).length }

    @Test fun keepsLastWeekOldestFirst() {
        val events = listOf(
            SharedLog(now - 8 * day, "WAKE_DONE", "old"),
            SharedLog(now - 2 * day, "WORKOUT", "b"),
            SharedLog(now - day, "WAKE_DONE", "a"),
        )
        val out = LogShareCore.pick(events, now, size = size)
        assertEquals(listOf("b", "a"), out.map { it.detail })
    }

    @Test fun dropsNotSentTypesAndFuture() {
        val events = listOf(
            SharedLog(now - 1000, "PARTNER_GAP", "x"),
            SharedLog(now - 1000, "BACKUP_SERVER", "x"),
            SharedLog(now - 1000, "UNLINK", "x"),
            SharedLog(now - 1000, "SYNC_REVOKED", "x"),
            SharedLog(now - 1000, "LINK_CANCEL", "x"),
            SharedLog(now + 10 * 60_000L, "WAKE_DONE", "future"),
            SharedLog(now - 1000, "SYNC_OFFLINE", "kept"),
        )
        assertEquals(listOf("kept"), LogShareCore.pick(events, now, size = size).map { it.detail })
    }

    @Test fun sleepTimesOnlyWhileSleepIsShared() {
        val events = listOf(SharedLog(now - 3, "SLEEP", "s"), SharedLog(now - 2, "WOKE_UP", "w"), SharedLog(now - 1, "WAKE_DONE", "check"))
        assertEquals(listOf("check"), LogShareCore.pick(events, now, size = size).map { it.detail })
        assertEquals(listOf("s", "w", "check"), LogShareCore.pick(events, now, sleepShared = true, size = size).map { it.detail })
    }

    @Test fun aPeekIsSentWithoutTheApp() {
        assertEquals(SharedLog(now - 1, "PEEK"), LogShareCore.pick(listOf(SharedLog(now - 1, "PEEK", "Instagram: 5-min peek")), now, size = size).single())
    }

    @Test fun budgetKeepsNewest() {
        val events = (1..200).map { SharedLog(now - it * 60_000L, "WAKE_DONE", "entry $it") }
        val out = LogShareCore.pick(events, now, maxBytes = 1_000, size = size)
        assertTrue(out.isNotEmpty())
        assertTrue(out.sumOf { size(it) + 1 } + 2 <= 1_000)
        // The newest entry is kept; the oldest kept is newer than any dropped one.
        assertEquals("entry 1", out.last().detail)
        assertEquals(out.sortedBy { it.at }, out)
    }

    @Test fun longDetailIsCut() {
        val out = LogShareCore.pick(listOf(SharedLog(now - 1, "ERROR", "x".repeat(1000))), now, size = size)
        assertEquals(LogShareCore.MAX_DETAIL, out.single().detail.length)
    }
}
