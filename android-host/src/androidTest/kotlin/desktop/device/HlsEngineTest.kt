package desktop.device

import android.media.MediaFormat
import androidx.media3.inspector.MediaExtractorCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import desktop.device.download.DevicePartials
import desktop.device.download.HlsEngine
import desktop.download.EngineRequest
import desktop.download.Outcome
import desktop.download.sniffContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Streams from `assets/hls` (see `make.sh` there) as [HlsEngine] saves them. */
@RunWith(AndroidJUnit4::class)
class HlsEngineTest {
    private val site = MockWebServer()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val dir = File(context.cacheDir, "hls").apply { deleteRecursively(); mkdirs() }
    private val asked = CopyOnWriteArrayList<String>()
    /** Answers instead of the file, when it has one. */
    @Volatile private var instead: (String) -> MockResponse? = { null }

    @Before fun open() {
        site.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath.removePrefix("/")
                asked += path
                if (request.headers["X-Key"] != "secret") return MockResponse(code = 401)
                instead(path)?.let { return it }
                val bytes = try { assets.open("hls/$path").use { it.readBytes() } } catch (_: IOException) { return MockResponse(code = 404) }
                val (from, to) = request.headers["Range"]?.removePrefix("bytes=")?.split('-')?.map { it.toInt() } ?: return MockResponse.Builder().body(Buffer().write(bytes)).build()
                return MockResponse.Builder().code(206).setHeader("Content-Range", "bytes $from-$to/${bytes.size}").body(Buffer().write(bytes, from, to - from + 1)).build()
            }
        }
        site.start()
    }

    @After fun close() {
        site.close()
        dir.deleteRecursively()
    }

    private val engine = HlsEngine({ OkHttpClient() }, waitsMs = listOf(1, 1, 1))
    private fun request(stream: String) = EngineRequest(site.url("/$stream/index.m3u8").toString(), mapOf("X-Key" to "secret"), dir, "ab12", 3)
    private fun download(stream: String) = runBlocking { withTimeout(30_000) { engine.download(request(stream)) {} } }
    private fun saved(stream: String): File = download(stream).let { assertIs<Outcome.Success>(it, it.message).file }

    private class Track(val type: String, val samples: Int, val from: Long, val to: Long, val language: String?)

    /** The tracks as the player reads them, the picture first. (Android 8's own extractor doesn't see that sound starts later.) Times in ms. */
    private fun tracks(file: File): List<Track> {
        val count = MediaExtractorCompat(context).run { setDataSource(file.path); trackCount.also { release() } }
        return (0 until count).map { t ->
            val x = MediaExtractorCompat(context).apply { setDataSource(file.path); selectTrack(t) }
            val times = generateSequence { x.sampleTime.takeIf { it >= 0 }?.also { x.advance() } }.toList()
            val format = x.getTrackFormat(t)
            x.release()
            Track(format.getString(MediaFormat.KEY_MIME)!!, times.size, times.min() / 1000, times.max() / 1000, format.getString(MediaFormat.KEY_LANGUAGE))
        }.sortedByDescending { it.type }
    }

    private fun checkTracks(file: File, frames: Int, sounds: Int, ms: Int): List<Track> {
        assertEquals("ab12.whole.mp4", file.name)
        assertEquals("mp4", sniffContainer(file))
        assertEquals(listOf(file.name), dir.list()!!.toList(), "nothing is left beside it")
        val (picture, sound) = tracks(file).also { assertEquals(listOf("video/avc", "audio/mp4a-latm"), it.map { t -> t.type }) }
        // The last picture of a TS gets lost.
        assertTrue(picture.samples in frames - 2..frames, "${picture.samples} pictures")
        assertTrue(sound.samples in sounds - 3..sounds, "${sound.samples} sounds")
        assertTrue(picture.to in ms - 200..ms + 100, "ends at ${picture.to}")
        return listOf(picture, sound)
    }

    @Test fun putsAStreamIntoOneMp4() {
        checkTracks(saved("ts"), 96, 174, 4000)
    }

    @Test fun joinsPictureAndSoundThatComeSeparately() {
        val (picture, sound) = checkTracks(saved("apart"), 96, 131, 4000)
        assertTrue(sound.from - picture.from in 380..410, "the sound starts ${sound.from - picture.from} ms after the picture")
        assertEquals("en", sound.language)
        assertTrue("apart/none.m3u8" !in asked, "only the best picture is fetched")
    }

    @Test fun takesBareAacAsTheSound() {
        assertTrue(checkTracks(saved("packed"), 96, 175, 4000)[1].from < 100)
    }

    @Test fun goesOnAfterABreakInTheTimes() {
        checkTracks(saved("break"), 96, 176, 4000)
    }

    @Test fun readsSegmentsThatAreRangesOfOneFile() {
        checkTracks(saved("ranges"), 72, 132, 3000)
    }

    @Test fun takesTheRangesFromAHostThatSendsOnlyWholeFiles() {
        instead = { path -> if (path.endsWith(".m4s")) MockResponse.Builder().body(Buffer().write(assets.open("hls/$path").use { it.readBytes() })).build() else null }
        checkTracks(saved("ranges"), 72, 132, 3000)
    }

    @Test fun downloadsTogetherFetchNoMoreSegmentsThanOneMay() = runBlocking {
        val now = AtomicInteger()
        val most = AtomicInteger()
        instead = { path ->
            if (path.endsWith(".ts")) {
                most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
                Thread.sleep(150)
                now.decrementAndGet()
            }
            null
        }
        val all = List(3) { n -> async(Dispatchers.Default) { withTimeout(30_000) { engine.download(request("ts").copy(baseName = "cd$n")) {} } } }.awaitAll()
        all.forEach { assertIs<Outcome.Success>(it, it.message) }
        assertEquals(all.map { (it as Outcome.Success).file.length() }.distinct().size, 1)
        assertTrue(most.get() in 2..4, "$most at once")
    }

    @Test fun keepsAStreamItsMp4CannotHold() {
        val file = saved("ac3")
        assertEquals("ab12.whole.ts", file.name)
        assertEquals((0..2).sumOf { assets.open("hls/ac3/$it.ts").use { s -> s.readBytes().size } }.toLong(), file.length())
    }

    @Test fun refusesWhatItCannotSaveBeforeFetchingIt() {
        val refused = assertIs<Outcome.Invalid>(download("eac3"))
        assertTrue("E-AC-3" in refused.message, refused.message)
        assertEquals(1, asked.count { "eac3/index" in it && it.endsWith(".m4s") } + asked.count { it == "eac3/0.m4s" }, "$asked")
        instead = { MockResponse(body = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1,\n0.ts\n") }
        assertTrue("Live" in assertIs<Outcome.Invalid>(download("ts")).message)
        instead = { MockResponse(body = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",KEYFORMAT=\"com.apple.streamingkeydelivery\"\n#EXTINF:1,\n0.ts\n#EXT-X-ENDLIST\n") }
        assertIs<Outcome.Invalid>(download("ts"))
    }

    @Test fun goesOnWithTheSegmentsItHas() {
        // Refused only once the others are here: it would end the run before they are.
        instead = { path ->
            if (path == "ts/3.ts") { while (!File(dir, "ab12.v00001").exists() || !File(dir, "ab12.v00002").exists()) Thread.sleep(5); MockResponse(code = 503) } else null
        }
        assertIs<Outcome.Partial>(download("ts"))
        assertTrue(DevicePartials.resumable(dir, "ab12") > 0)
        instead = { null }
        asked.clear()
        checkTracks(saved("ts"), 96, 174, 4000)
        assertEquals(listOf("ts/0.ts", "ts/3.ts"), asked.filter { it.endsWith(".ts") }.sorted(), "one is compared, one was missing")
    }

    @Test fun startsOverWhenTheStreamIsAnotherOne() {
        instead = { path -> MockResponse(code = 404).takeIf { path == "ts/3.ts" } }
        assertEquals(false, assertIs<Outcome.Failed>(download("ts")).transient)
        // As many segments of the same length, but not the same.
        instead = { path -> if (path == "ts/0.ts") MockResponse.Builder().body(Buffer().write(assets.open("hls/ac3/0.ts").use { it.readBytes() })).build() else null }
        asked.clear()
        download("ts")
        assertEquals(setOf("ts/0.ts", "ts/1.ts", "ts/2.ts", "ts/3.ts"), asked.filter { it.endsWith(".ts") }.toSet())
    }

    @Test fun fetchesThePictureWithItsSound() {
        runBlocking { withTimeout(30_000) { assertIs<Outcome.Success>(engine.download(request("apart").copy(connections = 1)) {}) } }
        assertEquals(listOf("v0", "a0", "v1", "a1", "v2", "a2", "v3", "a3"), asked.filter { it.endsWith(".m4s") }.map { it.substringAfter('/').substringBefore('.') })
    }

    @Test fun stopsEarlyWithoutRoomForTheVideoBesideItsSegments() = runBlocking<Unit> {
        // The stream has 47 KB: they fit once, but not a second time.
        var room = 60_000L
        val tight = HlsEngine({ OkHttpClient() }, waitsMs = listOf(1), space = { room - dir.listFiles()!!.sumOf { it.length() } })
        val outcome = withTimeout(30_000) { tight.download(request("ts")) {} }
        assertTrue("Not enough disk space: " in assertIs<Outcome.NoSpace>(outcome).message, outcome.message)
        assertEquals(listOf("ts/0.ts"), asked.filter { it.endsWith(".ts") }, "the first tells")
        // With room for both it goes on.
        room = 110_000
        assertIs<Outcome.Success>(withTimeout(30_000) { tight.download(request("ts")) {} })
    }

    @Test fun goesOnWhenWhatIsHereAlreadyLeavesRoomForTheRest() = runBlocking<Unit> {
        // Room for the stream twice, which is what it takes. What the first run left has its part of that already.
        val whole = (0..3).sumOf { assets.open("hls/ts/$it.ts").use { s -> s.readBytes().size } }
        val room = whole * 2L + 1_000
        val tight = HlsEngine({ OkHttpClient() }, waitsMs = listOf(1), space = { room - dir.listFiles()!!.sumOf { it.length() } })
        instead = { path -> MockResponse(code = 503).takeIf { path == "ts/3.ts" } }
        val first = withTimeout(30_000) { tight.download(request("ts").copy(connections = 1)) {} }
        assertIs<Outcome.Partial>(first, first.message)
        instead = { null }
        val again = withTimeout(30_000) { tight.download(request("ts").copy(connections = 1)) {} }
        assertIs<Outcome.Success>(again, again.message)
    }

    @Test fun waitsForAProxyThatDecryptsAWholeSegmentFirst() = runBlocking {
        instead = { path -> if (path.endsWith(".ts")) Thread.sleep(2_500); null }
        val hasty = HlsEngine({ OkHttpClient.Builder().readTimeout(1, java.util.concurrent.TimeUnit.SECONDS).build() }, waitsMs = emptyList())
        assertIs<Outcome.Success>(withTimeout(30_000) { hasty.download(request("ts")) {} })
        assertEquals(4, asked.count { it.endsWith(".ts") }, "nothing is asked for twice")
    }

    @Test fun aStopLeavesOnlyWholeSegments() = runBlocking {
        instead = { path -> if (path == "ts/2.ts") MockResponse.Builder().body("x".repeat(9000)).throttleBody(1000, 20, java.util.concurrent.TimeUnit.SECONDS).build() else null }
        val job = launch(Dispatchers.Default) { engine.download(request("ts")) {} }
        withTimeout(10_000) { while ("ts/3.ts" !in asked || dir.list()!!.count { ".v0" in it && !it.endsWith(".tmp") } < 3) delay(20) }
        withTimeout(2_000) { job.cancelAndJoin() }
        assertEquals(setOf("ab12.hls", "ab12.v00000", "ab12.v00001", "ab12.v00003"), dir.list()!!.toSet())
    }
}
