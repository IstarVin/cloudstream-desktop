package desktop

import desktop.download.Aria2cEngine
import desktop.download.EngineRequest
import desktop.download.Outcome
import desktop.download.ToolProgress
import desktop.download.YtDlpEngine
import desktop.download.aria2Command
import desktop.download.aria2HeaderConfig
import desktop.download.collapsed
import desktop.download.runTool
import desktop.download.ytDlpCommand
import desktop.download.ytDlpHeaderConfig
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The engines against the real aria2c, yt-dlp and ffmpeg (skipped when one isn't installed) and a local server. */
class DownloadEnginesTest {
    private fun has(tool: String, flag: String = "--version") = runCatching { runBlocking { runTool(listOf(tool, flag)).exit == 0 } }.getOrDefault(false)

    private val seen = CopyOnWriteArrayList<String>()

    @Test
    fun aria2cDownloadsAFileWithTheLinkHeaders() {
        assumeTrue(has("aria2c"), "aria2c isn't installed")
        val body = ByteArray(300_000) { (it % 251).toByte() }
        LocalServer { ex ->
            seen += "${ex.requestURI} ${ex.requestHeaders.getFirst("Referer")} ${ex.requestHeaders.getFirst("X-Token")}"
            when (ex.requestURI.path) {
                "/video.mp4" -> ex.respond(200, body, "video/mp4")
                // A small but real MP4 (an `ftyp` box) is kept; a small HTML error page served as a video is not.
                "/small.mp4" -> ex.respond(200, ByteArray(4) + "ftypisom".toByteArray() + ByteArray(2000), "video/mp4")
                "/page.mp4" -> ex.respond(200, "<html><body>Forbidden</body></html>".toByteArray(), "text/html")
                else -> ex.respond(404, "")
            }
        }.use { server ->
            val dir = createTempDirectory().toFile()
            val engine = Aria2cEngine("aria2c", minimumBytes = 1000)
            val headers = mapOf("Referer" to "https://site.example/", "X-Token" to "abc", "User-Agent" to "Test/1")
            val ok = runBlocking { engine.download(EngineRequest("${server.url}/video.mp4", headers, dir, "movie", 2)) {} }
            assertIs<Outcome.Success>(ok)
            assertEquals("movie.whole.mp4", ok.file.name)
            assertEquals(listOf("movie.whole.mp4"), dir.list()!!.toList(), "nothing else is left behind")
            assertContentEquals(body, ok.file.readBytes())
            assertTrue(seen.all { it.endsWith("https://site.example/ abc") }, seen.toString())

            val missing = runBlocking { engine.download(EngineRequest("${server.url}/gone.mp4", emptyMap(), dir, "Gone", 1)) {} }
            assertTrue(missing.tryNext, missing.toString())

            // Not a known container and under the floor: an error page, not a video.
            val tiny = runBlocking { Aria2cEngine("aria2c", minimumBytes = 1_000_000).download(EngineRequest("${server.url}/video.mp4", emptyMap(), dir, "Tiny", 1)) {} }
            assertIs<Outcome.Invalid>(tiny)
            assertTrue(dir.list()!!.none { it.startsWith("Tiny") })

            val html = runBlocking { Aria2cEngine("aria2c").download(EngineRequest("${server.url}/page.mp4", emptyMap(), dir, "Page", 1)) {} }
            assertIs<Outcome.Invalid>(html)

            val small = runBlocking { Aria2cEngine("aria2c").download(EngineRequest("${server.url}/small.mp4", emptyMap(), dir, "Small", 1)) {} }
            assertIs<Outcome.Success>(small, small.toString())
        }
    }

    @Test
    fun ytDlpDownloadsHlsWithoutAnExtensionAndRemuxes() {
        assumeTrue(has("yt-dlp") && has("ffmpeg", "-version"), "yt-dlp or ffmpeg isn't installed")
        val media = createTempDirectory().toFile()
        val made = runBlocking {
            runTool(listOf("ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=160x120:rate=25", "-t", "6",
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-f", "hls", "-hls_time", "2", "-hls_list_size", "0",
                "-hls_segment_filename", "${media.absolutePath}/seg%d.ts", "${media.absolutePath}/index.m3u8"))
        }
        assumeTrue(made.exit == 0, "ffmpeg couldn't make test HLS: ${made.lines}")
        LocalServer { ex ->
            seen += "${ex.requestURI} ${ex.requestHeaders.getFirst("X-Cloudstream-Internal")}"
            val name = ex.requestURI.path.removePrefix("/")
            // The playlist is served without an extension, as proxy paths often are; yt-dlp has to sniff it.
            val file = File(media, if (name == "playlist") "index.m3u8" else name)
            if (file.isFile) ex.respond(200, file.readBytes(), "application/octet-stream") else ex.respond(404, "")
        }.use { server ->
            val dir = createTempDirectory().toFile()
            val progress = CopyOnWriteArrayList<ToolProgress>()
            val engine = YtDlpEngine("yt-dlp", "ffmpeg")
            val result = runBlocking {
                engine.download(EngineRequest("${server.url}/playlist", mapOf("X-Cloudstream-Internal" to "secret"), dir, "show", 2)) { progress += it }
            }
            assertIs<Outcome.Success>(result, result.toString())
            assertEquals("show.whole.mkv", result.file.name)
            assertTrue(result.file.length() > 1000)
            assertTrue(progress.isNotEmpty())
            // The internal header reaches the playlist and every segment, as the server's proxy requires.
            assertTrue(seen.size >= 4 && seen.all { it.endsWith(" secret") }, seen.toString())

            val missing = runBlocking { engine.download(EngineRequest("${server.url}/nope.m3u8", emptyMap(), dir, "Nope", 1)) {} }
            assertTrue(missing.tryNext && !missing.transient, missing.toString())
            assertEquals("HTTP Error 404: Not Found", missing.message)
        }
    }

    @Test
    fun ytDlpRejectsAStreamWhoseRemuxCollapsesToAFewBytes() {
        assumeTrue(has("yt-dlp") && has("ffmpeg", "-version"), "yt-dlp or ffmpeg isn't installed")
        val media = createTempDirectory().toFile()
        val made = runBlocking {
            runTool(listOf("ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=640x360:rate=25,noise=alls=100:allf=t", "-t", "8",
                "-c:v", "mpeg2video", "-b:v", "8M", "-f", "hls", "-hls_time", "4", "-hls_list_size", "0",
                "-hls_segment_filename", "${media.absolutePath}/seg%d.ts", "${media.absolutePath}/index.m3u8"))
        }
        assumeTrue(made.exit == 0, "ffmpeg couldn't make test HLS: ${made.lines}")
        // The picture some hosts put in front of every segment (its IEND length is one byte short, as in the wild).
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D, 0x49, 0x48, 0x44, 0x52, 0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, 0x1F, 0x15, 0xC4.toByte(), 0x89.toByte(),
            0, 0, 0, 0x0B, 0x49, 0x44, 0x41, 0x54, 0x78, 0xDA.toByte(), 0x62, 0, 2, 0, 0, 5, 0, 1, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0, 0, 0, 0, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
        LocalServer { ex ->
            val name = ex.requestURI.path.removePrefix("/")
            val file = File(media, if (name == "playlist") "index.m3u8" else name)
            when {
                !file.isFile -> ex.respond(404, "")
                name.endsWith(".ts") -> ex.respond(200, png + file.readBytes(), "image/png")
                else -> ex.respond(200, file.readBytes(), "application/octet-stream")
            }
        }.use { server ->
            val dir = createTempDirectory().toFile()
            val result = runBlocking { YtDlpEngine("yt-dlp", "ffmpeg").download(EngineRequest("${server.url}/playlist", emptyMap(), dir, "Disguised", 1)) {} }
            assertIs<Outcome.Invalid>(result, result.toString())
            assertTrue(result.tryNext)
            assertTrue(dir.listFiles().orEmpty().none { it.extension == "mkv" }, "the collapsed file was left behind")
        }
    }

    @Test
    fun collapsedFlagsOnlyResultsFarSmallerThanWhatWasFetched() {
        assertTrue(collapsed(549, 1_384_911_284))
        assertTrue(!collapsed(549, 100_000))                 // little fetched: a small file proves nothing
        assertTrue(!collapsed(900_000_000, 1_000_000_000))   // an ordinary remux
        assertTrue(!collapsed(0, 0))
    }

    private fun request(headers: Map<String, String> = emptyMap(), base: String = "Movie", dir: File = File("/tmp/a %(title)s \$HOME")) =
        EngineRequest("http://127.0.0.1:1/x", headers, dir, base, 2)

    @Test
    fun ytDlpNeverSeesTheDirectory() {
        // It would expand the `%(title)s` and `$HOME` that a folder named after a title can have.
        val command = ytDlpCommand("yt-dlp", null, request(base = "ab12"), null)
        assertEquals("ab12.%(ext)s", command[command.indexOf("-o") + 1])
        assertTrue(command.none { "/tmp/a" in it }, command.toString())
    }

    @Test
    fun theServersOwnProxyIsReachedDirectlyAndHostsThroughTheConfiguredOne() {
        // With `http_proxy` set for the server, both tools would ask that proxy for 127.0.0.1.
        val own = request()
        assertEquals("", ytDlpCommand("yt-dlp", null, own, null).let { it[it.indexOf("--proxy") + 1] })
        assertTrue(aria2Command("aria2c", own, null).any { it.startsWith("--no-proxy=") && "127.0.0.1" in it })
        val host = own.copy(url = "https://cdn.example/x.mp4")
        assertTrue("--proxy" !in ytDlpCommand("yt-dlp", null, host, null))
        assertTrue(aria2Command("aria2c", host, null).none { "no-proxy" in it })
    }

    @Test
    fun headersStayOutOfTheCommandLine() {
        val headers = mapOf("X-Cloudstream-Internal" to "s3cret-token", "Cookie" to "sid=abc", "Referer" to "https://r.example/", "User-Agent" to "UA/1")
        val config = File("/tmp/h.conf")
        val aria = aria2Command("aria2c", request(headers), config)
        val yt = ytDlpCommand("yt-dlp", "/usr/bin/ffmpeg", request(headers), config)
        for (secret in listOf("s3cret-token", "sid=abc", "r.example", "UA/1")) {
            assertTrue(aria.none { secret in it } && yt.none { secret in it }, "$secret leaked into $aria / $yt")
        }
        assertTrue("--conf-path=/tmp/h.conf" in aria)
        assertTrue("--no-conf=true" in aria2Command("aria2c", request(), null), "the user's own aria2.conf stays out of it")
        assertEquals("/tmp/h.conf", yt[yt.indexOf("--config-locations") + 1])
        assertTrue("--socket-timeout" in yt)

        val aria2Conf = aria2HeaderConfig(headers).lines()
        assertTrue("header=X-Cloudstream-Internal: s3cret-token" in aria2Conf && "referer=https://r.example/" in aria2Conf && "user-agent=UA/1" in aria2Conf, aria2Conf.toString())
        val ytConf = ytDlpHeaderConfig(headers).lines()
        assertTrue("--add-header \"Cookie:sid=abc\"" in ytConf, ytConf.toString())
    }

    @Test
    fun headerValuesCannotInjectConfigLines() {
        val evil = mapOf("X-A" to "v\r\n--exec \"touch /tmp/pwn\"", "Bad Name" to "x", "X-B" to "say \"hi\" \\ #c\nheader=Y: z")
        val aria = aria2HeaderConfig(evil).trimEnd().lines()
        assertTrue(aria.all { it.startsWith("header=X-") } && aria.size == 2, aria.toString())
        val yt = ytDlpHeaderConfig(evil).trimEnd().lines()
        assertTrue(yt.all { it.startsWith("--add-header \"X-") && it.endsWith("\"") } && yt.size == 2, yt.toString())
        assertEquals("--add-header \"X-B:say \\\"hi\\\" \\\\ #cheader=Y: z\"", yt[1])
    }

    private fun script(body: String): String = File(createTempDirectory().toFile(), "tool").apply {
        writeText("#!/bin/sh\n$body\n")
        setExecutable(true)
    }.absolutePath

    /** A tool that only says [output] and ends with [exit]. */
    private fun tool(output: String, exit: Int): String = script("cat <<'END'\n$output\nEND\nexit $exit")

    @Test
    fun aFullDiskIsNotTheLinksFault() {
        // What aria2c 1.37 and yt-dlp 2026.12 say about one.
        val req = request(dir = createTempDirectory().toFile())
        val aria = tool("Exception: [AbstractDiskWriter.cc:453] errNum=28 errorCode=9 Failed to write into the file movie.download, cause: No space left on device", 9)
        assertIs<Outcome.NoSpace>(runBlocking { Aria2cEngine(aria).download(req) {} })
        val yt = tool("ERROR: Unable to download video: [Errno 28] No space left on device", 1)
        assertIs<Outcome.NoSpace>(runBlocking { YtDlpEngine(yt, null).download(req) {} })
        // Whereas this one can have any reason, and the disk isn't full.
        val other = tool("ERROR: Postprocessing: Conversion failed!", 1)
        assertEquals(Outcome.Failed("Postprocessing: Conversion failed!"), runBlocking { YtDlpEngine(other, null).download(req) {} })
    }

    @Test
    fun onlyWhatThisRunFetchedMakesAnotherGoWorthwhile() {
        // Both have 3 MiB from an earlier run.
        val stream = createTempDirectory().toFile()
        repeat(3) { File(stream, "Movie.mp4.part-Frag$it").writeBytes(ByteArray(1 shl 20)) }
        fun ytDlp(fetched: Int) = runBlocking {
            val tool = tool("""CSDL {"status": "downloading", "downloaded_bytes": $fetched, "fragment_index": 4, "fragment_count": 9, "filename": "Movie.mp4"}
ERROR: The read operation timed out""", 1)
            YtDlpEngine(tool, null).download(request(dir = stream)) {}
        }
        assertEquals(Outcome.Failed("The host stopped answering", transient = true), ytDlp(0))
        // One of them is fetched again, which gets it no further.
        assertEquals(Outcome.Failed("The host stopped answering", transient = true), ytDlp(2 shl 20))
        assertEquals(Outcome.Partial("The host stopped answering"), ytDlp(3 shl 20))

        val file = createTempDirectory().toFile()
        File(file, "Movie.download").writeBytes(ByteArray(3 shl 20))
        /** aria2c's control file with [bits] of the eight pieces of 1 MiB. */
        fun control(at: File, bits: Int) = at.also {
            DataOutputStream(it.outputStream()).use { o ->
                o.writeShort(1); o.writeInt(0); o.writeInt(0); o.writeInt(1 shl 20); o.writeLong(8L shl 20); o.writeLong(0); o.writeInt(1); o.writeByte(bits)
            }
        }
        control(File(file, "Movie.download.aria2"), 0b11100000)
        // What it prints is too rough to go by: "0.1GiB" more can be nothing at all.
        fun aria2c(bits: Int) = runBlocking {
            val after = control(File(createTempDirectory().toFile(), "after"), bits)
            Aria2cEngine(script("echo '[#2089b0 4.5MiB/8.0MiB(56%) CN:1 DL:0B]'\ncp '$after' '$file/Movie.download.aria2'\nexit 2")).download(request(dir = file)) {}
        }
        assertEquals(Outcome.Failed("The host stopped answering", transient = true), aria2c(0b11100000))
        assertEquals(Outcome.Partial("The host stopped answering"), aria2c(0b11111000))
    }

    @Test
    fun aHostThatNeverSaysHowLongAFileIsStillGetsAnotherGo() {
        // No control file to tell how far it got, so what aria2c printed has to do.
        fun aria2c(done: String) = runBlocking { Aria2cEngine(tool("[#2089b0 $done/0B CN:1 DL:1MiB]", 2)).download(request(dir = createTempDirectory().toFile())) {} }
        assertEquals(Outcome.Partial("The host stopped answering"), aria2c("5.0MiB"))
        assertEquals(Outcome.Failed("The host stopped answering", transient = true), aria2c("200KiB"))
    }

    @Test
    fun theHeadersAreGoneFromTheDiskOnceTheToolHasReadThem() {
        val req = request(mapOf("Cookie" to "sid=abc"), dir = createTempDirectory().toFile())
        // Says something before it has read them (a wrapper's own words, say), reads them, and then looks for the file again.
        fun looking(findConfig: String, started: String) = script("""
            $findConfig
            echo "just a wrapper"; sleep 0.5
            grep -q sid=abc "${'$'}conf" || { echo "ERROR: gone too early"; exit 1; }
            echo '$started'
            for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
              [ -e "${'$'}conf" ] || { echo "ERROR: gone in time"; exit 1; }
              sleep 0.1
            done
            echo "ERROR: still there"; exit 1""".trimIndent())
        val aria = looking("conf=\"${'$'}{1#--conf-path=}\"", "[#2089b0 400.0KiB/33.2MiB(1%) CN:1 DL:115.7KiB ETA:4m51s]")
        assertTrue("gone in time" in runBlocking { Aria2cEngine(aria).download(req) {} }.toString())
        val yt = looking("conf=\"${'$'}3\"", "CSID live=False")
        assertEquals(Outcome.Failed("gone in time"), runBlocking { YtDlpEngine(yt, null).download(req) {} })
    }

    @Test
    fun aMissingToolIsABadConfigNotACrash() {
        val req = EngineRequest("http://127.0.0.1:1/x", mapOf("X" to "y"), createTempDirectory().toFile(), "Movie", 1)
        val aria = runBlocking { Aria2cEngine("/nonexistent/aria2c").download(req) {} }
        assertIs<Outcome.BadConfig>(aria)
        assertTrue("aria2c not found or not executable: /nonexistent/aria2c" in aria.message, aria.message)
        val yt = runBlocking { YtDlpEngine("/nonexistent/yt-dlp", null).download(req) {} }
        assertIs<Outcome.BadConfig>(yt)
        assertTrue("yt-dlp not found or not executable" in yt.message, yt.message)
    }
}
