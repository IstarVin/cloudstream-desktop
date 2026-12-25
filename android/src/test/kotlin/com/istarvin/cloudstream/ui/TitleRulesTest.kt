package com.istarvin.cloudstream.ui

import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.ui.unit.dp
import desktop.api.Episode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleRulesTest {
    private fun season(count: Int, picture: (Int) -> String? = { "picture" }) =
        (1..count).map { Episode("$it", null, 1, it, picture(it), null, null, null) }

    @Test fun cardsForAShortSeasonWithAPictureOfItsOwn() {
        assertTrue(showsCards(season(1)))
        assertTrue(showsCards(season(20)))
        assertTrue(showsCards(season(8) { n -> "picture".takeIf { n == 8 } }))
        assertFalse(showsCards(season(21)))
        assertFalse(showsCards(season(8) { null }))
        assertFalse(showsCards(season(8) { " " }))
        assertFalse(showsCards(emptyList()))
    }

    @Test fun aLengthInHoursAndMinutes() {
        assertEquals("2h 5m", runtimeText(125))
        assertEquals("45m", runtimeText(45))
        assertEquals("1h", runtimeText(60))
        assertEquals("1h 1m", runtimeText(61))
    }

    @Test fun backdropFollowsTheWidthWithinItsLimits() {
        // A phone: 1.33 of the width, never less than 420 nor more than 760.
        assertEquals(399f * 1.33f, backdropHeight(399.dp, 900.dp, wide = false).value, 0.01f)
        assertEquals(420.dp, backdropHeight(300.dp, 900.dp, wide = false))
        assertEquals(760.dp, backdropHeight(600.dp, 1200.dp, wide = false))
        // Wide: 0.45 of it, never more than 720.
        assertEquals(540f, backdropHeight(1200.dp, 1200.dp, wide = true).value, 0.01f)
        assertEquals(420.dp, backdropHeight(800.dp, 1200.dp, wide = true))
        assertEquals(720.dp, backdropHeight(1800.dp, 1200.dp, wide = true))
    }

    @Test fun focusStopsBelowWhatCoversTheTop() {
        // Scrolls back to what starts above the view, and leaves the rest.
        val spec = belowTop(
            object : BringIntoViewSpec {
                override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = minOf(offset, 0f)
            },
            top = 100f,
        )
        assertEquals(-60f, spec.calculateScrollDistance(40f, 50f, 800f), 0.01f)
        assertEquals(0f, spec.calculateScrollDistance(100f, 50f, 800f), 0.01f)
    }

    @Test fun backdropLeavesRoomInTheWindow() {
        // The window's share wins over the least height, but never goes under 240.
        assertEquals(360.dp, backdropHeight(360.dp, 500.dp, wide = false))
        // A wide pane takes less of it.
        assertEquals(300f, backdropHeight(800.dp, 500.dp, wide = true).value, 0.01f)
        assertEquals(240.dp, backdropHeight(800.dp, 360.dp, wide = true))
    }
}
