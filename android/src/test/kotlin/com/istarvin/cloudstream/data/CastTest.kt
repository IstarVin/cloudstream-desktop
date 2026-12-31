package com.istarvin.cloudstream.data

import android.content.ContextWrapper
import desktop.api.CastFrame
import desktop.api.DeviceInfo
import desktop.api.DeviceKind
import desktop.api.PlayRequest
import desktop.api.PlayerCommand
import desktop.player.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** This device on the casting socket: how it copes without the server, and how often it says where its player is. */
class CastTest {
    private companion object {
        /** One for all tests: the store opens its file once for the whole process. */
        val files: File = createTempDirectory("cast-test").toFile()

        @JvmStatic @AfterClass fun clean() { files.deleteRecursively() }
    }

    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val web = MockWebServer()

    /** Whether the server takes connections, when it was asked for one, what it got, and its side of the last one. */
    @Volatile private var up = true
    private val asked = CopyOnWriteArrayList<Long>()
    private val states = CopyOnWriteArrayList<PlayerState>()
    @Volatile private var there: WebSocket? = null

    private val me = DeviceInfo("me", "Phone", DeviceKind.PHONE, receiver = true)
    private val tv = DeviceInfo("tv", "TV", DeviceKind.TV, receiver = true, controller = "me")

    /** Only for where the choices are kept. */
    private val context = object : ContextWrapper(null) {
        override fun getApplicationContext() = this
        override fun getFilesDir(): File = files
    }

    private inner class Server : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            asked += System.nanoTime() / 1_000_000
            if (!up) return MockResponse.Builder().code(503).build()
            return MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { there = webSocket }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    (json.decodeFromString<CastFrame>(text) as? CastFrame.State)?.let { states += it.state }
                }
            }).build()
        }
    }

    private fun cast(timing: Cast.Timing): Cast {
        web.dispatcher = Server()
        web.start()
        val api = Api(ServerConfig(web.url("/").toString().trimEnd('/'), "token"))
        return Cast(api, Prefs(context), scope, DeviceKind.PHONE, Prefs.CastPrefs("me", null, true, "tv"), "Phone", timing)
    }

    private fun on(block: () -> Unit) = runBlocking { withContext(main) { block() } }

    private fun waitFor(what: String, block: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000
        while (!block()) {
            assertTrue("no $what", System.nanoTime() < until)
            Thread.sleep(10)
        }
    }

    private fun tell(vararg devices: DeviceInfo) {
        waitFor("connection") { there != null }
        there!!.send(json.encodeToString<CastFrame>(CastFrame.Devices(devices.toList())))
    }

    @After fun close() {
        scope.cancel()
        web.close()
        main.close()
    }

    @Test fun aServerThatStaysAwayIsAskedLessAndLessOften() {
        up = false
        val cast = cast(Cast.Timing(retry = 100.milliseconds..400.milliseconds))
        on { cast.start() }
        waitFor("fifth try") { asked.size >= 5 }
        val waits = asked.zipWithNext { a, b -> b - a }.take(4)
        // Never sooner than that; a busy machine may make it later.
        waits.zip(listOf(100L, 200L, 400L, 400L)) { got, least -> assertTrue("$waits", got >= least - 10) }
    }

    @Test fun someoneLookingAgainDoesNotSitOutTheWait() {
        up = false
        val cast = cast(Cast.Timing(retry = 30.seconds..60.seconds))
        on { cast.start() }
        waitFor("first try") { asked.size == 1 }
        Thread.sleep(300)
        on { cast.start() }
        waitFor("second try") { asked.size == 2 }
    }

    @Test fun otherDevicesOutliveAShortBreakButNotALongOne() {
        val cast = cast(Cast.Timing(retry = 100.milliseconds..100.milliseconds, gone = 1500.milliseconds))
        on { cast.start() }
        tell(me, tv)
        runBlocking { withTimeout(10_000) { cast.devices.first { it.size == 2 } } }
        there!!.send(json.encodeToString<CastFrame>(CastFrame.State(PlayerState("playing", title = "Film"), "tv")))
        runBlocking { withTimeout(10_000) { cast.states.first { "tv" in it } } }

        // Back within the time: nothing is lost, also once the time has passed.
        val first = there!!
        there = null
        first.close(1001, null)
        waitFor("new connection") { there != null && cast.connected.value }
        Thread.sleep(2000)
        assertEquals(setOf("tv"), cast.states.value.keys)

        up = false
        there!!.close(1001, null)
        runBlocking { withTimeout(10_000) { cast.connected.first { !it } } }
        assertEquals("right after", listOf(me, tv), cast.devices.value)
        runBlocking { withTimeout(10_000) { cast.devices.first { it.isEmpty() } } }
        waitFor("end of the state") { cast.states.value.isEmpty() }
    }

    /** A player that is always a bit further on. */
    private class Playing : CastReceiver {
        @Volatile var paused = false
        private var at = 0.0
        override val castReady = true
        override fun castState() = PlayerState(if (paused) "paused" else "playing", position = ++at, paused = paused, title = "Film")
        override fun castPlay(req: PlayRequest) {}
        override fun castCommand(cmd: String, body: PlayerCommand) {}
    }

    @Test fun thePositionGoesOutOftenOnlyWhileSomeoneControlsThisPlayer() {
        val cast = cast(Cast.Timing(unwatched = 60.seconds))
        val player = Playing()
        on { cast.receiverPlayer = player; cast.start() }
        tell(me)
        waitFor("first state") { states.any { it.title == "Film" } }
        Thread.sleep(1500)
        // The first may be sent once more, when the connection opens after it.
        val quiet = states.size
        assertTrue("$quiet sent", quiet <= 2)

        player.paused = true
        waitFor("pause") { states.last().paused }
        player.paused = false
        waitFor("play") { !states.last().paused }

        val before = states.size
        tell(me.copy(controller = "tv"))
        waitFor("positions") { states.size >= before + 4 }
    }

    @Test fun thePositionStillGoesOutNowAndThen() {
        val cast = cast(Cast.Timing(unwatched = 1.seconds))
        on { cast.receiverPlayer = Playing(); cast.start() }
        tell(me)
        waitFor("later positions") { states.size >= 4 }
    }
}
