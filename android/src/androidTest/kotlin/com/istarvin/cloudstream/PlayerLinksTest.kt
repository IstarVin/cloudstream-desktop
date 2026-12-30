@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.istarvin.cloudstream

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.player.PlayerViewModel
import com.istarvin.cloudstream.player.Session
import desktop.api.Details
import desktop.api.LinkDto
import desktop.api.PlayRequest
import desktop.api.PlayerCommand
import desktop.api.StreamDto
import desktop.api.SubtitleDto
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** How the player goes from link to link, with a server that only pretends and ten minutes of silence to play. */
class PlayerLinksTest {
    private class Listing(val links: List<LinkDto>, val subtitles: List<SubtitleDto> = emptyList(), val complete: Boolean = true)

    private val server = MockWebServer()
    /** What the server finds each time it is asked for links; the last answer is also every later one. */
    private val listings = CopyOnWriteArrayList<Listing>()
    private val lookups = CopyOnWriteArrayList<String>()
    /** Links whose media can't be had any more, and links the server has forgotten. */
    private val dead = CopyOnWriteArrayList<String>()
    private val forgotten = CopyOnWriteArrayList<String>()
    /** The languages of each link's own subtitles; English and Japanese unless given. */
    private val languages = mutableMapOf<String, List<String>>()
    /** Only a gateway answers, always or to the first requests for where the title was left ([left], in seconds). */
    @Volatile private var away = false
    @Volatile private var lostResumes = 0
    @Volatile private var left: Double? = null
    @Volatile private var streamDelayMs = 0L

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as App
    private var previous: ServerConfig? = null
    private lateinit var activity: ActivityScenario<ComponentActivity>
    private lateinit var vm: PlayerViewModel

