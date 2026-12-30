package desktop

import desktop.config.Settings
import desktop.db.Database
import desktop.db.Finished
import desktop.db.Store
import desktop.player.SourceProfile
import desktop.plugins.RepoSource
import desktop.sync.Change
import desktop.sync.FileHubAccess
import desktop.sync.HubAccess
import desktop.sync.HubClient
import desktop.sync.HubFailure
import desktop.sync.LibraryPart
import desktop.sync.SettingsPart
import desktop.sync.SyncJournal
import desktop.sync.SyncKind
import desktop.sync.SyncService
import desktop.sync.SyncTiming
import desktop.sync.WatchPart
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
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

    private inner class Server(val name: String, defaultRepos: List<String> = emptyList()) {
        val dir: File = createTempDirectory(name).toFile()
        val db = Database(File(dir, "test.db"))
        val journal = SyncJournal(db)
        val store = Store(db, journal)
        var toldWatched = 0
        val access = FileHubAccess(File(dir, "sync.json"))
        var devMode = false
        val settings = Settings(db, mapOf(
            Settings.PLUGIN_REPO_URLS to defaultRepos, Settings.ENABLED_PLUGINS to emptyList<String>(), Settings.AUTOPLAY_BEST to true,
            Settings.AUTOPLAY_NEXT to true, Settings.AUTO_UPDATE_PLUGINS to true, Settings.SKIP_SEGMENTS to "prompt", Settings.PROXY_ALL to false,
        ))
        val changedSettings = ArrayList<String>().also { list -> settings.onChange { list += it } }
        val sync = SyncService(scope, db, journal, listOf(WatchPart(db) { toldWatched++ }, LibraryPart(db), SettingsPart(db, settings, journal) { devMode }), access, name, File(dir, "backups"), SyncTiming(settle = 100, every = 1_000, fresh = 0, retry = 200))

        suspend fun connect() = apply { sync.connect(url, key) }
        /** With nothing on either side there is nothing to choose, and it has joined already. */
        suspend fun joinWithHub() = apply { connect(); if (sync.describe().state == "choose") sync.join(merge = false) }
        suspend fun joinMerging() = apply { connect(); sync.join(merge = true) }
        suspend fun exchange() = assertTrue(sync.exchange(), "exchange failed: ${runBlocking { sync.describe().error }}")

        fun watch(title: String, episode: String, position: Double, watched: Boolean = false) {
            store.touchHistory("P", title, "Title $title", "poster", "TvSeries", false)
            store.saveProgress("P", title, episode, "Label $episode", position, 1000.0, watched)
        }
        fun repos(vararg urls: String) = settings.update(buildJsonObject { putJsonArray(Settings.PLUGIN_REPO_URLS) { urls.forEach { add(it) } } })
        fun profiles(vararg profiles: SourceProfile) = settings.update(buildJsonObject { put(Settings.SOURCE_PROFILES, Json.encodeToJsonElement(profiles.toList())) })
        val repos get() = settings.repoUrls()
        val plugins get() = settings.enabledPlugins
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

    // ---- repos, plugins, profiles, settings ----

    private val repoA = "https://a.example/repo.json"
    private val repoB = "https://b.example/repo.json"
    private val repoC = "https://c.example/repo.json"
    private fun id(plugin: String, repo: String) = RepoSource.idOf(plugin, repo)

    @Test
    fun reposAndPluginsGoBothWaysAndNothingIsSentBack() = together {
        val a = Server("a")
        a.repos(repoA, repoB)
        a.settings.setPluginEnabled(id("One", repoA), true)
        a.connect()
        val b = Server("b").joinWithHub()
        assertEquals(listOf(repoA, repoB), b.repos)
        assertEquals(setOf(id("One", repoA)), b.plugins)
        assertTrue(Settings.PLUGIN_REPO_URLS in b.changedSettings && Settings.ENABLED_PLUGINS in b.changedSettings, "the plugin host is told")
        assertEquals(0, b.sync.describe().pending)

        b.repos(repoA, repoB, repoC)
        b.settings.setPluginEnabled(id("Two", repoC), true)
        b.settings.setPluginEnabled(id("One", repoA), false)
        b.exchange(); a.exchange()
        assertEquals(listOf(repoA, repoB, repoC), a.repos)
        assertEquals(setOf(id("Two", repoC)), a.plugins)
        assertEquals(0, a.sync.describe().pending)

        a.repos(repoB, repoC)
        a.exchange(); b.exchange()
        assertEquals(listOf(repoB, repoC), b.repos)
        b.changedSettings.clear()
        a.exchange(); b.exchange()
        assertEquals(emptyList(), b.changedSettings, "nothing new, nobody told")
    }

    @Test
    fun reposAddedInTwoPlacesAtOnceEndUpInTheSameOrder() = together {
        val a = Server("a").apply { repos(repoB) }.connect()
        val b = Server("b").joinWithHub()
        a.repos(repoB, repoC)
        b.repos(repoB, repoA)
        a.exchange(); b.exchange(); a.exchange()
        assertEquals(a.repos, b.repos)
        assertEquals(setOf(repoA, repoB, repoC), a.repos.toSet())
        assertEquals(repoB, a.repos.first())
        // And another order, chosen by somebody.
        a.repos(repoC, repoA, repoB)
        a.exchange(); b.exchange()
        assertEquals(listOf(repoC, repoA, repoB), b.repos)
    }

    @Test
    fun mergingPutsOwnReposAfterTheHubs() = together {
        val a = Server("a").apply { repos(repoB, repoC) }.connect()
        a.settings.setPluginEnabled(id("One", repoB), true)
        a.exchange()
        val b = Server("b")
        b.repos(repoA, repoC)
        b.settings.setPluginEnabled(id("Two", repoA), true)
        b.joinMerging()
        a.exchange()
        for (s in listOf(a, b)) {
            assertEquals(listOf(repoB, repoC, repoA), s.repos, s.name)
            assertEquals(setOf(id("One", repoB), id("Two", repoA)), s.plugins, s.name)
        }
        assertEquals(0, a.sync.describe().pending + b.sync.describe().pending)
    }

    @Test
    fun localReposAndUnusedDefaultsStayOnTheirServer() = together {
        val local = "http://192.168.1.5:8000/repo.json"
        val a = Server("a")
        a.repos(local, repoA)
        a.settings.setPluginEnabled(id("Mine", local), true)
        a.settings.setPluginEnabled(id("One", repoA), true)
        a.connect()
        val b = Server("b", defaultRepos = listOf(repoC)).joinWithHub()
        assertEquals(setOf(repoA, repoC), b.repos.toSet(), "its own default stays, and nothing local came")
        assertEquals(setOf(id("One", repoA)), b.plugins)
        a.repos(local, repoA, repoB)
        a.exchange(); b.exchange(); a.exchange()
        assertEquals(listOf(local, repoA, repoB), a.repos, "the default reaches nobody")
        // Until a plugin of it is used.
        b.settings.setPluginEnabled(id("Three", repoC), true)
        b.exchange(); a.exchange()
        assertEquals(setOf(local, repoA, repoB, repoC), a.repos.toSet())
        assertTrue(id("Three", repoC) in a.plugins)
        // Taking over the hub's data leaves what isn't shared.
        a.sync.disconnect(); a.connect(); a.sync.join(merge = false)
        assertTrue(local in a.repos && id("Mine", local) in a.plugins)
    }

    @Test
    fun aDefaultRepoThatIsUsedReachesTheOthers() = together {
        Server("a", defaultRepos = listOf(repoA)).apply { settings.setPluginEnabled(id("One", repoA), true) }.connect()
        val b = Server("b").joinWithHub()
        assertEquals(listOf(repoA), b.repos)
        assertEquals(setOf(id("One", repoA)), b.plugins)
    }

    @Test
    fun aServerInDevModeKeepsItsPluginsAndMergesThemWhenItLeavesIt() = together {
        val a = Server("a").apply { repos(repoA) }.connect()
        val b = Server("b")
        b.repos(repoB)
        b.devMode = true
        b.joinWithHub()
        assertEquals(listOf(repoB), b.repos)
        b.settings.setPluginEnabled("Bare", true)
        b.exchange(); a.exchange()
        assertEquals(listOf(repoA), a.repos)
        assertEquals(emptySet(), a.plugins)
        b.devMode = false
        b.exchange(); a.exchange()
        for (s in listOf(a, b)) assertEquals(listOf(repoA, repoB), s.repos, s.name)
        assertEquals(emptySet(), a.plugins, "a name without its repo means nothing elsewhere")
    }

    @Test
    fun profilesAndPlaybackSettingsFollowButNotWhichProfileIsChosen() = together {
        val anime = SourceProfile(5, "Anime", mapOf("X" to 3))
        val a = Server("a")
        a.profiles(SourceProfile(1), anime)
        a.settings.update(buildJsonObject { put(Settings.SOURCE_PROFILE, 5); put(Settings.SKIP_SEGMENTS, "auto"); put(Settings.PROXY_ALL, true) })
        a.connect()
        val b = Server("b")
        b.settings.update(buildJsonObject { put(Settings.DOWNLOAD_SOURCE_PROFILE, 3) })
        b.joinWithHub()
        assertEquals(listOf(SourceProfile(1), anime), b.settings.sourceProfiles())
        assertEquals(1, b.settings.activeSourceProfile().id)
        assertEquals(1, b.settings.downloadSourceProfile().id)
        assertEquals("auto", b.settings.string(Settings.SKIP_SEGMENTS))
        assertFalse(b.settings.bool(Settings.PROXY_ALL), "only what is meant to be shared")
        b.settings.update(buildJsonObject { put(Settings.AUTOPLAY_NEXT, false) })
        // Its chosen profile is gone from a as well; one added later under the same id isn't chosen by itself.
        b.profiles(SourceProfile(1), SourceProfile(2, "New"))
        b.exchange(); a.exchange()
        assertFalse(a.settings.bool(Settings.AUTOPLAY_NEXT))
        assertEquals(1, a.settings.activeSourceProfile().id)
        b.profiles(SourceProfile(1), anime)
        b.exchange(); a.exchange()
        assertEquals(1, a.settings.activeSourceProfile().id)
    }

    @Test
    fun whenMergingSomebodySaysWhoseProfilesStay() = together {
        val a = Server("a").apply { profiles(SourceProfile(1, "Hub's")) }.connect()
        val untouched = Server("untouched").joinMerging()
        assertEquals("Hub's", untouched.settings.sourceProfiles().single().name)
        val b = Server("b").apply { profiles(SourceProfile(1, "B's")) }.joinMerging()
        assertEquals("Hub's", b.settings.sourceProfiles().single().name)
        val c = Server("c").apply { profiles(SourceProfile(1, "C's")) }.connect()
        c.sync.join(merge = true, prefer = setOf(SyncKind.PROFILES))
        a.exchange()
        for (s in listOf(a, c)) assertEquals("C's", s.settings.sourceProfiles().single().name, s.name)
    }

    @Test
    fun whatAnotherVersionSendsWrongIsLeftOut() = together {
        val a = Server("a").connect()
        val hub = HubClient(HubAccess.of(url, key, "other"), "other")
        val at = System.currentTimeMillis()
        val now = hub.status()
        hub.sync(now.generation, 0, listOf(
            Change(SyncKind.SETTING, Settings.SKIP_SEGMENTS, "\"later\"", at), Change(SyncKind.SETTING, Settings.PLUGIN_SOURCE, "\"dev\"", at),
            Change(SyncKind.PROFILES, "all", "[]", at), Change(SyncKind.REPO, "file:///etc/passwd", """{"place":0}""", at),
            Change("later", "x", "1", at), Change(SyncKind.REPO, repoA, """{"place":0,"later":1}""", at),
        ))
        a.exchange()
        assertEquals("prompt", a.settings.string(Settings.SKIP_SEGMENTS))
        assertEquals(SourceProfile.defaults(), a.settings.sourceProfiles())
        assertEquals(listOf(repoA), a.repos)
        assertFalse(Settings.PLUGIN_SOURCE in a.settings.saved())
    }

    @Test
    fun aBackupHasTheReposAndSettingsToo() = together {
        Server("a").apply { repos(repoA) }.connect()
        val b = Server("b")
        b.repos(repoB)
        b.settings.setPluginEnabled(id("Two", repoB), true)
        b.profiles(SourceProfile(1, "B's"))
        b.joinWithHub()
        assertEquals(listOf(repoA), b.repos)
        assertEquals(emptySet(), b.plugins)
        assertEquals(SourceProfile.defaults(), b.settings.sourceProfiles())
        b.sync.restore(b.sync.describe().backups.single().id)
        assertEquals(listOf(repoB), b.repos)
        assertEquals(setOf(id("Two", repoB)), b.plugins)
        assertEquals("B's", b.settings.sourceProfiles().single().name)
    }

    @Test
    fun knowsWhichAddressesOnlyThisNetworkHas() {
        for (url in listOf("http://localhost/r", "http://nas/r", "http://nas.lan/r", "http://10.0.0.2/r", "http://192.168.1.1:80/r", "http://100.100.1.1/r", "http://[::1]/r", "http://[fd00::1]/r", "http://127.0.0.1/r", "nonsense"))
            assertTrue(SettingsPart.isLocal(url), url)
        for (url in listOf("https://raw.githubusercontent.com/a/repo.json", "https://cutt.ly/abc", "http://8.8.8.8/r", "https://[2606:4700::1]/r"))
            assertFalse(SettingsPart.isLocal(url), url)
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
