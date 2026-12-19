package com.dedoom.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoredListTest {
    enum class Kind { WAKE, STUDY }

    @Serializable
    data class Entry(val id: String, val kind: Kind, val note: String = "")

    private val ser = Entry.serializer()

    @Test fun nothingStoredIsAnEmptyList() {
        val r = StoredList.read(null, ser)
        assertTrue(r.items.isEmpty())
        assertTrue(r.unread.isEmpty())
        assertFalse(r.broken)
    }

    @Test fun aNormalListReadsAndWritesAsBefore() {
        val list = listOf(Entry("a", Kind.WAKE), Entry("b", Kind.STUDY, "late"))
        val stored = JsonCfg.encodeToString(ListSerializer(ser), list)
        val r = StoredList.read(stored, ser)
        assertEquals(list, r.items)
        assertTrue(r.unread.isEmpty())
        // Same text as the old writer, so nothing changes for lists that read fine.
        assertEquals(stored, StoredList.write(list, ser, r.unread))
    }

    @Test fun anEntryThisVersionCantReadIsKeptNotDropped() {
        // "GYM" is a kind from a newer version: before, the whole list read as empty.
        val stored = """[{"id":"a","kind":"WAKE"},{"id":"b","kind":"GYM","extra":1},{"id":"c","kind":"STUDY"}]"""
        val r = StoredList.read(stored, ser)
        assertEquals(listOf(Entry("a", Kind.WAKE), Entry("c", Kind.STUDY)), r.items)
        assertEquals(1, r.unread.size)
        assertFalse(r.broken)

        // A write (here: one entry removed, one added) keeps the unknown entry exactly as stored.
        val next = r.items.filter { it.id != "a" } + Entry("d", Kind.WAKE)
        val written = StoredList.write(next, ser, r.unread)
        assertTrue(written, written.contains("""{"id":"b","kind":"GYM","extra":1}"""))
        val again = StoredList.read(written, ser)
        assertEquals(next, again.items)
        assertEquals(r.unread, again.unread)
    }

    @Test fun textThatIsntAListIsBroken() {
        for (s in listOf("", "not json", """{"id":"a","kind":"WAKE"}""", "[{\"id\":")) {
            val r = StoredList.read(s, ser)
            assertTrue(s, r.broken)
            assertTrue(s, r.items.isEmpty())
        }
    }

    @Test fun entriesThatArentObjectsAreKeptToo() {
        val r = StoredList.read("""[{"id":"a","kind":"WAKE"},42,null]""", ser)
        assertEquals(listOf(Entry("a", Kind.WAKE)), r.items)
        assertEquals(2, r.unread.size)
        assertEquals("""[{"id":"a","kind":"WAKE"},42,null]""", StoredList.write(r.items, ser, r.unread))
    }
}
