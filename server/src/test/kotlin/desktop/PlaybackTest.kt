package desktop

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newLiveStreamLoadResponse
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import desktop.api.Catalog
import desktop.api.PlayRequest
import desktop.api.PlayerCommand
import desktop.config.Config
import desktop.config.Settings
import desktop.db.Database
import desktop.db.Store
import desktop.download.DownloadRow
import desktop.links.LinkService
import desktop.links.LocalMedia
import desktop.links.StreamProxy
import desktop.player.LinkExpiry
import desktop.player.MpvError
import desktop.player.MpvIpc
import desktop.player.MpvManager
import desktop.player.Playback
import desktop.player.SkipTimes
import desktop.plugins.ModuleInfo
import desktop.plugins.PluginHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The mpv session against a stand-in that speaks mpv's JSON IPC. */
class PlaybackTest {
    /** A track as `track-list` shows it. */
    private data class FakeTrack(val type: String, val id: Int, val lang: String?, val file: String? = null, val title: String? = null)

    /** Answers like an mpv that never finishes loading anything by itself; the tests send its events. */
    private class FakeMpv(socket: Path) : AutoCloseable {
        private val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(socket))
        private lateinit var client: SocketChannel
        /** Every command received, its arguments as text. */
        val commands = CopyOnWriteArrayList<List<String>>()
        /** The options of each `loadfile`. */
        val options = CopyOnWriteArrayList<Map<String, String>>()
        val properties = mutableMapOf<String, JsonElement>("aid" to JsonPrimitive("auto"), "sid" to JsonPrimitive("auto"), "alang" to JsonArray(emptyList()))
        @Volatile var tracks = listOf<FakeTrack>()
        /** The selected track's id by type. */
        val selected = mutableMapOf<String, Int?>()
        @Volatile var entry = 0
        /** How many files it has started on. */
        @Volatile var started = 0
        /** Runs before the answer to a command. */
        @Volatile var before: (List<String>) -> Unit = {}
        /** Commands that get no answer, like one that takes long or a hung mpv. */
        @Volatile var silent: (List<String>) -> Boolean = { false }

        private val reader = thread(isDaemon = true) {
            runCatching {
                client = server.accept()
                Channels.newReader(client, Charsets.UTF_8).buffered().forEachLine { answer(Json.parseToJsonElement(it) as JsonObject) }
            }
        }

        private fun answer(msg: JsonObject) {
            val args = msg["command"] as JsonArray
            val cmd = args.map { (it as? JsonPrimitive)?.contentOrNull ?: "" }
            if (cmd[0] == "loadfile") {
                entry++
                options += (args[4] as JsonObject).mapValues { (it.value as JsonPrimitive).content }
            }
            commands += cmd
            before(cmd)
            if (silent(cmd)) return
            val data = when (cmd[0]) {
                "loadfile" -> JsonObject(mapOf("playlist_entry_id" to JsonPrimitive(entry)))
                "get_property" -> if (cmd[1] == "track-list") trackList() else properties.getValue(cmd[1])
                else -> JsonNull
            }
            msg["request_id"]?.let { send(mapOf("request_id" to it, "error" to JsonPrimitive("success"), "data" to data)) }
            when {
                cmd[0] == "loadfile" -> {
                    event("start-file", "playlist_entry_id" to JsonPrimitive(entry))
                    started++
                }
                cmd[0] == "set_property" && cmd[1] == "aid" -> select("audio", cmd[2].toIntOrNull())
                cmd[0] == "set_property" && cmd[1] == "sid" -> select("sub", cmd[2].toIntOrNull())
                cmd[0] == "sub-add" && cmd[2] == "auto" -> tracks = tracks + FakeTrack("sub", tracks.count { it.type == "sub" } + 1, cmd[4], cmd[1])
                cmd[0] == "sub-add" -> select("sub", tracks.first { it.file == cmd[1] }.id)
            }
        }

        /** Switches tracks, as a key inside mpv would. */
        fun select(type: String, id: Int?) {
            selected[type] = id
            sendTracks()
        }

        fun sendTracks() = property("track-list", trackList())

        private fun trackList() = JsonArray(tracks.map { t ->
            JsonObject(buildMap {
                put("type", JsonPrimitive(t.type)); put("id", JsonPrimitive(t.id)); put("lang", JsonPrimitive(t.lang))
                put("title", JsonPrimitive(t.title))
                put("selected", JsonPrimitive(selected[t.type] == t.id)); put("external", JsonPrimitive(t.file != null))
                t.file?.let { put("external-filename", JsonPrimitive(it)) }
            })
        })

        fun property(name: String, value: JsonElement) = event("property-change", "name" to JsonPrimitive(name), "data" to value)

        fun event(name: String, vararg fields: Pair<String, JsonElement>) = send(mapOf("event" to JsonPrimitive(name)) + fields)

        @Synchronized
        private fun send(msg: Map<String, JsonElement>) {
            val buf = ByteBuffer.wrap((JsonObject(msg).toString() + "\n").toByteArray())
            while (buf.hasRemaining()) client.write(buf)
        }

        /** The file of the last `loadfile` has loaded with [list], the ones of [on] selected, and plays at [position]. */
        fun load(vararg list: FakeTrack, on: Map<String, Int?> = emptyMap(), position: Double = 1.0, duration: Double = 1000.0) {
            tracks = list.toList()
            selected.clear()
            selected.putAll(on)
            event("file-loaded")
            property("duration", JsonPrimitive(duration))
            sendTracks()
            property("time-pos", JsonPrimitive(position))
        }

