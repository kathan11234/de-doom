package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComingCoreTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private fun at(name: String, inMin: Long) = Coming(Coming.Kind.ALARM, name, now + inMin * min, Glyph.BELL, LiveNow.Go.ALARMS)

    @Test fun soonestFirstWithinADay() {
        val l = ComingCore.pick(listOf(at("late", 600), at("past", -1), at("now", 0), at("first", 5), at("edge", 1440), at("far", 1441)), now)
        assertEquals(listOf("first", "late", "edge"), l.map { it.name })
    }

    @Test fun theSameThingOnce() {
        assertEquals(1, ComingCore.pick(listOf(at("a", 5), at("a", 5)), now).size)
        assertEquals("two alarms at one time are two", 2, ComingCore.pick(listOf(at("a", 5), at("b", 5)), now).size)
    }

    @Test fun countsDownInTheLastHour() {
        assertTrue(ComingCore.soon(at("a", 60), now))
        assertFalse(ComingCore.soon(at("a", 61), now))
    }

    @Test fun theClockSaysWhatItCountsTo() {
        assertEquals("Night Lock in", ComingCore.counting(at("Night Lock", 45)))
        assertEquals("Night Lock ends in", ComingCore.counting(at("Night Lock ends by", 45)))
        assertEquals("Wake check within", ComingCore.counting(at("Wake check by", 3).copy(kind = Coming.Kind.WAKE_CHECK)))
    }

    @Test fun theWakeCheckRunningOutIsNotAnEndToCelebrate() {
        val i = LiveNow.Island("Wake check by", "Wake check by", Glyph.SUN, LiveNow.Go.HOME, endsAt = now + min)
        assertTrue(i.ends)
        assertFalse(i.copy(lapses = true).ends)
    }

    @Test fun shortWords() {
        assertEquals("6:20", ComingCore.small("6:20 am"))
        assertEquals("Study", ComingCore.words("📚 Study"))
        assertEquals("🎉", ComingCore.words("🎉"))
    }
}
