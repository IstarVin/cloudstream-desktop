package desktop

import desktop.db.Database
import desktop.db.Finished
import desktop.db.Store
import desktop.sync.FileHubAccess
import desktop.sync.HubAccess
import desktop.sync.HubClient
import desktop.sync.HubFailure
import desktop.sync.LibraryPart
import desktop.sync.SyncJournal
import desktop.sync.SyncKind
import desktop.sync.SyncService
import desktop.sync.SyncTiming
import desktop.sync.WatchPart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * Servers that share one hub. With SYNC_TEST_HUB_URL and SYNC_TEST_HUB_KEY the hub is a real Worker, whose data is replaced:
 * only ever give it one for tests.
 */
class SyncTest {
    private val realUrl = System.getenv("SYNC_TEST_HUB_URL")
    private val hub = FakeHub()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val url = realUrl ?: hub.url
    private val key = System.getenv("SYNC_TEST_HUB_KEY") ?: ("csk_" + "a".repeat(64))

    init {
        if (realUrl != null) runBlocking {
            val client = HubClient(HubAccess.of(url, key, "wipe"), "wipe")
            client.replace(client.status().generation, "wipe", first = true, last = true, emptyList())
        }
    }

    /** For what only the stand-in can do. */
    private fun fakeOnly() = assumeTrue(realUrl == null, "Needs the stand-in hub")

    @AfterTest
    fun close() {
        scope.cancel()
        hub.close()
    }

    private inner class Server(val name: String) {
        val dir: File = createTempDirectory(name).toFile()
        val db = Database(File(dir, "test.db"))
        val journal = SyncJournal(db)
        val store = Store(db, journal)
        var toldWatched = 0
        val access = FileHubAccess(File(dir, "sync.json"))
        val sync = SyncService(scope, db, journal, listOf(WatchPart(db) { toldWatched++ }, LibraryPart(db)), access, name, File(dir, "backups"), SyncTiming(settle = 100, every = 1_000, fresh = 0, retry = 200))

        suspend fun connect() = apply { sync.connect(url, key) }
        /** With nothing on either side there is nothing to choose, and it has joined already. */
        suspend fun joinWithHub() = apply { connect(); if (sync.describe().state == "choose") sync.join(merge = false) }
        suspend fun joinMerging() = apply { connect(); sync.join(merge = true) }
        suspend fun exchange() = assertTrue(sync.exchange(), "exchange failed: ${runBlocking { sync.describe().error }}")

        fun watch(title: String, episode: String, position: Double, watched: Boolean = false) {
            store.touchHistory("P", title, "Title $title", "poster", "TvSeries", false)
            store.saveProgress("P", title, episode, "Label $episode", position, 1000.0, watched)
        }
        val titles get() = store.history().map { it.url }.toSet()
        fun progress(episode: String) = store.progress("P", episode)
    }

    private fun together(block: suspend () -> Unit) = runBlocking { block() }

    @Test
    fun theFirstServerFillsTheHubAndOthersTakeItsData() = together {
        val main = Server("main")
        main.watch("show", "e1", 1000.0, watched = true)
        main.watch("show", "e2", 300.0)
        main.store.setWatched("P", "other", "marked", true)
        main.store.setBookmark("P", "saved", "Saved", null, "Movie", false, "Watching")
        val before = main.store.history() to main.store.bookmarks(true)
        main.connect()
        assertEquals("joined", main.sync.describe().state)
        assertEquals(before, main.store.history() to main.store.bookmarks(true), "nothing changes on the first server")

        val second = Server("second")
        second.watch("mine", "x", 200.0)
        second.connect()
        val seen = second.sync.describe()
        assertEquals("choose", seen.state)
        assertEquals(mapOf("history" to 1, "position" to 2, "watched" to 2, "bookmark" to 1), seen.hub)
        assertEquals(mapOf("history" to 1, "position" to 1), seen.local)
        assertEquals(setOf("mine"), second.titles, "nothing happens before somebody chose")

        second.sync.join(merge = false)
        assertEquals(before, second.store.history() to second.store.bookmarks(true))
        assertTrue(second.progress("marked")!!.watched, "a mark on a title that isn't in the history comes too")
        assertNull(second.progress("x"))
        assertTrue(second.toldWatched > 0)
        assertEquals("join", second.sync.describe().backups.single().reason)
    }

