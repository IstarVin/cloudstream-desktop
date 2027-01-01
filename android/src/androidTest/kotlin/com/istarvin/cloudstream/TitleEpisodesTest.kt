package com.istarvin.cloudstream

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.CatalogLayout
import com.istarvin.cloudstream.ui.FocusMemory
import com.istarvin.cloudstream.ui.LocalCatalogLayout
import com.istarvin.cloudstream.ui.LocalFocusMemory
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.TitleScreen
import desktop.api.Details
import desktop.api.Episode
import desktop.api.Progress
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** A long title's plot, and the line above its episodes: season, search and range. */
class TitleEpisodesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val plot = "For as long as he can remember, Ichigo Kurosaki has been able to see ghosts. ".repeat(7).trim()

    /** 20 episodes, all watched, then 50 of which 25 are, then 30 new ones. */
    private inner class Server : Dispatcher() {
        private fun details() = Details(
            "Source", "title", "Long show", "Anime", "anime", null, null, null, null, plot, null, emptyList(), null, null, null, null,
            emptyList(), emptyList(), emptyList(), emptyList(),
            listOf(1 to 20, 2 to 50, 3 to 30).flatMap { (season, count) ->
                (1..count).map { n ->
                    val seen = season == 1 || season == 2 && n <= 25
                    Episode("s$season-$n", "Part $n", season, n, null, null, null, 24, null, if (seen) Progress(1200.0, 1500.0, true, season * 100L + n) else null)
                }
            },
            movieData = null, nsfw = false,
        )

        override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
            "/api/load" -> MockResponse.Builder().setHeader("Content-Type", "application/json").body(Json.encodeToString(details())).build()
            else -> MockResponse.Builder().code(404).build()
        }
    }

    private fun page(tv: Boolean = false, test: () -> Unit) {
        val app = compose.activity.app
        val previous = app.api.server
        try {
            MockWebServer().use { web ->
                web.dispatcher = Server()
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                compose.setContent {
                    AppTheme {
                        CompositionLocalProvider(LocalTv provides tv, LocalFocusMemory provides remember { FocusMemory() }, LocalCatalogLayout provides CatalogLayout(expanded = tv, television = tv, width = 360.dp)) {
                            Surface(Modifier.fillMaxSize()) { TitleScreen("Source", "title", onTitle = { _, _ -> }, onBack = {}) }
                        }
                    }
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Long show").fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithText("Resume", substring = true).fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithText("Play", substring = true).fetchSemanticsNodes().isNotEmpty() }
                test()
            }
        } finally {
            app.api.server = previous
        }
    }

    private fun scrollTo(matcher: SemanticsMatcher) = compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(matcher)
    private fun top(matcher: SemanticsMatcher) = compose.onNode(matcher).fetchSemanticsNode().positionInRoot.y
    private fun narrow() = compose.activity.resources.configuration.screenWidthDp < 600
    private fun texts(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test fun thePlotOpensAndClosesByPressingIt() = page {
        val text = hasText(plot)
        scrollTo(text)
        fun height() = compose.onNode(text).fetchSemanticsNode().size.height
        val closed = height()
        captureTvScreen("plot-closed")
        compose.mainClock.autoAdvance = false
        compose.onNode(text).performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(80)
        captureTvScreen("plot-opening")
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        captureTvScreen("plot-open")
        assertTrue("it opened", height() > closed)
        compose.onNode(text).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        compose.onNode(text).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(closed, height())
    }

    @Test fun aPhonesSearchTakesTheLineOfThePickers() = page {
        assumeTrue(narrow())
        scrollTo(hasText("25 of 50 watched"))
        captureTvScreen("episodes")
        compose.onNodeWithContentDescription("Find an episode").performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        assertEquals("the pickers make room", 0, texts("Season 2"))
        compose.onNode(hasSetTextAction()).performTextInput("Part 4")
        compose.onNodeWithText("11 matching episodes").assertExists()
        captureTvScreen("episodes-search")
        compose.onNodeWithContentDescription("Close episode search").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("25 of 50 watched").assertExists()
        compose.onNodeWithText("Season 2").assertExists()
    }

    @Test fun openingTheSearchMovesNothing() = page {
        assumeTrue(narrow())
        scrollTo(hasText("25 of 50 watched"))
        val first = hasText("Part 1", substring = true) and hasClickAction()
        val before = compose.onAllNodes(first).onFirst().fetchSemanticsNode().positionInRoot.y - top(hasText("25 of 50 watched"))
        compose.onNodeWithContentDescription("Find an episode").performClick()
        compose.waitForIdle()
        val after = compose.onAllNodes(first).onFirst().fetchSemanticsNode().positionInRoot.y - top(hasText("25 of 50 watched"))
        assertEquals(before, after, 1f)
    }

    @Test fun rangesAndSeasonsArePicked() = page {
        scrollTo(hasText("25 of 50 watched"))
        compose.onAllNodesWithText("1–20").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("41–50").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("41–50").onFirst().assertExists()
        scrollTo(hasText("Season 2"))
        compose.onNodeWithText("Season 2").performSemanticsAction(SemanticsActions.OnClick)
        captureTvScreen("episodes-seasons")
        compose.onNodeWithText("Season 1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("20 of 20 watched").assertExists()
        compose.onNodeWithText("Jump to next").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000) { texts("25 of 50 watched") == 1 || compose.onAllNodesWithText("Part 26", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    /** The range control stays on screen through the change, and must turn the new season's pages. */
    @Test fun theRangeTurnsThePagesOfAnotherSeason() = page {
        scrollTo(hasText("25 of 50 watched"))
        compose.onNodeWithText("Season 2").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Season 3").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Next episodes").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertTrue("it shows the second range", texts("21–30") > 0)
    }

    private fun focusedLabel(): String = compose.onAllNodes(isFocused()).fetchSemanticsNodes().joinToString("|") { n ->
        (n.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } + n.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }).joinToString(",").take(40)
    }

    /** Every control is on the remote's way, and none of them drops the focus. */
    @Test fun aRemoteReachesEveryControl() = page(tv = true) {
        assumeTrue(!narrow())
        fun press(key: Key): String {
            compose.onNode(isFocused()).performKeyInput { pressKey(key) }
            compose.waitForIdle()
            return focusedLabel()
        }
        compose.waitUntil(10_000) { focusedLabel().isNotEmpty() }
        val seen = mutableListOf(focusedLabel())
        repeat(4) { seen += press(Key.DirectionDown) }
        assertTrue("$seen", seen.any { it.startsWith("For as long") })
        assertTrue("$seen", seen.any { it.startsWith("Jump to next") })
        // Along the line of the pickers.
        compose.onNodeWithText("Season 2").requestFocus()
        val line = mutableListOf(focusedLabel())
        repeat(4) { line += press(Key.DirectionRight) }
        assertTrue("$line", line.any { it.startsWith("Find an episode") } && line.last() == "Next episodes")
        assertEquals("Next episodes", press(Key.DirectionCenter))
        assertEquals("Next episodes", press(Key.DirectionCenter))
        // The last range; the button stays, so the focus does too.
        assertEquals("Next episodes", press(Key.DirectionCenter))
        captureTvScreen("tv-range")
        // OK on the field starts the typing.
        compose.onNodeWithContentDescription("Find an episode").requestFocus()
        press(Key.DirectionCenter)
        compose.onNodeWithContentDescription("Find an episode").performTextReplacement("Part 4")
        compose.waitForIdle()
        captureTvScreen("tv-search")
        compose.onNodeWithText("Clear").requestFocus()
        assertTrue(press(Key.DirectionCenter).startsWith("Find an episode"))
        compose.onNodeWithText("25 of 50 watched").assertExists()
    }
}
