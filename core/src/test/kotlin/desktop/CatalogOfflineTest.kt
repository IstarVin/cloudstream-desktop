package desktop

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newLiveStreamLoadResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import desktop.api.Catalog
import desktop.api.NotFound
import desktop.api.PluginFailure
import desktop.db.Database
import desktop.db.Store
import desktop.download.DownloadRow
import desktop.plugins.ModuleInfo
import desktop.plugins.PluginHost
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Downloaded episodes stay playable when the provider's plugin is gone or its site is down (see [Catalog.details]). */
class CatalogOfflineTest {
    private val store = Store(Database(File(createTempDirectory().toFile(), "test.db")))

    private class FlakyApi : MainAPI() {
        override var name = "Flaky"
        override var mainUrl = "https://flaky.example"
        val calls = AtomicInteger()
        @Volatile var failing = true
        override suspend fun load(url: String): LoadResponse? {
            calls.incrementAndGet()
            if (failing) throw java.io.IOException("site down")
            return newMovieLoadResponse("Live title", url, TvType.Movie, "movie-data")
        }
    }

    private fun provider(api: MainAPI) =
        PluginHost.Provider(api, PluginHost.Record(ModuleInfo(api.name, 1, null, null, emptyList(), null, 1)))

    private fun episode(n: Int, nsfw: Boolean = false, season: Int? = 1) = DownloadRow(
        id = n.toLong(), provider = "Gone", url = "https://gone.example/show", data = "ep$n", title = "A Show", poster = "https://img/p.jpg",
        type = "TvSeries", nsfw = nsfw, season = season, episode = n, episodeName = "Episode $n", status = DownloadRow.DONE,
    )

    private fun catalog(vararg providers: PluginHost.Provider, rows: List<DownloadRow> = emptyList()) =
        Catalog({ providers.toList() }, { id -> providers.firstOrNull { it.id == id } }, { _, _ -> }, { null }, store).also { c ->
            c.downloadsForTitle = { p, u -> rows.filter { it.provider == p && it.url == u } }
            c.downloadFor = { p, d -> rows.firstOrNull { it.provider == p && it.data == d } }
        }

    @Test
    fun `a downloaded episode about to be played is answered without asking the source`() = runBlocking {
        val api = FlakyApi().apply { failing = false }
        val row = episode(1).copy(provider = "Flaky")
        val c = catalog(provider(api), rows = listOf(row))
        val d = c.details("Flaky", row.url, nsfw = false, play = "ep1")
        assertTrue(d.partial)
        assertNull(d.plot)
        assertEquals(listOf("ep1"), d.episodes.map { it.data })
        assertEquals(0, api.calls.get())
        // Once the source has answered, that is at hand and better.
        assertFalse(c.details("Flaky", row.url, nsfw = false).partial)
        assertEquals("Live title", c.details("Flaky", row.url, nsfw = false, play = "ep1").name)
        assertEquals(1, api.calls.get())
    }

    @Test
    fun `an episode that isn't downloaded waits for the source`() = runBlocking {
        val api = FlakyApi().apply { failing = false }
        val row = episode(1).copy(provider = "Flaky")
        val c = catalog(provider(api), rows = listOf(row))
        assertFalse(c.details("Flaky", row.url, nsfw = false, play = "ep2").partial)
        assertEquals(1, api.calls.get())
    }

    @Test
    fun `cached details never ask the source`() = runBlocking {
        val api = FlakyApi().apply { failing = false }
        val c = catalog(provider(api))
        assertNull(c.cachedDetails("Flaky", "https://flaky.example/a", nsfw = false))
        assertEquals(0, api.calls.get())
        c.details("Flaky", "https://flaky.example/a", nsfw = false)
        assertEquals("Live title", c.cachedDetails("Flaky", "https://flaky.example/a", nsfw = false)?.name)
        assertEquals(1, api.calls.get())
        assertNull(c.cachedDetails("Gone", "https://flaky.example/a", nsfw = false), "a source that isn't loaded")
    }

