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
    // The cases of web/src/lib/history-format.test.ts.
    @Test fun timeLeftCountsInMinutesThenHours() {
        assertEquals("29 min left", timeLeft(60.0, 1800.0))
        assertEquals("1 h 5 min left", timeLeft(0.0, 3900.0))
        assertEquals("2 h left", timeLeft(Double.NaN, 7200.0))
        assertEquals("Under 1 min left", timeLeft(590.0, 600.0))
    }

    @Test fun timeLeftSaysNothingWithoutALength() {
        assertNull(timeLeft(30.0, 0.0))
        assertNull(timeLeft(30.0, Double.NaN))
    }

    @Test fun watchedAgoIsRelativeForADayThenADate() {
        val now = 10 * 24 * 60 * 60_000L
        assertEquals("Just now", watchedAgo(now - 10_000, now))
        assertEquals("2 min ago", watchedAgo(now - 2 * 60_000, now))
        assertEquals("3 h ago", watchedAgo(now - 3 * 60 * 60_000, now))
        assertEquals(DateFormat.getDateInstance(DateFormat.SHORT).format(Date(0)), watchedAgo(0, now))
    }

    private fun entry(url: String, label: String? = "S1 E4", duration: Double = 2400.0) =
        HistoryEntry("Dulo", url, "Title", null, null, 0, label, 720.0, duration)

    @Test fun rowLinesLeaveOutWhatIsNotKnown() {
        assertEquals("S1 E4 · 28 min left", historyMeta(entry("a")))
        assertEquals("28 min left", historyMeta(entry("a", label = null)))
        assertEquals("", historyMeta(entry("a", label = null, duration = 0.0)))
        assertEquals("Dulo · 34 min ago", historyNote(entry("a"), 34 * 60_000L))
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
