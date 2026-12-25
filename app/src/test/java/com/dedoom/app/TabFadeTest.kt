package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TabFadeTest {
    private val home = listOf(1f, 0f, 0f, 0f)

    @Test fun oneChangeIsAPlainCrossfade() {
        assertEquals(home, TabFadeCore.at(home, 2, 0f))
        assertEquals(listOf(.75f, 0f, .25f, 0f), TabFadeCore.at(home, 2, .25f))
        assertEquals(listOf(0f, 0f, 1f, 0f), TabFadeCore.at(home, 2, 1f))
        assertEquals(170, TabFadeCore.ms(170, 0f))
    }

    /** 0.6.1: each tab ran its own fade, so quick changes left them faint together and the wallpaper flashed through. */
    @Test fun howeverOftenInterruptedTheyAddUpToOne() {
        val r = Random(7)
        repeat(300) {
            var a = home
            repeat(12) {
                val to = r.nextInt(4)
                val before = a
                a = TabFadeCore.at(TabFadeCore.start(a, 0, 1f), to, r.nextFloat())
                assertEquals(1f, a.sum(), 1e-4f)
                assertTrue("the picked one never fades", a[to] >= before[to] - 1e-6f)
                assertTrue(a.all { it in 0f..1.0001f })
            }
        }
    }

    @Test fun aReversalGoesOnFromWhereItIsAndTakesOnlyTheRest() {
        val half = TabFadeCore.at(home, 1, .5f)
        assertEquals(half, TabFadeCore.at(TabFadeCore.start(half, 1, 1f), 0, 0f))
        assertEquals(85, TabFadeCore.ms(170, half[0]))
    }

    @Test fun aTabCoveredByAPageIsNotSeenLeaving() {
        assertEquals(0f, TabFadeCore.at(TabFadeCore.start(home, 0, 0f), 3, .01f)[0], 0f)
        assertEquals(.3f, TabFadeCore.start(home, 0, .3f)[0], 0f)
    }
}