    @Test
    fun `a missing provider falls back to the downloaded episodes`() = runBlocking {
        val c = catalog(rows = listOf(episode(2), episode(1)))
        val d = c.details("Gone", "https://gone.example/show", nsfw = false)
        assertEquals("A Show", d.name)
        assertEquals("https://img/p.jpg", d.poster)
        assertEquals("series", d.kind)
        assertEquals(listOf("ep2", "ep1"), d.episodes.map { it.data }, "the rows' order is kept (the manager sorts them)")
        assertEquals(listOf(1), d.seasons.map { it.season })
        assertEquals("Episode 1", d.episodes.last().name)
        assertNull(d.movieData)
        assertTrue(d.plot!!.contains("downloaded episodes only"), d.plot)
        assertTrue(d.plot!!.contains("Gone"))
    }

    @Test
    fun `a movie can be resumed, a live channel can't`() = runBlocking {
        val api = object : MainAPI() {
            override var name = "Both"
            override var mainUrl = "https://both.example"
            override suspend fun load(url: String): LoadResponse =
                if (url == "live") newLiveStreamLoadResponse("Channel", url, "live-data") else newMovieLoadResponse("Film", url, TvType.Movie, "movie-data")
        }
        val c = catalog(provider(api))
        for ((url, data) in listOf("live" to "live-data", "film" to "movie-data")) store.saveProgress("Both", url, data, null, 41.0, 60.0, false)
        assertEquals(41.0, c.details("Both", "film", nsfw = false).movieProgress?.position)
        assertNull(c.details("Both", "live", nsfw = false).movieProgress)
    }

    @Test
    fun `offline episodes keep their dub label`() = runBlocking {
        val c = catalog(rows = listOf(episode(1).copy(type = "Anime", dub = "Dubbed"), episode(2).copy(type = "Anime", dub = "Subbed"), episode(3).copy(type = "Anime")))
        val d = c.details("Gone", "https://gone.example/show", nsfw = false)
        assertEquals("anime", d.kind)
        assertEquals(listOf("Dubbed", "Subbed", null), d.episodes.map { it.dub })
    }

    @Test
    fun `a single episode-less download is a movie`() = runBlocking {
        val row = episode(1).copy(type = "Movie", season = null, episode = null, episodeName = null, data = "movie-data")
        val d = catalog(rows = listOf(row)).details("Gone", row.url, nsfw = false)
        assertEquals("movie", d.kind)
        assertEquals("movie-data", d.movieData)
        assertTrue(d.episodes.isEmpty())
    }

    @Test
    fun `with nothing downloaded the original error is rethrown`() {
        assertFailsWith<NotFound> { runBlocking { catalog().details("Gone", "https://gone.example/show", nsfw = true) } }
        val flaky = FlakyApi()
        val e = assertFailsWith<PluginFailure> { runBlocking { catalog(provider(flaky)).details("Flaky", "u", nsfw = true) } }
        assertTrue(e.message!!.isNotBlank())
    }

    @Test
    fun `a download can't be started from the stand-in for a title that doesn't load`() {
        // Replacing a finished download would delete its file, with nothing to download it from.
        assertFailsWith<NotFound> { runBlocking { catalog(rows = listOf(episode(1))).details("Gone", "https://gone.example/show", nsfw = true, offline = false) } }
        val rows = listOf(episode(1).copy(provider = "Flaky", url = "u"))
        assertFailsWith<PluginFailure> { runBlocking { catalog(provider(FlakyApi()), rows = rows).details("Flaky", "u", nsfw = true, offline = false) } }
    }

    @Test
    fun `NSFW downloads stay hidden from a caller that can't see them`() = runBlocking {
        val c = catalog(rows = listOf(episode(1, nsfw = true), episode(2)))
        assertEquals(listOf("ep2"), c.details("Gone", "https://gone.example/show", nsfw = false).episodes.map { it.data })
        assertNull(c.offlineRow("Gone", "ep1", nsfw = false))
        assertNotNull(c.offlineRow("Gone", "ep1", nsfw = true))
        assertEquals(listOf("ep1", "ep2"), c.details("Gone", "https://gone.example/show", nsfw = true).episodes.map { it.data }.sorted())
        assertTrue(c.details("Gone", "https://gone.example/show", nsfw = true).nsfw)

        val onlyHidden = catalog(rows = listOf(episode(1, nsfw = true)))
        assertFailsWith<NotFound> { runBlocking { onlyHidden.details("Gone", "https://gone.example/show", nsfw = false) } }
        assertFailsWith<NotFound> { onlyHidden.checkPlayable("Gone", "https://gone.example/show", nsfw = false) }
        assertTrue(onlyHidden.checkPlayable("Gone", "https://gone.example/show", nsfw = true))
    }

