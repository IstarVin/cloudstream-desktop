@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.istarvin.cloudstream

import android.content.Intent
import android.os.SystemClock
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.player.PlayerActivity
import com.istarvin.cloudstream.player.PlayerViewModel
import desktop.api.CastFrame
import desktop.api.Details
import desktop.api.DeviceInfo
import desktop.api.DeviceKind
import desktop.api.LinkDto
import desktop.api.StreamDto
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** What the player leaves off while nobody watches: the picture without a screen, and the screen without a picture. */
class PlayerWaitingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as App
    private val video = instrumentation.context.assets.open("background-play.mkv").use { it.readBytes() }
    private val server = MockWebServer()
    @Volatile private var autoplay = true
    @Volatile private var away = false
    @Volatile private var linksFound = true
    @Volatile private var controlled = false
    @Volatile private var socket: WebSocket? = null
    private var previous: ServerConfig? = null
    private lateinit var prefs: PlayerPrefs
    private lateinit var activity: ActivityScenario<PlayerActivity>
    private lateinit var vm: PlayerViewModel

    @Before fun open() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
        previous = app.api.server
        app.api.server = ServerConfig(server.url("/").toString().trimEnd('/'), "token")
        prefs = runBlocking { app.prefs.player.first() }
        runBlocking { app.prefs.updatePlayer { it.copy(backgroundPlay = true, pictureInPicture = false) } }
    }

    @After fun close() {
        if (::activity.isInitialized) activity.close()
        runBlocking { app.prefs.updatePlayer { prefs } }
        app.api.server = previous
        server.close()
    }

    @Test fun onlyTheSoundIsDecodedWithoutAScreen() {
        play()
        await("the picture") { vm.player.isPlaying && frames() > 5 }

        activity.moveToState(Lifecycle.State.CREATED)
        await("the video decoder to be let go") { vm.player.videoFormat == null }
        val from = main { vm.player.currentPosition }
        val decoded = main { frames() }
        SystemClock.sleep(3_000)
        main {
            assertTrue("the sound goes on", vm.player.isPlaying && vm.player.currentPosition > from + 2_000)
            assertEquals("no picture is decoded", decoded, frames())
        }

        activity.moveToState(Lifecycle.State.RESUMED)
        await("the picture again") { vm.player.isPlaying && vm.player.videoFormat != null && frames() > 5 }
        main { assertTrue("it goes on where the sound is", vm.player.currentPosition > from + 3_000) }
    }

    @Test fun theScreenMaySleepWhileTheViewerHasSourcesToPickFrom() {
        autoplay = false
        play()
        await("the picker") { vm.session.value.pickSource }
        await("the screen to be let go") { !screenOn() }
        // Closed without a pick it still waits for one.
        main { vm.dismissPicker() }
        SystemClock.sleep(500)
        assertFalse(main { screenOn() })
        main { vm.play(vm.session.value.links.first()) }
        await("the video, with the screen kept on") { vm.player.isPlaying && screenOn() }
    }

    /** Asleep it would leave the other device's list, which is where the source may be picked. */
    @Test fun theScreenStaysOnForADeviceThatControlsThisOne() {
        autoplay = false
        controlled = true
        play()
        await("the picker") { vm.session.value.pickSource && app.cast.devices.value.any { it.controller == "other" } }
        SystemClock.sleep(500)
        assertTrue(main { screenOn() })
        controlled = false
        socket!!.send(devices())
        await("the screen to be let go") { !screenOn() }
    }

    @Test fun theScreenStaysOnWhileSourcesAreLookedFor() {
        autoplay = false
        linksFound = false
        play()
        await("the picker") { vm.session.value.pickSource }
        SystemClock.sleep(500)
        assertTrue(main { screenOn() })
    }

    @Test fun theScreenMaySleepWhileTheServerIsAway() {
        play()
        await("the video") { vm.player.isPlaying && screenOn() }
        away = true
        main { vm.play(vm.session.value.links.first()) }
        await("the server to be missed") { "Can't reach the server" in vm.session.value.message.orEmpty() && !screenOn() }
        away = false
        await("the video again, with the screen kept on") { vm.player.isPlaying && screenOn() }
    }

    private fun answer(request: RecordedRequest): MockResponse {
        if (away) return response("Bad gateway", "text/plain").code(502).build()
        return when (request.url.encodedPath) {
            "/api/load" -> response(DETAILS).build()
            "/api/settings" -> response("""{"autoplay_best":$autoplay}""").build()
            "/api/links" -> {
                val link = LinkDto("a", "Source", "Source", 1080, "1080p", "VIDEO", drm = false, playable = true, proxied = true, host = "")
                if (linksFound) response("event: link\ndata: ${Json.encodeToString(link)}\n\nevent: done\ndata: {}\n\n", "text/event-stream").build()
                // One that keeps looking, and breaks off after five seconds, for which it is asked again.
                else response("event: ping\ndata: {}\n\n".repeat(5), "text/event-stream").throttleBody(24, 1, TimeUnit.SECONDS).build()
            }
            "/api/stream" -> response(Json.encodeToString(StreamDto("/video.mkv", "VIDEO", proxied = true))).build()
            "/api/cast" -> MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    socket = webSocket
                    webSocket.send(devices())
                }
            }).build()
            "/api/resume" -> response("""{"position":null}""").build()
            "/video.mkv" -> {
                val range = request.headers["Range"]?.removePrefix("bytes=")?.split('-') ?: listOf("0", "")
                val from = range[0].toInt()
                val to = range[1].toIntOrNull()?.coerceAtMost(video.size - 1) ?: (video.size - 1)
                response("", "video/x-matroska").code(206).setHeader("Content-Range", "bytes $from-$to/${video.size}")
                    .body(Buffer().write(video, from, to - from + 1)).build()
            }
            else -> response("{}").build()
        }
    }

    private fun devices(): String = Json.encodeToString<CastFrame>(
        CastFrame.Devices(listOf(DeviceInfo(app.cast.id, "This one", DeviceKind.PHONE, receiver = true, controller = if (controlled) "other" else null))),
    )

    private fun response(body: String, type: String = "application/json") = MockResponse.Builder().setHeader("Content-Type", type).body(body)

    private fun play() {
        activity = ActivityScenario.launch(
            Intent(app, PlayerActivity::class.java).putExtra("provider", "P").putExtra("url", "u").putExtra("data", "d"),
        )
        activity.onActivity { vm = ViewModelProvider(it)[PlayerViewModel::class.java] }
    }

    /** How many pictures the decoder there is now gave; 0 without one. */
    private fun frames() = vm.player.videoDecoderCounters?.run { ensureUpdated(); renderedOutputBufferCount + skippedOutputBufferCount + droppedBufferCount } ?: 0

    private fun screenOn(): Boolean {
        var on = false
        activity.onActivity { on = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0 }
        return on
    }

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!main(condition)) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("Waited for $what in vain: " + main { "${vm.session.value}, ${vm.loadError.value}, ${vm.player.playerError}" })
            SystemClock.sleep(50)
        }
    }

    private companion object {
        val DETAILS = Json.encodeToString(
            Details(
                "P", "u", "Title", "Movie", "movie", null, null, null, null, null, null, emptyList(), null, null, null, null,
                emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), "d", null, false,
            ),
        )
    }
}
