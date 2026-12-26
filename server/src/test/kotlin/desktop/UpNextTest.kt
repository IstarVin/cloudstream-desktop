package desktop

import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newAnimeLoadResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import desktop.api.Catalog
import desktop.db.Database
import desktop.db.Store
import desktop.player.UpNext
import desktop.plugins.ModuleInfo
import desktop.plugins.PluginHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Continue watching goes on with the episode after a finished one. */
class UpNextTest {
    private val db = Database(File(createTempDirectory().toFile(), "test.db"))
    private val store = Store(db)

    private class Api(val answer: suspend MainAPI.(String) -> LoadResponse) : MainAPI() {
        override var name = "P"
        override var mainUrl = "https://p.example"
        val calls = AtomicInteger()
        override suspend fun load(url: String): LoadResponse {
            calls.incrementAndGet()
            return answer(url)
        }
    }

    private fun MainAPI.ep(data: String, season: Int?, number: Int, airs: Long? = null): Episode =
        newEpisode(data, { this.season = season; episode = number; date = airs }, fix = false)

    private var loaded = true

    private fun upNext(api: Api): UpNext {
        val provider = PluginHost.Provider(api, PluginHost.Record(ModuleInfo("P", 1, null, null, emptyList(), null, 1)))
        val catalog = Catalog({ listOf(provider) }, { id -> provider.takeIf { loaded && it.id == id } }, { _, _ -> }, { null }, store)
        return UpNext(CoroutineScope(Dispatchers.Default), catalog, store).also { store.onWatched = it::refresh }
    }

    private fun series(vararg episodes: Triple<String, Int?, Int>) = Api { url ->
        newTvSeriesLoadResponse("Show", url, TvType.TvSeries, episodes.map { (data, season, n) -> ep(data, season, n) })
    }

    private fun finish(data: String) {
        store.touchHistory("P", "show", "Show", null, "TvSeries", false)
        store.saveProgress("P", "show", data, null, 1000.0, 1000.0, true)
    }

    private fun next() = store.continueWatching().map { it.episodeData to it.episodeLabel }

    @Test
    fun `the next episode follows, and the next season after a season's last`() = runBlocking {
        val upNext = upNext(series(Triple("s2e1", 2, 1), Triple("s1e1", 1, 1), Triple("s1e2", 1, 2)))
        finish("s1e1")
        upNext.settle()
        assertEquals(listOf<Pair<String, String?>>("s1e2" to "S1E2"), next())
        finish("s1e2")
        upNext.settle()
        assertEquals(listOf<Pair<String, String?>>("s2e1" to "S2E1"), next())
        finish("s2e1")
        upNext.settle()
        assertTrue(next().isEmpty(), "nothing after the last one")
    }

    @Test
    fun `episodes watched already are passed over, and marks are followed`() = runBlocking {
        val upNext = upNext(series(Triple("e1", 1, 1), Triple("e2", 1, 2), Triple("e3", 1, 3)))
        finish("e2")
        Thread.sleep(5)
        finish("e1")
        upNext.settle()
        assertEquals(listOf("e3"), next().map { it.first })
        store.setWatched("P", "show", "e2", false)
        upNext.settle()
        // Unmarked, e2 has been left at its end: it is the one to go on with, as before.
        assertEquals(listOf("e2"), next().map { it.first })
        store.setWatched("P", "show", "e3", true)
        upNext.settle()
        assertTrue(next().isEmpty())
    }

    @Test
    fun `a title waits for its plugin without counting as failed`() = runBlocking {
        val upNext = upNext(series(Triple("e1", 1, 1), Triple("e2", 1, 2)))
        loaded = false
        finish("e1")
        upNext.settle()
        assertTrue(next().isEmpty())
        loaded = true
        upNext.refresh()
        upNext.settle()
        assertEquals(listOf("e2"), next().map { it.first })
    }

    @Test
    fun `it stays in the audio version that was watched`() = runBlocking {
        val upNext = upNext(Api { url ->
            newAnimeLoadResponse("Show", url, TvType.Anime) {
                episodes[DubStatus.Subbed] = listOf(ep("s1", null, 1), ep("s2", null, 2))
                episodes[DubStatus.Dubbed] = listOf(ep("d1", null, 1), ep("d2", null, 2))
            }
        })
        finish("d1")
        upNext.settle()
        assertEquals(listOf("d2"), next().map { it.first })
        Thread.sleep(5)
        finish("s2")
        upNext.settle()
        assertTrue(next().isEmpty(), "the other version doesn't follow the last episode")
    }

    @Test
    fun `an episode that hasn't aired isn't offered`() = runBlocking {
        val upNext = upNext(Api { url ->
            newTvSeriesLoadResponse("Show", url, TvType.TvSeries, listOf(ep("e1", 1, 1, 1000), ep("e2", 1, 2, System.currentTimeMillis() + 86_400_000)))
        })
        finish("e1")
        upNext.settle()
        assertTrue(next().isEmpty())
    }

    @Test
    fun `a film is asked about once, and a source that fails not again at once`() = runBlocking {
        val film = Api { url -> newMovieLoadResponse("Film", url, TvType.Movie, "e1") }
        val upNext = upNext(film)
        finish("e1")
        upNext.settle()
        upNext.refresh()
        upNext.settle()
        assertEquals(1, film.calls.get())
        assertTrue(store.wantingUpNext(0, System.currentTimeMillis() + 1_000_000_000).isEmpty())

        val down = Api { throw java.io.IOException("site down") }
        val failing = upNext(down)
        finish("other")
        failing.settle()
        failing.refresh()
        failing.settle()
        assertEquals(1, down.calls.get())
        assertTrue(next().isEmpty())
    }
}
