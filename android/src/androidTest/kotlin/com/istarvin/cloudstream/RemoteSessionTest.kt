package com.istarvin.cloudstream

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.ServerConfig
import desktop.api.CastFrame
import desktop.api.DeviceInfo
import desktop.api.DeviceKind
import desktop.player.PlayerState
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/** The media session for mpv on the desktop: there while something plays, gone when that is over. */
class RemoteSessionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val json = Json { encodeDefaults = true }
    private val film = PlayerState(status = "playing", title = "Dune", position = 7100.0, duration = 7200.0, mpvRunning = true)
    @Volatile private var socket: WebSocket? = null

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun waitFor(what: String, block: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000
        while (!block()) {
            assertTrue("no $what", System.nanoTime() < until)
            Thread.sleep(20)
        }
    }

    private fun say(state: PlayerState) = socket!!.send(json.encodeToString<CastFrame>(CastFrame.State(state, "mpv")))

    @Test fun theSessionEndsWithTheFilmAndOutlivesAChangeOfEpisode() {
        val app = compose.activity.app
        val media = app.media
        val previous = app.api.server
        val idleFor = media.idleFor
        fun session() = onMain { media.remote }
        fun <T> player(read: (Player) -> T) = onMain { read(media.remote!!.player) }
        try {
            MockWebServer().use { web ->
                web.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest) =
                        if (request.url.encodedPath != "/api/cast") MockResponse.Builder().code(404).build()
                        else MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                            override fun onOpen(webSocket: WebSocket, response: Response) { socket = webSocket }
                        }).build()
                }
                web.start()
                media.idleFor = 2.seconds
                onMain {
                    app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                    app.cast.reconnect()
                }
                waitFor("connection") { socket != null }
                val mpv = DeviceInfo("mpv", "mpv", DeviceKind.MPV, receiver = true, controller = app.cast.id)
                socket!!.send(json.encodeToString<CastFrame>(CastFrame.Devices(listOf(mpv))))
                say(film)
                waitFor("session") { session() != null }
                val first = session()
                assertTrue(player { it.isPlaying })
                waitFor("service") { onMain { media.service } != null }

                // The next episode: mpv is idle for a moment in between.
                say(film.copy(status = "idle"))
                Thread.sleep(700)
                assertSame("still there", first, session())
                assertTrue("not a pause, which would cost the foreground", player { it.playWhenReady })
                say(film.copy(status = "resolving", title = "Dune 2", position = 0.0))
                say(film.copy(title = "Dune 2", position = 1.0))
                Thread.sleep(2_500)
                assertSame("the same one", first, session())
                assertTrue(player { it.isPlaying })

                // It won't play. That is no reason to stay in the foreground.
                say(film.copy(status = "error"))
                waitFor("stop") { !player { it.playWhenReady } }
                assertSame(first, session())

                say(film)
                waitFor("start") { player { it.isPlaying } }
                say(film.copy(status = "idle", message = "Finished"))
                waitFor("end") { session() == null }
                assertFalse(media.holdsCast)
                waitFor("end of the service") { onMain { media.service } == null }
                // Something else changes on the idle player: the session doesn't come back for that.
                say(film.copy(status = "idle", message = "Finished", volume = 50.0))
                Thread.sleep(700)
                assertNull(session())
                say(film)
                waitFor("session for the next film") { session() != null }
            }
        } finally {
            media.idleFor = idleFor
            onMain {
                app.api.server = previous
                app.cast.reconnect()
            }
        }
    }
}
