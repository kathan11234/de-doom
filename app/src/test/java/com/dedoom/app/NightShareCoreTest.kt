package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class NightShareCoreTest {
    private fun at(d: String, h: Int, m: Int = 0): Long = LocalDate.parse(d).atTime(h, m).toEpochSecond(ZoneOffset.UTC) * 1000
    private val noon: (LocalDate) -> Long = { it.atTime(12, 0).toEpochSecond(ZoneOffset.UTC) * 1000 }

    private val tonight = LocalDate.parse("2026-12-18")
    private fun owner(overs: List<NightOver> = emptyList(), nowMorning: LocalDate = tonight) =
        NightShareCore.Owner(tonight, nowMorning, overs, noon)

    private fun edit(id: String, act: String, at: Long, morning: String = "2026-12-18", start: Long = 0) =
        NightEdit(id, at, act, morning, start)

    @Test fun setStartAppliesForTonight() {
        val now = at("2026-12-17", 20)
        val e = edit("aaaaaa1", NightShareCore.Act.START, now - 60_000, start = at("2026-12-18", 0, 30))
        val r = NightShareCore.judge(listOf(e), emptySet(), owner(), now).single()
        assertEquals("", r.ack.why)
        assertEquals(at("2026-12-18", 0, 30), r.over!!.start)
        assertEquals(0L, r.over!!.off)
    }

    @Test fun startOutsideTheNightIsInvalid() {
        val now = at("2026-12-17", 20)
        val e = edit("aaaaaa2", NightShareCore.Act.START, now, start = at("2026-12-18", 13))
        val r = NightShareCore.judge(listOf(e), emptySet(), owner(), now).single()
        assertEquals(NightShareCore.Why.INVALID, r.ack.why)
        assertNull(r.over)
    }

    @Test fun anotherNightIsStale() {
        val now = at("2026-12-17", 20)
        val e = edit("aaaaaa3", NightShareCore.Act.OFF, now, morning = "2026-12-16")
        assertEquals(NightShareCore.Why.STALE, NightShareCore.judge(listOf(e), emptySet(), owner(), now).single().ack.why)
    }

    @Test fun oldEditsExpire() {
        val now = at("2026-12-17", 20)
        val off = edit("aaaaaa4", NightShareCore.Act.OFF, now - NightShareCore.MAX_AGE_MS - 1)
        val on = edit("aaaaaa5", NightShareCore.Act.ON, now - NightShareCore.ON_MAX_AGE_MS - 1)
        val r = NightShareCore.judge(listOf(off, on), emptySet(), owner(), now)
        assertTrue(r.all { it.ack.why == NightShareCore.Why.EXPIRED })
    }

    @Test fun duplicatesAndDoneAreSkipped() {
        val now = at("2026-12-17", 20)
        val e = edit("aaaaaa6", NightShareCore.Act.OFF, now)
        assertTrue(NightShareCore.judge(listOf(e), setOf("aaaaaa6"), owner(), now).isEmpty())
        assertEquals(1, NightShareCore.judge(listOf(e, e), emptySet(), owner(), now).size)
    }

    @Test fun newestWinsAndOlderIsRefused() {
        val now = at("2026-12-17", 22)
        val off = edit("aaaaaa7", NightShareCore.Act.OFF, now - 10_000)
        val start = edit("aaaaaa8", NightShareCore.Act.START, now - 20_000, start = at("2026-12-18", 1))
        val r = NightShareCore.judge(listOf(off, start), emptySet(), owner(), now)
        // Oldest first: the start applies, then the newer off.
        assertEquals(listOf("aaaaaa8", "aaaaaa7"), r.map { it.edit.id })
        val final = NightShareCore.keepOvers(emptyList(), r.mapNotNull { it.over }).single()
        assertTrue(final.off > 0)
        // An edit made before the one in force is refused.
        val late = edit("aaaaaa9", NightShareCore.Act.START, now - 30_000, start = at("2026-12-18", 2))
        val r2 = NightShareCore.judge(listOf(late), emptySet(), owner(listOf(final)), now).single()
        assertEquals(NightShareCore.Why.OLDER, r2.ack.why)
    }

    @Test fun turnOnNowStartsAtThePressNeverInTheFuture() {
        val now = at("2026-12-17", 21)
        val e = edit("aaaaab1", NightShareCore.Act.ON, now + 60_000) // the manager's clock runs ahead
        val r = NightShareCore.judge(listOf(e), emptySet(), owner(), now).single()
        assertEquals(now, r.over!!.start)
        assertEquals("2026-12-18", r.over!!.morning)
    }

    @Test fun turnOnAfterWakeCheckUsesTheCurrentMorning() {
        val now = at("2026-12-18", 9)
        val e = edit("aaaaab2", NightShareCore.Act.ON, now - 1000, morning = "2026-12-19")
        val r = NightShareCore.judge(listOf(e), emptySet(), NightShareCore.Owner(LocalDate.parse("2026-12-19"), LocalDate.parse("2026-12-18"), emptyList(), noon), now).single()
        assertEquals("2026-12-18", r.over!!.morning)
        // Locked again after the 7 am wake check, until the night's end.
        assertTrue(NightShareCore.isNight(now + 1000, at("2026-12-17", 23), at("2026-12-18", 12), at("2026-12-18", 7), r.over))
    }

    @Test fun isNightRules() {
        val planned = at("2026-12-17", 23)
        val end = at("2026-12-18", 12)
        // Usual night.
        assertTrue(NightShareCore.isNight(at("2026-12-17", 23, 30), planned, end, null, null))
        assertFalse(NightShareCore.isNight(at("2026-12-17", 22), planned, end, null, null))
        // Wake check ends it.
        assertFalse(NightShareCore.isNight(at("2026-12-18", 8), planned, end, at("2026-12-18", 7), null))
        // Moved later.
        val later = NightOver("2026-12-18", start = at("2026-12-18", 0, 30))
        assertFalse(NightShareCore.isNight(at("2026-12-17", 23, 30), planned, end, null, later))
        assertTrue(NightShareCore.isNight(at("2026-12-18", 0, 31), planned, end, null, later))
        // Off for tonight.
        val off = NightOver("2026-12-18", off = at("2026-12-17", 21))
        assertFalse(NightShareCore.isNight(at("2026-12-18", 1), planned, end, null, off))
    }

    @Test fun managerSideSendAndResolve() {
        val now = at("2026-12-17", 20)
        val e = edit("aaaaab3", NightShareCore.Act.OFF, now)
        val sent = listOf(SentNightEdit(e, "L1"), SentNightEdit(edit("aaaaab4", NightShareCore.Act.ON, now), "L2"))
        assertEquals(listOf(e), NightShareCore.toSend(sent, "L1", now))
        val ack = NightAck("aaaaab3", now + 5000, NightShareCore.Act.OFF)
        val after = NightShareCore.resolve(sent, "L1", listOf(ack), now + 6000)
        assertEquals(ack, after[0].ack)
        assertTrue(after[1].open)
        assertTrue(NightShareCore.toSend(after, "L1", now).isEmpty())
        val expired = NightShareCore.resolve(sent, "L1", emptyList(), now + NightShareCore.MAX_AGE_MS + 1)
        assertEquals(NightShareCore.Why.EXPIRED, expired[0].gone)
    }

    @Test fun acksOnlyForThisLink() {
        val now = at("2026-12-17", 20)
        val recs = listOf(NightAckRec("L1", NightAck("aaaaab5", now)), NightAckRec("L2", NightAck("aaaaab6", now)))
        assertEquals(listOf("aaaaab5"), NightShareCore.acksToSend(recs, "L1", emptySet(), now).map { it.id })
        assertTrue(NightShareCore.acksToSend(recs, null, emptySet(), now).isEmpty())
    }
}
