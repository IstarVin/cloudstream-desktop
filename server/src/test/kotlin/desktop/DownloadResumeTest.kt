package desktop

import com.sun.net.httpserver.HttpExchange
import desktop.download.Aria2cEngine
import desktop.download.DownloadEngine
import desktop.download.EngineRequest
import desktop.download.Outcome
import desktop.download.ToolProgress
import desktop.download.YtDlpEngine
import desktop.download.resumable
import desktop.download.runTool
import desktop.links.StreamProxy
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The real tools stopped half-way and started again, and hosts that let them down (skipped when a tool isn't installed).
 * Whatever happened before, a download that ends as a success must be whole.
 */
class DownloadResumeTest {
    private val temp = createTempDirectory("resume").toFile()
    private val dir = File(temp, "download").apply { mkdirs() }
    /** Closed when a host may send what it holds back. */
    private val held = CountDownLatch(1)
    private val asked = CopyOnWriteArrayList<String>()

    @AfterTest
    fun clean() { temp.deleteRecursively() }

    private fun folder(name: String) = createTempDirectory(temp.toPath(), name).toFile()

    private fun has(tool: String, flag: String = "--version") = runCatching { runBlocking { runTool(listOf(tool, flag)).exit == 0 } }.getOrDefault(false)

    private fun request(url: String, connections: Int = 2) = EngineRequest(url, emptyMap(), dir, STEM, connections)

    private fun DownloadEngine.run(req: EngineRequest): Outcome = runBlocking { download(req) {} }

    /** Runs [engine] until [enough], then stops it the way a pause or a server shutdown does. */
    private fun stopWhen(engine: DownloadEngine, req: EngineRequest, enough: () -> Boolean) = runBlocking {
        val job = launch(Dispatchers.Default) { engine.download(req) {} }
        withTimeout(20_000) { while (!enough()) delay(20) }
        job.cancelAndJoin()
    }

    // ---- HLS ----------------------------------------------------------------------------------------------------

    private fun needsYtDlp() = assumeTrue(has("yt-dlp") && has("ffmpeg", "-version") && has("ffprobe", "-version"), "yt-dlp or ffmpeg isn't installed")

    /** The test film as HLS cut into segments of [seconds]; [options] and [name] for another layout than one stream. */
    private fun film(seconds: Int, options: List<String> = listOf("-an", "seg%02d.ts"), name: String = "index.m3u8"): File {
        val media = folder("film")
        val made = runBlocking {
            runTool(listOf("ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=160x120:rate=25", "-f", "lavfi", "-i", "sine=frequency=440",
                "-t", "${FRAMES / 25}", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "25", "-c:a", "aac", "-f", "hls", "-hls_time", "$seconds",
                "-hls_list_size", "0", "-hls_playlist_type", "vod") + options.dropLast(1) + listOf("-hls_segment_filename", options.last(), name), media)
        }
        assumeTrue(made.exit == 0, "ffmpeg couldn't make test HLS: ${made.lines}")
        return media
    }

    private fun HttpExchange.serve(media: File) {
        val file = File(media, requestURI.path.removePrefix("/"))
        if (file.isFile) respond(200, file.readBytes(), if (file.extension == "m3u8") "application/vnd.apple.mpegurl" else "video/mp2t") else respond(404, "")
    }

    private fun probe(file: File, vararg entries: String) = runBlocking { runTool(listOf("ffprobe", "-v", "error", *entries, "-of", "csv=p=0", file.absolutePath)).lines }

    private fun frames(file: File) = probe(file, "-select_streams", "v:0", "-count_packets", "-show_entries", "stream=nb_read_packets").first().trim(',').toInt()

    private fun segment(name: String) = Regex("""seg(\d+)\.ts""").matchEntire(name)?.groupValues?.get(1)?.toInt()

    private fun fragments() = dir.list().orEmpty().filter { Regex(""".*\.part-Frag\d+""").matches(it) }

    @Test
    fun aStoppedStreamGoesOnFromTheFragmentsItHas() {
        needsYtDlp()
        val media = film(1)
        LocalServer { ex ->
            val name = ex.requestURI.path.removePrefix("/")
            asked += name
            if ((segment(name) ?: 0) >= 6) held.await(20, TimeUnit.SECONDS)
            ex.serve(media)
        }.use { server ->
            val engine = YtDlpEngine("yt-dlp", "ffmpeg")
            val req = request("${server.url}/index.m3u8")
            stopWhen(engine, req) { fragments().size >= 6 }
            val had = resumable(dir, STEM)
            assertTrue(had > 0)
            assertEquals(had, dir.listFiles()!!.filter { it.extension != "cut" }.sumOf { it.length() }, "what a stopped one takes up is what it goes on from")
            // What yt-dlp's own place mark can say after a stop, when another connection has moved it on: further than it got.
            File(dir, "$STEM.mp4.ytdl").writeText("""{"downloader": {"current_fragment": {"index": 9}, "extra_state": {}}}""")
            File(dir, "$STEM.mp4.part").writeBytes(ByteArray(1000))
            held.countDown()
            asked.clear()

            val progress = CopyOnWriteArrayList<ToolProgress>()
            val done = runBlocking { engine.download(req) { progress += it } }
            assertIs<Outcome.Success>(done, done.toString())
            assertEquals(FRAMES, frames(done.file))
            assertEquals((6..11).toList(), asked.mapNotNull(::segment).filter { it >= 6 }.sorted())
            assertEquals(1, asked.mapNotNull(::segment).count { it < 6 }, "only what was missing is fetched, and one to see that it is the same stream: $asked")
            // The bar goes on from where it was, out of a size that is about right.
            val size = media.listFiles()!!.filter { it.extension == "ts" }.sumOf { it.length() }
            assertTrue(progress.isNotEmpty() && progress.all { it.done in had..size && it.total in maxOf(it.done, size / 2)..size * 2 }, "$had, then $progress of $size")
            assertEquals(emptyList(), fragments(), "the fragments are only taking up space once the video is whole")

            // Asked again with the video still there, because the database couldn't be told that it is.
            asked.clear()
            assertEquals(done, engine.run(req))
            assertEquals(emptyList(), asked.mapNotNull(::segment))
        }
    }

    @Test
    fun aStreamThatIsCutDifferentlyNowStartsOver() {
        needsYtDlp()
        val before = film(1)
        // The largest is the one that is compared, and in the second of these it is what it was. But the next ones have moved up.
        File(before, "seg00.ts").let { first -> repeat(500) { first.appendBytes(EMPTY_PACKET) } }
        val without = folder("without").also { before.copyRecursively(it, overwrite = true) }
        File(without, "index.m3u8").let { it.writeText(it.readText().replace(Regex("#EXTINF.*\nseg01.ts\n"), "")) }
        var media = before
        var gate = CountDownLatch(1)
        LocalServer { ex ->
            val name = ex.requestURI.path.removePrefix("/")
            asked += name
            if ((segment(name) ?: 0) >= 6) gate.await(20, TimeUnit.SECONDS)
            ex.serve(media)
        }.use { server ->
            val engine = YtDlpEngine("yt-dlp", "ffmpeg")
            val req = request("${server.url}/index.m3u8")
            for ((now, segments) in listOf(film(2) to (0..5).toSet(), without to (0..11).toSet() - 1)) {
                gate = CountDownLatch(1)
                media = before
                stopWhen(engine, req) { fragments().size >= 6 }
                gate.countDown()
                // The same link, but its fragment 3 is another part of the film now.
                media = now
                asked.clear()
                val done = engine.run(req)
                assertIs<Outcome.Success>(done, done.toString())
                assertEquals(if (now === without) FRAMES - 25 else FRAMES, frames(done.file))
                assertEquals(segments, asked.mapNotNull(::segment).toSet())
                dir.listFiles()!!.forEach { it.delete() }
            }
        }
    }

    @Test
    fun aSegmentThatIsMissingFailsTheDownloadInsteadOfLeavingAHole() {
        needsYtDlp()
        val media = film(1)
        var gone = true
        LocalServer { ex ->
            asked += ex.requestURI.path.removePrefix("/")
            if (gone && ex.requestURI.path == "/seg07.ts") ex.respond(404, "") else ex.serve(media)
        }.use { server ->
            val engine = YtDlpEngine("yt-dlp", "ffmpeg", tries = 1)
            val req = request("${server.url}/index.m3u8")
            val failed = engine.run(req)
            assertIs<Outcome.Failed>(failed, failed.toString())
            assertEquals("HTTP Error 404: Not Found", failed.message)
            assertFalse(failed.transient, "waiting doesn't bring it back")
            assertEquals(emptyList(), dir.list()!!.filter { it.endsWith(".mkv") || it.endsWith(".mp4") || it.endsWith(".part") })

            // Should it come back after all, only what is missing is fetched.
            gone = false
            asked.clear()
            val done = engine.run(req)
            assertIs<Outcome.Success>(done, done.toString())
            assertEquals(FRAMES, frames(done.file))
            assertTrue(asked.mapNotNull(::segment).count { it < 7 } <= 1, "one at most, to see that it is the same stream: $asked")
        }
    }

    /** The test film as [film] cuts it, from a host that has it in another size. */
    private fun largerFilm(seconds: Int): File {
        val media = folder("larger")
        val made = runBlocking {
            runTool(listOf("ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=320x240:rate=25", "-t", "${FRAMES / 25}", "-c:v", "libx264",
                "-pix_fmt", "yuv420p", "-g", "25", "-f", "hls", "-hls_time", "$seconds", "-hls_list_size", "0", "-hls_playlist_type", "vod",
                "-hls_segment_filename", "seg%02d.ts", "index.m3u8"), media)
        }
        assumeTrue(made.exit == 0, "ffmpeg couldn't make test HLS: ${made.lines}")
        return media
    }

    /** The picture sizes in [file]: more than one in a video joined from two. (Of what a tool says, only the last lines are kept.) */
    private fun sizes(file: File): Set<String> = ConcurrentHashMap.newKeySet<String>().also { sizes ->
        val command = listOf("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "frame=width,height", "-of", "csv=p=0", file.absolutePath)
        runBlocking { runTool(command) { sizes += it.trim(',') } }
    }

    @Test
    fun aVideoIsNeverJoinedFromTwoHosts() {
        needsYtDlp()
        // Cut into just as many segments, so only what is in them tells the two apart.
        var media = film(1)
        val other = largerFilm(1)
        LocalServer { ex ->
            if ((segment(ex.requestURI.path.removePrefix("/")) ?: 0) >= 6) held.await(20, TimeUnit.SECONDS)
            ex.serve(media)
        }.use { server ->
            val engine = YtDlpEngine("yt-dlp", "ffmpeg")
            val req = request("${server.url}/index.m3u8")
            stopWhen(engine, req) { fragments().size >= 6 }
            held.countDown()
            media = other
            val done = engine.run(req)
            assertIs<Outcome.Success>(done, done.toString())
            assertEquals(FRAMES to setOf("320,240"), frames(done.file) to sizes(done.file))
        }
    }

    @Test
    fun aRunThatIsKilledBeforeItComparedIsNoWayRoundThat() {
        needsYtDlp()
        var media = film(1)
        val other = largerFilm(1)
        LocalServer { ex ->
            if ((segment(ex.requestURI.path.removePrefix("/")) ?: 0) >= 6) held.await(20, TimeUnit.SECONDS)
            ex.serve(media)
        }.use { server ->
            val engine = YtDlpEngine("yt-dlp", "ffmpeg")
            val req = request("${server.url}/index.m3u8")
            stopWhen(engine, req) { fragments().size >= 6 }
            // As the next run leaves it that has fetched one of them again, from the other host, and is killed right then.
            val fragment = File(dir, "$STEM.mp4.part-Frag3")
            fragment.renameTo(File(dir, "${fragment.name}.sample"))
            File(other, "seg02.ts").copyTo(fragment)
            held.countDown()
            media = other
            val done = engine.run(req)
            assertIs<Outcome.Success>(done, done.toString())
            assertEquals(FRAMES to setOf("320,240"), frames(done.file) to sizes(done.file))
        }
    }

    @Test
    fun aSampleThatWasNotFetchedAgainIsStillAPartOfTheStream() {
        needsYtDlp()
        val media = film(1)
        LocalServer { ex ->
            asked += ex.requestURI.path.removePrefix("/")
            if ((segment(asked.last()) ?: 0) >= 6) held.await(20, TimeUnit.SECONDS)
            ex.serve(media)
        }.use { server ->
            val engine = YtDlpEngine("yt-dlp", "ffmpeg")
            val req = request("${server.url}/index.m3u8")
            stopWhen(engine, req) { fragments().size >= 6 }
            val had = resumable(dir, STEM)
            // As a run leaves it whose host didn't answer.
            val fragment = File(dir, "$STEM.mp4.part-Frag1")
            fragment.renameTo(File(dir, "${fragment.name}.sample"))
            assertEquals(had, resumable(dir, STEM))
            held.countDown()
            asked.clear()
            val done = engine.run(req)
            assertIs<Outcome.Success>(done, done.toString())
            assertEquals(FRAMES, frames(done.file))
            assertEquals(1, asked.mapNotNull(::segment).count { it < 6 }, asked.toString())
        }
    }

    /**
     * Encryption that yt-dlp can't undo itself (here because the Python module for it is missing, as on most machines) has it
     * hand the stream to ffmpeg, which goes on without what it can't get and calls that a success.
     */
    @Test
    fun aStreamThatFfmpegFetchesIsWholeToo() {
        needsYtDlp()
        val media = encrypted()
        var trouble = ""
        LocalServer { ex ->
            if (ex.requestURI.path != "/seg04.ts" || trouble.isEmpty()) ex.serve(media)
            else if (trouble == "gone") ex.respond(404, "")
            else File(media, "seg04.ts").readBytes().let { bytes ->
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.write(bytes, 0, bytes.size / 2)
                ex.responseBody.flush()
            }
        }.use { server ->
            val engine = YtDlpEngine("yt-dlp", "ffmpeg", tries = 1)
            val req = request("${server.url}/index.m3u8")
            for ((problem, passes) in listOf("gone" to false, "cut off" to true)) {
                trouble = problem
                val failed = engine.run(req)
                assertTrue(failed is Outcome.Failed || failed is Outcome.Partial, "$problem: $failed")
                assertEquals(passes, failed.transient, "$problem: $failed")
                assertEquals(emptyList(), dir.list()!!.filter { it.endsWith(".mkv") || it.endsWith(".mp4") || it.endsWith(".part") }, problem)
            }
            trouble = ""
            // As a run leaves it that was killed before it could say that something is missing.
            for (name in listOf("$STEM.mp4", "$STEM.mkv")) File(media, "seg00.ts").copyTo(File(dir, name))
            assertEquals(0, resumable(dir, STEM))
            val done = engine.run(req)
            assertIs<Outcome.Success>(done, done.toString())
            assertEquals(FRAMES, frames(done.file))
        }
    }

    /** The test film as [film] cuts it, encrypted. */
    private fun encrypted(): File {
        val keys = folder("keys")
        val key = File(keys, "key").apply { writeBytes(ByteArray(16) { (it * 17).toByte() }) }
        val info = File(keys, "info").apply { writeText("key\n$key\n00112233445566778899aabbccddeeff\n") }
        return film(1, listOf("-an", "-hls_key_info_file", info.absolutePath, "seg%02d.ts")).also { key.copyTo(File(it, "key")) }
    }

    /**
     * A host that drops the connection half-way through [broken], the first [times] times. What tells the client is its length,
     * a last chunk that is missing, or a reset.
     */
    private class DroppingHost(media: File, broken: String, how: String, times: Int = Int.MAX_VALUE) : AutoCloseable {
        private val socket = ServerSocket(0)
        private val left = AtomicInteger(times)
        val url = "http://127.0.0.1:${socket.localPort}"

        init {
            thread(isDaemon = true) {
                while (true) {
                    val client = try { socket.accept() } catch (_: IOException) { break }
                    thread(isDaemon = true) { client.use { runCatching { answer(it, media, broken, how) } } }
                }
            }
        }

        private fun answer(client: Socket, media: File, broken: String, how: String) {
            val reader = client.getInputStream().bufferedReader()
            val path = reader.readLine().split(' ')[1].removePrefix("/")
            while (reader.readLine()?.isNotEmpty() == true) Unit
            val body = File(media, path).readBytes()
            val drop = path == broken && left.getAndDecrement() > 0
            val sent = if (drop) body.copyOf(body.size / 2) else body
            val out = client.getOutputStream()
            fun head(framing: String) = out.write(("HTTP/1.1 200 OK\r\nContent-Type: ${if (path.endsWith("m3u8")) "application/vnd.apple.mpegurl" else "video/mp2t"}\r\n" +
                "Connection: close\r\n$framing\r\n\r\n").toByteArray())
            if (how == "chunked") {
                head("Transfer-Encoding: chunked")
                out.write("%x\r\n".format(sent.size).toByteArray() + sent + "\r\n".toByteArray())
                if (!drop) out.write("0\r\n\r\n".toByteArray())
            } else {
                head("Content-Length: ${body.size}")
                out.write(sent)
            }
            out.flush()
            if (how == "reset" && drop) { Thread.sleep(100); client.setSoLinger(true, 0) }
        }

        override fun close() = socket.close()
    }

    @Test
    fun ffmpegGetsThroughTheProxyAllOfAStreamOrIsToldThatItIsnt() {
        needsYtDlp()
        val media = encrypted()
        // Twice is what the proxy puts up with here, so then ffmpeg never notices.
        for (how in listOf("length", "chunked", "reset")) for (times in listOf(2, Int.MAX_VALUE)) DroppingHost(media, "seg04.ts", how, times).use { host ->
            // Encryption that the proxy leaves alone, so that ffmpeg gets it.
            val outcome = proxied("${host.url}/index.m3u8", decrypt = false) { YtDlpEngine("yt-dlp", "ffmpeg", tries = 1).run(request(it)) }
            if (times == 2) assertEquals(FRAMES, frames(assertIs<Outcome.Success>(outcome, "$how: $outcome").file), how)
            else assertTrue(outcome.transient, "$how: $outcome")
            dir.listFiles()!!.forEach { it.delete() }
        }
    }

    /** Runs [block] with [url]'s address behind the server's proxy, which is where a download gets a stream from. */
    private fun <T> proxied(url: String, decrypt: Boolean = true, block: (String) -> T): T {
        val proxy = StreamProxy(segmentRetryMs = listOf(10, 10))
        val port = ServerSocket(0).use { it.localPort }
        val server = embeddedServer(CIO, port, "127.0.0.1") {
            routing { get("/proxy/{token}/{url}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["url"]!!) } }
        }.start()
        try {
            return block("http://127.0.0.1:$port${proxy.register(url, emptyMap(), null, decryptHls = true, decryptAes128 = decrypt, signed = true)}")
        } finally {
            server.stop(0, 0)
        }
    }

    /** The host calls all of these a success, and yt-dlp and ffmpeg believe it. */
    @Test
    fun whatIsNoSegmentIsNotAPartOfTheFilm() {
        needsYtDlp()
        val picture = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10) + ByteArray(60) { it.toByte() }
        val odd = mapOf("/seg02.ts" to "<html><body>Please try again later</body></html>".toByteArray(), "/seg04.ts" to ByteArray(0),
            "/seg06.ts" to "Too many requests, slow down".toByteArray(), "/seg08.ts" to picture)
        // yt-dlp gets the first by itself, and leaves the other, encrypted in a way that the proxy leaves alone, to ffmpeg.
        for ((media, decrypt) in listOf(film(1) to true, encrypted() to false)) {
            // By a name and a type that don't say what it is.
            File(media, "index.m3u8").renameTo(File(media, "index.txt"))
            for (always in listOf(false, true)) {
                val left = ConcurrentHashMap(if (always) odd.filterKeys { it == "/seg04.ts" } else odd)
                LocalServer { ex ->
                    val answer = if (always) left[ex.requestURI.path] else left.remove(ex.requestURI.path)
                    if (answer != null) ex.respond(200, answer, "video/mp2t") else ex.serve(media)
                }.use { host ->
                    val outcome = proxied("${host.url}/index.txt", decrypt) { YtDlpEngine("yt-dlp", "ffmpeg", tries = 1).run(request(it)) }
                    if (always) assertTrue(outcome.transient, outcome.toString())
                    else assertEquals(FRAMES, frames(assertIs<Outcome.Success>(outcome, outcome.toString()).file), "decrypted: $decrypt")
                }
                assertEquals(if (always) odd.filterKeys { it == "/seg04.ts" }.keys else emptySet(), left.keys.toSet(), "the host was asked for them")
                dir.listFiles()!!.forEach { it.delete() }
            }
        }
    }

    @Test
    fun aSegmentThatIsCutOffIsFetchedAgain() {
        needsYtDlp()
        val media = film(1)
        val cuts = AtomicInteger()
        LocalServer { ex ->
            if (ex.requestURI.path == "/seg04.ts" && cuts.getAndIncrement() == 0) {
                val bytes = File(media, "seg04.ts").readBytes()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.write(bytes, 0, bytes.size / 2)
                ex.responseBody.flush()
            } else ex.serve(media)
        }.use { server ->
            val done = YtDlpEngine("yt-dlp", "ffmpeg").run(request("${server.url}/index.m3u8"))
            assertIs<Outcome.Success>(done, done.toString())
            assertEquals(FRAMES, frames(done.file))
            assertTrue(cuts.get() >= 2)
        }
    }

    @Test
    fun aHostThatIsBusyOrGoneIsWorthTryingAgainLater() {
        needsYtDlp()
        val media = film(1)
        val engine = YtDlpEngine("yt-dlp", "ffmpeg", tries = 1)
        val address = LocalServer { ex -> if (ex.requestURI.path.endsWith(".ts")) ex.respond(503, "") else ex.serve(media) }.use { server ->
            val busy = engine.run(request("${server.url}/index.m3u8"))
            assertTrue(busy.transient && "503" in busy.message, busy.toString())
            server.url
        }
        val gone = engine.run(request("$address/index.m3u8"))
        assertTrue(gone.transient, gone.toString())
        assertFalse(address in gone.message, "the server's own proxy URLs are secret")
    }

    @Test
    fun aLiveStreamIsRefusedInsteadOfRecordedForEver() {
        needsYtDlp()
        val media = film(1)
        File(media, "index.m3u8").let { it.writeText(it.readText().replace("#EXT-X-ENDLIST", "").replace("#EXT-X-PLAYLIST-TYPE:VOD", "")) }
        LocalServer { ex -> ex.serve(media) }.use { server ->
            val refused = YtDlpEngine("yt-dlp", "ffmpeg").run(request("${server.url}/index.m3u8"))
            assertIs<Outcome.Invalid>(refused, refused.toString())
            assertTrue("live" in refused.message, refused.message)
        }
    }

    /**
     * The test film with its sound apart: the picture in six parts (`part_0_00.ts` and on), the sound in seven (`part_1_00.ts` and on).
     * The sound is called `audio=1`, as with some hosts, and so are the files that yt-dlp writes it to.
     */
    private fun apart(): File =
        film(2, listOf("-var_stream_map", "v:0,agroup:a a:0,agroup:a", "-master_pl_name", "master.m3u8", "part_%v_%02d.ts"), "part_%v.m3u8").also { media ->
            val master = File(media, "master.m3u8")
            assertTrue("\"group_a\"" in master.readText())
            // ffmpeg also lists the sound as a version of the film, after an empty line. yt-dlp would prefer that one.
            master.writeText(master.readText().substringBefore("\n\n").replace("\"group_a\"", "\"audio=1\"") + "\n")
        }

    @Test
    fun soundThatIsApartFromThePictureIsJoinedAndCountedWithIt() {
        needsYtDlp()
        val apart = apart()
        LocalServer { ex -> ex.serve(apart) }.use { server ->
            val progress = CopyOnWriteArrayList<ToolProgress>()
            val done = runBlocking { YtDlpEngine("yt-dlp", "ffmpeg").download(request("${server.url}/master.m3u8")) { progress += it } }
            assertIs<Outcome.Success>(done, done.toString())
            assertEquals(FRAMES, frames(done.file))
            assertEquals(setOf("video", "audio"), probe(done.file, "-show_entries", "stream=codec_type").map { it.trim(',') }.toSet())
            // The sound comes after the picture and must not start the bar over.
            assertTrue(progress.zipWithNext().all { (a, b) -> b.done >= a.done }, progress.map { it.done }.toString())

            // Nothing can join them without ffmpeg, and half a film would be worse than none.
            dir.listFiles()!!.forEach { it.delete() }
            val without = YtDlpEngine("yt-dlp", null).run(request("${server.url}/master.m3u8"))
            assertIs<Outcome.Invalid>(without, without.toString())
            assertTrue("ffmpeg" in without.message, without.message)
        }
    }

    /** Stopped when the picture is there and the sound isn't yet, the only time that one of two streams is joined already. */
    @Test
    fun theSoundOfOneHostNeverGoesWithThePictureOfAnother() {
        needsYtDlp()
        val one = apart()
        // Cut alike and called alike, but not the same: an empty packet more in every part.
        val other = folder("other").also { one.copyRecursively(it, overwrite = true) }
        for (part in other.listFiles()!!.filter { it.extension == "ts" }) part.appendBytes(EMPTY_PACKET)
        var gate = CountDownLatch(1)
        var media = one
        LocalServer { ex ->
            val name = ex.requestURI.path.removePrefix("/")
            asked += name
            if (name.startsWith("part_1_") && name >= "part_1_03") gate.await(10, TimeUnit.SECONDS)
            ex.serve(media)
        }.use { server ->
            val engine = YtDlpEngine("yt-dlp", "ffmpeg")
            val req = request("${server.url}/master.m3u8")
            for ((next, pictures) in listOf(one to 1, other to 6)) {
                dir.listFiles()!!.forEach { it.delete() }
                gate = CountDownLatch(1)
                media = one
                asked.clear()
                stopWhen(engine, req) { fragments().count { "audio=1" in it } >= 3 }
                val had = resumable(dir, STEM)
                assertEquals(9, fragments().size)
                gate.countDown()
                media = next
                asked.clear()
                val progress = CopyOnWriteArrayList<ToolProgress>()
                val done = runBlocking { engine.download(req) { progress += it } }
                assertIs<Outcome.Success>(done, done.toString())
                assertEquals(FRAMES, frames(done.file))
                // One is enough to see that it's still the same film.
                assertEquals(pictures, asked.filter { it.startsWith("part_0_") }.toSet().size, "$asked")
                if (next === one) assertTrue(progress.all { it.done >= had }, "had $had, then said ${progress.map { it.done }}")
            }
        }
    }

    /** yt-dlp and ffmpeg go on when the server that runs them is killed, and then nobody is there to say that they are done. */
    @Test
    fun aStreamFinishedWithoutTheServerIsTakenAsItIs() {
        needsYtDlp()
        // What yt-dlp doesn't know it hands to ffmpeg, which plays it all the same.
        fun File.forFfmpeg() = apply { writeText(readText().replaceFirst("#EXTINF", "#EXT-X-KEY:METHOD=NEW,URI=\"key\"\n#EXTINF")) }
        val (plain, two) = film(1) to apart()
        val odd = folder("odd").also { plain.copyRecursively(it, overwrite = true) }.also { File(it, "index.m3u8").forFfmpeg() }
        val half = folder("half").also { two.copyRecursively(it, overwrite = true) }.also { File(it, "part_0.m3u8").forFfmpeg() }
        var media = plain
        var gate = CountDownLatch(0)
        LocalServer { ex ->
            val name = ex.requestURI.path.removePrefix("/")
            asked += name
            if (name.startsWith("part_1_")) gate.await(10, TimeUnit.SECONDS)
            ex.serve(media)
        }.use { server ->
            val engine = YtDlpEngine("yt-dlp", "ffmpeg")
            /** Downloads [from], undoes the last step, which is the engine's, and does it once more. What had to be fetched for that? */
            fun again(from: File): List<String> {
                media = from
                val req = request("${server.url}/${if (File(from, "master.m3u8").exists()) "master" else "index"}.m3u8")
                val done = engine.run(req)
                assertIs<Outcome.Success>(done, done.toString())
                val video = File(dir, "$STEM.mkv")
                assertTrue(done.file.renameTo(video))
                assertEquals(setOf(video.name, "$STEM.cut"), dir.list()!!.toSet())
                val length = video.length()
                val worth = resumable(dir, STEM)
                asked.clear()
                val taken = engine.run(req)
                assertIs<Outcome.Success>(taken, taken.toString())
                assertEquals(FRAMES, frames(taken.file))
                assertEquals(if (asked.isEmpty()) length else 0, worth)
                dir.listFiles()!!.forEach { it.delete() }
                return asked.toList()
            }
            assertEquals(emptyList(), again(plain))
            assertEquals(emptyList(), again(two))
            // Nobody was there to hear whether ffmpeg left something out.
            assertTrue(again(odd).isNotEmpty())
            assertTrue(again(half).isNotEmpty())
            // yt-dlp had joined the picture itself once, but it is ffmpeg's now.
            gate = CountDownLatch(1)
            media = two
            asked.clear()
            stopWhen(engine, request("${server.url}/master.m3u8")) { asked.any { it.startsWith("part_1_") } }
            gate.countDown()
            assertTrue(again(half).isNotEmpty())
        }
    }

    @Test
    fun aStopJustAfterTheVideoIsThereKeepsIt() {
        needsYtDlp()
        val media = film(1)
        LocalServer { ex ->
            asked += ex.requestURI.path.removePrefix("/")
            ex.serve(media)
        }.use { server ->
            val slow = File(folder("bin"), "yt-dlp").apply { writeText("#!/bin/sh\nyt-dlp \"$@\"\nexec sleep 60\n"); setExecutable(true) }
            val req = request("${server.url}/index.m3u8")
            stopWhen(YtDlpEngine(slow.absolutePath, "ffmpeg"), req) { File(dir, "$STEM.mkv").exists() && !File(dir, "$STEM.mp4").exists() }
            asked.clear()
            val done = YtDlpEngine("yt-dlp", "ffmpeg").run(req)
            assertIs<Outcome.Success>(done, done.toString())
            assertEquals(FRAMES, frames(done.file))
            assertEquals(emptyList(), asked.toList())
        }
    }

    /**
     * Captured from yt-dlp 2026.12.12 with several connections: it gives up on a fragment, puts an earlier one in its place,
     * finishes the video and only says by its exit code that something was wrong.
     */
    @Test
    fun aVideoFinishedAfterAnErrorIsNotBelieved() {
        needsYtDlp()
        val media = film(1)
        LocalServer { ex ->
            asked += ex.requestURI.path.removePrefix("/")
            ex.serve(media)
        }.use { server ->
            val req = request("${server.url}/index.m3u8")
            // Stopped before it has said so, there is only the error to go by.
            for (end in listOf("exit 1", "exec sleep 60")) {
                val wrong = File(folder("bin"), "yt-dlp").apply {
                    writeText("#!/bin/sh\nprintf 'ERROR: \\r[download] Got error: HTTP Error 503: Service Unavailable. Giving up after 1 retries\\n'\nyt-dlp \"$@\"\n$end\n")
                    setExecutable(true)
                }
                val engine = YtDlpEngine(wrong.absolutePath, "ffmpeg")
                if (end == "exit 1") engine.run(req).let { assertTrue(it.transient && "503" in it.message, it.toString()) }
                else stopWhen(engine, req) { File(dir, "$STEM.mkv").exists() && !File(dir, "$STEM.mp4").exists() }
                assertEquals(12, fragments().size, "only the fragments are as the host sent them: ${dir.list()!!.toList()}")
                assertEquals(fragments().toSet() + "$STEM.cut", dir.list()!!.toSet())
                asked.clear()
                val done = YtDlpEngine("yt-dlp", "ffmpeg").run(req)
                assertIs<Outcome.Success>(done, done.toString())
                assertEquals(FRAMES, frames(done.file))
                assertEquals(1, asked.mapNotNull(::segment).size, "$asked")
                dir.listFiles()!!.forEach { it.delete() }
            }
        }
    }

    @Test
    fun aStopWhileFfmpegWritesTheVideoCostsNothingAndNeverLeavesHalfOfOne() {
        needsYtDlp()
        var media = temp
        LocalServer { ex ->
            asked += ex.requestURI.path.removePrefix("/")
            ex.serve(media)
        }.use { server ->
            // An ffmpeg that is in the middle of the video for as long as it is let.
            val slow = File(folder("bin"), "ffmpeg").apply {
                writeText("#!/bin/sh\nfor last; do :; done\ncase \"${'$'}last\" in *.mkv) echo half > \"${'$'}{last#file:}\"; exec sleep 60;; esac\nexec ffmpeg \"${'$'}@\"\n")
                setExecutable(true)
            }
            for ((film, playlist) in listOf(film(1) to "index.m3u8", apart() to "master.m3u8")) {
                media = film
                val req = request("${server.url}/$playlist")
                stopWhen(YtDlpEngine("yt-dlp", slow.absolutePath), req) { dir.listFiles()!!.any { it.extension == "mkv" && it.length() > 0 } }
                assertEquals(emptyList(), dir.list()!!.filter { it.endsWith(".mkv") }, "yt-dlp would call one of that name already downloaded")
                asked.clear()

                val done = YtDlpEngine("yt-dlp", "ffmpeg").run(req)
                assertIs<Outcome.Success>(done, done.toString())
                assertEquals(FRAMES, frames(done.file))
                assertEquals(emptyList(), asked.filter { it.endsWith(".ts") }, "everything was there and only needs writing again")
                dir.listFiles()!!.forEach { it.delete() }
            }
        }
    }

    @Test
    fun withoutFfmpegAPlainStreamIsStillDownloaded() {
        needsYtDlp()
        val media = film(1)
        // yt-dlp looks for ffmpeg by itself, so it gets a PATH with nothing but its Python.
        val bin = folder("bin")
        fun which(tool: String) = runBlocking { runTool(listOf("sh", "-c", "command -v $tool")).lines.single() }
        Files.createSymbolicLink(File(bin, "python3").toPath(), File(which("python3")).toPath())
        val alone = File(bin, "yt-dlp").apply { writeText("#!/bin/sh\nPATH='$bin' exec '${which("yt-dlp")}' \"$@\"\n"); setExecutable(true) }
        LocalServer { ex -> ex.serve(media) }.use { server ->
            val done = YtDlpEngine(alone.absolutePath, null).run(request("${server.url}/index.m3u8"))
            assertIs<Outcome.Success>(done, done.toString())
            assertEquals("ts", done.file.extension, "called what it is")
            assertEquals(FRAMES, frames(done.file))
        }
    }

    // ---- plain files --------------------------------------------------------------------------------------------

    private fun needsAria2() = assumeTrue(has("aria2c"), "aria2c isn't installed")

    /** [size] bytes that differ from place to place, and from those of another [seed]. */
    private fun body(size: Int, seed: Int = 1) = ByteArray(size) { ((it / 1000 + it) * 31 + seed).toByte() }

    /** Where in the file each request to [file] began. */
    private val starts = CopyOnWriteArrayList<Int>()

    /**
     * Serves [body] as a file host does, with [ranges] or without, or without even saying how long it is ([length] false).
     * Holds everything after [upTo] bytes of the file back until [held] is released.
     */
    private fun HttpExchange.file(body: ByteArray, ranges: Boolean = true, length: Boolean = true, upTo: Int = Int.MAX_VALUE) {
        val range = requestHeaders.getFirst("Range")?.takeIf { ranges }?.let { Regex("""bytes=(\d+)-(\d*)""").find(it) }
        val from = range?.groupValues?.get(1)?.toInt() ?: 0
        val end = (range?.groupValues?.get(2)?.toIntOrNull() ?: body.lastIndex).coerceAtMost(body.lastIndex) + 1
        starts += from
        if (ranges) responseHeaders.add("Accept-Ranges", "bytes")
        if (range != null) responseHeaders.add("Content-Range", "bytes $from-${end - 1}/${body.size}")
        sendResponseHeaders(if (range != null) 206 else 200, if (length) (end - from).toLong() else 0)
        responseBody.use { out ->
            var at = from
            while (at < end) {
                // Not for ever, so that a test that fails is over soon.
                if (at >= upTo && !held.await(10, TimeUnit.SECONDS)) held.countDown()
                val n = minOf(64 * 1024, end - at)
                out.write(body, at, n)
                at += n
            }
        }
    }

    private val partial get() = File(dir, "$STEM.download")

    private fun mib(n: Int) = n shl 20

    @Test
    fun aStoppedFileGoesOnWhereItStopped() {
        needsAria2()
        val body = body(mib(6))
        var delayMs = 0L
        LocalServer { ex -> Thread.sleep(delayMs); ex.file(body, upTo = mib(3)) }.use { server ->
            val engine = Aria2cEngine("aria2c")
            stopWhen(engine, request("${server.url}/film.mp4", 1)) { partial.length() >= mib(3) }
            // aria2c counts whole pieces; the file is as long as whatever got furthest.
            val had = resumable(dir, STEM)
            assertTrue(had in mib(1)..mib(3), "$had")
            held.countDown()
            starts.clear()
            // Long enough for aria2c to say what it has before the host has answered, which is nothing.
            delayMs = 1_500
            val progress = CopyOnWriteArrayList<ToolProgress>()
            val done = runBlocking { engine.download(request("${server.url}/film.mp4", 1)) { progress += it } }
            assertIs<Outcome.Success>(done, done.toString())
            assertTrue(progress.all { it.done >= had }, "went on from $had, then $progress")
            assertContentEquals(body, done.file.readBytes())
            // It asks for the whole file first, only to see that it is still the same one.
            assertTrue(starts.last() >= had, "asked for the file from $starts with $had bytes there")
            // Asked again with the video still there, because the database couldn't be told that it is.
            starts.clear()
            assertEquals(done, engine.run(request("${server.url}/film.mp4", 1)))
            assertEquals(emptyList(), starts)
            assertEquals(listOf(done.file.name), dir.list()!!.toList())
        }
    }

    @Test
    fun aHostThatCannotContinueAFileStartsItOver() {
        needsAria2()
        val body = body(mib(4))
        LocalServer { ex -> ex.file(body, ranges = false, upTo = mib(2)) }.use { server ->
            val engine = Aria2cEngine("aria2c")
            stopWhen(engine, request("${server.url}/film.mp4")) { partial.length() >= mib(2) }
            held.countDown()
            // aria2c itself refuses (exit 8), and would again at every later try.
            val done = engine.run(request("${server.url}/film.mp4"))
            assertIs<Outcome.Success>(done, done.toString())
            assertContentEquals(body, done.file.readBytes())
        }
    }

    @Test
    fun oneWrongAnswerDoesNotStartAFileOver() {
        needsAria2()
        val body = body(mib(6))
        // Only the whole file, although the client asks for the rest of it: an expired cache does this.
        val wrong = AtomicInteger()
        LocalServer { ex -> ex.file(body, ranges = ex.requestHeaders.getFirst("Range") == null || wrong.getAndDecrement() <= 0, upTo = mib(3)) }.use { server ->
            val engine = Aria2cEngine("aria2c")
            // Over one connection, what is there doesn't show that the host ever sent parts of it.
            stopWhen(engine, request("${server.url}/film.mp4", 1)) { partial.length() >= mib(3) }
            val had = resumable(dir, STEM)
            assertTrue(had >= mib(1), "$had")
            held.countDown()
            wrong.set(1)
            starts.clear()
            val done = engine.run(request("${server.url}/film.mp4", 1))
            assertIs<Outcome.Success>(done, done.toString())
            assertContentEquals(body, done.file.readBytes())
            assertTrue(starts.last() >= had, "went on from $starts with $had bytes there")
        }
    }

    @Test
    fun aHostThatSentPartsOfAFileIsWaitedFor() {
        needsAria2()
        val body = body(mib(16))
        var ranges = true
        LocalServer { ex ->
            val from = ex.requestHeaders.getFirst("Range")?.let { Regex("""\d+""").find(it)?.value?.toInt() } ?: 0
            // Each of the connections gets a little way.
            ex.file(body, ranges = ranges, upTo = if (ranges) from + mib(2) else Int.MAX_VALUE)
        }.use { server ->
            val engine = Aria2cEngine("aria2c", tries = 1)
            stopWhen(engine, request("${server.url}/film.mp4")) { starts.size >= 2 && partial.length() >= mib(9) }
            val had = resumable(dir, STEM)
            assertTrue(had >= mib(1), "$had")
            held.countDown()
            ranges = false
            // It can only have the second half from a host that sends it, so nobody throws hours of download away for this.
            val refused = engine.run(request("${server.url}/film.mp4"))
            assertTrue(refused is Outcome.Failed && refused.transient, refused.toString())
            assertEquals(had, resumable(dir, STEM))
            ranges = true
            starts.clear()
            val done = engine.run(request("${server.url}/film.mp4"))
            assertIs<Outcome.Success>(done, done.toString())
            assertContentEquals(body, done.file.readBytes())
        }
    }

    @Test
    fun aPageInsteadOfTheRestLeavesWhatIsThere() {
        needsAria2()
        val body = body(mib(6))
        val page = "<!doctype html><title>Download limit reached</title>${"x".repeat(100_000)}".toByteArray()
        /** Whether the page says how long it is; null while the host sends the file. */
        var pageLength: Boolean? = null
        LocalServer { ex ->
            val says = pageLength
            if (says == null) ex.file(body, upTo = mib(3))
            else {
                ex.responseHeaders.add("Content-Type", "text/html")
                ex.sendResponseHeaders(200, if (says) page.size.toLong() else 0)
                ex.responseBody.use { it.write(page) }
            }
        }.use { server ->
            val engine = Aria2cEngine("aria2c")
            stopWhen(engine, request("${server.url}/film.mp4", 1)) { partial.length() >= mib(3) }
            val had = resumable(dir, STEM)
            held.countDown()
            for (says in listOf(true, false)) {
                pageLength = says
                val refused = engine.run(request("${server.url}/film.mp4", 1))
                // Not the same as a link that has nothing but a page: it did send the file, and may again.
                assertTrue(refused is Outcome.Failed && refused.transient, refused.toString())
                assertEquals("The host sent something else than the rest of the video", refused.message)
                assertEquals(had, resumable(dir, STEM), "with a length: $says")
            }
            pageLength = null
            starts.clear()
            val done = engine.run(request("${server.url}/film.mp4", 1))
            assertIs<Outcome.Success>(done, done.toString())
            assertContentEquals(body, done.file.readBytes())
            assertTrue(starts.last() >= had, "went on from $starts with $had bytes there")
        }
    }

    @Test
    fun aFileFinishedWithoutTheServerIsTakenAsItIs() {
        needsAria2()
        val body = body(mib(6))
        LocalServer { ex -> ex.file(body, upTo = mib(3)) }.use { server ->
            val engine = Aria2cEngine("aria2c", tries = 1)
            // It says how long the file is once a second.
            stopWhen(engine, request("${server.url}/film.mp4", 1)) { partial.length() >= mib(3) && File(dir, "$STEM.size").isFile }
            val left = dir.listFiles()!!.associate { it.name to it.readBytes() }
            // aria2c goes on when the server is killed, and deletes its control file once it is done.
            partial.writeBytes(body)
            assertTrue(File(dir, "$STEM.download.aria2").delete())
            assertEquals(body.size.toLong(), resumable(dir, STEM), "the manager keeps the link that got furthest")
            starts.clear()
            val done = engine.run(request("${server.url}/film.mp4", 1))
            assertIs<Outcome.Success>(done, done.toString())
            assertContentEquals(body, done.file.readBytes())
            assertEquals(emptyList(), starts)
            assertEquals(listOf(done.file.name), dir.list()!!.toList())

            // Without the control file, one that isn't as long as it should be says nothing about what is in it.
            done.file.delete()
            left.filterKeys { !it.endsWith(".aria2") }.forEach { (name, bytes) -> File(dir, name).writeBytes(bytes) }
            assertEquals(0, resumable(dir, STEM))
            held.countDown()
            val again = engine.run(request("${server.url}/film.mp4", 1))
            assertIs<Outcome.Success>(again, again.toString())
            assertContentEquals(body, again.file.readBytes())
            assertEquals(0, starts.first())
        }
    }

    @Test
    fun aPlaylistOfferedAsAFileIsNotAVideo() {
        needsAria2()
        val playlist = "#EXTM3U\n" + (1..3000).joinToString("\n") { "#EXTINF:4,\nhttps://cdn.example/a/long/path/segment$it.ts" }
        LocalServer { ex -> ex.respond(200, playlist, "application/vnd.apple.mpegurl") }.use { server ->
            val refused = Aria2cEngine("aria2c").run(request("${server.url}/film.mp4"))
            assertIs<Outcome.Invalid>(refused, refused.toString())
            assertEquals(emptyList(), dir.list()!!.toList())
        }
    }

    @Test
    fun anotherFileUnderTheSameLinkStartsOver() {
        needsAria2()
        var body = body(mib(4))
        LocalServer { ex -> ex.file(body, upTo = mib(2)) }.use { server ->
            val engine = Aria2cEngine("aria2c")
            stopWhen(engine, request("${server.url}/film.mp4")) { partial.length() >= mib(2) }
            held.countDown()
            body = body(mib(3) + 12345, seed = 7)
            val done = engine.run(request("${server.url}/film.mp4"))
            assertIs<Outcome.Success>(done, done.toString())
            assertContentEquals(body, done.file.readBytes())
        }
    }

    @Test
    fun aFileOfUnknownLengthIsNeverContinued() {
        needsAria2()
        var body = body(mib(4))
        LocalServer { ex -> ex.file(body, length = false, upTo = mib(2)) }.use { server ->
            val engine = Aria2cEngine("aria2c")
            stopWhen(engine, request("${server.url}/film.mp4")) { partial.length() >= mib(1) }
            assertEquals(0, resumable(dir, STEM), "nothing says how much of it is right")
            held.countDown()
            // aria2c would append to it whatever comes now.
            body = body(mib(4), seed = 7)
            val done = engine.run(request("${server.url}/film.mp4"))
            assertIs<Outcome.Success>(done, done.toString())
            assertContentEquals(body, done.file.readBytes())
        }
    }

    @Test
    fun anEmptyControlFileDoesNotBlockADownloadForEver() {
        needsAria2()
        val body = body(mib(2))
        LocalServer { ex -> ex.file(body) }.use { server ->
            // What a full disk leaves behind.
            partial.writeBytes(ByteArray(mib(1)))
            File(dir, "$STEM.download.aria2").createNewFile()
            assertEquals(0, resumable(dir, STEM))
            val done = Aria2cEngine("aria2c").run(request("${server.url}/film.mp4"))
            assertIs<Outcome.Success>(done, done.toString())
            assertContentEquals(body, done.file.readBytes())
        }
    }

    @Test
    fun aFileHostSaysWhetherWaitingHelps() {
        needsAria2()
        val engine = Aria2cEngine("aria2c", tries = 1)
        val address = LocalServer { ex -> ex.requestURI.path.filter { it.isDigit() }.toIntOrNull()?.let { ex.respond(it, "") } ?: ex.close() }.use { server ->
            for ((status, passes) in mapOf(408 to true, 429 to true, 500 to true, 503 to true, 403 to false, 410 to false)) {
                engine.run(request("${server.url}/$status.mkv")).let { assertTrue(it.transient == passes && it.tryNext, "$status: $it") }
            }
            // This one hangs up without a word.
            engine.run(request("${server.url}/film.mkv")).let { assertTrue(it.transient && it.tryNext, it.toString()) }
            server.url
        }
        engine.run(request("$address/gone.mp4")).let { assertTrue(it.transient && it.tryNext, it.toString()) }
    }

    private companion object {
        const val STEM = "ab12"
        const val FRAMES = 300
        /** A packet of a transport stream that players skip. */
        val EMPTY_PACKET = ByteArray(188) { if (it == 0) 0x47 else if (it == 1) 0x1f else if (it == 3) 0x10 else -1 }
    }
}
