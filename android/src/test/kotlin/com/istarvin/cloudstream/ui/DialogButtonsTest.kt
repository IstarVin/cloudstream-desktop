package com.istarvin.cloudstream.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogButtonsTest {
    @Test
    fun twoThatFitAnEqualShareGoSideBySide() {
        assertTrue(fitsSideBySide(listOf(80, 145), available = 300, gap = 10))
        assertTrue(fitsSideBySide(listOf(80), available = 300, gap = 10))
    }

    /** Both would fit beside each other, but not equally wide. */
    @Test
    fun oneLongLabelStacksThem() = assertFalse(fitsSideBySide(listOf(80, 146), available = 300, gap = 10))

    @Test
    fun threeChoicesAreAlwaysStacked() = assertFalse(fitsSideBySide(listOf(50, 50, 50), available = 600, gap = 10))
}
