package com.istarvin.cloudstream.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardsTest {
    @Test fun timeLeftInACardsCorner() {
        assertEquals("19m left", shortTimeLeft(1560.0, 2700.0))
        assertEquals("1h 5m left", shortTimeLeft(0.0, 3900.0))
        assertEquals("2h left", shortTimeLeft(0.0, 7200.0))
        assertEquals("1m left", shortTimeLeft(2690.0, 2700.0))
        assertNull(shortTimeLeft(10.0, 0.0))
        assertNull(shortTimeLeft(10.0, Double.NaN))
    }

    @Test fun gutterGrowsWithTheWidth() {
        fun gutter(width: Int) = CatalogLayout(width = width.dp).gutter
        assertEquals(16.dp, gutter(360))
        assertEquals(24.dp, gutter(768))
        assertEquals(28.dp, gutter(1024))
        assertEquals(32.dp, gutter(1440))
        assertEquals(40.dp, CatalogLayout(television = true, width = 884.dp).gutter)
    }

    @Test fun artworkHasTheSameWidthInsideEveryInset() {
        fun artwork(layout: CatalogLayout) = listOf(layout.posterWidth, layout.landscapeWidth).map { it - layout.cardInset * 2 }
        assertEquals(listOf(126.dp, 248.dp), artwork(CatalogLayout()))
        assertEquals(listOf(160.dp, 304.dp), artwork(CatalogLayout(expanded = true)))
        // A TV's window is no wider than a tablet's, and its inset leaves room for the focus ring.
        val tv = CatalogLayout(expanded = true, television = true)
        assertEquals(listOf(140.dp, 272.dp), artwork(tv))
        assertEquals(8.dp, tv.cardInset)
        assertEquals(156.dp, tv.gridMinWidth)
    }

    @Test fun aPhoneHasThreeColumns() {
        for (width in listOf(360, 411)) {
            val layout = CatalogLayout(width = width.dp)
            val room = width.dp - (layout.gutter - layout.cardInset) * 2
            assertEquals(3, (room / layout.gridMinWidth).toInt())
        }
    }

    @Test fun landscapeGridsHaveFewerColumns() {
        fun columns(layout: CatalogLayout) = ((layout.width - (layout.gutter - layout.cardInset) * 2) / layout.landscapeGridMinWidth).toInt()
        for (width in listOf(320, 360, 411, 458)) assertEquals(2, columns(CatalogLayout(width = width.dp)))
        assertEquals(2, columns(CatalogLayout(width = 600.dp)))
        assertEquals(3, columns(CatalogLayout(expanded = true, television = true, width = 884.dp)))
    }

    @Test fun playButtonStaysAboveTheWords() {
        // Few lines on a tall picture: in the middle.
        assertEquals(61.5.dp, playButtonTop(171.dp, 53.dp))
        // Two lines on a phone's: moved up until the 44 drawn ends where they begin.
        assertEquals(40.5.dp, playButtonTop(139.5.dp, 53.dp))
        // Very large text can't push it off the picture.
        assertEquals(0.dp, playButtonTop(139.5.dp, 120.dp))
    }

    @Test fun lightCrossesTheWholeScreen() {
        assertEquals(-700f, sweepStart(0, 1000f), 0.01f)
        assertEquals(150f, sweepStart(SweepMillis / 2, 1000f), 0.01f)
        assertEquals(sweepStart(100, 1000f), sweepStart(SweepMillis + 100, 1000f), 0.01f)
    }
}
