package com.istarvin.cloudstream

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.MainActivity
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
import org.junit.Rule
import org.junit.Test

class TvAppTest {
    @get:Rule val compose = createEmptyComposeRule()

    /** A tab of the rail, which shows its name only while the remote is on it. */
    private fun tab(name: String): SemanticsNodeInteraction = compose.onNode(hasContentDescription(name) and isSelectable())
    /** A row or button by its text. */
    private fun control(text: String): SemanticsNodeInteraction = compose.onNode(hasText(text) and hasClickAction())
    private fun SemanticsNodeInteraction.press(key: Key) = performKeyInput { pressKey(key) }

    private fun back() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    /** The app, signed in to a server that can't be reached: everything but the content has to keep working. */
    private fun offline(test: () -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.app
        val previous = app.api.server
        app.api.server = ServerConfig("http://127.0.0.1:1", "offline-ui-test")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { test() }
        } finally {
            app.api.server = previous
        }
    }

    /** The app starts in the page, and Back leads from there to the rail. */
    private fun toRail() {
        compose.waitUntil(10_000) { compose.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        tab("Home").assertIsNotFocused()
        back()
        tab("Home").assertIsFocused()
    }

    /** Six shelves under a hero: more than a TV's screen holds, so the hero leaves the page. */
    private class HomeServer : Dispatcher() {
        private val picture = Buffer().also {
            Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it.outputStream())
        }

        override fun dispatch(request: RecordedRequest): MockResponse {
            fun json(body: String) = MockResponse.Builder().setHeader("Content-Type", "application/json").body(body).build()
            val path = request.url.encodedPath
            return when {
                path == "/api/providers" -> json(Json.encodeToString(listOf(ProviderDto("Alpha", "Alpha", "https://alpha.test", "en", listOf("Movie"), false, true, null))))
                path == "/api/providers/Alpha/home" -> json(Json.encodeToString(List(6) { HomeSection(it, "Section $it", false) }))
                path.startsWith("/api/providers/Alpha/home/") -> path.substringAfterLast('/').let {
                    json(Json.encodeToString(HomePage(listOf(HomeRow("Row $it", false, listOf(SearchItem("Alpha", "Title $it", "title$it", "Movie", null)))), false)))
                }
                path == "/api/continue" -> json("[]")
                path == "/api/load" -> json(Json.encodeToString(Details(
                    "Alpha", "title0", "Featured title", "Movie", "movie", null, null, "/backdrop.png", null, null, 2024,
                    emptyList(), null, 100, null, null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), movieData = null, nsfw = false,
                )))
                path == "/backdrop.png" -> MockResponse.Builder().setHeader("Content-Type", "image/png").body(picture.clone()).build()
                else -> MockResponse.Builder().code(404).build()
            }
        }
    }

    @Test fun theRailLeadsBackIntoAHomeScrolledPastItsHero() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.app
        val previous = app.api.server
        try {
            MockWebServer().use { web ->
                web.dispatcher = HomeServer()
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                ActivityScenario.launch(MainActivity::class.java).use {
                    fun focused(matcher: SemanticsMatcher) = compose.waitUntil(10_000) {
                        compose.onAllNodes(isFocused() and matcher).fetchSemanticsNodes().isNotEmpty()
                    }
                    fun press(key: Key) = compose.onNode(isFocused()).press(key)
                    focused(hasContentDescription("Featured title"))
                    for (shelf in 0..3) {
                        press(Key.DirectionDown)
                        focused(hasText("Title $shelf"))
                    }
                    compose.onNodeWithContentDescription("Featured title").assertDoesNotExist()
                    press(Key.DirectionLeft)
                    tab("Home").assertIsFocused().press(Key.DirectionDown)
                    tab("Search").assertIsFocused().press(Key.DirectionCenter)
                    compose.waitForIdle()
                    press(Key.DirectionUp)
                    tab("Home").assertIsFocused().press(Key.DirectionCenter)
                    compose.waitForIdle()
                    // Home comes back where it was, with the hero off the page.
                    tab("Home").assertIsFocused().press(Key.DirectionRight)
                    tab("Home").assertIsNotFocused()
                    focused(hasClickAction())
                }
            }
        } finally {
            app.api.server = previous
        }
    }

    @Test fun theRailLeadsBackIntoThePage() = offline {
        toRail()
        tab("Home").press(Key.DirectionRight)
        tab("Home").assertIsNotFocused()
        compose.onNode(isFocused()).assertExists()
        back()
        tab("Home").assertIsFocused()
    }

    @Test fun railNavigatesWithRemoteWhenServerIsOffline() = offline {
        toRail()
        tab("Home").press(Key.DirectionDown)
        tab("Search").assertIsFocused().press(Key.DirectionCenter)
        compose.onNodeWithText("Search every provider").assertExists()
        tab("Search").press(Key.DirectionDown)
        tab("Library").assertIsFocused().press(Key.DirectionDown)
        tab("Downloads").assertIsFocused().press(Key.DirectionDown)
        tab("Settings").assertIsFocused().press(Key.DirectionCenter)
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Plugins"))
        control("Plugins").assertExists()
        captureTvScreen("tv-settings")
    }

    @Test fun settingsShowEachPageBesideTheListAndBackRetracesTheSteps() = offline {
        toRail()
        repeat(4) { compose.onNode(isFocused()).press(Key.DirectionDown) }
        tab("Settings").assertIsFocused().press(Key.DirectionCenter)
        tab("Settings").press(Key.DirectionRight)
        // Moving through the list is enough to see a page.
        control("General").assertIsFocused().press(Key.DirectionDown)
        control("Player").assertIsFocused()
        control("Left and right on the remote").assertExists()
        // Touch gestures have no place on a TV.
        compose.onNodeWithText("Swipe sideways to seek").assertDoesNotExist()
        control("Player").press(Key.DirectionCenter)
        control("Left and right on the remote").assertIsFocused()
        captureTvScreen("tv-settings-content-focus")
        back()
        control("Player").assertIsFocused()
        back()
        tab("Settings").assertIsFocused()
    }
}
