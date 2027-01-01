package com.istarvin.cloudstream

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.CatalogLayout
import com.istarvin.cloudstream.ui.DownloadsScreen
import com.istarvin.cloudstream.ui.FocusMemory
import com.istarvin.cloudstream.ui.LocalCatalogLayout
import com.istarvin.cloudstream.ui.LocalFocusMemory
import desktop.api.DownloadDto
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** The Downloads screen: a card for each title, which opens to show its episodes. */
class DownloadsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var nextId = 0L
    private fun download(title: String, episode: Int? = null, status: String = "done", missing: Boolean = false, bytes: Long = GB, total: Long = GB, error: String? = null, name: String? = null) =
        (++nextId).let { id ->
            DownloadDto(
                id = id, provider = "OmniStream", url = title, data = "d$id", title = title, poster = "/poster-$id.png",
                season = episode?.let { 1 }, episode = episode, episodeName = name ?: episode?.let { "Part $it" }, mode = "auto", status = status,
                source = "Pickle", quality = "1080p", bytesDone = bytes, bytesTotal = total, position = id.toInt(), created = 0, updated = 1000 - id,
                speed = if (status == "downloading") 6 * GB / 1024 else 0, eta = if (status == "downloading") 190 else null, error = error, missing = missing,
            )
        }

    /** Answers with [list], less what was deleted, and keeps its event stream open. */
    private class Server(private val list: List<DownloadDto>) : Dispatcher() {
        val calls = CopyOnWriteArrayList<String>()

        private fun json(body: String) = MockResponse.Builder().setHeader("Content-Type", "application/json").body(body).build()

        private fun poster(path: String): MockResponse {
            val hue = path.filter { it.isDigit() }.toInt() * 67f % 360
            val image = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.5f, 0.7f))) }
            val bytes = Buffer().also { image.compress(Bitmap.CompressFormat.PNG, 100, it.outputStream()) }
            return MockResponse.Builder().setHeader("Content-Type", "image/png").body(bytes).build()
        }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath
            if (request.method != "GET") calls += "${request.method} $path"
            return when {
                request.method != "GET" -> json("{}")
                path.startsWith("/poster") -> poster(path)
                path == "/api/downloads" -> json(Json.encodeToString(list.filter { "DELETE /api/downloads/${it.id}" !in calls }))
                path == "/api/downloads/events" -> {
                    val event = "event: downloads\ndata: ${Json.encodeToString(list)}\n\n"
                    // The rest comes a minute later, so the stream stays up.
                    MockResponse.Builder().setHeader("Content-Type", "text/event-stream").body(event + ":\n".repeat(event.length))
                        .throttleBody(event.toByteArray().size.toLong(), 1, TimeUnit.MINUTES).build()
                }
                path == "/api/status" -> json("""{"downloads":{"enabled":true,"ytDlp":"1","aria2c":"1","ffmpeg":"1"}}""")
                else -> MockResponse.Builder().code(404).build()
            }
        }
    }

    private val opened = mutableListOf<String>()

    private fun screen(list: List<DownloadDto>, tv: Boolean = false, test: (Server) -> Unit) {
        val app = compose.activity.app
        val previous = app.api.server
        val server = Server(list)
        try {
            MockWebServer().use { web ->
                web.dispatcher = server
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                // The stream of the test before is kept for a moment, for the next screen: that one is to a server that is gone.
                app.downloads.retry()
                compose.setContent {
                    // The test runner makes everything a TV.
                    val configuration = Configuration(LocalConfiguration.current)
                    if (!tv) configuration.uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
                    val width = configuration.screenWidthDp.dp
                    CompositionLocalProvider(LocalConfiguration provides configuration) {
                        AppTheme {
                            CompositionLocalProvider(LocalFocusMemory provides remember { FocusMemory() }, LocalCatalogLayout provides CatalogLayout(expanded = tv || width >= 720.dp, television = tv, width = width)) {
                                Surface(Modifier.fillMaxSize()) { DownloadsScreen(onTitle = { _, url -> opened += url }, onBrowse = {}) }
                            }
                        }
                    }
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithText(list.first().title).fetchSemanticsNodes().isNotEmpty() }
                test(server)
            }
        } finally {
            app.api.server = previous
        }
    }

    private fun series() = listOf(download("Frieren", 1), download("Frieren", 2), download("Frieren", 3, missing = true), download("Dune"))
    private fun row(text: String) = compose.onNode(hasText(text) and hasClickAction())
    /** Scrolls to a row, which the list doesn't have while it is out of a low window. */
    private fun show(text: String) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text) and hasClickAction())
    private fun focused(text: String) = row(text).assertIsFocused()
    private fun press(key: Key) = press(listOf(key))
    private fun press(keys: List<Key>) = keys.forEach { key ->
        // The last one: a menu is a window of its own, and the button that opened it keeps its focus.
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    @Test fun aTitleOpensToShowItsEpisodesAndClosesAgain() = screen(series()) {
        compose.onNodeWithText("S1 E1 · Part 1").assertDoesNotExist()
        // What needs attention shows on a closed title too.
        compose.onNodeWithText("1 can't be found", substring = true).assertExists()
        captureTvScreen("downloads-touch-closed")
        row("Frieren").performClick()
        compose.onNodeWithText("S1 E1 · Part 1").assertExists()
        captureTvScreen("downloads-touch-open")
        row("Frieren").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("S1 E1 · Part 1").assertDoesNotExist()
        assertEquals("the name only opens the list", emptyList<String>(), opened)

        compose.onNodeWithContentDescription("More actions for Frieren").performClick()
        captureTvScreen("downloads-touch-menu")
        compose.onNodeWithText("Open title page").performClick()
        show("Dune")
        row("Dune").performClick()
        assertEquals(listOf("Frieren", "Dune"), opened)
    }

    @Test fun pickingAClosedTitlePicksAllOfIt() = screen(series()) {
        compose.onNodeWithText("Select").performClick()
        row("Frieren").performClick()
        compose.onNodeWithText("3 selected").assertExists()
        compose.onNodeWithContentDescription("Show the downloads of Frieren").performClick()
        show("S1 E2 · Part 2")
        row("S1 E2 · Part 2").performClick()
        compose.onNodeWithText("2 selected").assertExists()
        captureTvScreen("downloads-touch-selecting")
        show("Frieren")
        // Partly picked: a press completes it, the next one clears it.
        row("Frieren").performClick()
        compose.onNodeWithText("3 selected").assertExists()
        row("Frieren").performClick()
        compose.onNodeWithText("0 selected").assertExists()
    }

    @Test fun theQueueOffersWhatFitsEachRow() = screen(queue() + series()) {
        captureTvScreen("downloads-touch-queue")
        show("Oldboy")
        compose.onNodeWithContentDescription("Retry download: Oldboy", substring = true).assertExists()
    }

    private fun queue() = listOf(
        download("Severance", 3, "downloading", bytes = GB / 2, name = "Who Is Alive?"), download("Severance", 4, "pending", bytes = 0, total = 0),
        download("Severance", 5, "pending", bytes = 0, total = 0), download("Dark", 1, "paused", bytes = GB / 3), download("Oldboy", status = "failed", error = "No link worked: HTTP 403 from every source"),
    )

    @Test fun aRemoteOpensATitleAndReachesItsEpisodes() = screen(series(), tv = true) { server ->
        row("Frieren").requestFocus()
        captureTvScreen("downloads-tv-closed")
        press(Key.DirectionCenter)
        focused("Frieren")
        press(Key.DirectionDown)
        focused("S1 E1 · Part 1")
        captureTvScreen("downloads-tv-open")
        press(Key.DirectionRight)
        compose.onNodeWithContentDescription("Delete S1 E1 · Part 1").assertIsFocused()
        press(listOf(Key.DirectionLeft, Key.DirectionUp, Key.DirectionRight))
        compose.onNodeWithContentDescription("More actions for Frieren").assertIsFocused()
        press(Key.DirectionCenter)
        captureTvScreen("downloads-tv-menu")
        compose.onNodeWithText("Delete all 3").assertExists()
        press(Key.DirectionCenter)
        assertEquals(listOf("Frieren"), opened)
        assertEquals(emptyList<String>(), server.calls)
    }

    @Test fun theFocusStaysInTheListWhenAnEpisodeIsDeleted() = screen(series(), tv = true) { server ->
        row("Frieren").requestFocus()
        press(listOf(Key.DirectionCenter, Key.DirectionDown, Key.DirectionDown, Key.DirectionRight))
        compose.onNodeWithContentDescription("Delete S1 E2 · Part 2").assertIsFocused()
        press(Key.DirectionCenter)
        compose.onNodeWithText("Delete files").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("S1 E2 · Part 2").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        captureTvScreen("downloads-tv-deleted")
        assertEquals(1, server.calls.count { it.startsWith("DELETE") })
        focused("S1 E3 · Part 3")

        // All that is left of the title: on to the next one.
        press(listOf(Key.DirectionUp, Key.DirectionUp, Key.DirectionRight, Key.DirectionCenter, Key.DirectionDown, Key.DirectionCenter))
        compose.onNodeWithText("Delete all 2 downloads of Frieren?").assertExists()
        compose.onNodeWithText("Delete files").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Frieren").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        focused("Dune")
    }

    @Test fun aRemoteWalksTheQueueAndTheSelection() = screen(queue() + series(), tv = true) {
        compose.onAllNodes(hasText("Severance") and hasClickAction()).onFirst().requestFocus()
        captureTvScreen("downloads-tv-queue")
        compose.onNode(hasText("Select") and hasClickAction()).requestFocus()
        press(Key.DirectionCenter)
        captureTvScreen("downloads-tv-selecting")
    }

    private companion object { const val GB = 1024L * 1024 * 1024 }
}
