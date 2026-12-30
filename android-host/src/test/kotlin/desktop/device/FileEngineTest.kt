package desktop.device

import desktop.device.download.DevicePartials
import desktop.device.download.FileEngine
import desktop.device.download.Meter
import desktop.device.download.Turns
import desktop.download.EngineRequest
import desktop.download.Outcome
import desktop.download.ToolProgress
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
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FileEngineTest {
    private val site = MockWebServer()
    private val dir = createTempDirectory().toFile()
    private val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
    private val asked = CopyOnWriteArrayList<String?>()
    private val seen = CopyOnWriteArrayList<ToolProgress>()

    /** An MP4 as far as its first bytes tell. */
    private fun film(seed: Int, size: Int = 900_000) = Random(seed).nextBytes(size).also { byteArrayOf(0, 0, 0, 32, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()).copyInto(it) }

    /** What the host answers to a request for the bytes from a position on, null without one. */
    private var host: (Int?, RecordedRequest) -> MockResponse = { _, _ -> MockResponse(code = 500) }

    @Before fun open() {
        site.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.headers["Range"]
                return host(request.headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt(), request)
            }
        }
        site.start()
    }

    @After fun close() {
        site.close()
        dir.deleteRecursively()
    }

    private fun whole(film: ByteArray, from: Int?) = MockResponse.Builder().apply {
        if (from == null) body(Buffer().write(film))
        else if (from >= film.size) code(416)
        else code(206).setHeader("Content-Range", "bytes $from-${film.size - 1}/${film.size}").body(Buffer().write(film, from, film.size - from))
    }

    private fun MockResponse.Builder.cut() = onResponseBody(SocketEffect.CloseSocket()).build()

    private val engine = FileEngine({ http }, waitsMs = listOf(1, 1))
    private val request get() = EngineRequest(site.url("/film").toString(), mapOf("X-Key" to "secret"), dir, "ab12", 4)
    private fun download() = runBlocking { withTimeout(20_000) { engine.download(request) { seen += it } } }
    private fun names() = dir.list()!!.toSet()

    @Test fun savesAFileWithTheHeadersOfItsLink() {
        val film = film(1)
        host = { from, r -> if (r.headers["X-Key"] == "secret") whole(film, from).build() else MockResponse(code = 403) }
        val video = assertIs<Outcome.Success>(download()).file
        assertEquals("ab12.whole.mp4", video.name)
        assertContentEquals(film, video.readBytes())
        assertEquals(setOf(video.name), names())
        // The database didn't learn of it: the next run just takes it.
        val before = asked.size
        assertEquals(video, assertIs<Outcome.Success>(download()).file)
        assertEquals(before, asked.size)
    }

    @Test fun goesOnWhereTheHostCutItOff() {
        val film = film(2, 6_000_000)
        host = { from, _ -> whole(film, from).run { if (asked.size < 3) cut() else build() } }
        assertContentEquals(film, assertIs<Outcome.Success>(download()).file.readBytes())
        assertEquals(null, asked[0])
        assertTrue(asked.drop(1).all { it != null && it != "bytes=0-" }, "$asked")
    }

    @Test fun twoFilesTakeTurnsWhileAVideoPlays() = runBlocking {
        val films = listOf(film(10, 11_000_000), film(11, 9_000_000))
        host = { from, r -> whole(films[r.url.queryParameter("n")!!.toInt()], from).build() }
        val engine = FileEngine({ http }, waitsMs = listOf(1, 1), turns = Turns { true })
        val saved = films.indices.map { n ->
            async(Dispatchers.Default) { withTimeout(20_000) { engine.download(request.copy(url = site.url("/film?n=$n").toString(), baseName = "ab$n")) {} } }
        }.awaitAll()
        films.forEachIndexed { n, film -> assertContentEquals(film, assertIs<Outcome.Success>(saved[n]).file.readBytes()) }
    }

    @Test fun startsOverWhenThereIsAnotherFileNow() {
        val old = film(3)
        for (new in listOf(film(4), film(5, 800_000))) {
            dir.listFiles()!!.forEach { it.delete() }
            File(dir, "ab12.download").writeBytes(old.copyOf(400_000))
            File(dir, "ab12.size").writeText("${old.size}")
            host = { from, _ -> whole(new, from).build() }
            assertContentEquals(new, assertIs<Outcome.Success>(download()).file.readBytes())
        }
    }

    @Test fun startsOverWithAHostThatSendsNoParts() {
        val film = film(6)
        File(dir, "ab12.download").writeBytes(film.copyOf(400_000))
        host = { _, _ -> whole(film, null).build() }
        assertContentEquals(film, assertIs<Outcome.Success>(download()).file.readBytes())
    }

    @Test fun aPageInsteadOfTheRestCostsNothingOfWhatIsHere() {
        val film = film(7)
        File(dir, "ab12.download").writeBytes(film.copyOf(400_000))
        host = { _, _ -> MockResponse(body = "<!DOCTYPE html><p>Too many requests") }
        assertTrue(assertIs<Outcome.Failed>(download()).tryNext)
        assertEquals(400_000, DevicePartials.resumable(dir, "ab12"))
        host = { from, _ -> whole(film, from).build() }
        assertContentEquals(film, assertIs<Outcome.Success>(download()).file.readBytes())
    }

    @Test fun tellsWhatIsWorthAnotherTry() {
        host = { _, _ -> MockResponse(body = "<html>gone</html>") }
        assertIs<Outcome.Invalid>(download())
        host = { _, _ -> MockResponse(body = "nope") }
        assertIs<Outcome.Invalid>(download())
        for ((code, tries, transient) in listOf(Triple(404, 1, false), Triple(403, 1, false), Triple(503, 3, true), Triple(429, 3, true))) {
            asked.clear()
            host = { _, _ -> MockResponse(code = code) }
            assertEquals(transient, assertIs<Outcome.Failed>(download()).transient, "$code")
            assertEquals(tries, asked.size, "$code")
        }
        val film = film(8, 3_000_000)
        host = { from, _ -> if (from == null) whole(film, null).cut() else MockResponse(code = 503) }
        assertIs<Outcome.Partial>(download())
        assertTrue(DevicePartials.resumable(dir, "ab12") > 0)
    }

    @Test fun aStopEndsAReadThatWaitsForTheHost() = runBlocking {
        val film = film(9)
        host = { from, _ -> whole(film, from).throttleBody(200_000, 30, TimeUnit.SECONDS).build() }
        val job = launch(Dispatchers.Default) { engine.download(request) {} }
        withTimeout(10_000) { while (DevicePartials.resumable(dir, "ab12") == 0L) delay(20) }
        withTimeout(2_000) { job.cancelAndJoin() }
        host = { from, _ -> whole(film, from).build() }
        assertContentEquals(film, assertIs<Outcome.Success>(download()).file.readBytes())
        assertTrue(asked.last() != null, "it went on")
    }

    @Test fun onlyWhatANextRunCanUseCounts() {
        mapOf("ab12.v00001" to 10, "ab12.a00001" to 5, "ab12.v00002.tmp" to 100, "ab12.video.tmp" to 100, "ab12.hls" to 100, "ab12.hv0" to 100, "cd34.v00001" to 100)
            .forEach { (name, size) -> File(dir, name).writeBytes(ByteArray(size)) }
        assertEquals(15, DevicePartials.resumable(dir, "ab12"))
        File(dir, "ab12.whole.mp4").writeBytes(ByteArray(7))
        assertEquals(7, DevicePartials.resumable(dir, "ab12"))
    }

    @Test fun reportsSpeedAndTimeLeft() {
        var now = 0L
        val meter = Meter({ seen += it }) { now }
        meter.add(1000, 1000, 100_000)
        assertEquals(0, seen.size, "not more than twice a second")
        now = 1000
        meter.add(1000, 2000, 100_000)
        assertEquals(ToolProgress(2000, 100_000, 2000, 49), seen.single())
        now = 2000
        meter.add(2000, 4000, 0)
        assertEquals(null, seen.last().eta)
    }
}
