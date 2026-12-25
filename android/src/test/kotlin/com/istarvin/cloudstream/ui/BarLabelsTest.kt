package com.istarvin.cloudstream.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.assertEquals
import org.junit.Test

/** The web's rule, tested in `nav-labels.test.ts`. */
class BarLabelsTest {
    private fun after(vararg down: Float, across: Float = 0f) = BarLabels(hideAfter = 60f, showAfter = 12f).apply {
        for (y in down) onPostScroll(Offset(-across, -y), Offset.Zero, NestedScrollSource.UserInput)
    }

    @Test
    fun namesHideAfterSixtyDown() {
        assertEquals(false, after(59f).hidden)
        assertEquals(true, after(20f, 20f, 20f).hidden)
    }

    @Test
    fun aTurnStartsCountingAgain() = assertEquals(false, after(40f, -5f, 45f).hidden)

    @Test
    fun namesComeBackOnTheWayUpButNotForATremble() {
        assertEquals(true, after(200f, -5f).hidden)
        assertEquals(false, after(200f, -5f, -7f).hidden)
    }

    @Test
    fun aShelfScrolledSidewaysChangesNothing() = assertEquals(false, after(0f, 0f, across = 500f).hidden)

    @Test
    fun anotherScreenShowsThem() = assertEquals(false, after(200f).apply { reset() }.hidden)
}
