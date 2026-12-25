package com.istarvin.cloudstream

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.player.PlayerActivity
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.CatalogLayout
import com.istarvin.cloudstream.ui.LocalCatalogLayout
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.TitleScreen
import desktop.api.Details
import desktop.api.Episode
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Rule
import org.junit.Test

/** A title's page on a touch screen: its episode cards, and what "…" keeps behind it. */
class TitleLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** A short season whose episodes have pictures, which don't load. */
    private class Server : Dispatcher() {
        private fun details() = Details(
            "Source", "https://source.test/show", "Short season", "TvSeries", "series", null, null, null, null, null, null, emptyList(), null, null, null, null,
            emptyList(), emptyList(), emptyList(), emptyList(),
            listOf("First", "Second").mapIndexed { i, name -> Episode("e${i + 1}", name, 1, i + 1, "/picture-$i.jpg", null, null, 24) },
            movieData = null, nsfw = false,
        )

        override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
            "/api/load" -> MockResponse.Builder().setHeader("Content-Type", "application/json").body(Json.encodeToString(details())).build()
            else -> MockResponse.Builder().code(404).build()
        }
    }

    private fun page(test: () -> Unit) {
        val app = compose.activity.app
        val previous = app.api.server
        try {
            MockWebServer().use { web ->
                web.dispatcher = Server()
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                compose.setContent {
                    AppTheme {
                        CompositionLocalProvider(LocalTv provides false, LocalCatalogLayout provides CatalogLayout(width = 360.dp)) {
                            Surface(Modifier.fillMaxSize()) { TitleScreen("Source", "title", onTitle = { _, _ -> }, onBack = {}) }
                        }
                    }
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("More actions").fetchSemanticsNodes().isNotEmpty() }
                test()
            }
        } finally {
            app.api.server = previous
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
            compose.onNodeWithText("Play").performClick()
            compose.waitUntil(10_000) { player.hits == 2 }
        } finally {
            instrumentation.removeMonitor(player)
        }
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