    @Before fun open() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
        previous = app.api.server
        app.api.server = ServerConfig(server.url("/").toString().trimEnd('/'), "token")
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { vm = ViewModelProvider(it)[PlayerViewModel::class.java] }
    }

    @After fun close() {
        activity.close()
        app.api.server = previous
        server.close()
    }

    @Test fun pausingStopsAFirstLinkThatIsStillLoading() {
        listings += Listing(listOf(link("a")))
        streamDelayMs = 1_500
        play()
        await("loading") { it.status == "loading" }
        main {
            assertFalse("it is about to play", vm.castState().paused)
            vm.castCommand("toggle", PlayerCommand())
            assertTrue(vm.castState().paused)
        }
        await("ready") { it.status == "playing" }
        main { assertFalse(vm.player.playWhenReady) }

        // A title that can't be loaded has the screen to itself, whatever was still loading.
        main { vm.play(link("a")) }
        await("loading") { it.status == "loading" }
        main { vm.request(PlayRequest("P", "missing", "d")) }
        await("the error") { vm.loadError.value != null }
        await("ready") { it.status == "playing" }
        main { assertFalse(vm.player.playWhenReady) }
        main { vm.resume() }
        await("the video instead of the error") { vm.player.isPlaying && vm.loadError.value == null }
    }

    @Test fun whatTheViewerPicksCountsInEveryLinkAndWhileThereIsNone() {
        listings += Listing(listOf(link("a", 1080), link("b", 720), link("c", 480)))
        languages["b"] = listOf("en")
        play()
        await("playing") { it.status == "playing" && shownSubtitle() == "en" }
        main {
            val japanese = texts().first { it.getTrackFormat(0).language == "ja" }
            vm.selectEmbedded(japanese, 0)
        }
        await("Japanese") { shownSubtitle() == "ja" }
        main { vm.play(link("b", 720)) }
        await("English, all this one has") { it.current?.id == "b" && it.status == "playing" && shownSubtitle() == "en" }

        // The place gone to while the server is away.
        away = true
        main { vm.player.seekTo(500_000) }
        await("the server to be missed") { "Can't reach the server" in it.message.orEmpty() }
        main { vm.player.seekTo(300_000) }
        away = false
        await("the same link") { it.status == "playing" }
        main {
            assertEquals("b", vm.session.value.current?.id)
            assertEquals(300.0, vm.player.currentPosition / 1000.0, 5.0)
        }

        main { vm.play(link("c", 480), from = 300.0) }
        await("Japanese again") { it.current?.id == "c" && it.status == "playing" && shownSubtitle() == "ja" }
    }

    @Test fun anotherDevicesPicksWaitForTheirList() {
        listings += Listing(listOf(link("a")))
        listings += Listing(listOf(link("a2"), link("b2", 720)), listOf(SubtitleDto("s2", "French", "s2")))
        play()
        await("playing") { it.status == "playing" }
        main {
            vm.castCommand("source", PlayerCommand(linkId = "b2"))
            vm.castCommand("sub-add", PlayerCommand(id = "s2"))
        }
        await("both") { it.current?.id == "b2" && it.status == "playing" && it.subtitle == "s2" }
    }

    @Test fun anotherDevicesDragHoldsTheVideoWhereItsFingerIs() {
        listings += Listing(listOf(link("a")))
        play()
        await("playing") { it.status == "playing" && vm.player.isPlaying }
        fun drag(to: Double) = main { vm.castCommand("seek", PlayerCommand(seconds = to, type = PlayerCommand.SCRUB)) }
        fun at() = vm.player.currentPosition / 1000.0

        for (to in listOf(100.0, 200.0, 300.0)) drag(to)
        main {
            assertTrue(vm.player.isScrubbingModeEnabled)
            assertEquals(300.0, at(), 0.5)
            assertFalse("a drag isn't a pause", vm.castState().paused)
        }
        // Held there while the finger rests.
        SystemClock.sleep(1_000)
        main { assertEquals(300.0, at(), 0.5) }

        main { vm.castCommand("seek", PlayerCommand(seconds = 320.0)) }
        await("playing on") { !vm.player.isScrubbingModeEnabled && vm.player.isPlaying && at() > 320.5 }

        // A remote that goes quiet.
        drag(400.0)
        await("playing on by itself") { !vm.player.isScrubbingModeEnabled && vm.player.isPlaying && at() > 400.5 }

        // Pausing from elsewhere ends one too.
        drag(500.0)
        main {
            vm.castCommand("pause", PlayerCommand())
            assertFalse(vm.player.isScrubbingModeEnabled)
            assertFalse(vm.player.playWhenReady)
        }
    }

    @Test fun aLookupThatBreaksOffIsMadeAgain() {
        listings += Listing(listOf(link("a", 360)), complete = false)
        listings += Listing(listOf(link("a", 360), link("b")))
        left = 100.0
        lostResumes = 1
        play()
        await("the whole list") { it.linksDone && it.links.map(LinkDto::id) == listOf("b", "a") && it.status == "playing" }
        assertEquals(2, lookups.size)
        main { assertEquals(100.0, vm.player.currentPosition / 1000.0, 5.0) }

        // One that keeps breaking off isn't made for ever.
        listings.clear()
        listings += Listing(emptyList(), complete = false)
        play()
        await("an end") { it.linksDone && it.status == "error" }
        assertEquals(4, lookups.size)
    }

    @Test fun aLinkThatRanOutIsReplacedFromTheListLoadedSince() {
        listings += Listing(listOf(link("a")))
        listings += Listing(listOf(link("a2"), link("b2", 2160)))
        play()
        await("playing") { it.status == "playing" }
        main { vm.reloadLinks() }
        await("the new list") { it.linksDone && it.links.size == 2 }
        // The server only forgets links with time; one that it doesn't know at once is just a bad one.
        SystemClock.sleep(5_000)
        dead += "a"
        forgotten += "a"
        main { vm.player.seekTo(400_000) }
        await("the same source from the new list") { it.current?.id == "a2" && it.status == "playing" }
        main { assertEquals(400.0, vm.player.currentPosition / 1000.0, 5.0) }
        assertEquals("the list there was did", 2, lookups.size)
    }

    // ---- the server --------------------------------------------------------------------------------------------

    private fun link(id: String, quality: Int = 1080) =
        LinkDto(id, "Source", "Source", quality, "${quality}p", "M3U8", drm = false, playable = true, proxied = true, host = "")

    private fun answer(request: RecordedRequest): MockResponse {
        val url = request.url
        val path = url.encodedPath
        val asked = path.substringAfterLast('/').substringBefore('.')
        if (away || path == "/api/resume" && lostResumes-- > 0) return response("Bad gateway", "text/plain").code(502).build()
        return when {
            path == "/api/links" -> {
                val listing = listings.getOrElse(lookups.size) { listings.last() }
                lookups += url.toString()
                sse(listing)
            }
            path == "/api/stream" || path == "/api/links/report" -> {
                val id = url.queryParameter("link") ?: request.body!!.utf8().substringAfter("\"link\":\"").substringBefore('"')
                if (id in forgotten) response("""{"error":"Unknown link"}""").code(410).build()
                else response(Json.encodeToString(StreamDto("/hls/$id.m3u8", "M3U8", proxied = true))).headersDelay(streamDelayMs, TimeUnit.MILLISECONDS).build()
            }
            path == "/api/resume" -> response("{\"position\":$left}").build()
            path == "/api/details" -> response("""{"error":"No such title"}""").code(404).build()
            path == "/api/subtitle" -> response("1\n00:00:00,000 --> 00:10:00,000\nBonjour\n", "application/x-subrip").build()
            asked in dead -> response("Gone", "text/plain").code(404).build()
            path.startsWith("/hls/") -> response(master(asked), HLS).build()
            path.startsWith("/audio/") -> response(audio(asked), HLS).build()
            path.startsWith("/subs/") -> response("#EXTM3U\n#EXT-X-TARGETDURATION:600\n#EXTINF:600,\n/cues/x.vtt\n#EXT-X-ENDLIST\n", HLS).build()
            path.startsWith("/cues/") -> response("WEBVTT\n\n00:00.000 --> 10:00.000\nHello\n", "text/vtt").build()
            path.startsWith("/silence/") -> response("", "audio/aac").body(Buffer().apply { repeat(FRAMES) { write(SILENCE) } }).build()
            else -> response("{}").build()
        }
    }

    private fun response(body: String, type: String = "application/json") = MockResponse.Builder().setHeader("Content-Type", type).body(body)

    private fun sse(listing: Listing) = response(buildString {
        listing.links.forEach { append("event: link\ndata: ${Json.encodeToString(it)}\n\n") }
        listing.subtitles.forEach { append("event: subtitle\ndata: ${Json.encodeToString(it)}\n\n") }
        if (listing.complete) append("event: done\ndata: {}\n\n")
    }, "text/event-stream").build()

    private fun master(id: String) = buildString {
        append("#EXTM3U\n")
        (languages[id] ?: listOf("en", "ja")).forEach {
            append("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"$it\",LANGUAGE=\"$it\",URI=\"/subs/$id.m3u8\"\n")
        }
        append("#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\",SUBTITLES=\"s\"\n/audio/$id.m3u8\n")
    }

    private fun audio(id: String) = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n")
        repeat(100) { append("#EXTINF:5.991,\n/silence/$id.aac?$it\n") }
        append("#EXT-X-ENDLIST\n")
    }

    // ---- the player --------------------------------------------------------------------------------------------

    private fun play() = main {
        val details = Details(
            "P", "u", "Title", "Movie", "movie", null, null, null, null, null, null, emptyList(), null, null, null, null,
            emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), "d", null, false,
        )
        vm.request(PlayRequest("P", "u", "d"), details)
    }

    private fun texts() = vm.player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    private fun shownSubtitle() = texts().firstOrNull(Tracks.Group::isSelected)?.getTrackFormat(0)?.language

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun await(what: String, condition: (Session) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!main { condition(vm.session.value) }) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("Waited for $what in vain: " + main { state() })
            SystemClock.sleep(50)
        }
    }

    private fun state() = vm.session.value.run {
        "$status, ${current?.id}, \"$message\", links ${links.map { it.id }} done=$linksDone failed=$failed, subtitle $subtitle/${shownSubtitle()}, " +
            "at ${vm.player.currentPosition} ms, playWhenReady=${vm.player.playWhenReady}, ${vm.player.playerError}, lookups $lookups"
    }

    private companion object {
        const val HLS = "application/vnd.apple.mpegurl"
        /** An ADTS frame of silence: AAC-LC, 44.1 kHz, stereo, 1024 samples. */
        val SILENCE = byteArrayOf(0x21, 0x00, 0x49, 0x90.toByte(), 0x02, 0x19, 0x00, 0x23, 0x80.toByte()).let { payload ->
            val size = payload.size + 7
            byteArrayOf(
                0xFF.toByte(), 0xF1.toByte(), 0x50, (0x80 or (size shr 11)).toByte(), (size shr 3).toByte(), ((size and 7) shl 5 or 0x1F).toByte(), 0xFC.toByte(),
            ) + payload
        }
        /** How many of them make a segment of 5.991 seconds. */
        const val FRAMES = 258
    }
}
