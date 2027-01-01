package com.istarvin.cloudstream

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.CatalogLayout
import com.istarvin.cloudstream.ui.FocusMemory
import com.istarvin.cloudstream.ui.HomeScreen
import com.istarvin.cloudstream.ui.LocalCatalogLayout
import com.istarvin.cloudstream.ui.LocalFocusMemory
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.TitleArt
import com.istarvin.cloudstream.ui.TitleHero
import desktop.api.Details
import desktop.api.HomePage
import desktop.api.HomeRow
import desktop.api.HomeSection
import desktop.api.ProviderDto
import desktop.api.SearchItem
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** What the featured titles' pictures cost a TV. */
class HeroPicturesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val asked = ConcurrentHashMap.newKeySet<String>()

    /** One shelf with [count] titles that have a large backdrop, or only an upright poster. */
    private inner class Server(private val count: Int, private val upright: Boolean) : Dispatcher() {
        // Wide stripes, so that a blur shows.
        private val picture = Buffer().also {
            val (width, height) = if (upright) 1000 to 1500 else 1920 to 1080
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            for (x in 0 until width step 100) canvas.drawRect(x.toFloat(), 0f, x + 100f, height.toFloat(), Paint().apply { color = if (x / 100 % 2 == 0) Color.rgb(230, 120, 40) else Color.rgb(20, 40, 120) })
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it.outputStream())
        }

        fun details(url: String): Details {
            val path = "/$url.jpg"
            return Details(
                "Alpha", url, "Film $url", "Movie", "movie", path.takeIf { upright }, null, path.takeIf { !upright }, null, null, 2024,
                emptyList(), null, 100, null, null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), movieData = null, nsfw = false,
            )
        }

        override fun dispatch(request: RecordedRequest): MockResponse {
            fun json(body: String) = MockResponse.Builder().setHeader("Content-Type", "application/json").body(body).build()
            return when (val path = request.url.encodedPath) {
                "/api/providers" -> json(Json.encodeToString(listOf(ProviderDto("Alpha", "Alpha", "https://alpha.test", "en", listOf("Movie"), false, true, null))))
                "/api/providers/Alpha/home" -> json(Json.encodeToString(listOf(HomeSection(0, "Popular", false))))
                "/api/providers/Alpha/home/0" -> json(Json.encodeToString(HomePage(listOf(HomeRow("Popular", false, (1..count).map { SearchItem("Alpha", "Shelf $it", "$it", "Movie", null) })), false)))
                "/api/continue" -> json("[]")
                "/api/load" -> json(Json.encodeToString(details(request.url.queryParameter("url")!!)))
                else -> if (path.endsWith(".jpg")) MockResponse.Builder().setHeader("Content-Type", "image/jpeg").body(picture.clone()).build().also { asked += path }
                else MockResponse.Builder().code(404).build()
            }
        }
    }

    private fun home(count: Int, upright: Boolean, test: () -> Unit) {
        val app = compose.activity.app
        val previous = app.api.server
        SingletonImageLoader.get(app).memoryCache?.clear()
        try {
            MockWebServer().use { web ->
                web.dispatcher = Server(count, upright)
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                compose.setContent {
                    AppTheme {
                        val density = Density(LocalResources.current.displayMetrics.widthPixels / 960f)
                        CompositionLocalProvider(LocalDensity provides density, LocalTv provides true, LocalFocusMemory provides remember { FocusMemory() }, LocalCatalogLayout provides CatalogLayout(expanded = true, television = true, width = 960.dp)) {
                            Surface(Modifier.fillMaxSize()) {
                                HomeScreen(onTitle = { _, _ -> }, onSection = { _, _, _, _, _ -> }, onManage = {}, onSwitchServer = {})
                            }
                        }
                    }
                }
                test()
            }
        } finally {
            app.api.server = previous
        }
    }

    private fun exists(description: String) = compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()

    /** The pictures kept in memory at about the size of the screen, by name. */
    private fun large(): List<String> {
        val cache = SingletonImageLoader.get(compose.activity).memoryCache!!
        return cache.keys.filter { (cache[it]?.image?.width ?: 0) >= 900 }.map { it.key.substringAfterLast('/') }.sorted()
    }

    @Test fun onlyTheOpenPageAndTheNextKeepTheirPicture() = home(5, upright = false) {
        compose.waitUntil(20_000) { exists("Film 1") && asked.size == 5 }
        Thread.sleep(1500)
        assertEquals(listOf("1.jpg", "2.jpg"), large())
        compose.onNodeWithContentDescription("Film 1").requestFocus().performKeyInput { pressKey(Key.DirectionRight) }
        compose.waitUntil(5_000) { exists("Film 2") && large() == listOf("2.jpg", "3.jpg") }
        // Left of the first page is the rail, so from there it is the second one again that comes next.
        compose.onNodeWithContentDescription("Film 2").performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitUntil(5_000) { exists("Film 1") && "2.jpg" in large() && "3.jpg" !in large() }
    }

    @Test fun anUprightPosterIsOutOfFocusBehindTheWords() = home(1, upright = true) {
        compose.waitUntil(20_000) { exists("Film 1") }
        Thread.sleep(1500)
        compose.mainClock.advanceTimeBy(2_000)
        val shot = compose.onNodeWithContentDescription("Featured").captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        // Along a line right of the words: the stripes' colours are there, dim, and none has an edge.
        val y = shot.height / 4
        val reds = (shot.width / 2 until shot.width * 9 / 10).map { Color.red(shot.getPixel(it, y)) }
        assertTrue("dim: ${reds.max()}", reds.max() in 30..150)
        assertTrue("no edge", reds.zipWithNext().all { (a, b) -> abs(a - b) <= 6 })
        assertEquals(emptyList<String>(), large())
    }

    /** The title page's hero for a title with only a poster, [upright] or not; gives the colours right of its words. */
    private fun titlePage(upright: Boolean): List<Int> {
        val app = compose.activity.app
        val previous = app.api.server
        SingletonImageLoader.get(app).memoryCache?.clear()
        try {
            MockWebServer().use { web ->
                val server = Server(1, upright)
                web.dispatcher = server
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                val details = server.details("1").copy(poster = "/1.jpg", background = null)
                val art = TitleArt()
                compose.setContent {
                    AppTheme {
                        val density = Density(LocalResources.current.displayMetrics.widthPixels / 960f)
                        CompositionLocalProvider(LocalDensity provides density, LocalTv provides true, LocalCatalogLayout provides CatalogLayout(expanded = true, television = true, width = 960.dp)) {
                            Surface(Modifier.testTag("hero")) { TitleHero(details, art, away = { false }, scrolled = { 0 }) }
                        }
                    }
                }
                compose.waitUntil(10_000) { art.loaded }
                Thread.sleep(1000)
                compose.mainClock.advanceTimeBy(2_000)
                assertEquals(!upright, art.landscape)
                val shot = compose.onNodeWithTag("hero").captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
                return (shot.width * 7 / 10 until shot.width * 95 / 100).map { Color.red(shot.getPixel(it, shot.height / 2)) }
            }
        } finally {
            app.api.server = previous
        }
    }

    @Test fun aTitlePageHasAnUprightPosterOutOfFocus() {
        val reds = titlePage(upright = true)
        assertTrue("dim: ${reds.max()}", reds.max() in 30..150)
        assertTrue("no edge", reds.zipWithNext().all { (a, b) -> abs(a - b) <= 6 })
    }

    @Test fun aTitlePageHasALandscapePosterSharp() {
        val reds = titlePage(upright = false)
        assertTrue("bright: ${reds.max()}", reds.max() > 180)
        assertTrue("an edge", reds.zipWithNext().any { (a, b) -> abs(a - b) > 60 })
    }
}
