package com.istarvin.cloudstream.ui

import desktop.api.Episode
import desktop.api.Progress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeasonMarkTest {
    private fun episode(data: String, watched: Boolean? = null, date: Long? = null) = Episode(
        data, null, 1, null, null, null, date, null, progress = watched?.let { Progress(0.0, 0.0, it, 0) },
    )

    @Test fun marksWhatHasAiredAndIsNotWatchedThenTakesTheMarksBack() {
        val season = listOf(episode("1", true), episode("2", false), episode("3"), episode("4", date = 200))
        assertEquals(SeasonMark(listOf("2", "3"), true), seasonMark(season, now = 100))
        assertEquals(SeasonMark(listOf("1"), false), seasonMark(listOf(episode("1", true), episode("4", date = 200)), now = 100))
        assertNull(seasonMark(listOf(episode("4", date = 200)), now = 100))
    }
}
