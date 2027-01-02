package desktop

import desktop.db.Database
import desktop.db.Finished
import desktop.db.Store
import desktop.sync.SyncJournal
import desktop.sync.SyncKind
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoreTest {
    private val db = Database(File(createTempDirectory().toFile(), "test.db"))
    private val store = Store(db)

    @Test
    fun resumesOnlyBetweenTheFirst30SecondsAnd90Percent() {
        store.saveProgress("P", "u", "early", null, 20.0, 1000.0, false)
        store.saveProgress("P", "u", "middle", null, 400.0, 1000.0, false)
        store.saveProgress("P", "u", "late", null, 950.0, 1000.0, false)
        store.saveProgress("P", "u", "live", null, 400.0, 0.0, false)
        assertNull(store.resumePosition("P", "early"))
        assertEquals(400.0, store.resumePosition("P", "middle"))
        assertNull(store.resumePosition("P", "late"))
        assertEquals(400.0, store.resumePosition("P", "live"), "no duration (live): resume anyway")
        assertNull(store.resumePosition("P", "unknown"))
    }

    @Test
    fun watchedStaysWatchedUntilUnmarked() {
        store.saveProgress("P", "u", "e1", null, 980.0, 1000.0, true)
        store.saveProgress("P", "u", "e1", null, 100.0, 1000.0, false)
        assertTrue(store.progress("P", "e1")!!.watched, "a later partial play doesn't unwatch")
        assertNull(store.resumePosition("P", "e1"))
        store.setWatched("P", "u", "e1", false)
        assertEquals(100.0, store.resumePosition("P", "e1"))
    }

    @Test
    fun aMarkedSeasonCountsAsWatchedUpToItsLastEpisode() {
        store.touchHistory("P", "show", "Show", null, "TvSeries", false)
        store.saveProgress("P", "show", "s1e1", null, 300.0, 1400.0, false)
        Thread.sleep(5)
        var told = 0
        store.onWatched = { told++ }
        store.setWatched("P", "show", listOf("s1e1", "s1e2", "s1e3"), true, later = listOf("s2e1"))

        assertEquals(1, told, "once for the lot")
        assertTrue(listOf("s1e1", "s1e2", "s1e3").all { store.progress("P", it)!!.watched })
        assertEquals(300.0, store.progress("P", "s1e1")!!.position, "where it was left is kept")
        assertEquals(listOf(Finished("P", "show", "s1e3")), store.wantingUpNext(1000))
    }

    @Test
    fun markingAnEarlierSeasonKeepsTheViewersPlace() {
        store.touchHistory("P", "show", "Show", null, "TvSeries", false)
        store.saveProgress("P", "show", "s2e4", null, 300.0, 1400.0, false)
        Thread.sleep(5)
        store.setWatched("P", "show", listOf("s1e1", "s1e2"), true, later = listOf("s2e1", "s2e4"))
        assertEquals("s2e4", store.continueWatching().single().episodeData)

        Thread.sleep(5)
        store.setWatched("P", "show", listOf("s1e1", "s1e2"), false, later = listOf("s2e1", "s2e4"))
        assertFalse(store.progress("P", "s1e1")!!.watched)
        assertEquals("s2e4", store.continueWatching().single().episodeData)
    }

    @Test
    fun continueWatchingShowsTheLatestUnfinishedEpisodePerTitle() {
        store.touchHistory("P", "show", "Show", null, "TvSeries", false)
        store.touchHistory("P", "film", "Film", null, "Movie", false)
        store.saveProgress("P", "show", "s1e1", "S1E1", 300.0, 1400.0, false)
        Thread.sleep(5)
        store.saveProgress("P", "show", "s1e2", "S1E2", 200.0, 1400.0, false)
        Thread.sleep(5)
        store.saveProgress("P", "film", "film", null, 10.0, 6000.0, false)

        val entries = store.continueWatching()
        assertEquals(listOf("s1e2"), entries.map { it.episodeData }, "one entry per title; the film is under 30 s")
        assertEquals("S1E2", entries.single().episodeLabel)
    }

    @Test
    fun aFinishedEpisodeGivesWayToTheNextOneOnceThatIsKnown() {
        store.touchHistory("P", "show", "Show", "poster", "TvSeries", false)
        store.saveProgress("P", "show", "e1", "S1E1", 1390.0, 1400.0, true, "still1")
        val finished = Finished("P", "show", "e1")
        assertEquals(listOf(finished), store.wantingUpNext(1000))
        assertTrue(store.continueWatching().isEmpty())

        store.setUpNext(finished, "e2", "S1E2: Two", "still2")
        assertTrue(store.wantingUpNext(1000).isEmpty())
        val next = store.continueWatching().single()
        assertEquals("e2", next.episodeData)
        assertEquals("S1E2: Two", next.episodeLabel)
        assertEquals("still2", next.episodeImage)
        assertTrue(next.upNext)

        // Opened for a few seconds it is still next; from 30 s on it is resumed.
        store.saveProgress("P", "show", "e2", "S1E2", 10.0, 1400.0, false)
        assertEquals(listOf("e2" to true), store.continueWatching().map { it.episodeData to it.upNext })
        assertEquals(0.0, store.continueWatching().single().duration)
        store.saveProgress("P", "show", "e2", "S1E2", 300.0, 1400.0, false)
        assertEquals(listOf("e2" to false), store.continueWatching().map { it.episodeData to it.upNext })

        // Finished as well, what followed the first says nothing any more.
        store.saveProgress("P", "show", "e2", "S1E2", 1390.0, 1400.0, true)
        assertTrue(store.continueWatching().isEmpty())
        assertEquals(listOf(Finished("P", "show", "e2")), store.wantingUpNext(1000))
    }

    @Test
    fun aTitleWithNothingNextIsAskedAgainLaterUnlessItCannotGoOn() {
        for (url in listOf("show", "film")) {
            store.touchHistory("P", url, url, null, null, false)
            store.saveProgress("P", url, "$url-1", null, 1000.0, 1000.0, true)
        }
        val now = System.currentTimeMillis()
        store.setUpNext(Finished("P", "show", "show-1"), null, now = now)
        store.setUpNext(Finished("P", "film", "film-1"), null, final = true)
        assertTrue(store.wantingUpNext(1000, now + 500).isEmpty())
        assertEquals(listOf("show"), store.wantingUpNext(1000, now + 5000).map { it.url })
        // Watched long ago, it is asked less often.
        db.update("UPDATE progress SET updated = ?", now - 100_000)
        assertTrue(store.wantingUpNext(1000, now + 5000).isEmpty())
        assertEquals(listOf("show"), store.wantingUpNext(1000, now + 20_000).map { it.url })
    }

    @Test
    fun widePicturesAreKeptAndPreferTheEpisodes() {
        store.touchHistory("P", "show", "Show", "poster", "TvSeries", false)
        store.saveProgress("P", "show", "e1", "S1E1", 300.0, 1400.0, false)
        assertFalse(store.hasWideImages("P", "show", "e1"))
        assertEquals("poster", store.continueWatching().single().wideImages.first())

        val before = store.history().single().lastWatched
        store.setBackground("P", "show", "backdrop")
        assertEquals(before, store.history().single().lastWatched, "not a play")
        assertFalse(store.hasWideImages("P", "show", "e1"), "the episode's is still wanted")
        assertEquals("backdrop", store.continueWatching().single().wideImages.first())

        store.saveProgress("P", "show", "e1", "S1E1", 400.0, 1400.0, false, "still")
        assertTrue(store.hasWideImages("P", "show", "e1"))
        // Neither a later save nor a play from a download, which know no pictures, take them away.
        store.saveProgress("P", "show", "e1", "S1E1", 500.0, 1400.0, false)
        store.touchHistory("P", "show", "Show", "poster", "TvSeries", false)
        val entry = store.continueWatching().single()
        assertEquals("still", entry.wideImages.first())
        assertEquals("backdrop", entry.background)
        assertEquals("still", store.history().single().wideImages.first())
    }

    @Test
    fun theSameWidePictureAgainIsNoChangeToShare() {
        val journal = SyncJournal(db).apply { begin("hub", 0) }
        val store = Store(db, journal)
        store.touchHistory("P", "film", "Film", "poster", "Movie", false)
        val marked = ArrayList<String>()
        journal.onMarked = { marked += it }

        store.setBackground("P", "film", "backdrop")
        assertEquals(listOf(SyncKind.HISTORY), marked, "the first one is news")
        // A film has no picture of its own, so every save of a player looks for one and brings this along.
        repeat(3) { store.setBackground("P", "film", "backdrop") }
        assertEquals(listOf(SyncKind.HISTORY), marked)
        store.setBackground("P", "film", "another")
        assertEquals(listOf(SyncKind.HISTORY, SyncKind.HISTORY), marked)
        assertEquals("another", store.history().single().background)
    }

    @Test
    fun historyIncludesLatestEpisodeProgressEvenWhenCompletedOrUnder30Seconds() {
        store.touchHistory("P", "show", "Show", null, "TvSeries", false)
        store.touchHistory("P", "film", "Film", null, "Movie", false)
        store.touchHistory("P", "new", "New", null, "Movie", false)
        store.touchHistory("Other", "show", "Other show", null, "TvSeries", false)
        store.saveProgress("P", "show", "s1e1", "S1E1", 300.0, 1400.0, false)
        store.saveProgress("P", "show", "s1e2", "S1E2 · Episode 2", 1400.0, 1400.0, true)
        // Ties must still produce exactly one history card, using the later saved row.
        db.update("UPDATE progress SET updated = 100 WHERE provider = ? AND url = ?", "P", "show")
        store.saveProgress("P", "film", "film", null, 10.0, 6000.0, false)

        val entries = store.history()
        assertEquals(4, entries.size)
        val show = entries.single { it.provider == "P" && it.url == "show" }
        assertEquals("S1E2 · Episode 2", show.episodeLabel)
        assertEquals(1400.0, show.position)
        assertEquals(1400.0, show.duration)
        assertEquals(10.0, entries.single { it.url == "film" }.position)
        for (entry in entries.filter { it.url == "new" || it.provider == "Other" }) {
            assertNull(entry.episodeLabel)
            assertEquals(0.0, entry.position)
            assertEquals(0.0, entry.duration)
        }
    }

    @Test
    fun nsfwContentIsNeverRecordedInHistory() {
        store.touchHistory("P", "a", "A", null, "Movie", false)
        store.touchHistory("P", "unknown", "Unknown type", null, null, false)
        store.touchHistory("N", "b", "B", null, "Movie", true)
        store.touchHistory("P", "c", "C", null, "NSFW", false)
        store.saveProgress("N", "b", "b", null, 100.0, 1000.0, false)
        store.saveProgress("P", "c", "c", null, 100.0, 1000.0, false)

        assertEquals(setOf("a", "unknown"), store.history().map { it.url }.toSet())
        assertEquals(setOf("a", "unknown"), db.query("SELECT url FROM history") { it.getString(1) }.toSet())
        assertTrue(store.continueWatching().isEmpty())
    }

    @Test
    fun legacyNsfwEntriesAreExcludedBeforeApplyingHistoryLimits() {
        store.touchHistory("P", "safe", "Safe", null, null, false)
        store.saveProgress("P", "safe", "safe", null, 100.0, 1000.0, false)
        for ((url, type, nsfw) in listOf(Triple("flagged", "Movie", 1), Triple("typed", "NSFW", 0))) {
            db.update(
                "INSERT INTO history(provider, url, title, type, nsfw, last_watched) VALUES(?,?,?,?,?,?)",
                "P", url, url, type, nsfw, Long.MAX_VALUE,
            )
            store.saveProgress("P", url, url, null, 100.0, 1000.0, false)
            db.update("UPDATE progress SET updated = ? WHERE provider = ? AND url = ?", Long.MAX_VALUE, "P", url)
        }

        assertEquals(listOf("safe"), store.history(limit = 1).map { it.url })
        assertEquals(listOf("safe"), store.continueWatching(limit = 1).map { it.url })
    }

    @Test
    fun titlesReclassifiedAsNsfwAreRemovedFromHistory() {
        for ((url, type, nsfw) in listOf(Triple("flagged", "Movie", true), Triple("typed", "NSFW", false))) {
            store.touchHistory("P", url, url, null, "Movie", false)
            store.saveProgress("P", url, url, null, 100.0, 1000.0, false)
            store.touchHistory("P", url, url, null, type, nsfw)
        }

        assertTrue(store.history().isEmpty())
        assertTrue(store.continueWatching().isEmpty())
        assertTrue(db.query("SELECT url FROM history") { it.getString(1) }.isEmpty())
    }

    @Test
    fun deletingHistoryDropsProgress() {
        store.touchHistory("P", "a", "A", null, "Movie", false)
        store.saveProgress("P", "a", "a", null, 100.0, 1000.0, false)

        store.deleteHistory("P", "a")
        assertTrue(store.history().isEmpty())
        assertNull(store.progress("P", "a"))
    }

    @Test
    fun clearingHistoryRemovesAllEntriesAndTheirProgressButKeepsOtherData() {
        repeat(201) { i ->
            store.touchHistory("P", "url$i", "Title", null, "Movie", false)
            store.saveProgress("P", "url$i", "episode$i", null, 100.0, 1000.0, false)
        }
        store.saveProgress("P", "other", "other", null, 100.0, 1000.0, false)
        store.setBookmark("P", "url0", "Title", null, "Movie", false, "planned")

        store.clearHistory()

        assertTrue(store.history().isEmpty())
        assertTrue(store.continueWatching().isEmpty())
        assertNull(store.progress("P", "episode0"))
        assertNull(store.progress("P", "episode200"))
        assertEquals(100.0, store.resumePosition("P", "other"))
        assertEquals("planned", store.bookmarkList("P", "url0"))
    }

    @Test
    fun linkScoresAreSmoothedSuccessRatios() {
        assertTrue(store.linkScores("P").isEmpty())
        repeat(3) { store.recordLink("P", "Good", success = true) }
        store.recordLink("P", "Good", success = false)
        store.recordLink("P", "Bad", success = false)
        val scores = store.linkScores("P")
        assertEquals(4.0 / 6.0, scores.getValue("Good"), 1e-9)
        assertEquals(1.0 / 3.0, scores.getValue("Bad"), 1e-9)
    }

    @Test
    fun bookmarksMoveBetweenListsAndCanBeRemoved() {
        store.setBookmark("P", "u", "T", null, "Movie", false, "planned")
        store.setBookmark("P", "u", "T", null, "Movie", false, "watching")
        assertEquals("watching", store.bookmarkList("P", "u"))
        assertEquals(1, store.bookmarks(showNsfw = false).size)
        store.setBookmark("P", "u", "T", null, "Movie", false, null)
        assertNull(store.bookmarkList("P", "u"))
    }
}
