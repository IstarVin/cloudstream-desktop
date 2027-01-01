package com.istarvin.cloudstream

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.requestFocus
import com.istarvin.cloudstream.ui.FocusMemory
import com.istarvin.cloudstream.ui.LocalFocusMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.player.PlayerActivity
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.CatalogLayout
import com.istarvin.cloudstream.ui.LocalCatalogLayout
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.TitleScreen
import desktop.api.Details
import desktop.api.DownloadDto
import desktop.api.DownloadRequest
import desktop.api.DownloadToolsDto
import desktop.api.Episode
import desktop.api.LinkDto
import desktop.api.StatusDto
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** A title's page: its episode cards, and what "…" keeps behind it on a touch screen. */
class TitleLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** A short season whose episodes have pictures, which don't load. */
    private class Server(private val name: String, private val downloads: Boolean, private val movie: Boolean) : Dispatcher() {
        /** What was asked to be downloaded. */
        val asked = CopyOnWriteArrayList<DownloadRequest>()

        private fun json(body: String) = MockResponse.Builder().setHeader("Content-Type", "application/json").body(body).build()
        private fun link(id: String, source: String, quality: Int, type: String = "VIDEO") =
            LinkDto(id, source, "$source · 2.1 GB", quality, "${quality}p", type, drm = false, playable = true, proxied = false, host = "${source.lowercase()}.test")

        private fun details() = Details(
            "Source", "https://source.test/show", name, "TvSeries", "series", null, null, null, null, null, null, emptyList(), null, null, null, null,
            emptyList(), emptyList(), emptyList(), emptyList(),
            (if (movie) emptyList() else listOf("First", "Second")).mapIndexed { i, name -> Episode("e${i + 1}", name, 1, i + 1, "/picture-$i.jpg", "Plot of the $name one.", null, 24) },
            movieData = "film".takeIf { movie }, nsfw = false,
        )

        override fun dispatch(request: RecordedRequest): MockResponse = when (val path = request.url.encodedPath) {
            "/api/load" -> json(Json.encodeToString(details()))
            else -> if (!downloads) MockResponse.Builder().code(404).build() else when (path) {
                "/api/status" -> json(Json.encodeToString(StatusDto(false, 1, 1, 1, mpvRunning = false, authed = true, loopback = false, downloads = DownloadToolsDto(true, "1", "1", "1"))))
                "/api/links" -> MockResponse.Builder().setHeader("Content-Type", "text/event-stream").body(
                    listOf(link("a", "Alpha", 1080), link("b", "Bravo", 720, "M3U8"), link("c", "Dash", 1080, "DASH"))
                        .joinToString("") { "event: link\ndata: ${Json.encodeToString(it)}\n\n" } + "event: done\ndata: {}\n\n",
                ).build()
                "/api/downloads" -> if (request.method == "GET") json("[]") else {
                    val wanted = Json.decodeFromString<DownloadRequest>(request.body!!.utf8())
                    asked += wanted
                    json(Json.encodeToString(DownloadDto(1, "Source", wanted.url, wanted.data, name, mode = "mirror", status = "pending", created = 1, updated = 1)))
                }
                else -> MockResponse.Builder().code(404).build()
            }
        }
    }

    private fun page(tv: Boolean = false, name: String = "Short season", downloads: Boolean = false, movie: Boolean = false, test: (Server) -> Unit) {
        val app = compose.activity.app
        val previous = app.api.server
        try {
            MockWebServer().use { web ->
                val server = Server(name, downloads, movie)
                web.dispatcher = server
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                // What the last test's server could do is still remembered.
                app.downloads.retry()
                compose.setContent {
                    AppTheme {
                        CompositionLocalProvider(LocalTv provides tv, LocalFocusMemory provides remember { FocusMemory() }, LocalCatalogLayout provides CatalogLayout(expanded = tv, television = tv, width = 360.dp)) {
                            Surface(Modifier.fillMaxSize()) { TitleScreen("Source", "title", onTitle = { _, _ -> }, onBack = {}) }
                        }
                    }
                }
                compose.waitUntil(10_000) { compose.onAllNodes(if (tv) hasText(if (movie) "Play" else "Play S1E1") else hasContentDescription("More actions")).fetchSemanticsNodes().isNotEmpty() }
                test(server)
            }
        } finally {
            app.api.server = previous
        }
    }

    @Test fun aNameThatIsCutShortOpensOnATap() {
        val name = "A name that goes on for a whole sentence, ".repeat(6).trim()
        page(name = name) {
            val heading = compose.onNode(hasText(name) and isHeading())
            val short = heading.getBoundsInRoot().height
            heading.performTouchInput { click() }
            compose.waitForIdle()
            assertTrue("the whole name", heading.getBoundsInRoot().height > short * 1.5f)
            heading.performTouchInput { click() }
            compose.waitForIdle()
            assertEquals(short, heading.getBoundsInRoot().height)
        }
    }

    /** The card's own description goes on after the name; its button's doesn't. */
    private val firstCard = hasContentDescription("S1E1 · First, ", substring = true)

    @Test fun aCardPlaysAndALongPressOffersTheRest() = page {
        // The page's list comes before the row of cards in it.
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(firstCard)
        compose.onNode(firstCard).assertHasClickAction()
        compose.onNodeWithContentDescription("Mark S1E1 · First watched").assertExists()

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Stands in for the player, so that none opens.
        val player = instrumentation.addMonitor(PlayerActivity::class.java.name, null, true)
        try {
            compose.onNode(firstCard).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(10_000) { player.hits == 1 }

            compose.onNode(firstCard).performSemanticsAction(SemanticsActions.OnLongClick)
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Mark as watched").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Plot of the First one.").assertIsDisplayed()
            compose.onNodeWithText("Play").performClick()
            compose.waitUntil(10_000) { player.hits == 2 }
        } finally {
            instrumentation.removeMonitor(player)
        }
    }

    /** The key is still down when the options open, and must press nothing in them. */
    @Test fun holdingOkOnACardOffersTheRest() = page(tv = true) {
        compose.onNodeWithContentDescription("More actions").assertDoesNotExist()
        compose.onNode(hasText("Save") and hasClickAction()).assertExists()
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(firstCard)
        val player = InstrumentationRegistry.getInstrumentation().addMonitor(PlayerActivity::class.java.name, null, true)
        try {
            compose.onNode(firstCard).requestFocus().assertIsFocused()
            // Through the window, as a remote's: it goes on to the dialog, whose first row has the focus by then.
            fun ok(action: Int, down: Long, repeat: Int = 0) = InstrumentationRegistry.getInstrumentation()
                .sendKeySync(KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_DPAD_CENTER, repeat))
            val down = SystemClock.uptimeMillis()
            ok(KeyEvent.ACTION_DOWN, down)
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Mark as watched").fetchSemanticsNodes().isNotEmpty() }
            val play = compose.onNode(hasText("Play") and hasClickAction())
            compose.waitUntil(5_000) { runCatching { play.assertIsFocused() }.isSuccess }
            ok(KeyEvent.ACTION_DOWN, down, repeat = 1)
            ok(KeyEvent.ACTION_UP, down)
            compose.waitForIdle()
            play.assertIsFocused()
            assertEquals("nothing was pressed", 0, player.hits)
            ok(KeyEvent.ACTION_DOWN, SystemClock.uptimeMillis())
            ok(KeyEvent.ACTION_UP, SystemClock.uptimeMillis())
            compose.waitUntil(10_000) { player.hits == 1 }
        } finally {
            InstrumentationRegistry.getInstrumentation().removeMonitor(player)
        }
    }

    /** Picks Bravo in the open sheet, and sees it asked for. */
    private fun picksBravo(server: Server, data: String, shot: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Bravo").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Download from").assertIsDisplayed()
        compose.onNodeWithText("Dash").assertDoesNotExist()
        compose.onNodeWithText("1 link can't be downloaded").assertExists()
        captureTvScreen(shot)
        compose.onNode(hasText("Bravo") and hasClickAction()).performClick()
        compose.waitUntil(10_000) { server.asked.isNotEmpty() }
        assertEquals(listOf(data to "b"), server.asked.map { it.data to it.linkId })
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Download from").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun holdingADownloadButtonOffersItsSources() = page(downloads = true) { server ->
        val button = hasContentDescription("Download S1E1 · First")
        compose.waitUntil(10_000) { compose.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(firstCard)
        compose.onNode(button).performTouchInput { longClick() }
        picksBravo(server, "e1", "download-sources-touch")
    }

    @Test fun anEpisodesOptionsOfferItsSources() = page(tv = true, downloads = true) { server ->
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(firstCard)
        compose.waitUntil(10_000) {
            compose.onNode(firstCard).performSemanticsAction(SemanticsActions.OnLongClick)
            compose.onAllNodesWithText("Choose download source").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Choose download source").performClick()
        picksBravo(server, "e1", "download-sources-tv")
    }

    @Test fun aMoviesDownloadAsksWhichSource() = page(downloads = true, movie = true) { server ->
        compose.onNodeWithContentDescription("More actions").performClick()
        val button = hasContentDescription("Download Short season")
        compose.waitUntil(10_000) { compose.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(button).performClick()
        compose.onNodeWithText("Download").assertExists()
        captureTvScreen("download-menu-touch")
        compose.onNodeWithText("Choose source").performClick()
        picksBravo(server, "film", "download-sources-movie")
    }

    @Test fun moreActionsShowsTheLibraryAndHidesItAgain() = page {
        compose.onNodeWithContentDescription("Save").assertDoesNotExist()
        compose.onNodeWithContentDescription("More actions").performClick()
        compose.onNodeWithContentDescription("Save").assertIsDisplayed()
        compose.onNodeWithContentDescription("Open source page").assertIsDisplayed()
        compose.onNodeWithContentDescription("More actions").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Save").assertDoesNotExist()
    }
}