    @Test
    fun `playing a title needs a loaded provider or a visible download`() {
        val c = catalog(provider(FlakyApi()), rows = listOf(episode(1)))
        assertFalse(c.checkPlayable("Flaky", "u", nsfw = false))
        assertFalse(c.checkPlayable("Gone", "https://gone.example/show", nsfw = false))
        assertFailsWith<NotFound> { c.checkPlayable("Other", "https://gone.example/show", nsfw = false) }
        assertTrue(c.isLoaded("Flaky") && !c.isLoaded("Gone"))
    }

    @Test
    fun `a title asked for while the plugins are still being loaded waits for its own`() = runBlocking {
        val flaky = provider(FlakyApi().apply { failing = false })
        val loaded = CopyOnWriteArrayList<PluginHost.Provider>()
        val started = AtomicBoolean()
        val c = Catalog({ loaded }, { id -> loaded.firstOrNull { it.id == id } }, { _, _ -> }, { null }, store, started::get)

        val asked = async { c.details("Flaky", "u", nsfw = false) }
        assertNull(withTimeoutOrNull(300) { asked.join() }, "no answer before the plugin is in")
        loaded += flaky // the others are still on their way
        assertEquals("Live title", withTimeout(5_000) { asked.await() }.name)
        assertEquals("Flaky", c.awaitProvider("Flaky", nsfw = false).id)

        // Once all are in, one that isn't there is missing for good.
        started.set(true)
        withTimeout(5_000) { assertFailsWith<NotFound> { c.awaitProvider("Gone", nsfw = false) } }
    }

    @Test
    fun `offline playback only takes data of the title it was checked for`() {
        val movie = episode(3).copy(url = "https://gone.example/movie", type = "Movie", season = null, episode = null, episodeName = null, data = "movie-data")
        val hidden = movie.copy(id = 4, url = "https://gone.example/hidden", data = "hidden-data", nsfw = true)
        val c = catalog(rows = listOf(episode(1), episode(2), movie, hidden))
        assertEquals("A Show", c.offlinePlayable("Gone", "https://gone.example/show", "ep2")?.name)
        assertEquals("movie-data", c.offlinePlayable("Gone", movie.url, "movie-data")?.movieData)
        assertEquals("hidden-data", c.offlinePlayable("Gone", hidden.url, "hidden-data")?.movieData)
        for (visible in listOf("https://gone.example/show", movie.url)) {
            assertFalse(c.checkPlayable("Gone", visible, nsfw = false))
            assertNull(c.offlinePlayable("Gone", visible, "hidden-data"), visible)
        }
        assertNull(c.offlinePlayable("Gone", "https://gone.example/none", "ep1"))
    }

    @Test
    fun `a failed load falls back, is not cached, and real details return when the site recovers`() = runBlocking {
        val api = FlakyApi()
        val row = episode(1).copy(provider = "Flaky", url = "u", type = "Movie", season = null, episode = null, episodeName = null, data = "movie-data")
        val c = catalog(provider(api), rows = listOf(row))

        val offline = c.details("Flaky", "u", nsfw = false)
        assertEquals("A Show", offline.name)
        assertTrue(offline.plot!!.contains("downloaded episodes only"))
        assertEquals(1, api.calls.get())

        api.failing = false
        val live = c.details("Flaky", "u", nsfw = false)
        assertEquals("Live title", live.name, "the fallback must not have been cached")
        assertEquals(2, api.calls.get())
        assertEquals("Live title", c.details("Flaky", "u", nsfw = false).name)
        assertEquals(2, api.calls.get(), "the real answer is cached as before")
    }
}
