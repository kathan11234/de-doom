package com.dedoom.app

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HomeLensMorphTest {
    private val chip = Rect(300f, 200f, 380f, 234f)
    private val card = Rect(14f, 240f, 346f, 640f)
    private fun at(p: Float) = HomeLensMorph(chip, 17f, card, p)

    @Test fun startsAsTheControlAndEndsAsTheCard() {
        assertEquals(chip, at(0f).skin)
        assertEquals(17f, at(0f).corner, .01f)
        assertEquals(0f, at(0f).content, 0f)
        assertEquals(1f, at(0f).control, 0f)
        val end = at(1f)
        for ((a, b) in listOf(end.skin.left to card.left, end.skin.top to card.top, end.skin.right to card.right, end.skin.bottom to card.bottom)) assertEquals(b, a, .01f)
        assertEquals(HomeLensMorph.CORNER, end.corner, .01f)
        assertEquals(1f, end.content, 0f)
        assertEquals(0f, end.control, 0f)
        assertEquals(0f, end.seed, 0f)
    }

    @Test fun turningBackAnywhereNeverJumps() {
        var last = at(0f)
        for (i in 1..260) {
            val m = at(i / 200f)
            assertTrue("width at $i", abs(m.skin.width - last.skin.width) < 4f)
            assertTrue("height at $i", abs(m.skin.height - last.skin.height) < 4f)
            assertTrue("corner at $i", abs(m.corner - last.corner) < 1.2f)
            assertTrue("corner fits at $i", m.corner <= minOf(m.skin.width, m.skin.height) / 2 + .01f)
            last = m
        }
    }

    @Test fun aCardAlwaysRestsInsideItsRoom() {
        for (y in listOf(0f, 60f, 400f, 900f)) for (h in listOf(62f, 300f, 700f)) for (compact in listOf(true, false)) {
            val r = HomeLensMorph.place(Rect(330f, y, 358f, y + 30f), 332f, h, 360f, 32f, 732f, compact, 12f)
            assertTrue("$y $h $r", r.left >= 12f && r.right <= 348.01f && r.top >= 32f && r.bottom <= 732.01f)
        }
    }

    @Test fun widthsFitNarrowPhonesAndLargeText() {
        assertEquals(285f, HomeLensMorph.width(360f, true), 0f)
        assertEquals(296f, HomeLensMorph.width(320f, true, 2f), 0f)
        assertEquals(292f, HomeLensMorph.width(320f, false), 0f)
        assertEquals(480f, HomeLensMorph.width(900f, false), 0f)
    }

    @Test fun anOpenCardIsKeptThroughATurnedScreen() {
        for (card in listOf(HomeCard.Guard, HomeCard.Adjust, HomeCard.Tasks, HomeCard.Routine("sched:x_1"), HomeCard.Add(20_800), HomeCard.Task("a:b"))) assertEquals(card, HomeCard.decode(card.encode()))
        assertNull(HomeCard.decode(HomeCard.Done.encode()))
        assertNull(HomeCard.decode("add:x"))
        assertNull(HomeCard.decode(""))
    }

    @Test fun thePartnerCardGrowsStraightFromItsButton() {
        assertEquals(chip, peekSkin(chip, card, 0f))
        assertEquals(card, peekSkin(chip, card, 1f))
        assertEquals((chip.left + card.left) / 2, peekSkin(chip, card, .5f).left, .01f)
        assertEquals(500L, PARTNER_HOLD_MS)
    }
}
