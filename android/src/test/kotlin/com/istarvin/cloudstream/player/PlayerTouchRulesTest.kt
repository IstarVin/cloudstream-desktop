package com.istarvin.cloudstream.player

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerTouchRulesTest {
    private val length = 2_700_000L
    private val at = 754_000L

    @Test fun `the time names the length, or what is left of it`() {
        assertEquals("12:34 / 45:00", timeLabel(at, length, timeLeft = false))
        assertEquals("12:34 / −32:26", timeLabel(at, length, timeLeft = true))
        assertEquals("a position past the end leaves nothing", "46:00 / −0:00", timeLabel(2_760_000, length, timeLeft = true))
        assertEquals("1:00:00 / 2:00:00", timeLabel(3_600_000, 7_200_000, timeLeft = false))
    }

    @Test fun `an unknown length leaves the position alone`() {
        assertEquals("12:34", timeLabel(at, 0, timeLeft = false))
        assertEquals("12:34", timeLabel(at, 0, timeLeft = true))
    }

    @Test fun `big words and icons take a window that is high as well as wide`() {
        assertTrue(largePlayer(1280.dp, 800.dp))
        assertFalse("a phone on its side", largePlayer(915.dp, 412.dp))
        assertFalse(largePlayer(800.dp, 1280.dp))
    }

    @Test fun `up next takes the largest layout that fits under the top row`() {
        assertEquals(UpNextSize.Full, upNextSize(172.dp, 1f))
        assertEquals("a window 360 high with the controls up", UpNextSize.Small, upNextSize(120.dp, 1f))
        assertEquals("large words need more room", UpNextSize.Small, upNextSize(140.dp, 1.3f))
        assertEquals("a window 320 high", UpNextSize.Row, upNextSize(77.dp, 1.3f))
    }

    @Test fun `skip runs out over ten seconds`() {
        assertEquals(1f, skipLeft(0), 0f)
        assertEquals(0.5f, skipLeft(5_000), 0.001f)
        assertEquals(0f, skipLeft(10_000), 0f)
        assertEquals(0f, skipLeft(60_000), 0f)
        assertEquals("held part way, it goes on from there", 0.2f, skipLeft(4_000, from = 0.6f), 0.001f)
    }

    @Test fun `skip stays with the controls, its time, or whoever is on it`() {
        assertTrue(skipVisible(controlsShown = false, timeUp = false, held = false))
        assertFalse(skipVisible(controlsShown = false, timeUp = true, held = false))
        assertTrue("it comes back with the controls", skipVisible(controlsShown = true, timeUp = true, held = false))
        assertTrue("it never leaves from under a finger or the focus", skipVisible(controlsShown = false, timeUp = true, held = true))
    }
}
