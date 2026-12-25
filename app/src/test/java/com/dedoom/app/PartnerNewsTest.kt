package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartnerNewsTest {
    private fun lines(w: Wire, ask: List<Request>, seen: Set<String> = emptySet()) = PartnerNews.lines(w, emptyList(), emptyList(), ask, seen) { "6:00 pm" }

    @Test fun anEmergencyUnlockIsOneLineThatWaitsForMyAnswer() {
        val r = Request("u1", RKind.UNLOCK, 1, "locked out", minutes = 30, instant = true)
        val w = Wire(from = Profile("x", "P"), ts = 1, requests = listOf(r))
        val l = lines(w, listOf(r)).single()
        assertEquals("Your partner used an emergency unlock (30 min): “locked out”", l.text)
        assertTrue(l.asks)
        assertTrue(lines(w, listOf(r), setOf(l.key)).isEmpty())
        assertFalse("already answered", lines(w, emptyList()).single().asks)
    }

    @Test fun aRequestStillAsksAndASickDayIsNews() {
        val ask = Request("m1", RKind.UNLOCK, 1, "", minutes = 15, more = "com.a.app", label = "Insta")
        val sick = Request("s1", RKind.SICK, 1, "flu", status = RStatus.AUTO)
        val l = lines(Wire(from = Profile("x", "P"), ts = 1, requests = listOf(ask, sick), overrides = listOf(5)), listOf(ask))
        assertEquals(listOf(true, false, false), l.map { it.asks })
        assertEquals(listOf("r:m1", "i:s1", "o:5"), l.map { it.key })
        assertEquals(listOf("More time asked", "Sick day", "Emergency call"), l.map { it.title })
    }

    @Test fun aNewPickIsAskedForOnceMore() {
        val b = Break("b1", "2026-12-20", Rule.WORKOUT, 2, status = BStatus.OPEN)
        val w = Wire(from = Profile("x", "P"), ts = 1, options = listOf(PenaltyOption("o1", PType.BLOCK_CONTACT, "No games")))
        fun news(b: Break, seen: Set<String>) = PartnerNews.lines(w, listOf(b), emptyList(), emptyList(), seen) { "" }
        val first = news(b, emptySet()).single()
        assertEquals("Pick up to 2 penalties", first.title)
        assertEquals("b:b1", first.request)
        assertTrue(news(b, setOf(first.key)).isEmpty())
        assertTrue(news(b.copy(repick = 9), setOf(first.key)).single().text.endsWith("Pick again."))
    }
}
