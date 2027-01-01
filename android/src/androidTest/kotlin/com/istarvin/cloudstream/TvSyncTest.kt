package com.istarvin.cloudstream

import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.MainActivity
import desktop.api.SyncConnectRequest
import desktop.api.SyncJoinRequest
import desktop.api.SyncStatusDto
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Settings → Sync with nothing but a remote. */
class TvSyncTest {
    @get:Rule val compose = createEmptyComposeRule()

    private class SyncServer : Dispatcher() {
        val asked = CopyOnWriteArrayList<Any>()
        @Volatile private var status = SyncStatusDto("off", local = mapOf("history" to 2))

        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = request.body?.utf8().orEmpty()
            when (request.url.encodedPath) {
                "/api/sync" -> {}
                "/api/sync/connect" -> Json.decodeFromString<SyncConnectRequest>(body).let {
                    asked += it
                    status = status.copy(state = "choose", url = it.url, hub = mapOf("history" to 5, "repo" to 1))
                }
                "/api/sync/join" -> {
                    asked += Json.decodeFromString<SyncJoinRequest>(body)
                    status = status.copy(state = "joined", lastSync = System.currentTimeMillis())
                }
                "/api/sync/disconnect" -> {
                    asked += "disconnect"
                    status = SyncStatusDto("off")
                }
                else -> return MockResponse.Builder().code(404).build()
            }
            return MockResponse.Builder().setHeader("Content-Type", "application/json").body(Json.encodeToString(status)).build()
        }
    }

    private fun shown(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** What the remote is on. A dialog is a window of its own, and the row behind it keeps its focus. */
    private fun remote(): SemanticsMatcher = if (shown(isDialog())) isFocused() and hasAnyAncestor(isDialog()) else isFocused()
    private fun isOn(matcher: SemanticsMatcher) = shown(remote() and matcher)
    private fun focused(matcher: SemanticsMatcher) = compose.waitUntil("the remote is on ${matcher.description}", 10_000) { isOn(matcher) }
    private fun press(key: Key) = compose.onNode(remote()).performKeyInput { pressKey(key) }

    /** Down to the row, which has to be reachable that way. */
    private fun downTo(text: String) {
        repeat(14) {
            if (isOn(hasText(text))) return
            press(Key.DirectionDown)
            compose.waitForIdle()
        }
        focused(hasText(text))
    }

    private fun enter(row: String, text: String) {
        downTo(row)
        press(Key.DirectionCenter)
        // A field takes the remote first, OK starts typing, and the keyboard's own key saves.
        focused(hasContentDescription(row))
        press(Key.DirectionCenter)
        focused(hasSetTextAction())
        compose.onNode(hasSetTextAction()).performTextInput(text)
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntil(10_000) { !shown(isDialog()) }
        focused(hasText(row))
    }

    @Test fun aRemoteConnectsJoinsAndDisconnects() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.app
        val previous = app.api.server
        val key = "csk_" + "a1".repeat(32)
        try {
            MockWebServer().use { web ->
                val server = SyncServer()
                web.dispatcher = server
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.waitUntil(10_000) { shown(isFocused()) }
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    focused(hasContentDescription("Home") and isSelectable())
                    repeat(4) { press(Key.DirectionDown) }
                    focused(hasContentDescription("Settings") and isSelectable())
                    press(Key.DirectionCenter)
                    press(Key.DirectionRight)
                    focused(hasText("General"))
                    downTo("Sync")
                    press(Key.DirectionCenter)
                    focused(hasText("Hub address"))
                    enter("Hub address", "https://hub.example")
                    enter("API key", key)
                    captureTvScreen("tv-sync-connect")
                    downTo("Connect")
                    press(Key.DirectionCenter)

                    // The row it was on is gone, and the remote stays on the page.
                    compose.waitUntil(10_000) { shown(hasText("Use the hub's data") and hasClickAction()) }
                    focused(hasText("Check the hub again"))
                    captureTvScreen("tv-sync-choose")
                    downTo("Use the hub's data")
                    press(Key.DirectionCenter)
                    compose.waitUntil(10_000) { shown(hasText("Use hub's data")) }
                    captureTvScreen("tv-sync-ask")
                    toButton("Use hub's data")
                    press(Key.DirectionCenter)

                    compose.waitUntil(10_000) { shown(hasText("Sync now")) }
                    focused(hasText("Sync now"))
                    captureTvScreen("tv-sync-joined")
                    downTo("Disconnect")
                    press(Key.DirectionCenter)
                    compose.waitUntil(10_000) { shown(hasText("Disconnect from the hub?")) }
                    toButton("Disconnect")
                    press(Key.DirectionCenter)
                    compose.waitUntil(10_000) { server.asked.size == 3 }
                }
                assertEquals(listOf(SyncConnectRequest("https://hub.example", key), SyncJoinRequest("hub"), "disconnect"), server.asked.toList())
            }
        } finally {
            app.api.server = previous
        }
    }

    /** A dialog's answers can be beside each other or below. */
    private fun toButton(text: String) {
        for (way in listOf(Key.DirectionRight, Key.DirectionDown, Key.DirectionLeft, Key.DirectionUp)) {
            if (isOn(hasText(text))) return
            press(way)
            compose.waitForIdle()
        }
        focused(hasText(text))
    }
}