        fun end(reason: String, id: Int = entry) =
            event("end-file", "reason" to JsonPrimitive(reason), "playlist_entry_id" to JsonPrimitive(id))

        val urls get() = commands.filter { it[0] == "loadfile" }.map { it[1] }

        override fun close() {
            server.close()
            if (::client.isInitialized) client.close()
        }
    }

    private class FakeApi : MainAPI() {
        override var name = "Prov"
        override var mainUrl = "https://prov.example"
        /** Which `loadLinks` call this is, its episode, and what to call with a subtitle or a link. */
        var links: suspend FakeApi.(call: Int, data: String, sub: suspend (String) -> Unit, link: suspend (String) -> Unit) -> Unit =
            { _, _, _, link -> link("A"); link("B") }
        private var calls = 0
        /** Runs before a title is found. */
        var beforeTitle: suspend (url: String) -> Unit = {}

        override suspend fun load(url: String): LoadResponse {
            beforeTitle(url)
            return if (url.endsWith("live")) newLiveStreamLoadResponse("Channel", url, "live")
            else newTvSeriesLoadResponse("Show", url, TvType.Anime, listOf(newEpisode("ep1", fix = false), newEpisode("ep2", fix = false)))
        }

        override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
            val call = ++calls
            links(call, data, { subtitleCallback(newSubtitleFile(it, "https://cdn.example/$data/$call/$it.vtt")) }) { source ->
                callback(newExtractorLink(source, source, if (source.startsWith("http")) source else "https://cdn.example/$data/$call/$source.mp4",
                    if (source.startsWith("http")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO))
            }
            return true
        }
    }

    private val dir = createTempDirectory().toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val db = Database(File(dir, "test.db"))
    private val store = Store(db)
    private val settings = Settings(db, mapOf(
        Settings.AUTOPLAY_BEST to true, Settings.AUTOPLAY_NEXT to true, Settings.PROXY_ALL to false, Settings.SKIP_SEGMENTS to "off",
    ))
    private val config = Config(
        bindHost = "127.0.0.1", bindPort = 0, devPath = File(dir, "dev"), buildOnStart = false, mpvPath = "mpv", mpvEnabled = true,
        androidSdk = null, chromiumPath = "chromium", chromiumIdleMinutes = 1, chromiumAutoClick = false, maxRequestsPerHost = 2,
        settingDefaults = emptyMap(),
    )
    private val api = FakeApi()
    private val provider = PluginHost.Provider(api, PluginHost.Record(ModuleInfo("Prov", 1, null, null, emptyList(), null, 1)))
    private val links = LinkService(scope, store) { _, _ -> }
    // Directly under /tmp: a socket's path is limited to about a hundred characters.
    private val sockets = Files.createTempDirectory(Path.of("/tmp"), "cs-mpv")
    private val socket = sockets.resolve("mpv.sock")
    private val mpv = FakeMpv(socket)
    /** Moves the clock the age of a list is measured with. */
    @Volatile private var later = 0L
    /** How long a host may stay silent; set it before anything plays. */
    private var silenceMs = 15_000L
    /** mpv is there once this has passed. */
    private var starting: suspend () -> Unit = {}
    private val catalog = Catalog({ listOf(provider) }, { provider }, { _, _ -> }, { null }, store)
    private val playback by lazy {
        Playback(
            scope, { provider }, catalog, links, StreamProxy(),
            object : MpvManager(config, settings) {
                override val available get() = true
                override fun checkAvailable() {}
                override suspend fun launch(): MpvIpc {
                    starting()
                    return MpvIpc.connect(socket)
                }
            },
            store, settings, 1, SkipTimes(db), now = { System.currentTimeMillis() + later }, silenceMs = silenceMs,
        )
    }

    @AfterTest
    fun stop() {
        scope.cancel()
        mpv.close()
        sockets.toFile().deleteRecursively()
        dir.deleteRecursively()
    }

    private fun until(what: String, condition: () -> Boolean) = runBlocking {
        withTimeoutOrNull(30_000) { while (!condition()) delay(5) } ?: throw AssertionError("Timed out waiting until $what; commands: ${mpv.commands}")
    }

    private fun play(url: String = "https://prov.example/show", data: String = "ep1", subtitleIds: List<String> = emptyList()) =
        runBlocking { playback.play(PlayRequest("Prov", url, data, subtitleIds = subtitleIds)) }

    private fun command(cmd: String, body: PlayerCommand = PlayerCommand()) = runBlocking { playback.command(cmd, body) }

    private fun untilLoads(n: Int) = until("$n files are loaded") { mpv.started >= n }
    private fun source(url: String) = url.substringAfterLast('/').removeSuffix(".mp4")
    private fun untilPlaying() = until("it plays") { playback.state.value.let { it.status in setOf("playing", "paused") && it.duration > 0 } }

    private var marks = 0.0

    /** Returns once every event sent so far has been handled, along with what the handling started right away. */
    private fun settle() {
        repeat(3) {
            val mark = ++marks
            mpv.property("volume", JsonPrimitive(mark))
            until("the events are handled") { playback.state.value.volume == mark }
            command("volume", PlayerCommand(value = mark))
        }
    }

    private fun linkId(source: String, data: String = "ep1") = links.existing("Prov", data)!!.links.first { it.link.source == source }.id
    private fun subId(lang: String) = links.existing("Prov", "ep1")!!.subtitles.first { it.sub.lang == lang }.id
    private fun shownSubtitles() = mpv.commands.filter { it[0] == "sub-add" && it[2] == "cached" }.map { it[3] }

    @Test
    fun `a file that breaks off is a failed link, not a watched episode`() {
        play()
        untilLoads(1)
        mpv.load(position = 300.0)
        mpv.end("eof")
        untilLoads(2)
        assertEquals(listOf("A", "B"), mpv.urls.map(::source))
        assertEquals("300.0", mpv.options.last()["start"])
        assertEquals(1, store.linkStats("Prov").getValue("A").failures)
        assertTrue(store.progress("Prov", "ep1")?.watched != true)

        // This one plays to its end.
        mpv.load(position = 999.0)
        mpv.end("eof")
        untilLoads(3)
        assertEquals("https://cdn.example/ep2", mpv.urls.last().substringBeforeLast('/').substringBeforeLast('/'))
        assertEquals(true, store.progress("Prov", "ep1")?.watched)
    }

    @Test
    fun `a source picked from a newer list of the episode plays`() {
        play()
        untilLoads(1)
        mpv.load()
        untilPlaying()
        val old = linkId("B")
        links.resolve(provider, "ep1", fresh = true)
        until("the newer list is complete") { links.existing("Prov", "ep1")!!.done }
        command("source", PlayerCommand(linkId = linkId("B")))
        assertEquals(listOf("https://cdn.example/ep1/1/A.mp4", "https://cdn.example/ep1/2/B.mp4"), mpv.urls)
        assertEquals(links.existing("Prov", "ep1"), playback.currentSet())
        // The first list's links are no longer the session's, and another episode's never were.
        command("source", PlayerCommand(linkId = old))
        links.resolve(provider, "ep2")
        until("ep2 is resolved") { links.existing("Prov", "ep2")!!.done }
        command("source", PlayerCommand(linkId = linkId("A", "ep2")))
        assertEquals(2, mpv.urls.size)
        // The session's own list still plays when the service has forgotten it.
        val own = linkId("A")
        links.expire(System.currentTimeMillis() + 13 * 3_600_000L)
        assertNull(links.link(own))
        command("source", PlayerCommand(linkId = own))
        assertEquals("https://cdn.example/ep1/2/A.mp4", mpv.urls.last())
    }

    @Test
    fun `each file starts with the configured tracks, and only a new item is unpaused`() {
        mpv.properties["sid"] = JsonPrimitive(false)
        api.links = { _, _, sub, link -> sub("English"); link("A"); link("B") }
        play()
        untilLoads(1)
        assertEquals("auto", mpv.options[0]["aid"])
        assertEquals("no", mpv.options[0]["sid"])
        val unpause = listOf("set_property", "pause", "false")
        assertEquals(1, mpv.commands.count { it == unpause })
        mpv.load()
        until("the subtitle is added") { mpv.tracks.any { it.type == "sub" } }
        settle()
        assertEquals(emptyList(), shownSubtitles(), "the user's own sid=no")

        mpv.property("pause", JsonPrimitive(true))
        mpv.end("error")
        untilLoads(2)
        assertEquals("no", mpv.options[1]["sid"])
        mpv.load()
        until("it's loaded, paused") { playback.state.value.status == "paused" }
        assertEquals(1, mpv.commands.count { it == unpause })
        command("next")
        untilLoads(3)
        assertEquals(2, mpv.commands.count { it == unpause })
    }

    /** Has ep1 of the test's show on disk, as the server's downloads would offer it. */
    private fun download() {
        val row = DownloadRow(
            id = 1, provider = "Prov", url = "https://prov.example/show", data = "ep1", title = "Show", poster = null,
            type = "Anime", nsfw = false, season = null, episode = 1, episodeName = null, status = DownloadRow.DONE,
        )
        catalog.downloadsForTitle = { _, _ -> listOf(row) }
        catalog.downloadFor = { _, data -> row.takeIf { data == "ep1" } }
        links.local = { _, data -> if (data == "ep1") LocalMedia("http://127.0.0.1:1/saved.mp4", 1080, emptyMap()) else null }
    }

    @Test
    fun `a downloaded episode plays before the source answers, and the rest of the title follows`() {
        download()
        val answer = CompletableDeferred<Unit>()
        api.beforeTitle = { answer.await() }
        runBlocking { withTimeout(10_000) { playback.play(PlayRequest("Prov", "https://prov.example/show", "ep1")) } }
        untilLoads(1)
        assertEquals("http://127.0.0.1:1/saved.mp4", mpv.urls.single())
        assertEquals(false, playback.state.value.hasNext)
        answer.complete(Unit)
        until("the next episode is known") { playback.state.value.hasNext }
        assertEquals(1, mpv.urls.size, "the file goes on playing")
    }

    @Test
    fun `a downloaded copy plays when auto-play is off`() {
        settings.update(JsonObject(mapOf(Settings.AUTOPLAY_BEST to JsonPrimitive(false))))
        download()
        play()
        untilLoads(1)
        assertEquals("http://127.0.0.1:1/saved.mp4", mpv.urls.single())
    }

    @Test
    fun `the overlay goes away on stop, and asks for a source when auto-play is off`() {
        settings.update(JsonObject(mapOf(Settings.AUTOPLAY_BEST to JsonPrimitive(false))))
        play()
        until("the overlay asks") { mpv.commands.any { it.take(3) == listOf("script-message-to", "cloudstream", "pick-source") } }
        command("stop")
        assertTrue(mpv.commands.any { it.take(3) == listOf("script-message-to", "cloudstream", "loading-done") })
        assertEquals("idle", playback.state.value.status)
    }

    @Test
    fun `a load that is still being prepared gives way to stop and to a newer pick`() {
        val release = CountDownLatch(1)
        val preparing = AtomicInteger()
        LocalServer { ex -> preparing.incrementAndGet(); release.await(); ex.respond(200, "#EXTM3U") }.use { server ->
            val slow = "${server.url}/slow.m3u8"
            api.links = { _, _, _, link -> link("A"); link("B"); link(slow) }
            play()
            untilLoads(1)
            mpv.load()
            untilPlaying()
            val finished = CompletableDeferred<Unit>()
            scope.launch { playback.command("source", PlayerCommand(linkId = linkId(slow))); finished.complete(Unit) }
            until("the slow one is being prepared") { preparing.get() == 1 }
            // The old file's end is no reason to pick another link while the chosen one is on its way.
            mpv.end("error")
            settle()
            command("source", PlayerCommand(linkId = linkId("B")))
            val stopped = CompletableDeferred<Unit>()
            scope.launch { playback.command("source", PlayerCommand(linkId = linkId(slow))); stopped.complete(Unit) }
            until("the slow one is being prepared again") { preparing.get() == 2 }
            command("stop")
            release.countDown()
            runBlocking { withTimeout(30_000) { finished.await(); stopped.await() } }
        }
        assertEquals(listOf("A", "B"), mpv.urls.map(::source))
        assertNull(playback.state.value.link)
        assertEquals("idle", playback.state.value.status)
    }

    @Test
    fun `the next link keeps subtitles off, or the chosen one`() {
        api.links = { _, _, sub, link -> sub("English"); sub("Spanish"); link("A"); link("B"); link("C") }
        play()
        untilLoads(1)
        mpv.load()
        until("the English one shows") { shownSubtitles() == listOf("English") }
        command("track", PlayerCommand(type = "sub", id = "no"))
        mpv.end("error")
        untilLoads(2)
        assertEquals("no", mpv.options[1]["sid"])
        mpv.load()
        until("the subtitle is added") { mpv.tracks.any { it.type == "sub" } }
        settle()
        assertEquals(listOf("English"), shownSubtitles())

        command("sub-add", PlayerCommand(id = subId("Spanish")))
        assertEquals(listOf("English", "Spanish"), shownSubtitles())
        settle()
        mpv.end("error")
        untilLoads(3)
        mpv.load()
        until("the Spanish one shows again") { shownSubtitles() == listOf("English", "Spanish", "Spanish") }
        settle()

        // Turned off inside mpv this time.
        mpv.select("sub", null)
        settle()
        command("source", PlayerCommand(linkId = linkId("A")))
        assertEquals("no", mpv.options.last()["sid"])
    }

    @Test
    fun `the volume is mpv's from the start and after stop`() {
        mpv.before = { if (it[0] == "observe_property" && it[2] == "volume") mpv.property("volume", JsonPrimitive(35.0)) }
        play()
        until("the volume is known") { playback.state.value.volume == 35.0 }
        command("stop")
        assertEquals(35.0, playback.state.value.volume)
    }

    private fun speed(type: String) = command("speed", PlayerCommand(type = type, value = 2.0))
    private fun setSpeeds() = mpv.commands.filter { it.take(2) == listOf("set_property", "speed") }.map { it[2].toDouble() }
    private fun shownSpeed() = playback.state.value.let { it.speed to it.speedLocked }

    @Test
    fun `a held speed is let go of on release, unless it was locked`() {
        play()
        untilLoads(1)
        mpv.load()
        untilPlaying()
        speed("hold")
        speed("release")
        assertEquals(listOf(2.0, 1.0), setSpeeds())

        speed("hold")
        speed("lock")
        speed("release")
        assertEquals(2.0 to true, shownSpeed())
        // Held again, unlocked and released: back to the speed from before the lock.
        speed("hold")
        speed("unlock")
        speed("release")
        assertEquals(1.0 to false, shownSpeed())
        assertEquals(listOf(2.0, 1.0, 2.0, 2.0, 1.0), setSpeeds())
    }

    @Test
    fun `a lock is over once mpv changes speed by itself, and stop goes back from one`() {
        play()
        untilLoads(1)
        mpv.load()
        untilPlaying()
        speed("hold")
        speed("lock")
        speed("release")
        mpv.property("speed", JsonPrimitive(1.5))
        until("the lock is over") { shownSpeed() == 1.5 to false }

        speed("hold")
        speed("lock")
        command("stop")
        assertEquals(1.5 to false, shownSpeed())
        assertEquals(1.5, setSpeeds().last())
    }

    private val audio = arrayOf(FakeTrack("audio", 1, "hin"), FakeTrack("audio", 2, "jpn"), FakeTrack("audio", 3, "tam"))
    private fun scrub(seconds: Double) = command("seek", PlayerCommand(seconds = seconds, type = PlayerCommand.SCRUB))
    private fun seeksAndPauses() = mpv.commands.filter { it[0] == "seek" || it.take(2) == listOf("set_property", "pause") }
        .map { if (it[0] == "seek") "seek ${it[1]}" else "pause ${it[2]}" }

    @Test
    fun `a drag holds the video still where the finger is, and plays on from where it ends`() {
        play()
        untilLoads(1)
        mpv.load()
        untilPlaying()
        val before = seeksAndPauses().size
        scrub(100.0)
        // A resting finger says the same point again.
        scrub(100.0)
        scrub(200.0)
        mpv.property("pause", JsonPrimitive(true))
        settle()
        assertEquals(false, playback.state.value.paused)
        command("seek", PlayerCommand(seconds = 210.0))
        until("it plays on") { seeksAndPauses().lastOrNull() == "pause false" }
        assertEquals(listOf("pause true", "seek 100.0", "seek 200.0", "seek 210.0", "pause false"), seeksAndPauses().drop(before))
    }

    @Test
    fun `a drag of a paused video leaves it paused`() {
        play()
        untilLoads(1)
        mpv.load()
        untilPlaying()
        mpv.property("pause", JsonPrimitive(true))
        until("it is paused") { playback.state.value.paused }
        val before = seeksAndPauses().size
        scrub(100.0)
        command("seek", PlayerCommand(seconds = 110.0))
        settle()
        assertEquals(listOf("seek 100.0", "seek 110.0"), seeksAndPauses().drop(before))
    }

    @Test
    fun `a drag the remote goes quiet on ends by itself`() {
        play()
        untilLoads(1)
        mpv.load()
        untilPlaying()
        scrub(100.0)
        until("it plays on") { seeksAndPauses().lastOrNull() == "pause false" }
    }

    private fun pickedAudio() = mpv.commands.filter { it.take(2) == listOf("set_property", "aid") }.map { it[2] }

    @Test
    fun `the original language plays unless the viewer picked another for the title`() {
        // Track lists from before the server's own switch are still under way when it asks for it.
        mpv.before = { if (it.take(2) == listOf("set_property", "aid")) mpv.sendTracks() }
        play()
        untilLoads(1)
        mpv.load(*audio, on = mapOf("audio" to 1))
        until("the Japanese track is picked") { pickedAudio() == listOf("2") }
        until("the switch shows") { playback.state.value.audioTracks.any { it.id == 2 && it.selected } }
        settle()
        command("next")
        untilLoads(2)
        mpv.load(*audio, on = mapOf("audio" to 1))
        until("the rule still decides") { pickedAudio() == listOf("2", "2") }
        settle()

        // Switched with a key in mpv.
        mpv.select("audio", 3)
        settle()
        command("source", PlayerCommand(linkId = linkId("B", "ep2")))
        untilLoads(3)
        mpv.load(*audio, on = mapOf("audio" to 1))
        until("the viewer's language is kept") { pickedAudio() == listOf("2", "2", "3") }
        settle()

        // Picked in the web UI, which counts for the title's other episodes.
        command("track", PlayerCommand(type = "audio", id = "1"))
        settle()
        command("prev")
        untilLoads(4)
        mpv.load(*audio, on = mapOf("audio" to 2))
        until("the language is kept for the other episode") { pickedAudio() == listOf("2", "2", "3", "1", "1") }
    }

    @Test
    fun `the user's alang decides until the viewer picks a language`() {
        mpv.properties["alang"] = JsonArray(listOf(JsonPrimitive("hi")))
        play()
        untilLoads(1)
        mpv.load(*audio, on = mapOf("audio" to 1))
        untilPlaying()
        settle()
        assertEquals(emptyList(), pickedAudio())
        mpv.select("audio", 3)
        settle()
        command("next")
        untilLoads(2)
        mpv.load(*audio, on = mapOf("audio" to 1))
        until("the viewer's language wins") { pickedAudio() == listOf("3") }
    }

    @Test
    fun `a slow subtitle holds up nothing`() {
        api.links = { _, _, sub, link -> sub("English"); link("A"); link("B") }
        mpv.silent = { it[0] == "sub-add" }
        play()
        untilLoads(1)
        mpv.load()
        until("the subtitle is being added") { mpv.commands.any { it[0] == "sub-add" } }
        repeat(1000) { mpv.property("time-pos", JsonPrimitive(it.toDouble())) }
        mpv.end("error")
        untilLoads(2)
    }

    @Test
    fun `a command mpv doesn't answer fails like any other`() {
        FakeMpv(sockets.resolve("hung.sock")).use { hung ->
            hung.silent = { true }
            val ipc = MpvIpc.connect(sockets.resolve("hung.sock"), timeoutMs = 50)
            assertFailsWith<MpvError> { runBlocking { ipc.command("get_property", "pause") } }
            ipc.close()
        }
    }

    @Test
    fun `a file that ends before its entry is known counts as failed`() {
        mpv.before = { if (it[0] == "loadfile" && mpv.entry == 1) mpv.end("error", 1) }
        play()
        untilLoads(2)
        assertEquals(listOf("A", "B"), mpv.urls.map(::source))
        // The first file's end again, with the second playing: too late to matter.
        mpv.load()
        untilPlaying()
        mpv.end("error", 1)
        settle()
        assertEquals(2, mpv.urls.size)
    }

    @Test
    fun `expired links are resolved again and the same source goes on`() {
        val gate = CompletableDeferred<Unit>()
        api.links = { call, _, sub, link ->
            sub("Spanish")
            if (call > 1) { link("B"); gate.await() }
            link("A")
            if (call == 1) link("B")
        }
        play()
        untilLoads(1)
        mpv.load(position = 400.0)
        untilPlaying()
        command("sub-add", PlayerCommand(id = subId("Spanish")))
        mpv.property("time-pos", JsonPrimitive(420.0))
        until("the link has played well") { playback.state.value.position == 420.0 && store.linkStats("Prov")["A"]?.successes == 1 }
        later = LinkExpiry.TTL_MS + 1000
        mpv.end("error")
        until("the new list has a link") { playback.currentSet()!!.links.any { it.link.url.contains("/2/B") } }
        settle()
        assertEquals(1, mpv.urls.size, "it waits for the source that was playing")
        gate.complete(Unit)
        untilLoads(2)
        later = 0
        assertEquals("https://cdn.example/ep1/2/A.mp4", mpv.urls.last())
        assertEquals("420.0", mpv.options.last()["start"])
        assertEquals(0, store.linkStats("Prov").getValue("A").failures)
        assertEquals(emptyList(), playback.state.value.failedLinks)
        mpv.load(position = 420.0)
        until("the subtitle is found again") { shownSubtitles() == listOf("Spanish", "Spanish") }
        // The new list is young: its links fail as usual.
        mpv.end("error")
        untilLoads(3)
        assertEquals("https://cdn.example/ep1/2/B.mp4", mpv.urls.last())
        assertEquals(1, store.linkStats("Prov").getValue("A").failures)
    }

    @Test
    fun `a newer list that is there already is used when the playing link has expired`() {
        api.links = { _, _, sub, link -> sub("Spanish"); link("B"); link("A") }
        play()
        until("the list is complete") { links.existing("Prov", "ep1")!!.done }
        command("source", PlayerCommand(linkId = linkId("A")))
        val loads = mpv.started
        mpv.load(position = 400.0)
        mpv.property("time-pos", JsonPrimitive(420.0))
        until("the link has played well") { playback.state.value.position == 420.0 && store.linkStats("Prov")["A"]?.successes == 1 }
        // The sources sheet looks the links up again, and only a subtitle is picked from them.
        links.existing("Prov", "ep1")!!.created -= LinkExpiry.TTL_MS + 1000
        val newer = links.resolve(provider, "ep1")
        until("the newer list is complete") { newer.done }
        command("sub-add", PlayerCommand(id = subId("Spanish")))
        assertEquals(newer, playback.currentSet())
        mpv.end("error")
        untilLoads(loads + 1)
        assertEquals("https://cdn.example/ep1/2/A.mp4", mpv.urls.last())
        assertEquals("420.0", mpv.options.last()["start"])
        assertEquals(0, store.linkStats("Prov").getValue("A").failures)
    }

    @Test
    fun `a newer list without links is no use when the playing link has expired`() {
        api.links = { call, _, _, link -> if (call != 2) link("A") }
        play()
        until("the list is complete") { links.existing("Prov", "ep1")!!.done }
        command("source", PlayerCommand(linkId = linkId("A")))
        val loads = mpv.started
        mpv.load(position = 420.0)
        links.existing("Prov", "ep1")!!.created -= LinkExpiry.TTL_MS + 1000
        val newer = links.resolve(provider, "ep1")
        until("the newer list is complete") { newer.done }
        mpv.end("error")
        untilLoads(loads + 1)
        assertEquals("https://cdn.example/ep1/3/A.mp4", mpv.urls.last())
    }

    @Test
    fun `a link that doesn't start is given up`() {
        silenceMs = 300
        play()
        untilLoads(1)
        // Another one is left, so it isn't waited for as long as the last one is.
        untilLoads(2)
        assertEquals(listOf("A", "B"), mpv.urls.map(::source))
        until("nothing is left") { playback.state.value.status == "error" }
        assertEquals("All links failed", playback.state.value.message)
        // mpv must not start with it after all.
        assertEquals(listOf("stop"), mpv.commands.last { it[0] in setOf("loadfile", "stop") })
        assertTrue(mpv.options.all { it["ytdl"] == "no" })
    }

    @Test
    fun `a file whose host goes silent is opened again where it stood, then given up`() {
        silenceMs = 300
        fun read(bytes: Int, idle: Boolean = false) {
            mpv.properties["demuxer-cache-state"] = JsonObject(mapOf("total-bytes" to JsonPrimitive(bytes), "idle" to JsonPrimitive(idle)))
        }
        read(1)
        play()
        untilLoads(1)
        mpv.load(position = 100.0)
        mpv.property("time-pos", JsonPrimitive(120.0))

        // Paused, still reading slowly, or with nothing more to read: none of them is a silent host.
        mpv.property("pause", JsonPrimitive(true))
        mpv.property("core-idle", JsonPrimitive(true))
        runBlocking { delay(600) }
        mpv.property("pause", JsonPrimitive(false))
        runBlocking { repeat(30) { read(it + 2); delay(20) } }
        read(100, idle = true)
        runBlocking { delay(600) }
        assertEquals(1, mpv.urls.size)

        read(100)
        untilLoads(2)
        assertEquals(listOf("A", "A"), mpv.urls.map(::source))
        assertEquals("120.0", mpv.options.last()["start"])
        assertEquals(0, store.linkStats("Prov").getValue("A").failures)
        // Silent again right away.
        mpv.load(position = 121.0)
        untilLoads(3)
        assertEquals("B", source(mpv.urls.last()))
        assertEquals("121.0", mpv.options.last()["start"])
        assertEquals(1, store.linkStats("Prov").getValue("A").failures)
    }

    @Test
    fun `a long search for a place in the file isn't taken for a silent host`() {
        silenceMs = 300
        mpv.properties["demuxer-cache-state"] = JsonObject(mapOf("total-bytes" to JsonPrimitive(1), "debug-seeking" to JsonPrimitive(600.0)))
        play()
        untilLoads(1)
        mpv.load(position = 100.0)
        mpv.property("core-idle", JsonPrimitive(true))
        runBlocking { delay(600) }
        assertEquals(1, mpv.urls.size)
        // It isn't waited for without end, though.
        untilLoads(2)
    }

    @Test
    fun `a source picked while the host is silent isn't given up along with it`() {
        silenceMs = 500
        mpv.properties["demuxer-cache-state"] = JsonObject(mapOf("total-bytes" to JsonPrimitive(1)))
        // Reading its playlist ahead takes longer than the other link's host may stay silent.
        LocalServer { ex -> Thread.sleep(1200); ex.respond(200, "#EXTM3U") }.use { server ->
            val slow = listOf("one", "two").map { "${server.url}/$it.m3u8" }
            api.links = { _, _, _, link -> link("A"); link("B"); slow.forEach { link(it) } }
            play()
            untilLoads(1)
            for ((i, url) in slow.withIndex()) {
                mpv.load(position = 100.0)
                // Only one that has played for a while is opened again.
                if (i > 0) mpv.property("time-pos", JsonPrimitive(120.0))
                mpv.property("core-idle", JsonPrimitive(true))
                settle()
                command("source", PlayerCommand(linkId = linkId(url)))
                mpv.property("core-idle", JsonPrimitive(false))
                untilLoads(i + 2)
            }
            settle()
            assertEquals(listOf("A", "one.m3u8", "two.m3u8"), mpv.urls.map(::source))
        }
    }

    @Test
    fun `a silent source picked while the video is paused doesn't set the last file going`() {
        val client = app.baseClient
        app.baseClient = client.newBuilder().readTimeout(300, TimeUnit.MILLISECONDS).build()
        try {
            LocalServer { Thread.sleep(1500) }.use { server ->
                val dead = "${server.url}/dead.m3u8"
                api.links = { _, _, _, link -> link("A"); link("B"); link(dead) }
                play()
                untilLoads(1)
                mpv.load()
                mpv.property("pause", JsonPrimitive(true))
                until("it's paused") { playback.state.value.status == "paused" }
                command("source", PlayerCommand(linkId = linkId(dead)))
                untilLoads(2)
                val steps = mpv.commands.mapNotNull {
                    when {
                        it[0] == "loadfile" -> source(it[1])
                        it[0] == "stop" || it.take(2) == listOf("set_property", "pause") -> it.last()
                        else -> null
                    }
                }
                assertEquals(listOf("stop", "false", "A", "stop", "false", "B"), steps)
            }
        } finally {
            app.baseClient = client
        }
    }

    @Test
    fun `the subtitle track chosen in the file is found again among others in its language`() {
        val signs = FakeTrack("sub", 1, "eng", title = "Signs")
        val full = FakeTrack("sub", 2, "eng", title = "Full")
        api.links = { _, _, _, link -> link("A"); link("B"); link("C") }
        play()
        untilLoads(1)
        mpv.load(signs, full, on = mapOf("sub" to 1))
        until("the tracks are known") { playback.state.value.subTracks.size == 2 }
        settle()
        command("track", PlayerCommand(type = "sub", id = "2"))
        fun picked() = mpv.commands.filter { it.take(2) == listOf("set_property", "sid") }.map { it[2] }
        mpv.end("error")
        untilLoads(2)
        // The other link's file has them the other way round.
        mpv.load(full.copy(id = 1), signs.copy(id = 2), on = mapOf("sub" to 2))
        until("the same subtitle shows") { picked() == listOf("2", "1") }
        settle()
        mpv.end("error")
        untilLoads(3)
        // Only the language is left to go by.
        mpv.load(FakeTrack("sub", 1, "spa"), FakeTrack("sub", 2, "eng"), on = mapOf("sub" to 1))
        until("one in its language shows") { picked() == listOf("2", "1", "2") }
        settle()

        // Without a name or a language, it's the same track of the same file.
        val bare = arrayOf(FakeTrack("sub", 1, null), FakeTrack("sub", 2, null))
        command("source", PlayerCommand(linkId = linkId("A")))
        mpv.load(*bare, on = mapOf("sub" to 1))
        settle()
        command("track", PlayerCommand(type = "sub", id = "2"))
        command("source", PlayerCommand(linkId = linkId("A")))
        mpv.load(*bare, on = mapOf("sub" to 1))
        until("the second track shows again") { picked().takeLast(2) == listOf("2", "2") && picked().size == 5 }
    }

    @Test
    fun `a source picked while mpv is starting plays`() {
        val gate = CompletableDeferred<Unit>()
        starting = { gate.await() }
        val playing = scope.launch { playback.play(PlayRequest("Prov", "https://prov.example/show", "ep1")) }
        until("the links are there") { links.existing("Prov", "ep1")?.done == true && playback.currentSet() != null }
        command("source", PlayerCommand(linkId = linkId("B")))
        assertEquals(0, mpv.urls.size)
        gate.complete(Unit)
        runBlocking { withTimeout(30_000) { playing.join() } }
        settle()
        assertEquals(listOf("B"), mpv.urls.map(::source))
    }

    @Test
    fun `a source picked after mpv failed to start has it started again`() {
        var starts = 0
        starting = { if (starts++ == 0) throw MpvError("mpv didn't start") }
        play()
        assertEquals("error", playback.state.value.status)
        until("the list is complete") { links.existing("Prov", "ep1")!!.done }
        command("source", PlayerCommand(linkId = linkId("B")))
        settle()
        assertEquals(listOf("B"), mpv.urls.map(::source))
    }

    @Test
    fun `a subtitle picked while mpv isn't there goes along with the source`() {
        api.links = { _, _, sub, link -> sub("English"); sub("Spanish"); link("A"); link("B") }
        var starts = 0
        starting = { if (starts++ == 0) throw MpvError("mpv didn't start") }
        play()
        until("the list is complete") { links.existing("Prov", "ep1")!!.done }
        command("sub-add", PlayerCommand(id = subId("Spanish")))
        command("source", PlayerCommand(linkId = linkId("B")))
        mpv.load()
        until("a subtitle shows") { shownSubtitles().isNotEmpty() }
        settle()
        assertEquals(listOf("Spanish"), shownSubtitles())
    }

    @Test
    fun `a source picked while mpv ends the last file plays`() {
        val stopped = CountDownLatch(1)
        mpv.before = { if (it[0] == "stop") stopped.await() }
        val playing = scope.launch { playback.play(PlayRequest("Prov", "https://prov.example/show", "ep1")) }
        until("mpv is told to stop") { mpv.commands.any { it[0] == "stop" } && links.existing("Prov", "ep1")!!.done }
        val picked = scope.launch { playback.command("source", PlayerCommand(linkId = linkId("B"))) }
        until("the source is picked") { playback.state.value.link?.source == "B" }
        stopped.countDown()
        runBlocking { withTimeout(30_000) { playing.join(); picked.join() } }
        settle()
        assertEquals(listOf("B"), mpv.urls.map(::source))
    }

    @Test
    fun `a source picked by hand plays, also when the video was paused`() {
        play()
        untilLoads(1)
        mpv.load()
        mpv.property("pause", JsonPrimitive(true))
        until("it's paused") { playback.state.value.status == "paused" }
        command("source", PlayerCommand(linkId = linkId("B")))
        val sent = mpv.commands.toList()
        // Not before the new file is ready to load, or the old one would play on for a moment.
        assertEquals(listOf("set_property", "pause", "false"), sent[sent.indexOfLast { it[0] == "loadfile" } - 1])
    }

    @Test
    fun `a link picked from an old list is looked up again when it doesn't play`() {
        play()
        untilLoads(1)
        mpv.load()
        untilPlaying()
        later = LinkExpiry.TTL_MS + 1000
        command("source", PlayerCommand(linkId = linkId("B")))
        mpv.end("error")
        untilLoads(3)
        later = 0
        assertEquals(listOf("https://cdn.example/ep1/1/B.mp4", "https://cdn.example/ep1/2/B.mp4"), mpv.urls.drop(1))
        assertEquals(0, store.linkStats("Prov")["B"]?.failures ?: 0)
    }

    @Test
    fun `the title asked for last plays, and none after stop`() {
        val gates = mapOf("first" to CompletableDeferred<Unit>(), "stopped" to CompletableDeferred())
        val waiting = CopyOnWriteArrayList<String>()
        api.beforeTitle = { url -> gates[url.substringAfterLast('/')]?.let { waiting += url.substringAfterLast('/'); it.await() } }
        fun ask(name: String) = scope.launch { playback.play(PlayRequest("Prov", "https://prov.example/$name", "ep1")) }.also { until("$name is being looked up") { name in waiting } }
        val first = ask("first")
        play()
        untilLoads(1)
        gates.getValue("first").complete(Unit)
        runBlocking { withTimeout(30_000) { first.join() } }
        settle()
        assertEquals("https://prov.example/show", playback.state.value.url)

        val stopped = ask("stopped")
        command("stop")
        gates.getValue("stopped").complete(Unit)
        runBlocking { withTimeout(30_000) { stopped.join() } }
        settle()
        assertEquals("idle", playback.state.value.status)
        assertEquals(1, mpv.urls.size)
    }

    @Test
    fun `a live stream starts at the live edge`() {
        store.saveProgress("Prov", "https://prov.example/live", "live", null, 300.0, 1000.0, false)
        play("https://prov.example/live", "live")
        untilLoads(1)
        assertNull(mpv.options.single()["start"])
    }
}
