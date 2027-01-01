package com.istarvin.cloudstream

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ActivityScenario
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.CatalogLayout
import com.istarvin.cloudstream.ui.FocusMemory
import com.istarvin.cloudstream.ui.HomeScreen
import com.istarvin.cloudstream.ui.LocalCatalogLayout
import com.istarvin.cloudstream.ui.LocalFocusMemory
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.MainActivity
import com.istarvin.cloudstream.ui.SearchScreen
import desktop.api.ProviderDto
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import kotlinx.coroutines.runBlocking
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** A search of one source, and going from it to all of them. */
class SearchSourceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** Two sources, each with one title for any query. [asked] has the `providers` of every search. */
    private class Server(@Volatile var broken: Boolean = false) : Dispatcher() {
        val asked = CopyOnWriteArrayList<String?>()

        override fun dispatch(request: RecordedRequest): MockResponse {
            fun json(body: String) = MockResponse.Builder().setHeader("Content-Type", "application/json").body(body).build()
            when (request.url.encodedPath) {
                "/api/providers" -> return json(Json.encodeToString(listOf(ProviderDto("Alpha", "Alpha", "https://alpha.test", "en", listOf("Movie"), false, true, null))))
                "/api/providers/Alpha/home", "/api/continue" -> return json("[]")
                "/api/search" -> Unit
                else -> return MockResponse.Builder().code(404).build()
            }
            val only = request.url.queryParameter("providers")
            asked += only
            val events = listOf("Alpha", "Beta").filter { only == null || it in only.split(',') }.joinToString("") {
                if (broken) "event: error\ndata: {\"provider\":\"$it\",\"error\":\"It timed out\"}\n\n"
                else "event: results\ndata: {\"provider\":\"$it\",\"items\":[{\"provider\":\"$it\",\"name\":\"$it title\",\"url\":\"$it\",\"type\":\"Movie\",\"poster\":null}]}\n\n"
            }
            return MockResponse.Builder().setHeader("Content-Type", "text/event-stream").body("${events}event: done\ndata: {}\n\n").build()
        }
    }

    private fun serving(server: Server, test: () -> Unit) {
        val app = compose.activity.app
        val previous = app.api.server
        try {
            MockWebServer().use { web ->
                web.dispatcher = server
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                test()
            }
        } finally {
            app.api.server = previous
        }
    }

    private fun show(tv: Boolean, content: @Composable () -> Unit) = compose.setContent {
        AppTheme {
            CompositionLocalProvider(
                LocalTv provides tv, LocalCatalogLayout provides CatalogLayout(television = tv), LocalFocusMemory provides remember { FocusMemory() },
            ) { Surface(Modifier.fillMaxSize(), content = content) }
        }
    }

    private fun screen(server: Server, query: String, source: String?, tv: Boolean = false, test: () -> Unit) = serving(server) {
        show(tv) { SearchScreen(query, source, onTitle = { _, _ -> }) }
        test()
    }

    private fun waitFor(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun searchesOneSourceThenAllOfThem() {
        val server = Server()
        screen(server, "dune", "Alpha") {
            waitFor("Alpha title")
            compose.onNodeWithText("Searching in Alpha").assertIsDisplayed()
            compose.onNodeWithText("Beta title").assertDoesNotExist()
            captureTvScreen("search-one-source")

            compose.onNodeWithText("Search all sources").performClick()
            // Beta's own titles can be below the edge of a short screen.
            waitFor("2 results for “dune”")
            compose.onNodeWithText("Search all sources").assertDoesNotExist()
            assertEquals(listOf("Alpha", null), server.asked.toList())
        }
    }

    @Test fun openedWithoutTextWaitsForItInTheField() {
        val server = Server()
        screen(server, "", "Alpha") {
            val field = compose.onNode(hasSetTextAction())
            compose.waitUntil(5_000) { runCatching { field.assertIsFocused() }.isSuccess }
            compose.onNodeWithText("Search Alpha").assertExists()
            field.performTextInput("dune")
            field.performImeAction()
            waitFor("Alpha title")
            assertEquals(listOf<String?>("Alpha"), server.asked.toList())
        }
    }

    @Test fun aFailedSourceIsTriedAgainAlone() {
        val server = Server(broken = true)
        screen(server, "dune", "Alpha") {
            waitFor("Couldn't search Alpha")
            compose.onNodeWithText("Sources that didn't answer").assertDoesNotExist()
            server.broken = false
            compose.onNodeWithText("Try again").performClick()
            waitFor("Alpha title")
            assertEquals(listOf<String?>("Alpha", "Alpha"), server.asked.toList())
        }
    }

    @Test fun aRemoteReachesTheButtonFromBothSides() {
        val server = Server()
        screen(server, "dune", "Alpha", tv = true) {
            waitFor("Alpha title")
            val field = compose.onNodeWithContentDescription("Search Alpha")
            val all = compose.onNode(hasText("Search all sources") and hasClickAction())
            compose.waitUntil(5_000) { runCatching { field.assertIsFocused() }.isSuccess }
            field.performKeyInput { pressKey(Key.DirectionDown) }
            all.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
            compose.onNode(hasText("All") and isSelected()).assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
            all.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            waitFor("2 results for “dune”")
            // The button is gone; the remote is back in the field.
            compose.onNodeWithContentDescription("Search all sources").assertIsFocused()
        }
    }

    private fun recents(tv: Boolean, test: () -> Unit) {
        val prefs = compose.activity.app.prefs
        runBlocking {
            prefs.clearRecentSearches()
            listOf("Harry Potter", "berry", "bleach").forEach { prefs.addRecentSearch(it) }
        }
        try {
            screen(Server(), "", null, tv) {
                waitFor("Harry Potter")
                test()
            }
        } finally {
            runBlocking { prefs.clearRecentSearches() }
        }
    }

    private fun remove(query: String) = compose.onNodeWithContentDescription("Remove $query from recent searches")

    private fun waitUntilGone(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

    @Test fun oneRecentSearchIsRemovedAlone() = recents(tv = false) {
        captureTvScreen("search-recents-phone")
        remove("berry").performClick()
        waitUntilGone("berry")
        compose.onNodeWithText("bleach").assertIsDisplayed()
        compose.onNodeWithText("Harry Potter").assertIsDisplayed()
    }

    @Test fun aRemoteRemovesRecentSearchesOneAfterAnother() = recents(tv = true) {
        val row = compose.onNode(hasText("bleach") and hasClickAction())
        row.requestFocus()
        row.performKeyInput { pressKey(Key.DirectionRight) }
        remove("bleach").assertIsFocused()
        captureTvScreen("search-recents-tv")
        remove("bleach").performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntilGone("bleach")
        remove("berry").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        // The last one hands the remote to the one before it.
        remove("Harry Potter").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntilGone("Harry Potter")
        remove("berry").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntilGone("berry")
        compose.onNodeWithContentDescription("Search all sources").assertIsFocused()
    }

    @Test fun homeOnAPhoneOffersTheSourceItShows() = serving(Server()) {
        var asked: Pair<String, String?>? = null
        show(tv = false) { HomeScreen(onTitle = { _, _ -> }, onSection = { _, _, _, _, _ -> }, onManage = {}, onSwitchServer = {}, onSearch = { q, s -> asked = q to s }) }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Search Alpha").fetchSemanticsNodes().isNotEmpty() }
        captureTvScreen("search-home-phone")
        compose.onNodeWithContentDescription("Search Alpha").performClick()
        compose.runOnIdle { assertEquals("" to "Alpha", asked) }
    }

    /** The whole app with a remote: from Home's button into the field, which searches that source. */
    @Test fun homeOnATvOpensTheSearchOfItsSource() = serving(Server()) {
        // On a TV the field can't be typed in until it is pressed, so it has no action to set its text.
        val input = SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)
        ActivityScenario.launch(MainActivity::class.java).use {
            val button = compose.onNode(hasContentDescription("Search Alpha") and hasClickAction() and !input)
            compose.waitUntil(10_000) { runCatching { button.assertExists() }.isSuccess }
            button.requestFocus()
            captureTvScreen("search-home-tv")
            button.performKeyInput { pressKey(Key.DirectionCenter) }
            val field = compose.onNode(hasContentDescription("Search Alpha") and input)
            compose.waitUntil(10_000) { runCatching { field.assertIsFocused() }.isSuccess }
            compose.onNodeWithText("Search all sources").assertIsDisplayed()
            captureTvScreen("search-tv")
        }
    }
}
