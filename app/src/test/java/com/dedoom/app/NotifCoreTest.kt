package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NotifCoreTest {
    private fun msg(n: Int, tag: String = "m$n") = NotifCore.Posted(tag, Notif.ID_PARTNER, n.toLong())
    private val ask = NotifCore.REQUEST

    /** Two kinds with one number: the week's summary went with the emergency unlock's countdown (A6). */
    @Test fun noTwoKindsShareANumber() {
        val ids = listOf("Notif.kt", "LiveNow.kt", "Weekly.kt").flatMap { f ->
            Regex("""const val (ID\w*) = (\d+)""").findAll(File("src/main/java/com/dedoom/app/$f").readText()).map { it.groupValues[1] to it.groupValues[2] }
        }
        assertTrue("found $ids", ids.size > 15)
        assertEquals(emptyMap<String, List<Any>>(), ids.groupBy { it.second }.filter { it.value.size > 1 })
    }

    @Test fun roomIsMadeFromTheOldestOrdinaryOnes() {
        assertEquals(emptyList<Any>(), NotifCore.toDrop((1..3).map { msg(it) }, max = 4))
        val shown = listOf(msg(3), msg(1, "${ask}r:1"), msg(2))
        assertEquals("one place short", listOf(msg(2)), NotifCore.toDrop(shown, max = 3))
        assertEquals("a request only at the very end", listOf(2L, 3L, 1L), NotifCore.toDrop(shown, max = 1).map { it.at })
        assertTrue("alarms and countdowns fit under Android's 50", NotifCore.MAX_MESSAGES <= 45)
    }

    @Test fun onlyAnsweredRequestsGo() {
        val shown = listOf(msg(1), msg(2, "${ask}r:a"), msg(3, "${ask}c:b"), msg(4, "${ask}p:x"))
        assertEquals(listOf(2L, 4L), NotifCore.answered(shown, setOf("c:b")).map { it.at })
    }

    @Test fun theNightlyNoteKnowsTheMorning() {
        assertEquals("Your apps come back after your morning check.", NotifCore.nightText(true, "12:00 pm"))
        assertTrue(NotifCore.nightText(false, "9:00 am").startsWith("Your apps open at 9:00 am"))
    }
}
