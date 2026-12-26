package com.istarvin.cloudstream

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.CatalogLayout
import com.istarvin.cloudstream.ui.HomeScreen
import com.istarvin.cloudstream.ui.LocalCatalogLayout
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
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** The featured titles at the top of a touch screen's Home, and Home without them. */
class HomeHeroTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** Longer than a logo's room is wide. */
    private companion object {
        const val Name = "The Lord of the Rings: The Return of the King"
    }

    /** One source with one title, whose details have a backdrop or none. */
    private class Server(private val backdrop: Boolean) : Dispatcher() {
        private val picture = Buffer().also {
            Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it.outputStream())
        }

        private fun details() = Details(
            "Alpha", "title", Name, "Movie", "movie", null, null, "/backdrop.png".takeIf { backdrop }, null, null, 2024,
            emptyList(), null, 100, null, null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), movieData = null, nsfw = false,
        )

        override fun dispatch(request: RecordedRequest): MockResponse {
            fun json(body: String) = MockResponse.Builder().setHeader("Content-Type", "application/json").body(body).build()
            return when (request.url.encodedPath) {
                "/api/providers" -> json(Json.encodeToString(listOf(ProviderDto("Alpha", "Alpha", "https://alpha.test", "en", listOf("Movie"), false, true, null))))
                "/api/providers/Alpha/home" -> json(Json.encodeToString(listOf(HomeSection(0, "Popular", false))))
                "/api/providers/Alpha/home/0" -> json(Json.encodeToString(HomePage(listOf(HomeRow("Popular", false, listOf(SearchItem("Alpha", "Shelf title", "title", "Movie", null)))), false)))
                "/api/continue" -> json("[]")
                "/api/load" -> json(Json.encodeToString(details()))
                "/backdrop.png" -> MockResponse.Builder().setHeader("Content-Type", "image/png").body(picture.clone()).build()
                else -> MockResponse.Builder().code(404).build()
            }
        }
    }

    private fun home(backdrop: Boolean, test: (opened: () -> Pair<String, String>?) -> Unit) {
        val app = compose.activity.app
        val previous = app.api.server
        try {
            MockWebServer().use { web ->
                web.dispatcher = Server(backdrop)
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                var opened: Pair<String, String>? = null
                compose.setContent {
                    AppTheme {
                        CompositionLocalProvider(LocalTv provides false, LocalCatalogLayout provides CatalogLayout(width = 360.dp)) {
                            Surface(Modifier.fillMaxSize()) {
                                HomeScreen(onTitle = { p, u -> opened = p to u }, onSection = { _, _, _, _ -> }, onManage = {}, onSwitchServer = {})
                            }
                        }
                    }
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Shelf title").fetchSemanticsNodes().isNotEmpty() || exists(Name) }
                test { opened }
            }
        } finally {
            app.api.server = previous
        }
    }

    private fun exists(description: String) = compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()

    @Test fun aTitleWithABackdropLeadsThePage() = home(backdrop = true) { opened ->
        compose.waitUntil(10_000) { exists(Name) }
        compose.onNodeWithContentDescription("Featured").assertIsDisplayed()
        compose.onNodeWithContentDescription("Home").assertExists()
        // The page's heading is only for a screen reader now.
        compose.onNodeWithText("Home").assertDoesNotExist()
        compose.onNodeWithContentDescription(Name).performClick()
        compose.runOnIdle { assertEquals("Alpha" to "title", opened()) }
    }

    @Test fun aNameWithoutALogoIsShownWhole() = home(backdrop = true) {
        compose.waitUntil(10_000) { exists(Name) }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(Name, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val name = layouts.single()
        assertFalse(name.hasVisualOverflow)
        assertFalse(name.isLineEllipsized(name.lineCount - 1))
    }

    @Test fun withoutABackdropThePageIsAsBefore() = home(backdrop = false) {
        compose.waitUntil(10_000) { !exists("Loading featured titles") && !exists("Featured") }
        compose.onNodeWithText("Home").assertIsDisplayed()
    }
}
