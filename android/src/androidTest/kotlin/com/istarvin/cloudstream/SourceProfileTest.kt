@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.istarvin.cloudstream

import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.player.PlayerViewModel
import com.istarvin.cloudstream.player.Session
import com.istarvin.cloudstream.player.SourcesPanel
import com.istarvin.cloudstream.ui.AppTheme
import desktop.api.LinkDto
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Switching the source profile in the player's source picker. */
class SourceProfileTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val server = MockWebServer()
    private val saved = CopyOnWriteArrayList<String>()
    @Volatile private var active = 1
    @Volatile private var refuse = false
    private val app get() = compose.activity.applicationContext as App
    private var previous: ServerConfig? = null

    @Before fun open() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.url.encodedPath != "/api/settings") return json("{}")
                if (request.method == "PUT") {
                    if (refuse) return json("""{"error":"No"}""", 500)
                    val body = request.body!!.utf8()
                    saved += body
                    active = body.filter(Char::isDigit).toInt()
                }
                return json(
                    """{"source_profile":$active,"source_profiles":[{"id":1,"name":"Everything"},""" +
                        """{"id":2,"name":"No Alpha","sourcePriorities":{"Alpha":-50},"hideNegativeSources":true}]}""",
                )
            }
        }
        server.start()
        previous = app.api.server
        app.api.server = ServerConfig(server.url("/").toString().trimEnd('/'), "token")
    }

    @After fun close() {
        app.api.server = previous
        server.close()
    }

    @Test fun choosingAProfileRanksTheLinksByItAndSavesIt() {
        lateinit var vm: PlayerViewModel
        compose.runOnUiThread {
            vm = ViewModelProvider(compose.activity)[PlayerViewModel::class.java]
            @Suppress("UNCHECKED_CAST")
            (vm.session as MutableStateFlow<Session>).value = Session(status = "playing", links = listOf(link("Alpha"), link("Beta")), linksDone = true)
        }
        compose.setContent {
            val session by vm.session.collectAsState()
            AppTheme { SourcesPanel(vm, session, onDismiss = {}) }
        }
        shows("Everything")
        compose.onNodeWithText("Alpha · 1080p").assertExists()

        choose("Everything", "No Alpha")
        shows("Show 1 hidden")
        compose.onNodeWithText("Alpha · 1080p").assertDoesNotExist()
        compose.onNodeWithText("Beta · 1080p").assertExists()
        compose.waitUntil(5_000) { saved.isNotEmpty() }
        assertEquals(listOf("""{"source_profile":2}"""), saved.toList())
        captureTvScreen("tv-source-profile")

        // One that the server refuses goes back.
        refuse = true
        choose("No Alpha", "Everything")
        compose.waitUntil(5_000) { vm.profile.id == 2 && compose.onAllNodesWithText("Show 1 hidden").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun shows(text: String) = compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun choose(from: String, to: String) {
        compose.onNodeWithText(from).performSemanticsAction(SemanticsActions.OnClick)
        shows(to)
        compose.onNodeWithText(to).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun link(source: String) =
        LinkDto(source, source, source, 1080, "1080p", "M3U8", drm = false, playable = true, proxied = true, host = "")

    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build()
}