    @Test
    fun mergingKeepsBothSidesAndTheNewestOfWhatBothHave() = together {
        val a = Server("a")
        a.watch("both", "e", 100.0)
        a.watch("onlyA", "a1", 100.0)
        delay(5)
        val b = Server("b")
        b.watch("both", "e", 500.0)
        b.watch("onlyB", "b1", 100.0)
        a.connect()
        b.joinMerging()
        a.exchange()
        for (s in listOf(a, b)) {
            assertEquals(setOf("both", "onlyA", "onlyB"), s.titles, s.name)
            assertEquals(500.0, s.progress("e")!!.position, s.name)
        }
    }

    @Test
    fun changesGoBothWaysAfterJoining() = together {
        val a = Server("a").connect()
        val b = Server("b").joinWithHub()
        a.watch("show", "e1", 300.0)
        a.store.setBookmark("P", "saved", "Saved", null, "Movie", false, "Watching")
        a.exchange(); b.exchange()
        assertEquals(300.0, b.progress("e1")!!.position)
        assertEquals("Watching", b.store.bookmarkList("P", "saved"))
        b.watch("show", "e1", 400.0)
        b.store.setBookmark("P", "saved", "Saved", null, "Movie", false, "Completed")
        b.exchange(); a.exchange()
        assertEquals(400.0, a.progress("e1")!!.position)
        assertEquals("Completed", a.store.bookmarkList("P", "saved"))
        b.store.setBookmark("P", "saved", "Saved", null, "Movie", false, null)
        b.exchange(); a.exchange()
        assertNull(a.store.bookmarkList("P", "saved"))
        assertEquals(0, a.sync.describe().pending + b.sync.describe().pending)
        assertEquals(a.store.history().map { it.lastWatched }, b.store.history().map { it.lastWatched }, "both order Continue watching alike")
    }

    @Test
    fun playingOnAServerThatWasOfflineDoesNotTakeAMarkAway() = together {
        val a = Server("a").connect()
        val b = Server("b").joinWithHub()
        a.watch("show", "e1", 1000.0, watched = true)
        a.exchange()
        delay(5)
        b.watch("show", "e1", 60.0)
        b.exchange(); a.exchange()
        for (s in listOf(a, b)) {
            assertTrue(s.progress("e1")!!.watched, s.name)
            assertEquals(60.0, s.progress("e1")!!.position, s.name)
        }
        a.store.setWatched("P", "show", "e1", false)
        a.exchange(); b.exchange()
        assertFalse(b.progress("e1")!!.watched, "unmarking does")
        // Playing on here must not bring the mark back from before.
        b.watch("show", "e1", 70.0)
        b.exchange(); a.exchange()
        assertFalse(a.progress("e1")!!.watched)
    }

    @Test
    fun aDeletedTitleGoesEverywhereWithEpisodesTheOtherServerDidNotKnow() = together {
        val a = Server("a").connect()
        a.watch("show", "e1", 300.0)
        a.watch("kept", "k1", 300.0)
        a.exchange()
        val b = Server("b").joinWithHub()
        b.watch("show", "e2", 300.0)
        delay(5)
        a.store.deleteHistory("P", "show")
        a.exchange(); b.exchange(); a.exchange()
        for (s in listOf(a, b)) {
            assertEquals(setOf("kept"), s.titles, s.name)
            assertNull(s.progress("e1"), s.name)
            assertNull(s.progress("e2"), s.name)
        }
        delay(5)
        b.watch("show", "e1", 50.0)
        b.exchange(); a.exchange()
        assertEquals(setOf("kept", "show"), a.titles, "watching it again brings it back")
        assertEquals(50.0, a.progress("e1")!!.position)
    }

    @Test
    fun clearingTheHistoryClearsItEverywhereButKeepsMarksOutsideIt() = together {
        val a = Server("a").connect()
        for (i in 1..5) a.watch("t$i", "e$i", 300.0)
        a.store.setWatched("P", "unplayed", "marked", true)
        a.exchange()
        val b = Server("b").joinWithHub()
        assertEquals(5, b.titles.size)
        delay(5)
        b.store.clearHistory()
        b.exchange(); a.exchange()
        assertEquals(emptySet(), a.titles)
        assertTrue(a.progress("marked")!!.watched)
        assertEquals(setOf("P/marked"), a.db.query("SELECT provider, episode_data FROM progress") { it.getString(1) + "/" + it.getString(2) }.toSet())
    }

