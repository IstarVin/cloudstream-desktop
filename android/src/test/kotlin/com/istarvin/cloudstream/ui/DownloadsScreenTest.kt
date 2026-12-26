package com.istarvin.cloudstream.ui

import desktop.api.DownloadDto
import com.istarvin.cloudstream.data.BulkAction
import com.istarvin.cloudstream.data.linkName
import com.istarvin.cloudstream.data.targets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsScreenTest {
    private fun d(id: Long, status: String, position: Int = 0, provider: String = "P", url: String = "u", season: Int? = null, episode: Int? = null, updated: Long = 0) =
        DownloadDto(id = id, provider = provider, url = url, data = "d$id", title = "T", season = season, episode = episode, mode = "auto",
            status = status, position = position, created = 0, updated = updated)

    @Test fun queueListsRunningThenWaitingThenTheRestAndLeavesOutFinished() {
        val all = listOf(
            d(1, "pending", position = 2), d(2, "failed", position = 0), d(3, "downloading", position = 5),
            d(4, "done"), d(5, "pending", position = 1), d(6, "paused", position = 3), d(7, "resolving", position = 4),
        )
        // Running and loading first (by position), then waiting, then paused and failed.
        assertEquals(listOf(7L, 3L, 5L, 1L, 2L, 6L), downloadQueue(all).map { it.id })
    }

    @Test fun eachAllControlActsOnItsOwnStatuses() {
        val all = listOf("pending", "resolving", "downloading", "paused", "failed", "stopped", "done").mapIndexed { i, s -> d(i + 1L, s) }
        fun ids(a: BulkAction) = all.targets(a).map { it.status }
        assertEquals(listOf("pending", "resolving", "downloading"), ids(BulkAction.Pause))
        assertEquals(listOf("paused"), ids(BulkAction.Resume))
        assertEquals(listOf("failed", "stopped"), ids(BulkAction.Retry))
        assertEquals(listOf("pending", "resolving", "downloading", "paused"), ids(BulkAction.Stop))
        assertEquals(listOf("failed", "stopped"), ids(BulkAction.Clear))
    }

    @Test fun finishedAreGroupedByTitleNewestFirstAndSortedByEpisode() {
        val all = listOf(
            d(1, "done", url = "a", season = 1, episode = 2, updated = 10),
            d(2, "done", url = "b", season = 1, episode = 1, updated = 50),
            d(3, "done", url = "a", season = 1, episode = 1, updated = 20),
            d(4, "pending", url = "a"),
        )
        val groups = finishedDownloads(all)
        assertEquals(listOf("b", "a"), groups.map { it.first().url })
        assertEquals(listOf(3L, 1L), groups[1].map { it.id })
    }

    @Test fun aLongSaveNameIsCutByBytesAndKeepsItsExtension() {
        fun name(fileName: String) = saveFileName(d(1, "done").copy(fileName = fileName))
        assertEquals("Show - S1 E2.mp4", name("Show - S1 E2.mp4"))
        assertEquals("a".repeat(196) + ".mp4", name("a".repeat(300) + ".mp4"))
        // Three bytes each: 65 fit in what the extension leaves of 200.
        assertEquals("\u6f22".repeat(65) + ".mkv", name("\u6f22".repeat(150) + ".mkv"))
        // A surrogate pair is one four-byte character and is never split.
        assertEquals("a" + "\uD83C\uDFAC".repeat(48) + ".mkv", name("a" + "\uD83C\uDFAC".repeat(80) + ".mkv"))
        assertEquals("Mr. " + "x".repeat(40) + ".mkv", name("Mr. " + "x".repeat(40)))
    }

    @Test fun aRetriedDeleteKeepsOnlyWhatIsStillFinished() {
        val asked = listOf(d(1, "done"), d(2, "done"), d(3, "done"))
        assertEquals(listOf(2L), stillFinished(asked, listOf(d(2, "done"), d(3, "pending"), d(4, "done"))).map { it.id })
    }

    /** The cases of web/src/lib/downloads.test.ts. */
    @Test fun theQueueIsOnlyInProgressWhenNothingHasFailedOrStopped() {
        fun title(vararg statuses: String) = queueTitle(statuses.mapIndexed { i, s -> d(i + 1L, s) })
        assertEquals("In progress", title("downloading", "pending", "paused"))
        assertEquals("Failed", title("failed", "failed"))
        assertEquals("Stopped", title("stopped"))
        assertEquals("Failed or stopped", title("failed", "stopped"))
        assertEquals("Not finished", title("paused", "failed"))
    }

    @Test fun aMovieRowSaysMovieInsteadOfRepeatingTheTitle() {
        val movie = d(1, "done").copy(title = "Dune")
        assertEquals("Movie", rowLabel(movie))
        assertEquals("Movie", rowLabel(movie.copy(episodeName = "Dune")))
        assertEquals("Movie · Dubbed", rowLabel(movie.copy(dub = "Dubbed")))
        assertEquals("Director's cut", rowLabel(movie.copy(episodeName = "Director's cut")))
        assertEquals("S1 E2 · Two", rowLabel(movie.copy(season = 1, episode = 2, episodeName = "Two")))
    }

    /** The cases of web/src/lib/downloads.test.ts. */
    @Test fun theLinkIsNamedWithoutWhatThePageAlreadySays() {
        fun name(source: String?, quality: String?) = d(1, "done").copy(source = source, quality = quality).linkName()
        assertEquals("Pickle 1080p", name("Pickle", "1080p"))
        assertEquals("1080p", name("P", "1080p"))
        assertEquals("Pickle", name("Pickle", "Auto"))
        assertEquals("", name("P", "Auto"))
        assertEquals("", name(null, null))
    }

    @Test fun aTitleSaysHowManyItHasAndTheSizeOfThoseStillThere() {
        val gb = 1024L * 1024 * 1024
        fun episode(id: Long) = d(id, "done", season = 1, episode = id.toInt()).copy(bytesDone = gb)
        fun plain(items: List<DownloadDto>) = groupLine(items).replace('\u00a0', ' ')
        assertEquals("2 episodes · 2.0 GB · P", plain(listOf(episode(1), episode(2))))
        assertEquals("2 episodes · 1.0 GB · P", plain(listOf(episode(1), episode(2).copy(missing = true))))
        assertEquals("2 videos · P", plain(listOf(d(1, "done"), d(2, "done"))))
    }

    @Test fun theFocusGoesToTheRowThatTakesTheDeletedOnesPlace() {
        val queue = listOf(d(9, "pending"))
        val finished = finishedDownloads(listOf(d(1, "done", url = "a", episode = 1, updated = 5), d(2, "done", url = "a", episode = 2), d(3, "done", url = "b", updated = 1)))
        val rows = rowKeys(queue, finished, setOf("P\na"))
        assertEquals(listOf("q9", "gP\na", "d1", "d2", "d3"), rows)
        assertEquals("a closed title's episodes aren't rows", listOf("q9", "gP\na", "d3"), rowKeys(queue, finished, emptySet()))
        assertEquals("d2", nextFocus(rows, setOf("d1")).first())
        // All of a title: the next title, and without one what is above.
        assertEquals("d3", nextFocus(rows, setOf("gP\na", "d1", "d2")).first())
        assertEquals("d2", nextFocus(rows, setOf("d3")).first())
        assertEquals(emptyList<String>(), nextFocus(rows, setOf("d7")))
    }

    @Test fun theStopQuestionStaysWhileTheDownloadCanStillBeStopped() {
        val asked = d(1, "pending")
        for (now in listOf("pending", "resolving", "downloading", "paused")) assertTrue(now, stillApplies(Ask.Cancel, asked, listOf(d(1, now))))
        for (now in listOf("done", "failed", "stopped")) assertFalse(now, stillApplies(Ask.Cancel, asked, listOf(d(1, now))))
        assertFalse(stillApplies(Ask.Cancel, asked, listOf(d(2, "pending"))))
    }

    @Test fun aQuestionThatDeletesFilesHoldsOnlyForTheStatusItSpokeOf() {
        assertTrue(stillApplies(Ask.Remove, d(1, "failed"), listOf(d(1, "failed"))))
        for (now in listOf("done", "pending", "downloading", "stopped")) assertFalse(now, stillApplies(Ask.Remove, d(1, "failed"), listOf(d(1, now))))
        assertTrue(stillApplies(Ask.Delete, d(1, "done"), listOf(d(1, "done"))))
        assertFalse(stillApplies(Ask.Delete, d(1, "done"), listOf(d(1, "pending"))))
        assertFalse(stillApplies(Ask.Delete, d(1, "done"), emptyList()))
    }

    @Test fun theSavedNameIsEncodedForTheSystemDownloader() {
        val name = d(1, "done").copy(fileName = "Show #1 100%25 + more.mp4")
        assertEquals("Show%20%231%20100%2525%20%2B%20more.mp4", saveDestination(name))
    }
}
