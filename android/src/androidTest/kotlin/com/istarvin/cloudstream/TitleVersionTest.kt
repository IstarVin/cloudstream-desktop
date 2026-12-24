package com.istarvin.cloudstream

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.TitleScreen
import desktop.api.Details
import desktop.api.Episode
import desktop.api.Progress
import desktop.api.ProgressRequest
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/** Which of a title's audio versions its page opens in, and that the list isn't swapped while the page is open. */
class TitleVersionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** A title with two episodes in each version, whose marks are kept as the server keeps them. */
    private class Server(vararg progress: Pair<String, Progress>) : Dispatcher() {
        val progress = ConcurrentHashMap(progress.toMap())

        private fun details() = Details(
            "Source", "title", "Two versions", "Anime", "anime", null, null, null, null, null, null, emptyList(), null, null, null, null,
            emptyList(), emptyList(), emptyList(), emptyList(),
            listOf("Dubbed" to "d", "Subbed" to "s").flatMap { (dub, id) ->
                (1..2).map { n -> Episode("$id$n", null, 1, n, null, null, null, null, dub, progress["$id$n"]) }
            },
            movieData = null, nsfw = false,
        )

        override fun dispatch(request: RecordedRequest): MockResponse {
            fun json(body: String) = MockResponse.Builder().setHeader("Content-Type", "application/json").body(body).build()
            return when (request.url.encodedPath) {
                "/api/load" -> json(Json.encodeToString(details()))
                "/api/progress" -> {
                    val mark = Json.decodeFromString<ProgressRequest>(request.body!!.utf8())
                    progress[mark.data] = Progress(0.0, 0.0, mark.watched, System.currentTimeMillis())
                    json("""{"ok":true}""")
                }
                else -> MockResponse.Builder().code(404).build()
            }
        }
    }

    private fun watched(at: Long) = Progress(1200.0, 1500.0, true, at)

    /** The title's page on a TV, where each episode's watched button is in view. [reopen] leaves it and opens it again. */
    private fun page(server: Server, test: (reopen: () -> Unit) -> Unit) {
        val app = compose.activity.app
        val previous = app.api.server
        try {
            MockWebServer().use { web ->
                web.dispatcher = server
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                var open by mutableStateOf(true)
                compose.setContent { AppTheme { CompositionLocalProvider(LocalTv provides true) {
                    Surface(Modifier.fillMaxSize()) { if (open) TitleScreen("Source", "title", onTitle = { _, _ -> }, onBack = {}) }
                } } }
                test {
                    compose.runOnIdle { open = false }
                    compose.waitForIdle()
                    compose.runOnIdle { open = true }
                }
            }
        } finally {
            app.api.server = previous
        }
    }

    private fun shows(version: String, main: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(version) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(main).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Presses an episode's watched button with the remote and waits for the page to have the answer. */
    private fun mark(episode: String, before: String, after: String) {
        compose.onNodeWithContentDescription("Mark $episode $before").performScrollTo().requestFocus()
        compose.onNodeWithContentDescription("Mark $episode $before").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Mark $episode $after").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun opensInTheVersionLastWatched() = page(Server("d1" to watched(2), "s1" to watched(1))) {
        shows("Dubbed", "Play S1E2")
        captureTvScreen("title-version")
    }

    @Test fun opensSubbedWhileNothingIsWatched() = page(Server()) { shows("Subbed", "Play S1E1") }

    @Test fun takingBackTheOnlyMarkKeepsTheListAndTheFocus() = page(Server("d1" to watched(1))) { reopen ->
        shows("Dubbed", "Play S1E2")
        mark("S1E1", before = "unwatched", after = "watched")
        // Nothing dubbed counts as watched any more, but the list on screen is still the dubbed one.
        shows("Dubbed", "Play S1E1")
        compose.onNodeWithContentDescription("Mark S1E1 watched").assertIsFocused()
        reopen()
        shows("Subbed", "Play S1E1")
    }

    @Test fun aVersionPickedByHandStays() = page(Server("d1" to watched(1))) { reopen ->
        shows("Dubbed", "Play S1E2")
        // A remote enters the row at the version on screen; the other one is a step to the right.
        compose.onNodeWithText("Dubbed").performScrollTo().requestFocus()
        compose.onNodeWithText("Dubbed").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Subbed").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        shows("Subbed", "Play S1E1")
        mark("S1E1", before = "watched", after = "unwatched")
        shows("Subbed", "Play S1E2")
        reopen()
        // Now the subbed version is the one last watched.
        shows("Subbed", "Play S1E2")
    }
}
