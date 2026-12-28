package desktop

import desktop.auth.Auth
import desktop.auth.LocalBackend
import desktop.links.AudioConverter
import desktop.links.FragmentedMp4
import desktop.links.StreamProxy
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AudioConverterTest {
    // ---- a small MP4 writer ----------------------------------------------------------------------------------------

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { a, b -> a + b }
        return ByteBuffer.allocate(8).putInt(body.size + 8).put(type.toByteArray()).array() + body
    }

    private fun ints(vararg v: Int): ByteArray = ByteBuffer.allocate(v.size * 4).apply { v.forEach(::putInt) }.array()

    private fun trak(id: Int, scale: Int, vararg edits: Pair<Int, Int>) = box("trak",
        box("tkhd", ints(0, 0, 0, id)),
        box("edts", box("elst", ints(0, edits.size), edits.map { (d, m) -> ints(d, m, 0x10000) }.fold(ByteArray(0)) { a, b -> a + b })),
        box("mdia", box("mdhd", ints(0, 0, 0, scale))),
    )

    private fun traf(id: Int, time: Long) = box("traf",
        box("tfhd", ints(0, id)), box("tfdt", ints(1 shl 24), ByteBuffer.allocate(8).putLong(time).array()))

    private fun all(mp4: FragmentedMp4): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) out.write(mp4.next() ?: break)
        return out.toByteArray()
    }

    /** Decode times of every fragment, by track. */
    private fun times(b: ByteArray): Map<Int, List<Long>> {
        val out = HashMap<Int, MutableList<Long>>()
        val buf = ByteBuffer.wrap(b)
        var id = 0
        fun walk(from: Int, to: Int) {
            var p = from
            while (p + 8 <= to) {
                val size = buf.getInt(p)
                when (String(b, p + 4, 4)) {
                    "moof", "traf" -> walk(p + 8, p + size)
                    "tfhd" -> id = buf.getInt(p + 12)
                    "tfdt" -> out.getOrPut(id) { ArrayList() }.add(buf.getLong(p + 12))
                }
                p += size
            }
        }
        walk(0, b.size)
        return out
    }

    @Test
    fun movesEditListsIntoFragmentTimes() {
        // Track 1 starts 1.5 s in and shows media time 100 first; track 2 has only an empty edit of 2 s.
        val media = ByteArray(700_000) { it.toByte() }
        val file = box("ftyp", ints(1)) +
            box("moov", box("mvhd", ints(0, 0, 0, 1000)), trak(1, 16000, 1500 to -1, 0 to 100), trak(2, 48000, 2000 to -1)) +
            box("moof", traf(1, 0), traf(2, 0)) + box("mdat", media) +
            box("moof", traf(1, 16000), traf(2, 48000)) + box("mdat", media) + box("mfra", ints(1))
        val mp4 = FragmentedMp4(ByteArrayInputStream(file))
        val header = mp4.next()!!
        assertTrue("moov" in String(header, Charsets.ISO_8859_1) && "edts" !in String(header, Charsets.ISO_8859_1))
        val rest = all(mp4)
        assertEquals(mapOf(1 to listOf(23_900L, 39_900L), 2 to listOf(96_000L, 144_000L)), times(rest).toMap())
        assertEquals(file.size, header.size + rest.size + 12, "everything but the index is passed on")
        assertContentEquals(media, rest.copyOfRange(rest.size - media.size, rest.size))
    }

    @Test
    fun refusesBrokenBoxes() {
        assertFailsWith<java.io.IOException> { FragmentedMp4(ByteArrayInputStream(ints(4) + "moov".toByteArray())).next() }
        assertFailsWith<java.io.IOException> { FragmentedMp4(ByteArrayInputStream(ints(900) + "moov".toByteArray() + ints(1))).next() }
        assertEquals(null, FragmentedMp4(ByteArrayInputStream(ByteArray(0))).next())
    }

    @Test
    fun takesOnlyProxiedStreams() = runBlocking<Unit> {
        val converter = AudioConverter("ffmpeg", 1)
        for (bad in listOf("http://10.0.0.1/a.mkv", "/api/status", "/proxy/a", "/proxy/a/../../x", "/proxy/a/b?x=1", "file:/etc/passwd", "-i"))
            assertFailsWith<IllegalArgumentException>(bad) { converter.info(bad) }
        assertFailsWith<AudioConverter.Unavailable> { AudioConverter("/nowhere/ffmpeg", 1).info("/proxy/a/b") }
    }

    @Test
    fun givesUpOnAFileThatTakesTooLongToRead() = runBlocking<Unit> {
        assumeTrue(File("/bin/sh").canExecute(), "needs sh")
        val dir = kotlin.io.path.createTempDirectory("convert").toFile()
        try {
            File(dir, "ffprobe").apply { writeText("#!/bin/sh\nexec sleep 30\n"); setExecutable(true) }
            val converter = AudioConverter(File(dir, "ffmpeg").path, 1, probeTimeoutMs = 300)
            val began = System.nanoTime()
            val error = assertFailsWith<AudioConverter.Unavailable> { converter.info("/proxy/a/b") }
            assertEquals("Reading the file took too long", error.message)
            assertTrue(System.nanoTime() - began < TimeUnit.SECONDS.toNanos(10), "it waited for ffprobe to end by itself")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tellsAPicturesRange() = runBlocking<Unit> {
        assumeTrue(File("/bin/sh").canExecute(), "needs sh")
        val dir = kotlin.io.path.createTempDirectory("convert").toFile()
        try {
            suspend fun range(video: String): String? {
                val json = """{"streams":[{"codec_type":"video"$video}],"format":{"duration":"5"}}"""
                File(dir, "ffprobe").apply { writeText("#!/bin/sh\necho '$json'\n"); setExecutable(true) }
                return AudioConverter(File(dir, "ffmpeg").path, 1).info("/proxy/a/b").videoRange
            }
            assertEquals(null, range(""","color_transfer":"bt709""""))
            assertEquals("HDR10", range(""","color_transfer":"smpte2084""""))
            assertEquals("HLG", range(""","color_transfer":"arib-std-b67""""))
            assertEquals("DOLBY_VISION", range(""","codec_tag_string":"dvh1","color_transfer":"smpte2084""""))
            assertEquals("DOLBY_VISION", range(""","side_data_list":[{"side_data_type":"DOVI configuration record"}]"""))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- with ffmpeg -----------------------------------------------------------------------------------------------

    private fun run(vararg command: String): String {
        val p = ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val text = p.inputStream.readBytes().decodeToString()
        p.waitFor()
        return text
    }

    private fun hasFfmpeg() = runCatching { ProcessBuilder("ffmpeg", "-version").start().waitFor(5, TimeUnit.SECONDS) }.getOrDefault(false) &&
        runCatching { ProcessBuilder("ffprobe", "-version").start().waitFor(5, TimeUnit.SECONDS) }.getOrDefault(false)

    private fun starts(file: File, stream: String) =
        run("ffprobe", "-v", "error", "-select_streams", stream, "-show_entries", "packet=pts_time", "-of", "csv=p=0", file.path)
            .lines().mapNotNull { it.trim(',').toDoubleOrNull() }.min()

    @Test
    fun convertsDolbyFromAnyPointAtItsOwnTime() = runBlocking {
        assumeTrue(hasFfmpeg(), "ffmpeg isn't installed")
        val dir = kotlin.io.path.createTempDirectory("convert").toFile()
        val port = ServerSocket(0).use { it.localPort }
        val source = File(dir, "in.mkv")
        // A keyframe every 2 s, reordered frames, and two Dolby tracks.
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=s=160x90:r=24:d=20", "-f", "lavfi", "-i", "sine=d=20", "-map", "0", "-map", "1", "-map", "1",
            "-c:v", "mpeg4", "-bf", "2", "-g", "48", "-c:a:0", "eac3", "-c:a:1", "ac3", "-metadata:s:a:0", "language=hin", "-metadata:s:a:1", "language=eng",
            "-disposition:a:1", "default", source.path)
        // The same with times that start at 5 s, as in a part cut out of a longer file.
        run("ffmpeg", "-v", "error", "-i", source.path, "-map", "0", "-c", "copy", "-output_ts_offset", "5", File(dir, "late.mkv").path)
        LocalServer { ex ->
            val media = File(dir, ex.requestURI.path.substringAfterLast('/')).readBytes()
            val from = ex.requestHeaders.getFirst("Range")?.let { Regex("""bytes=(\d+)-""").find(it)?.groupValues?.get(1)?.toInt() } ?: 0
            ex.respond(206, media.copyOfRange(from, media.size), "video/x-matroska", mapOf("Content-Range" to "bytes $from-${media.size - 1}/${media.size}", "Accept-Ranges" to "bytes"))
        }.use { upstream ->
            val proxy = StreamProxy()
            val converter = AudioConverter("ffmpeg", port)
            val stream = proxy.register(upstream.url + "/in.mkv", emptyMap(), null)
            val late = proxy.register(upstream.url + "/late.mkv", emptyMap(), null)
            // ffmpeg reads over a real socket and has to get past the sign-in, as in the server.
            val server = embeddedServer(CIO, port, "127.0.0.1") {
                install(Auth.plugin(Auth(File(dir, "sessions.json"), LocalBackend(File(dir, "owner.json")), publicOrigin = null)))
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
            }.start()
            try {
                val info = converter.info(stream)
                assertTrue(abs(info.duration - 20) < 0.2, "duration ${info.duration}")
                assertEquals(listOf("eac3" to "hin", "ac3" to "eng"), info.audio.map { it.codec to it.lang })
                assertEquals(listOf(false, true), info.audio.map { it.default })
                testApplication {
                    install(StatusPages) { exception<AudioConverter.Unavailable> { call, _ -> call.respond(HttpStatusCode.ServiceUnavailable) } }
                    routing {
                        get("/convert") {
                            val q = call.request.queryParameters
                            converter.serve(call, q["stream"]!!, q["start"]!!.toDouble(), q["audio"]!!.toInt(), "session-1")
                        }
                    }
                    suspend fun convert(stream: String, start: Double, audio: Int) =
                        client.get("/convert") { parameter("stream", stream); parameter("start", start); parameter("audio", audio) }
                    // Asked for 9.5 s, it starts a second earlier: from the keyframe before that, picture and sound alike.
                    for ((file, start, keyframe) in listOf(Triple(stream, 0.0, 0.0), Triple(stream, 9.5, 8.0), Triple(late, 0.0, 5.0), Triple(late, 14.5, 13.0))) {
                        val out = File(dir, "out.mp4").apply { writeBytes(convert(file, start, 1).readRawBytes()) }
                        assertEquals("aac", run("ffprobe", "-v", "error", "-select_streams", "a", "-show_entries", "stream=codec_name", "-of", "csv=p=0", out.path).trim(',', '\n'))
                        val video = starts(out, "v") - info.offset
                        val audio = starts(out, "a") - info.offset
                        assertTrue(abs(video - keyframe) < 0.05, "picture from $start starts at $video, not $keyframe")
                        assertTrue(audio - keyframe in -0.2..0.05, "sound from $start starts at $audio, not $keyframe")
                    }
                    assertEquals(HttpStatusCode.ServiceUnavailable, convert(stream, 0.0, 7).status)
                }
            } finally {
                server.stop(0, 0)
                dir.deleteRecursively()
            }
        }
    }
}
