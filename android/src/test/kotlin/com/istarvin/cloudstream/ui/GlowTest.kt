package com.istarvin.cloudstream.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class GlowTest {
    private fun flat(color: Int) = glowPixels(IntArray(48 * 27) { color }, 48, 27)
    private fun channels(color: Int) = listOf(16, 8, 0).map { color shr it and 0xFF }
    private fun luminance(color: Int) = channels(color).map { it / 255.0 }.map { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        .let { (r, g, b) -> 0.2126 * r + 0.7152 * g + 0.0722 * b }

    @Test fun aPictureWithoutColourIsTheGreyHoweverBright() {
        for (picture in listOf(0xFFFFFFFF, 0xFF000000, 0xFF808080)) assertEquals(setOf(0xFF1F1F1F.toInt()), flat(picture.toInt()).toSet())
    }

    @Test fun mutedTextIsReadableOverAnyPicture() {
        val muted = luminance(0xFF969CA3.toInt())
        val steps = listOf(0, 64, 128, 192, 255)
        for (r in steps) for (g in steps) for (b in steps) {
            val glow = flat(0xFF shl 24 or (r shl 16) or (g shl 8) or b).first()
            val contrast = (muted + 0.05) / (luminance(glow) + 0.05)
            assertTrue("$r $g $b: $contrast", contrast >= 4.5)
        }
    }

    @Test fun mutedTextIsReadableOnASheetOverAnyPage() {
        val muted = luminance(0xFF969CA3.toInt())
        val steps = listOf(0, 64, 128, 192, 255)
        for (r in steps) for (g in steps) for (b in steps) {
            val glass = frostPixels(IntArray(60 * 120) { 0xFF shl 24 or (r shl 16) or (g shl 8) or b }, 60, 120).first()
            val contrast = (muted + 0.05) / (luminance(glass) + 0.05)
            assertTrue("$r $g $b: $contrast", contrast >= 4.5)
        }
    }

    @Test fun aSheetIsLighterOverALightPage() {
        val (black, white) = listOf(0xFF000000, 0xFFFFFFFF).map { page -> channels(frostPixels(IntArray(60 * 120) { page.toInt() }, 60, 120).first())[0] }
        assertTrue("$black $white", white - black >= 16)
    }

    @Test fun aMenuIsReadableOverAnyPage() {
        val (text, danger) = listOf(0xFFF5F5F5, 0xFFE36A8A).map { luminance(it.toInt()) }
        val white = luminance(frostPixels(IntArray(60 * 120) { -1 }, 60, 120, MenuTone).first())
        assertTrue((text + 0.05) / (white + 0.05) >= 7)
        assertTrue((danger + 0.05) / (white + 0.05) >= 3)
    }

    @Test fun itKeepsTheHue() {
        val (r, g, b) = channels(flat(0xFFD9742B.toInt()).first())
        assertTrue("$r $g $b", r > g && g > b)
    }

    @Test fun coloursRunIntoEachOther() {
        val halves = glowPixels(IntArray(48 * 27) { if (it % 48 < 24) 0xFFFF0000.toInt() else 0xFF0000FF.toInt() }, 48, 27)
        val reds = (0 until 48).map { channels(halves[it])[0] }
        assertTrue(reds.first() > reds.last())
        assertTrue("no hard edge: $reds", reds.zipWithNext().all { (a, b) -> a - b in 0..12 })
    }

    @Test fun itGoesOutFurtherDownHome() {
        assertEquals(1f, glowLeft(0, 1000), 0f)
        assertEquals(1f, glowLeft(400, 1000), 0f)
        assertEquals(0.5f, glowLeft(1100, 1000), 0.001f)
        assertEquals(0f, glowLeft(1800, 1000), 0f)
        assertEquals(0f, glowLeft(9000, 1000), 0f)
        assertEquals(1f, glowLeft(500, 0), 0f)
    }

    @Test fun theDepthCountsWhatHasNotBeenSeenAsTallAsTheRest() {
        val depth = ScrollDepth()
        assertEquals(0, depth.before(3))
        depth.note(0, 600)
        depth.note(1, 200)
        assertEquals(0, depth.before(0))
        assertEquals(800, depth.before(2))
        assertEquals(1200, depth.before(3))
    }

    @Test fun outOfFocusKeepsColoursAndLosesEdges() {
        val orange = 0xFFE67828.toInt()
        assertEquals(setOf(orange), softPixels(IntArray(40 * 60) { orange }, 40, 60).toSet())
        val halves = softPixels(IntArray(40 * 60) { if (it % 40 < 20) 0xFFFF0000.toInt() else 0xFF0000FF.toInt() }, 40, 60)
        val reds = (0 until 40).map { channels(halves[it])[0] }
        assertEquals(255, reds.first())
        assertEquals(0, reds.last())
        assertTrue("no hard edge: $reds", reds.zipWithNext().all { (a, b) -> a - b in 0..40 })
    }
}
