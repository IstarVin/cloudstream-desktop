package com.istarvin.cloudstream

import android.animation.ValueAnimator
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.CatalogLayout
import com.istarvin.cloudstream.ui.FocusMemory
import com.istarvin.cloudstream.ui.HomeScreen
import com.istarvin.cloudstream.ui.LocalCatalogLayout
import com.istarvin.cloudstream.ui.LocalFocusMemory
import com.istarvin.cloudstream.ui.LocalTv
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
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** What Home leaves alone while nobody looks at it or touches it. */
class HomeIdleTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val names = mapOf("a" to "First film", "b" to "Second film")
    private val looks = AtomicInteger()

    /** One source with two titles, or none at all. */
    private inner class Server(private val source: Boolean) : Dispatcher() {
        private val picture = Buffer().also { Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it.outputStream()) }

        private fun details(url: String) = Details(
            "Alpha", url, names.getValue(url), "Movie", "movie", null, null, "/$url.png", null, null, 2024,
            emptyList(), null, 100, null, null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), movieData = null, nsfw = false,
        )

        override fun dispatch(request: RecordedRequest): MockResponse {
            fun json(body: String) = MockResponse.Builder().setHeader("Content-Type", "application/json").body(body).build()
            return when (val path = request.url.encodedPath) {
                "/api/status" -> MockResponse.Builder().code(404).build().also { looks.incrementAndGet() }
                "/api/providers" -> json(if (source) Json.encodeToString(listOf(ProviderDto("Alpha", "Alpha", "https://alpha.test", "en", listOf("Movie"), false, true, null))) else "[]")
                "/api/providers/Alpha/home" -> json(Json.encodeToString(listOf(HomeSection(0, "Popular", false))))
                "/api/providers/Alpha/home/0" -> json(Json.encodeToString(HomePage(listOf(HomeRow("Popular", false, names.keys.map { SearchItem("Alpha", "Shelf $it", it, "Movie", null) })), false)))
                "/api/continue", "/api/plugins" -> json("[]")
                "/api/load" -> json(Json.encodeToString(details(request.url.queryParameter("url")!!)))
                else -> if (path.endsWith(".png")) MockResponse.Builder().setHeader("Content-Type", "image/png").body(picture.clone()).build() else MockResponse.Builder().code(404).build()
            }
        }
    }

    private fun home(source: Boolean, tv: Boolean, test: () -> Unit) {
        val app = compose.activity.app
        val previous = app.api.server
        try {
            MockWebServer().use { web ->
                web.dispatcher = Server(source)
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                compose.setContent {
                    AppTheme {
                        val density = Density(LocalResources.current.displayMetrics.widthPixels / 960f)
                        CompositionLocalProvider(LocalDensity provides density, LocalTv provides tv, LocalFocusMemory provides remember { FocusMemory() }, LocalCatalogLayout provides CatalogLayout(expanded = true, television = tv, width = 960.dp)) {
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

    @Test fun aHiddenHomeNoLongerLooksAtTheServer() = home(source = false, tv = false) {
        // Without a source it looks every 4 seconds.
        compose.waitUntil(15_000) { looks.get() >= 3 }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(500)
        val before = looks.get()
        Thread.sleep(9_000)
        assertEquals("hidden", before, looks.get())
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitUntil(10_000) { looks.get() > before }
    }

    private fun shown() = names.values.firstOrNull { compose.onAllNodesWithContentDescription(it).fetchSemanticsNodes().isNotEmpty() }

    /** How often the featured titles change in [seconds]. */
    private fun turns(seconds: Int): Int {
        var last = shown()
        var changes = 0
        repeat(seconds) {
            compose.mainClock.advanceTimeBy(1_000)
            Thread.sleep(20)
            val now = shown()
            if (now != null && now != last) { changes++; last = now }
        }
        return changes
    }

    @Test fun onATvTheFeaturedTitlesRestUntilAKeyIsPressed() = home(source = true, tv = true) {
        assumeTrue("without animations the titles stand still anyway", ValueAnimator.areAnimatorsEnabled())
        compose.waitUntil(15_000) { shown() != null }
        val source = compose.onNodeWithContentDescription("Source: Alpha. Change source")
        // With the focus on them they stand still anyway.
        compose.onNodeWithContentDescription(shown()!!).requestFocus().performKeyInput { pressKey(Key.DirectionUp) }
        source.assertIsFocused()
        compose.mainClock.autoAdvance = false
        assertEquals("both titles twice", 4, turns(80))
        source.performKeyInput { pressKey(Key.DirectionUp) }
        val after = turns(30)
        assertTrue("$after turns after a key press", after in 2..4)
    }
}
