package com.istarvin.cloudstream

import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.data.json
import com.istarvin.cloudstream.ui.MainActivity
import desktop.api.LocalFolderDto
import desktop.api.LocalFolderRequest
import desktop.api.LocalLibraryDto
import desktop.api.LocalMatchDto
import desktop.api.LocalMatchRequest
import desktop.api.LocalPlaceDto
import desktop.api.LocalPlaceDto.LocalPlace
import desktop.api.LocalTitleDto
import desktop.api.LocalTmdbDto
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Settings → Local files with nothing but a remote. */
class TvLocalTest {
    @get:Rule val compose = createEmptyComposeRule()

    private class LocalServer : Dispatcher() {
        val asked = CopyOnWriteArrayList<Any>()
        private var folders = listOf(folder(1, "Shows"))
        private var unsure = true

        private fun folder(id: Long, name: String) = LocalFolderDto(id, "/media/$name", name, "auto", onHome = true, sort = "added", wide = false, titles = 1, scannedAt = 1)
        private fun library() = LocalLibraryDto(folders, scanning = false, LocalTmdbDto("builtin", matched = if (unsure) 0 else 1, unsure = if (unsure) 1 else 0), browsable = true)

        @Synchronized
        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = request.body?.utf8().orEmpty()
            val answer = when (val path = request.url.encodedPath) {
                "/api/settings" -> "{}"
                "/api/local" -> json.encodeToString(library())
                "/api/local/browse" -> json.encodeToString(
                    when (request.url.queryParameter("at")) {
                        null, "/media" -> LocalPlaceDto("/media", null, listOf("Clips", "Films", "Shows").map { LocalPlace(it, "/media/$it") })
                        else -> LocalPlaceDto("/media/Films", "/media", emptyList())
                    },
                )
                "/api/local/folders" -> {
                    asked += json.decodeFromString<LocalFolderRequest>(body)
                    folders = folders + folder(2, "Films")
                    json.encodeToString(library())
                }
                "/api/local/folders/order" -> {
                    val ids = json.decodeFromString<List<Long>>(body)
                    asked.add(ids)
                    folders = ids.map { id -> folders.single { it.id == id } }
                    json.encodeToString(library())
                }
                "/api/local/titles" -> json.encodeToString(listOf(LocalTitleDto(7, "Twins", null, show = false, "Twins.mkv", if (unsure) "unsure" else "picked")))
                "/api/local/titles/7/matches" -> json.encodeToString(listOf(LocalMatchDto(1, "Twins", 1988), LocalMatchDto(2, "Twins", 2007)))
                "/api/local/titles/7/match" -> {
                    asked += json.decodeFromString<LocalMatchRequest>(body)
                    unsure = false
                    json.encodeToString(library())
                }
                else -> if (path.startsWith("/api/local/folders/") && request.method == "DELETE") {
                    val id = path.substringAfterLast('/').toLong()
                    asked += "remove $id"
                    folders = folders.filter { it.id != id }
                    json.encodeToString(library())
                } else return MockResponse.Builder().code(404).build()
            }
            return MockResponse.Builder().setHeader("Content-Type", "application/json").body(answer).build()
        }
    }

    private fun shown(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** What the remote is on. A dialog is a window of its own, and the row behind it keeps its focus. */
    private fun remote(): SemanticsMatcher = if (shown(isDialog())) isFocused() and hasAnyAncestor(isDialog()) else isFocused()
    private fun isOn(matcher: SemanticsMatcher) = shown(remote() and matcher)
    private fun focused(matcher: SemanticsMatcher) = compose.waitUntil("the remote is on ${matcher.description}", 10_000) { isOn(matcher) }
    private fun press(key: Key) = compose.onNode(remote()).performKeyInput { pressKey(key) }
    private fun noDialog() = compose.waitUntil("the sheet is closed", 10_000) { !shown(isDialog()) }

    /** Moves [way] until the remote is on [matcher], which has to be reachable like that. */
    private fun to(matcher: SemanticsMatcher, ways: List<Key> = listOf(Key.DirectionDown)) {
        for (way in ways) repeat(12) {
            if (isOn(matcher)) return
            press(way)
            compose.waitForIdle()
        }
        focused(matcher)
    }

    @Test fun aRemoteAddsAFolderSetsATitleRightAndRemovesAFolder() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.app
        val previous = app.api.server
        try {
            MockWebServer().use { web ->
                val server = LocalServer()
                web.dispatcher = server
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.waitUntil(10_000) { shown(isFocused()) }
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    focused(hasContentDescription("Home") and isSelectable())
                    repeat(4) { press(Key.DirectionDown) }
                    press(Key.DirectionCenter)
                    press(Key.DirectionRight)
                    focused(hasText("General"))
                    to(hasText("Local files"))
                    press(Key.DirectionCenter)
                    focused(hasText("Shows"))
                    captureTvScreen("tv-local")

                    // Into a folder and back out lands on that folder, as a file manager does.
                    to(hasText("Add another folder"))
                    press(Key.DirectionCenter)
                    focused(hasText("Clips"))
                    to(hasText("Films"))
                    press(Key.DirectionCenter)
                    focused(hasText("Up to media"))
                    press(Key.DirectionCenter)
                    focused(hasText("Films"))
                    press(Key.DirectionCenter)
                    focused(hasText("Up to media"))
                    captureTvScreen("tv-local-browse")
                    to(hasText("Movies and shows"))
                    to(hasText("Movies only"), listOf(Key.DirectionRight))
                    press(Key.DirectionCenter)
                    to(hasText("Add Films"), listOf(Key.DirectionDown, Key.DirectionRight))
                    press(Key.DirectionCenter)
                    noDialog()

                    // The title leaves the list once it is set right, and the remote stays on the page.
                    to(hasText("Titles to check"))
                    press(Key.DirectionCenter)
                    focused(hasText("Twins"))
                    press(Key.DirectionCenter)
                    focused(hasContentDescription("Search TMDB"))
                    compose.waitUntil(10_000) { shown(hasText("Twins (2007)")) }
                    captureTvScreen("tv-local-match")
                    to(hasText("Twins (2007)"))
                    press(Key.DirectionCenter)
                    noDialog()
                    compose.waitUntil(10_000) { shown(hasText("Every title has its entry.")) }
                    focused(hasAnyDescendant(hasText("Every title has its entry.")))
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    focused(hasText("Titles to check"))

                    to(hasText("Films"), listOf(Key.DirectionUp))
                    press(Key.DirectionCenter)
                    focused(hasText("Name"))
                    to(hasContentDescription("Move up"))
                    press(Key.DirectionCenter)
                    compose.waitUntil(10_000) { shown(hasText("1 of 2")) }
                    // It can't go further, and the remote stays on it.
                    press(Key.DirectionCenter)
                    focused(hasContentDescription("Move up"))
                    captureTvScreen("tv-local-folder")
                    to(hasText("Remove this folder"))
                    press(Key.DirectionCenter)
                    focused(hasText("Cancel"))
                    to(hasText("Remove"), listOf(Key.DirectionRight, Key.DirectionDown, Key.DirectionUp))
                    press(Key.DirectionCenter)
                    compose.waitUntil(10_000) { "remove 2" in server.asked && !shown(hasText("Films")) }
                    compose.waitUntil(10_000) { shown(isFocused()) }
                }
                assertEquals(
                    listOf(LocalFolderRequest("/media/Films", kind = "movies"), LocalMatchRequest(2), listOf(2L, 1L), "remove 2"),
                    server.asked.toList(),
                )
            }
        } finally {
            app.api.server = previous
        }
    }
}
