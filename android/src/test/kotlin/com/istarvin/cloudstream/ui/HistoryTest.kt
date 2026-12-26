package com.istarvin.cloudstream.ui

import desktop.api.HistoryEntry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.DateFormat
import java.util.Date

class HistoryTest {
    @Test fun spokenTimeLeftCountsInMinutesThenHours() {
        assertEquals("29 min left", timeLeft(60.0, 1800.0))
        assertEquals("1 h 5 min left", timeLeft(0.0, 3900.0))
        assertEquals("2 h left", timeLeft(Double.NaN, 7200.0))
        assertEquals("Under 1 min left", timeLeft(590.0, 600.0))
    }

    @Test fun timeLeftSaysNothingWithoutALength() {
        assertNull(timeLeft(30.0, 0.0))
        assertNull(timeLeft(30.0, Double.NaN))
    }

    // The cases of web/src/lib/history-format.test.ts.
    @Test fun watchedAgoIsRelativeForADayThenADate() {
        val now = 10 * 24 * 60 * 60_000L
        assertEquals("Just now", watchedAgo(now - 10_000, now))
        assertEquals("2m ago", watchedAgo(now - 2 * 60_000, now))
        assertEquals("3h ago", watchedAgo(now - 3 * 60 * 60_000, now))
        assertEquals("2 min ago", watchedAgo(now - 2 * 60_000, now, spoken = true))
        assertEquals("3 h ago", watchedAgo(now - 3 * 60 * 60_000, now, spoken = true))
        assertEquals(DateFormat.getDateInstance(DateFormat.SHORT).format(Date(0)), watchedAgo(0, now))
    }

    private fun entry(url: String, label: String? = "S1 E4", duration: Double = 2400.0) =
        HistoryEntry("Dulo", url, "Title", null, null, 0, label, 720.0, duration)

    @Test fun rowLinesLeaveOutWhatIsNotKnown() {
        val now = 34 * 60_000L
        assertEquals("28m left · 34m ago · Dulo", historyNote(entry("a"), now).replace('\u00a0', ' '))
        assertEquals("34m ago · Dulo", historyNote(entry("a", duration = 0.0), now).replace('\u00a0', ' '))
        assertEquals("28 min left, 34 min ago, Dulo", spokenHistoryNote(entry("a"), now))
    }

    @Test fun noteWrapsOnlyBetweenItsParts() {
        assertEquals(listOf("28m\u00a0left\u00a0·", "34m\u00a0ago\u00a0·", "Dulo"), historyNote(entry("a"), 34 * 60_000L).split(' '))
    }

    @Test fun episodesReadTheSameHoweverTheirLabelWasSaved() {
        assertEquals("S1 E1" to "The Boy Who Lived", episodeLine("S1E1: The Boy Who Lived"))
        assertEquals("S1 E1" to "The Boy Who Lived", episodeLine("S1E1 · The Boy Who Lived"))
    }

    @Test fun aNameThatOnlyRepeatsTheNumberIsLeftOut() {
        assertEquals("S1 E1" to null, episodeLine("S1E1 · Episode 1"))
        assertEquals("E7" to null, episodeLine("E7: Episode 07"))
        assertEquals("S1 E11" to "Episode 1", episodeLine("S1E11: Episode 1"))
        assertEquals(null to "Episode 5", episodeLine("Episode 5"))
        assertEquals(null to null, episodeLine(null))
    }

    @Test fun removalWaitsForUndoAndDeletesOnlyOnce() = runBlocking {
        val deleted = mutableListOf<String>()
        val removals = HistoryRemovals(this) { deleted += it.url }
        removals.add(entry("a"))
        assertTrue(removals.hides(entry("a")))
        removals.undo()
        assertFalse(removals.hides(entry("a")))
        removals.commit()
        yield()
        assertEquals(emptyList<String>(), deleted)

        removals.add(entry("a"))
        removals.add(entry("b"))
        // The one before can't be undone any more; both stay out of the list while that runs.
        assertTrue(removals.hides(entry("a")))
        assertTrue(removals.hides(entry("b")))
        yield()
        assertEquals(listOf("a"), deleted)
        assertFalse(removals.hides(entry("a")))

        removals.commit()
        removals.commit()
        yield()
        assertEquals(listOf("a", "b"), deleted)
        assertNull(removals.pending)
    }
}