    @Test
    fun aMarkFromElsewhereForgetsWhatWasUpNext() = together {
        val a = Server("a").connect()
        a.watch("show", "e1", 1000.0, watched = true)
        a.exchange()
        val b = Server("b").joinWithHub()
        b.store.setUpNext(Finished("P", "show", "e1"), "e2", "Label e2")
        assertEquals("e2", b.store.continueWatching().single().episodeData)
        a.store.setWatched("P", "show", "e2", true)
        a.exchange(); b.exchange()
        assertTrue(b.store.continueWatching().none { it.episodeData == "e2" })
    }

    @Test
    fun whatChangesWhileTheHubIsAwayWaitsAndIsSentAfterARestart() = together {
        fakeOnly()
        val a = Server("a").connect()
        val b = Server("b").joinWithHub()
        hub.failing = 503
        a.watch("show", "e1", 300.0)
        assertFalse(a.sync.exchange())
        val told = a.sync.describe()
        assertEquals("joined", told.state)
        assertEquals("Out of order", told.error)
        assertEquals(2, told.pending)
        hub.failing = 0
        // The same data in a new process.
        val journal = SyncJournal(a.db)
        val again = SyncService(scope, a.db, journal, listOf(WatchPart(a.db) {}, LibraryPart(a.db)), a.access, "a", File(a.dir, "backups"))
        again.start()
        withinSeconds { again.describe().let { it.lastSync > 0 && it.pending == 0 } }
        b.exchange()
        assertEquals(300.0, b.progress("e1")!!.position)
    }

    @Test
    fun aChangeMadeWhileOthersAreOnTheirWayIsSentToo() = together {
        fakeOnly()
        val a = Server("a").connect()
        val b = Server("b").joinWithHub()
        a.watch("show", "e1", 300.0)
        var once = true
        hub.before = { path -> if (path == "sync" && once) { once = false; a.watch("show", "e1", 310.0) } }
        a.exchange(); a.exchange(); b.exchange()
        assertEquals(310.0, b.progress("e1")!!.position)
        assertEquals(0, a.sync.describe().pending)
    }

    @Test
    fun aWrongClockNeitherWinsNorLosesForever() = together {
        fakeOnly()
        // To the hub, this machine is an hour behind.
        hub.ahead = 3_600_000
        val a = Server("a").connect()
        a.watch("show", "e1", 100.0)
        a.exchange()
        val b = Server("b").joinWithHub()
        b.watch("show", "e1", 200.0)
        b.exchange(); a.exchange()
        assertEquals(200.0, a.progress("e1")!!.position)
        // Then somebody sets a's clock an hour ahead: what it notes lies in the hub's future.
        a.journal.offset += 3_600_000
        a.watch("show", "e1", 300.0)
        a.exchange(); b.exchange()
        b.watch("show", "e1", 400.0)
        b.exchange(); a.exchange()
        for (s in listOf(a, b)) assertEquals(400.0, s.progress("e1")!!.position, s.name)
    }

    @Test
    fun replacingTheHubsDataReachesEveryoneAndKeepsABackup() = together {
        val a = Server("a").connect()
        a.watch("wrong", "w", 300.0)
        a.exchange()
        val main = Server("main")
        main.watch("right", "r", 300.0)
        main.connect()
        assertEquals("choose", main.sync.describe().state)
        main.sync.replaceHub()
        assertEquals("joined", main.sync.describe().state)
        a.watch("unsent", "u", 300.0)
        a.exchange()
        assertEquals(setOf("right"), a.titles)
        val backup = a.sync.describe().backups.single()
        assertEquals("replaced", backup.reason)

        a.sync.restore(backup.id)
        assertEquals(setOf("wrong", "unsent"), a.titles)
        assertEquals(300.0, a.progress("w")!!.position)
        assertEquals("off", a.sync.describe().state, "or the hub would replace it again")
        assertEquals(listOf("restore", "replaced"), a.sync.describe().backups.map { it.reason })
        main.exchange()
        assertEquals(setOf("right"), main.titles)
    }

    @Test
    fun aHubThatWasEmptiedDeletesNothing() = together {
        fakeOnly()
        val a = Server("a")
        a.watch("show", "e1", 300.0)
        a.connect()
        hub.wipe()
        a.exchange()
        assertEquals(setOf("show"), a.titles)
        assertEquals("choose" to "emptied", a.sync.describe().let { it.state to it.paused })
        a.exchange()
        assertEquals(emptyMap(), hub.counts, "nor does it fill the hub unasked")
        a.sync.replaceHub()
        assertEquals("joined", a.sync.describe().state)
        assertEquals(1, hub.counts["history"])
    }

