package com.istarvin.cloudstream

import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import com.istarvin.cloudstream.ui.FocusMemory
import com.istarvin.cloudstream.ui.LocalFocusMemory
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The featured titles at the top of Home, and Home without them. */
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

    private var searched: Pair<String, String?>? = null

    private fun home(backdrop: Boolean, width: Dp = 360.dp, tv: Boolean = false, test: (opened: () -> Pair<String, String>?) -> Unit) {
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
                        // The pane really gets that width, whatever the device's.
                        val density = Density(LocalResources.current.displayMetrics.widthPixels / width.value)
                        CompositionLocalProvider(LocalDensity provides density, LocalTv provides tv, LocalFocusMemory provides remember { FocusMemory() }, LocalCatalogLayout provides CatalogLayout(expanded = width >= 720.dp, television = tv, width = width)) {
                            Surface(Modifier.fillMaxSize()) {
                                HomeScreen(onTitle = { p, u -> opened = p to u }, onSection = { _, _, _, _, _ -> }, onManage = {}, onSwitchServer = {}, onSearch = { q, s -> searched = q to s })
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

    @Test fun aRemoteGoesFromTheSourceThroughTheHeroToTheShelf() = home(backdrop = true, width = 960.dp, tv = true) { opened ->
        compose.waitUntil(10_000) { exists(Name) && exists(source) }
        val hero = compose.onNodeWithContentDescription(Name)
        val pill = compose.onNodeWithContentDescription(source)
        hero.requestFocus().assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        pill.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        hero.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNode(hasText("Shelf title") and hasClickAction()).assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        hero.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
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

    private val source = "Source: Alpha. Change source"

    @Test fun onAPhoneTheSourceFollowsTheHero() = home(backdrop = true) {
        compose.waitUntil(10_000) { exists(Name) && exists(source) }
        val hero = compose.onNodeWithContentDescription("Featured").getUnclippedBoundsInRoot()
        val pill = compose.onNodeWithContentDescription(source).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
        assertTrue("$pill is below $hero", pill.top >= hero.bottom)
        compose.onNodeWithText("Manage plugins").assertDoesNotExist()
        compose.onNodeWithContentDescription("Search Alpha").performClick()
        compose.runOnIdle { assertEquals("" to "Alpha", searched) }
    }

    @Test fun inAWidePaneTheSourceStandsOnTheHero() = home(backdrop = true, width = 900.dp) {
        compose.waitUntil(10_000) { exists(Name) && exists(source) }
        val hero = compose.onNodeWithContentDescription("Featured").getUnclippedBoundsInRoot()
        val pill = compose.onNodeWithContentDescription(source).getUnclippedBoundsInRoot()
        assertTrue("$pill is on $hero", pill.top > hero.top && pill.bottom < hero.bottom)
        val field = compose.onNode(hasSetTextAction())
        // Nothing to search for yet.
        field.performImeAction()
        compose.runOnIdle { assertNull(searched) }
        field.performTextInput(" dune ")
        compose.onNodeWithContentDescription("Submit search").performClick()
        compose.runOnIdle { assertEquals("dune" to "Alpha", searched) }
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithContentDescription("Submit search").assertDoesNotExist()
    }

    @Test fun inAWidePaneWithoutAHeroTheSourceStandsBesideTheHeading() = home(backdrop = false, width = 900.dp) {
        compose.waitUntil(10_000) { !exists("Loading featured titles") && !exists("Featured") && exists(source) }
        val heading = compose.onNodeWithText("Home").getUnclippedBoundsInRoot()
        val pill = compose.onNodeWithContentDescription(source).getUnclippedBoundsInRoot()
        assertTrue("$pill is beside $heading", pill.top < heading.bottom && pill.bottom > heading.top)
    }
}
