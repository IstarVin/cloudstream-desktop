package desktop

import desktop.api.DownloadDto
import desktop.db.Database
import desktop.download.Aria2cEngine
import desktop.download.Candidate
import desktop.download.DownloadLinks
import desktop.download.DownloadManager
import desktop.download.DownloadRow
import desktop.download.DownloadStore
import desktop.download.Resolved
import desktop.download.ToolPartials
import desktop.download.YtDlpEngine
import desktop.download.runTool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * [DownloadManager] driving the real aria2c and yt-dlp against a local server (skipped when a tool isn't installed):
 * the whole path from the queue to the file on disk, and that stopping a download really stops the tool.
 */
class DownloadIntegrationTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val root = createTempDirectory("dl-root").toFile()

    @AfterTest
    fun stop() = scope.cancel()

    private fun has(tool: String, flag: String = "--version") = runCatching { runBlocking { runTool(listOf(tool, flag)).exit == 0 } }.getOrDefault(false)

    /** Offers one link; [type] says which tool takes it. */
    private class Links(val type: String = "VIDEO", val title: String = "Real Movie", val url: () -> String) : DownloadLinks {
        override suspend fun ready() {}
        override suspend fun describe(provider: String, url: String, data: String, showNsfw: Boolean) =
            DownloadRow(provider = provider, url = url, data = data, title = title, type = "Movie")
        override fun pinned(linkId: String) = Triple(linkId, linkId, 1080)
        override suspend fun resolve(row: DownloadRow, fresh: Boolean) =
            Resolved(listOf(Candidate("cdn", "cdn", 1080, type, prepare = { url() to mapOf("X-Token" to "abc") })), emptyList())
    }

    private fun manager(links: DownloadLinks, root: File = this.root): DownloadManager {
        val store = DownloadStore(Database(File(createTempDirectory("dl-db").toFile(), "dl.db")))
        val engine = { type: String -> if (type == "M3U8") YtDlpEngine("yt-dlp", "ffmpeg") else Aria2cEngine("aria2c") }
        return DownloadManager(scope, store, links, root, engine, ToolPartials, { 2 }, { 4 }, { false }).also { it.start() }
    }

    private fun DownloadManager.await(id: Long, what: String, predicate: (DownloadDto) -> Boolean): DownloadDto = runBlocking {
        try {
            withTimeout(30_000) {
                while (true) {
                    items.value.firstOrNull { it.id == id }?.takeIf(predicate)?.let { return@withTimeout it }
                    delay(20)
                }
                @Suppress("UNREACHABLE_CODE") error("unreachable")
            }
        } catch (e: Exception) {
            error("Timed out waiting for $what; last: ${items.value.firstOrNull { it.id == id }}")
        }
    }

    /** Every running process whose command line mentions [needle] (the download folder is unique per test). */
    private fun toolsRunning(needle: String) = ProcessHandle.allProcesses()
        .filter { it.info().commandLine().map { c -> needle in c }.orElse(false) }.count()

    private fun waitForTools(needle: String, what: String, m: DownloadManager? = null) = runBlocking {
        try { withTimeout(10_000) { while (toolsRunning(needle) == 0L) delay(50) } } catch (e: Exception) { error("$what: no tool process started; ${m?.items?.value}") }
    }

    private fun waitForNoTools(needle: String) = runBlocking {
        withTimeout(10_000) { while (toolsRunning(needle) > 0) delay(50) }
    }

    @Test
    fun theQueueDownloadsARealFileThroughAria2c() {
        assumeTrue(has("aria2c"), "aria2c isn't installed")
        val body = ByteArray(2_000_000) { (it % 251).toByte() }
        val tokens = mutableListOf<String?>()
        LocalServer { ex ->
            synchronized(tokens) { tokens += ex.requestHeaders.getFirst("X-Token") }
            ex.respond(200, body, "video/mp4")
        }.use { server ->
            val m = manager(Links { "${server.url}/movie.mp4" })
            val d = runBlocking { m.enqueue("Prov", "https://site.example/m", "m1", null, showNsfw = false) }
            val done = m.await(d.id, "done") { it.status == DownloadRow.DONE }
            val file = File(assertNotNull(m.row(d.id)?.filePath))
            assertTrue(file.isFile && file.startsWith(root), file.toString())
            assertContentEquals(body, file.readBytes())
            assertTrue(tokens.isNotEmpty() && tokens.all { it == "abc" }, "headers must reach the server: $tokens")
            assertEquals(body.size.toLong(), done.bytesDone)
            assertEquals(0L, toolsRunning(root.absolutePath))
            // No header config (it holds the secrets) is left behind in the temp folder.
            val tmp = File(System.getProperty("java.io.tmpdir"))
            assertFalse(tmp.listFiles().orEmpty().any { it.isFile && it.length() < 4096 && runCatching { "X-Token" in it.readText() }.getOrDefault(false) },
                "a header config file was left in $tmp")
        }
    }

    @Test
    fun pausingCancellingAndDeletingKillTheToolAndItsFiles() {
        assumeTrue(has("aria2c"), "aria2c isn't installed")
        val hits = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        LocalServer { ex ->
            hits.incrementAndGet()
            // Trickles the body out so the download is still running when the test stops it; honours Range like a real file server.
            val total = 3_000_000L
            val range = Regex("""bytes=(\d+)-(\d*)""").find(ex.requestHeaders.getFirst("Range") ?: "")
            val from = range?.groupValues?.get(1)?.toLong() ?: 0L
            val to = range?.groupValues?.get(2)?.toLongOrNull()?.coerceAtMost(total - 1) ?: (total - 1)
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.responseHeaders.add("Accept-Ranges", "bytes")
            if (range != null) ex.responseHeaders.add("Content-Range", "bytes $from-$to/$total")
            ex.sendResponseHeaders(if (range != null) 206 else 200, to - from + 1)
            ex.responseBody.use { out ->
                var left = to - from + 1
                val chunk = ByteArray(30_000) { 1 }
                while (left > 0) {
                    if (release.isCompleted) return@use
                    val n = minOf(left, chunk.size.toLong()).toInt()
                    out.write(chunk, 0, n); out.flush(); left -= n
                    Thread.sleep(100)
                }
            }
        }.use { server ->
            val m = manager(Links { "${server.url}/slow.mp4" })
            val d = runBlocking { m.enqueue("Prov", "https://site.example/m", "slow", null, showNsfw = false) }
            m.await(d.id, "downloading with progress") { it.status == DownloadRow.DOWNLOADING && hits.get() > 0 }
            waitForTools(root.absolutePath, "first run")

            runBlocking { m.pause(d.id) }
            m.await(d.id, "paused") { it.status == DownloadRow.PAUSED }
            waitForNoTools(root.absolutePath)

            runBlocking { m.resume(d.id) }
            m.await(d.id, "downloading again") { it.status == DownloadRow.DOWNLOADING }
            waitForTools(root.absolutePath, "after resume", m)

            runBlocking { m.cancel(d.id) }
            m.await(d.id, "stopped") { it.status == DownloadRow.STOPPED }
            waitForNoTools(root.absolutePath)
            assertEquals(emptyList(), root.walkTopDown().filter { it.isFile }.toList(), "cancel must remove partial files")

            // Delete while it runs: the row and the tool both go away.
            runBlocking { m.resume(d.id) }
            m.await(d.id, "downloading a third time") { it.status == DownloadRow.DOWNLOADING }
            waitForTools(root.absolutePath, "third run")
            runBlocking { m.delete(d.id, files = true) }
            waitForNoTools(root.absolutePath)
            assertEquals(null, m.row(d.id))
            assertEquals(emptyList(), root.walkTopDown().filter { it.isFile }.toList())
            release.complete(Unit)
        }
    }

    @Test
    fun ytDlpHandlesPercentDollarAndTildeInNames() {
        assumeTrue(has("yt-dlp") && has("ffmpeg", "-version"), "yt-dlp or ffmpeg isn't installed")
        val media = createTempDirectory("hls").toFile()
        val made = runBlocking {
            runTool(listOf("ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=160x120:rate=25", "-t", "4",
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-f", "hls", "-hls_time", "2", "-hls_list_size", "0",
                "-hls_segment_filename", "${media.absolutePath}/seg%d.ts", "${media.absolutePath}/index.m3u8"))
        }
        assumeTrue(made.exit == 0, "ffmpeg couldn't make test HLS: ${made.lines}")
        LocalServer { ex ->
            val name = ex.requestURI.path.removePrefix("/")
            val file = File(media, if (name == "playlist") "index.m3u8" else name)
            if (file.isFile) ex.respond(200, file.readBytes(), "application/octet-stream") else ex.respond(404, "")
        }.use { server ->
            for (title in listOf("Show 50% S1", "\$HOME S1E2", "~root S1", "%(title)s \$(id) \${x}")) {
                val root = File(createTempDirectory("dl").toFile(), "100% %(title)s \$HOME ~").apply { mkdirs() }
                val m = manager(Links("M3U8", title) { "${server.url}/playlist" }, root)
                val d = runBlocking { m.enqueue("Prov", "https://site.example/m", title, null, showNsfw = false) }
                m.await(d.id, title) { it.status == DownloadRow.DONE }
                val movies = File(root, "Movies")
                assertEquals(listOf("$title.mkv"), movies.list().orEmpty().toList(), "$title left other files behind")
                assertTrue(File(movies, "$title.mkv").length() > 1000, title)
            }
        }
    }
}
