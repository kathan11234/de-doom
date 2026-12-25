package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxCoreTest {
    private val now = 1_800_000_000_000L
    private fun item(id: String, at: Long = now, seen: Boolean = false) = InboxItem(id, at, id, seen = seen)

    @Test fun newestFirstAndBatchKeepsItsOrder() {
        val l = InboxCore.add(listOf(item("old", now - 1000)), listOf(item("a"), item("b")), now)
        assertEquals(listOf("a", "b", "old"), l.map { it.id })
    }

    @Test fun keepsAtMostAHundred() {
        val l = InboxCore.add((1..100).map { item("o$it") }, listOf(item("new")), now)
        assertEquals(InboxCore.MAX, l.size)
        assertEquals("new", l.first().id)
        assertEquals("o99", l.last().id)
    }

    @Test fun dropsAfterFourteenDays() {
        val l = InboxCore.prune(listOf(item("in", now - InboxCore.KEEP_MS + 1), item("out", now - InboxCore.KEEP_MS)), now)
        assertEquals(listOf("in"), l.map { it.id })
    }

    @Test fun unreadUntilSeen() {
        val l = listOf(item("a"), item("b", seen = true))
        assertEquals(1, InboxCore.unread(l))
        assertEquals(0, InboxCore.unread(InboxCore.seen(l, "a")))
        assertEquals("only that one", 1, InboxCore.unread(InboxCore.seen(l, "b")))
        assertEquals("once", InboxCore.seen(l, "a"), InboxCore.seen(InboxCore.seen(l, "a"), "a"))
    }

    @Test fun theDropletMovesOnlyForNewerOnes() {
        val l = listOf(item("c"), item("b"), item("a"))
        assertEquals("c", InboxCore.news(l, ""))
        assertEquals("c", InboxCore.news(l, "b"))
        assertEquals(null, InboxCore.news(l, "c"))
        assertEquals("reading the newest is no news", null, InboxCore.news(InboxCore.seen(l, "c"), "c"))
        assertEquals(null, InboxCore.news(listOf(item("x", seen = true)), ""))
    }

    @Test fun aNeedMovesTheDropletOnceAndIsNotUnread() {
        val l = listOf(item("n", seen = true).copy(need = true), item("a", seen = true))
        assertEquals(0, InboxCore.unread(l))
        assertEquals("n", InboxCore.news(l, "a"))
        assertEquals(null, InboxCore.news(l, "n"))
    }

    @Test fun needsMostUrgentFirstAndOnlySomeCount() {
        fun need(id: String, l: Need.Level, counts: Boolean = true) = Need(id, id, "", Glyph.BELL, l, counts)
        val l = NeedsCore.sort(listOf(need("mine", Need.Level.WAITING, false), need("ask", Need.Level.REVIEW), need("rules", Need.Level.BAD, false), need("setup", Need.Level.SOON)))
        assertEquals(listOf("rules", "setup", "ask", "mine"), l.map { it.id })
        assertEquals(2, NeedsCore.count(l))
    }

    @Test fun headingLine() = assertEquals(
        listOf("2 need you · 1 unread", "1 needs you", "3 unread", "All read", "Nothing yet"),
        listOf(NeedsCore.line(2, 1, false), NeedsCore.line(1, 0, false), NeedsCore.line(0, 3, false), NeedsCore.line(0, 0, false), NeedsCore.line(0, 0, true)),
    )

    @Test fun badgeStopsAt99() =
        assertEquals(listOf("", "1", "99", "99+"), listOf(0, 1, 99, 100).map { InboxCore.badge(it) })

    @Test fun agesSayAgo() = assertEquals(listOf("Now", "5 min ago", "1 h ago"), listOf(0L, 300_000L, 3600_000L).map { InboxCore.ago(now - it, now) })

    @Test fun brokenRulesCountedOnce() {
        assertEquals("Missed workout 4 times, late for college. You can appeal.", NeedsCore.broken(List(4) { "missed workout" } + "late for college", true))
        assertEquals("Missed study.", NeedsCore.broken(listOf("missed study"), false))
    }

    @Test fun ages() = assertEquals(
        listOf("Now", "1 min", "59 min", "1 h", "23 h", "2 d"),
        listOf(59_999L, 60_000L, 59 * 60_000L, 3600_000L, 24 * 3600_000L - 1, 49 * 3600_000L).map { InboxCore.age(now - it, now) },
    )

    @Test fun listsKeptBeforeTheIconStillRead() {
        val r = StoredList.read("""[{"id":"a","at":1,"title":"A","seen":true}]""", InboxItem.serializer())
        assertEquals(listOf(InboxItem("a", 1, "A", seen = true)), r.items)
    }

    @Test fun unreadableEntriesStayStored() {
        val r = StoredList.read("""[{"id":"a","at":1,"title":"A"},{"kind":"later"}]""", InboxItem.serializer())
        assertEquals(1, r.items.size)
        assertTrue(StoredList.write(r.items, InboxItem.serializer(), r.unread).contains("later"))
    }

    @Test fun staysOnThePhone() = assertEquals(null, BackupSchema.kind(BackupSchema.DB, "inbox"))
}