    @Test
    fun serversWithNothingYetJustJoin() = together {
        val a = Server("a").connect()
        val b = Server("b").connect()
        a.exchange(); b.exchange()
        assertEquals(listOf("joined", "joined"), listOf(a, b).map { it.sync.describe().state })
        a.watch("show", "e1", 300.0)
        a.exchange(); b.exchange()
        assertEquals(setOf("show"), b.titles)
        assertEquals("choose", Server("c").connect().sync.describe().state)
    }

    @Test
    fun leavingKeepsTheDataAndStopsNotingChanges() = together {
        val a = Server("a")
        a.watch("show", "e1", 300.0)
        a.connect()
        a.sync.disconnect()
        assertEquals("off", a.sync.describe().state)
        assertEquals(setOf("show"), a.titles)
        assertNull(a.access.load())
        a.watch("later", "l", 300.0)
        assertEquals(0, a.journal.pending())
        a.connect()
        assertEquals("choose", a.sync.describe().state)
        a.sync.join(merge = true)
        val b = Server("b").joinWithHub()
        assertEquals(setOf("show", "later"), b.titles)
    }

    @Test
    fun nsfwTitlesStayOutOfTheHistoryAndTheirBookmarksStayHidden() = together {
        val a = Server("a").connect()
        a.store.touchHistory("P", "adult", "Adult", null, "NSFW", true)
        a.store.setBookmark("P", "adult", "Adult", null, "NSFW", true, "Watching")
        a.exchange()
        val b = Server("b").joinWithHub()
        assertEquals(emptySet(), b.titles)
        assertEquals(emptyList(), b.store.bookmarks(showNsfw = false))
        assertEquals(1, b.store.bookmarks(showNsfw = true).size)
    }

    @Test
    fun manyItemsGoThroughInBatchesAndPages() = together {
        hub.page = 400
        val a = Server("a")
        a.db.transaction { for (i in 1..900) a.store.setWatched("P", "u", "episode \"$i\" ünï", true) }
        a.connect()
        a.db.transaction { for (i in 901..1800) a.store.setWatched("P", "u", "episode \"$i\" ünï", true) }
        a.exchange()
        val b = Server("b").joinWithHub()
        assertEquals(1800, b.store.progressFor("P").size)
    }

    @Test
    fun badAddressesAndKeysAreRefusedBeforeAnythingIsSaved() = together {
        val a = Server("a")
        for (wrong in listOf("http://example.com", "example.com", "https://user@example.com", "https://example.com/path", ""))
            assertFailsWith<IllegalArgumentException>(wrong) { a.sync.connect(wrong, key) }
        assertFailsWith<IllegalArgumentException> { a.sync.connect(url, "secret") }
        assertFailsWith<IllegalArgumentException> { a.sync.join(merge = true) }
        assertFailsWith<HubFailure> { a.sync.connect("http://127.0.0.1:1", key) }
        assertEquals("off", a.sync.describe().state)
        assertNull(a.access.load())
        assertFailsWith<IllegalArgumentException> { a.sync.restore("../../etc/passwd") }
        File(a.dir, "123.json").writeText("""{"at":123,"reason":"join","items":[]}""")
        assertFailsWith<IllegalArgumentException>("nothing outside the folder") { a.sync.restore("../123") }
    }

    @Test
    fun changesAreSentOnTheirOwn() = together {
        val a = Server("a").connect()
        val b = Server("b").joinWithHub()
        a.sync.start()
        withinSeconds { a.sync.describe().lastSync > 0 }
        a.store.setBookmark("P", "saved", "Saved", null, "Movie", false, "Watching")
        withinSeconds { a.sync.describe().pending == 0 }
        b.exchange()
        assertNotNull(b.store.bookmarkList("P", "saved"))
        // Asking for a list fetches what others changed, without waiting for the next round.
        b.store.setBookmark("P", "saved", "Saved", null, "Movie", false, "Completed")
        b.exchange()
        a.sync.fresh()
        withinSeconds { a.store.bookmarkList("P", "saved") == "Completed" }
    }

    private suspend fun withinSeconds(seconds: Int = 20, condition: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!condition()) {
            assertTrue(System.currentTimeMillis() < end, "not within $seconds s")
            delay(50)
        }
    }

    @Test
    fun onlyTheKindsOfHistoryEverUsedAreNamed() {
        // They are stored on hubs: a renamed one would be another kind.
        assertEquals(listOf("history", "position", "watched", "bookmark"), listOf(SyncKind.HISTORY, SyncKind.POSITION, SyncKind.WATCHED, SyncKind.BOOKMARK))
    }
}
