package com.istarvin.cloudstream.data

import com.istarvin.cloudstream.ui.userMessage
import desktop.api.DownloadBulkRequest
import desktop.api.DownloadChanges
import desktop.api.DownloadDto
import desktop.api.DownloadRequest
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as web/src/lib/downloads.test.ts, so the two clients word a download the same way. */
class DownloadsTest {
    private val mb = 1024L * 1024
    private val base = DownloadDto(
        id = 1, provider = "P", url = "u", data = "d", title = "Show", season = 1, episode = 2, episodeName = "Pilot",
        mode = "auto", status = "downloading", bytesDone = 512 * mb, bytesTotal = 2048 * mb, speed = 5 * mb, eta = 300,
        position = 0, created = 0, updated = 0,
    )

    @Test fun formatsSizes() {
        assertEquals("900 B", formatBytes(900))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("300 MB", formatBytes(300 * mb))
    }

    @Test fun carriesRoundingIntoTheNextUnit() {
        assertEquals("1.0 MB", formatBytes(1048575))
        assertEquals("1.0 KB", formatBytes(1024))
        assertEquals("1023 B", formatBytes(1023))
        assertEquals("1.0 GB", formatBytes(1024 * mb - 1))
        assertEquals("100 KB", formatBytes(102349))
    }

    @Test fun formatsTimeLeftWithoutCarryingTo60() {
        assertEquals("5s", formatEta(5.0))
        assertEquals("59s", formatEta(59.0))
        assertEquals("1 min", formatEta(60.0))
        assertEquals("2 min", formatEta(90.0))
        assertEquals("1 h", formatEta(3599.0))
        assertEquals("1 h", formatEta(3600.0))
        assertEquals("2 h", formatEta(7199.0))
        assertEquals("1 h 30 min", formatEta(5400.0))
        assertEquals("1 min", formatEta(59.6))
    }

    @Test fun labelsEpisodesAndMovies() {
        assertEquals("S1 E2 · Pilot", base.label())
        assertEquals("E2", base.copy(season = null, episodeName = null).label())
        assertEquals("Show", base.copy(episode = null, episodeName = null).label())
        assertEquals("The Movie", base.copy(episode = null, episodeName = "The Movie").label())
    }

    @Test fun describesProgress() {
        assertEquals("512 MB of 2.0 GB · 5.0 MB/s · 5 min left", base.statusText())
        assertEquals(0.25f, base.fraction())
        assertNull(base.copy(bytesTotal = 0).fraction())
        assertEquals(1f, base.copy(status = "done").fraction())
        assertEquals("Failed: No links", base.copy(status = "failed", error = "No links").statusText())
    }

    @Test fun describesEveryStatus() {
        fun at(status: String, block: DownloadDto.() -> DownloadDto = { this }) = base.copy(status = status).block().statusText()
        assertEquals("Queued", at("pending"))
        assertEquals("Loading links…", at("resolving"))
        assertEquals("512 MB", at("downloading") { copy(bytesTotal = 0, speed = 0, eta = null) })
        assertEquals("512 MB of 2.0 GB · 5.0 MB/s · 2 h left", at("downloading") { copy(eta = 7199) })
        assertEquals("Paused · 512 MB", at("paused"))
        assertEquals("Paused", at("paused") { copy(bytesDone = 0) })
        assertEquals("Downloaded · 512 MB", at("done"))
        assertEquals("Downloaded", at("done") { copy(bytesDone = 0) })
        assertEquals("Failed", at("failed"))
        assertEquals("Stopped", at("stopped"))
    }

    @Test fun onlyEpisodesWithoutADownloadOrWithAStoppedOneNeedQueuing() {
        val list = listOf(
            base.copy(id = 1, data = "a", status = "done"),
            base.copy(id = 2, data = "b", status = "stopped"),
            base.copy(id = 3, data = "c", status = "failed"),
            base.copy(id = 4, provider = "Other", data = "d", status = "pending"),
        )
        assertFalse(list.needsDownload("P", "a"))
        assertTrue(list.needsDownload("P", "b"))
        assertFalse(list.needsDownload("P", "c"))
        assertTrue(list.needsDownload("P", "d"))
        assertTrue(list.needsDownload("P", "new"))
        assertEquals(2L, list.find("P", "b")?.id)
    }

    /** Removes two downloads against a server that answers every request with [status]. */
    private fun removeTwo(status: String): BulkResult = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().use { socket ->
                    val request = socket.getInputStream().bufferedReader()
                    while (!request.readLine().isNullOrEmpty()) {}
                    socket.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }
        val scope = CoroutineScope(Job())
        try {
            val downloads = Downloads(Api(ServerConfig("http://127.0.0.1:${server.localPort}", "t")), scope)
            runBlocking { downloads.removeMany(listOf(base, base.copy(id = 2)), files = true) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun aDownloadTheServerNoLongerHasCountsAsRemoved() {
        val gone = removeTwo("404 Not Found")
        assertEquals(2, gone.queued)
        assertNull(gone.error)
        val refused = removeTwo("500 Internal Server Error")
        assertEquals(0, refused.queued)
        assertEquals(500, (refused.error as ApiException).code)
    }

    @Test fun namesTheVersionSoTheTwoRowsOfAnEpisodeAreTold() {
        assertEquals("S1 E2 · Pilot · Dubbed", base.copy(dub = "Dubbed").label())
        assertEquals("E2 · Subbed", base.copy(season = null, episodeName = null, dub = "Subbed").label())
    }

    @Test fun saysWhenAFinishedFileIsGoneAndWhyAQueuedOneWaits() {
        assertEquals("File no longer on the server", base.copy(status = "done", missing = true).statusText())
        assertEquals("Waiting: No connection", base.copy(status = "pending", error = "No connection").statusText())
    }

    @Test fun aFileRequestOutsideTheClientCarriesTheSessionAndTheNsfwChoice() {
        val api = Api(ServerConfig("http://127.0.0.1:1", "t"))
        assertEquals(mapOf("Authorization" to "Bearer t"), api.sessionHeaders())
        api.showNsfw = true
        assertEquals(mapOf("Authorization" to "Bearer t", "X-Show-NSFW" to "1"), api.sessionHeaders())
        api.showNsfw = false
        assertEquals("0", api.sessionHeaders()["X-Show-NSFW"])
    }

    private fun row(id: Long, data: String = "d$id", position: Int = 0, status: String = "pending") =
        base.copy(id = id, data = data, position = position, status = status)

    /** A [Downloads] on one thread, as the app's is on the main one. */
    private class Running(val downloads: Downloads, val api: Api, val scope: CoroutineScope, private val thread: CoroutineDispatcher) {
        /** Lets what was handed to that thread run until it has to wait. */
        suspend fun settle() = withContext(thread) {}
    }

    private fun withDownloads(server: FakeServer, block: Running.() -> Unit) {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { thread ->
            val scope = CoroutineScope(SupervisorJob() + thread)
            try {
                val api = Api(server.config)
                Running(Downloads(api, scope), api, scope, thread).block()
            } finally {
                scope.cancel()
            }
        }
    }

    private fun await(what: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!what()) {
            check(System.nanoTime() < deadline) { "Timed out" }
            Thread.sleep(5)
        }
    }

    private fun FakeServer.queued() = requests.filter { it.path == "/api/downloads" }

    /** Queues "a", "b" and "c" against a server that holds its first answer back until [block] releases it. */
    private fun queueThree(block: suspend Running.(server: FakeServer, answer: CountDownLatch) -> Unit) {
        val answer = CountDownLatch(1)
        FakeServer { request, out ->
            when (request.path) {
                "/api/downloads" -> {
                    val data = json.decodeFromString<DownloadRequest>(request.body).data
                    if (data == "a") answer.await(10, TimeUnit.SECONDS)
                    out.reply(json.encodeToString(row(data[0].code.toLong(), data)))
                }
                "/api/downloads/bulk" -> out.reply("""{"changed":1}""")
                else -> out.reply("", "500 Internal Server Error")
            }
        }.use { server -> withDownloads(server) { runBlocking { block(server, answer) } } }
    }

    @Test fun queuingCarriesOnWhenTheScreenThatAskedForItGoes() = queueThree { server, answer ->
        val reported = LinkedBlockingQueue<BulkResult>()
        val screen = CoroutineScope(Job())
        screen.launch { downloads.startMany("P", "u", listOf("a", "b", "c")) { reported.add(it) }.await() }
        await { server.queued().size == 1 }
        screen.cancel()
        answer.countDown()
        assertEquals(BulkResult(3, 3), reported.poll(10, TimeUnit.SECONDS))
        assertEquals(3, server.queued().size)
        assertNull(downloads.queuing.value)
    }

    private fun stopsQueuing(action: BulkAction) = queueThree { server, answer ->
        coroutineScope {
            val queuing = downloads.startMany("P", "u", listOf("a", "b", "c"))
            await { server.queued().size == 1 }
            val bulk = async(start = CoroutineStart.UNDISPATCHED) { downloads.bulk(action, listOf(row(9))) }
            settle()
            answer.countDown()
            bulk.await()
            assertEquals(BulkResult(1, 3), queuing.await())
            assertEquals(1, server.queued().size)
            // The download that was on its way in is acted on too.
            val sent = json.decodeFromString<DownloadBulkRequest>(server.requests.single { it.path == "/api/downloads/bulk" }.body)
            assertEquals(listOf(9L, 'a'.code.toLong()), sent.ids)
        }
    }

    @Test fun pausingAllEndsTheQueuing() = stopsQueuing(BulkAction.Pause)

    @Test fun stoppingAllEndsTheQueuing() = stopsQueuing(BulkAction.Stop)

    @Test fun pairingWithAnotherServerEndsTheQueuing() = queueThree { server, answer ->
        val queuing = downloads.startMany("P", "u", listOf("a", "b", "c"))
        await { server.queued().size == 1 }
        api.server = ServerConfig("http://127.0.0.1:1", "other")
        answer.countDown()
        assertEquals(BulkResult(1, 3), queuing.await())
        assertEquals(1, server.queued().size)
        assertTrue(downloads.list.value.isEmpty())
    }

    /** What the person is told then. */
    private val moved = "The app is connected to another server now"

    @Test fun deletingSeveralEndsWhenTheAppLeavesTheirServer() {
        val answer = CountDownLatch(1)
        FakeServer { _, out -> answer.await(10, TimeUnit.SECONDS); out.reply("") }.use { left ->
            FakeServer { _, out -> out.reply("") }.use { next ->
                withDownloads(left) {
                    runBlocking {
                        val removing = downloads.removeInBackground(listOf(row(1), row(2)), files = true)
                        await { left.requests.size == 1 }
                        api.server = next.config
                        answer.countDown()
                        val result = removing.await()
                        assertEquals(1 to moved, result.queued to result.error?.userMessage())
                    }
                }
                // The same ids are other downloads there, and would go with their files.
                assertEquals(0, next.requests.size)
            }
        }
    }

    @Test fun stoppingAllIsNotSentToAnotherServer() = FakeServer { _, out -> out.reply("""{"changed":1}""") }.use { next ->
        queueThree { server, answer ->
            coroutineScope {
                downloads.startMany("P", "u", listOf("a", "b", "c"))
                await { server.queued().size == 1 }
                // Waits for the episode that is on its way in.
                val stopping = async(start = CoroutineStart.UNDISPATCHED) { runCatching { downloads.bulk(BulkAction.Stop, listOf(row(9))) } }
                settle()
                api.server = next.config
                answer.countDown()
                assertEquals(moved, stopping.await().exceptionOrNull()?.userMessage())
            }
        }
        assertEquals(0, next.requests.size)
    }

    @Test fun clearingKeepsARowThatHasMovedOn() {
        val streams = LinkedBlockingQueue<LinkedBlockingQueue<Pair<String, String>>>()
        var changed = 0
        FakeServer { request, out -> if (request.path == "/api/downloads/events") out.events(streams) else out.reply("""{"changed":$changed}""") }.use { server ->
            withDownloads(server) {
                val release = downloads.use(scope)
                runBlocking {
                    val failed = listOf(row(1, status = "failed"), row(2, status = "failed"))
                    checkNotNull(streams.poll(10, TimeUnit.SECONDS)).add("downloads" to json.encodeToString(failed))
                    withTimeout(10_000) { downloads.list.first { it == failed } }
                    // Retried on another device a moment ago, so the server leaves it alone.
                    downloads.bulk(BulkAction.Clear, failed.take(1))
                    assertEquals(failed, downloads.list.value)
                    changed = 2
                    downloads.bulk(BulkAction.Clear, failed)
                    assertEquals(emptyList<DownloadDto>(), downloads.list.value)
                }
                release()
            }
        }
    }

    @Test fun noChangeIsLostWhileTheAppIsBusy() {
        val streams = LinkedBlockingQueue<LinkedBlockingQueue<Pair<String, String>>>()
        FakeServer { request, out -> if (request.path == "/api/downloads/events") out.events(streams) else out.reply("", "500 Internal Server Error") }.use { server ->
            withDownloads(server) {
                val release = downloads.use(scope)
                runBlocking {
                    val frames = checkNotNull(streams.poll(10, TimeUnit.SECONDS))
                    frames.add("downloads" to json.encodeToString(listOf(row(1))))
                    withTimeout(10_000) { downloads.list.first { it.size == 1 } }
                    val (busy, free) = CountDownLatch(1) to CountDownLatch(1)
                    scope.launch { busy.countDown(); free.await(10, TimeUnit.SECONDS) }
                    busy.await(10, TimeUnit.SECONDS)
                    // A whole season added at once, say.
                    for (id in 2L..600L) frames.add("changes" to json.encodeToString(DownloadChanges(rows = listOf(row(id, position = id.toInt())))))
                    await { frames.isEmpty() }
                    Thread.sleep(300)
                    free.countDown()
                    withTimeout(10_000) { downloads.list.first { it.lastOrNull()?.id == 600L } }
                    assertEquals(600, downloads.list.value.size)
                }
                release()
            }
        }
    }

    @Test fun theToolsAreLookedForAgainWhenTheServerIsBack() {
        val streams = LinkedBlockingQueue<LinkedBlockingQueue<Pair<String, String>>>()
        var tools = ""
        FakeServer { request, out ->
            if (request.path == "/api/downloads/events") out.events(streams)
            else out.reply("""{"building":false,"plugins":0,"loaded":0,"providers":0,"mpvRunning":false,"authed":true,"loopback":false,"downloads":{"enabled":true$tools}}""")
        }.use { server ->
            withDownloads(server) {
                val release = downloads.use(scope)
                runBlocking {
                    withTimeout(10_000) { downloads.tools.first { it != null } }
                    assertFalse(downloads.available)
                    // They are installed, and the server is started again.
                    tools = ""","ytDlp":"1","aria2c":"1""""
                    checkNotNull(streams.poll(10, TimeUnit.SECONDS)).add(CLOSE)
                    checkNotNull(streams.poll(10, TimeUnit.SECONDS)).add("downloads" to "[]")
                    withTimeout(10_000) { downloads.tools.first { it?.available == true } }
                }
                release()
            }
        }
    }

    @Test fun changesApplyToWhatTheServerSentAndABrokenOneReopensTheStream() {
        val streams = LinkedBlockingQueue<LinkedBlockingQueue<Pair<String, String>>>()
        FakeServer { request, out ->
            when {
                request.path == "/api/downloads/events" -> out.events(streams)
                request.method == "DELETE" -> out.reply("")
                else -> out.reply("", "500 Internal Server Error")
            }
        }.use { server ->
            withDownloads(server) {
                val release = downloads.use(scope)
                runBlocking {
                    suspend fun shows(vararg ids: Long) = withTimeout(10_000) { downloads.list.first { all -> all.map { d -> d.id } == ids.toList() } }
                    val frames = checkNotNull(streams.poll(10, TimeUnit.SECONDS))
                    frames.add("downloads" to json.encodeToString(listOf(row(1, position = 1), row(2, position = 2))))
                    shows(1, 2)
                    // Dropped on screen, though the server kept it: the next change brings it back.
                    downloads.remove(row(2), false)
                    shows(1)
                    frames.add("changes" to json.encodeToString(DownloadChanges(rows = listOf(row(1, position = 1, status = "downloading")))))
                    shows(1, 2)
                    frames.add("changes" to json.encodeToString(DownloadChanges(rows = listOf(row(3, position = 1), row(4, position = 0)), removed = listOf(2))))
                    // By position, then id.
                    shows(4, 1, 3)
                    frames.add("changes" to "not json")
                    val again = checkNotNull(streams.poll(10, TimeUnit.SECONDS))
                    again.add("downloads" to json.encodeToString(listOf(row(5))))
                    shows(5)
                }
                release()
            }
            assertTrue(server.requests.filter { it.path == "/api/downloads/events" }.all { it.query == "delta=1" })
        }
    }

    @Test fun anActionWithTheStreamDownFetchesTheList() {
        var now = listOf(row(1, status = "downloading"))
        FakeServer { request, out ->
            when {
                request.path == "/api/downloads" && request.method == "GET" -> out.reply(json.encodeToString(now))
                request.path == "/api/downloads/1/pause" -> out.reply("")
                request.path == "/api/downloads/order" -> out.reply("")
                request.path == "/api/downloads/bulk" -> out.reply("""{"changed":1}""")
                else -> out.reply("", "500 Internal Server Error")
            }
        }.use { server ->
            withDownloads(server) {
                val release = downloads.use(scope)
                runBlocking {
                    withTimeout(10_000) { downloads.connected.first { up -> !up } }
                    now = listOf(row(1, status = "paused"))
                    downloads.action(row(1), "pause")
                    assertEquals(now, downloads.list.value)
                    now = listOf(row(2), row(1))
                    downloads.reorder(listOf(2, 1))
                    assertEquals(now, downloads.list.value)
                    now = listOf(row(2, status = "paused"))
                    downloads.bulk(BulkAction.Pause, listOf(row(2)))
                    assertEquals(now, downloads.list.value)
                }
                release()
            }
        }
    }

    @Test fun theServerIsAskedToLookForTheFilesOnceThereIsAList() {
        FakeServer { request, out -> out.reply(if (request.method == "GET") "[]" else json.encodeToString(row(1))) }.use { server ->
            withDownloads(server) {
                runBlocking {
                    downloads.checkFiles()
                    assertEquals(0, server.queued().size)
                    // A list, as the stream would bring it: from the fallback for a stream that is down.
                    val release = downloads.use(scope)
                    withTimeout(10_000) { downloads.connected.first { up -> !up } }
                    downloads.action(row(1), "pause")
                    withTimeout(10_000) { downloads.loaded.first { it } }
                    release()
                    val before = server.queued().size
                    downloads.checkFiles()
                    assertEquals(before + 1, server.queued().size)
                }
            }
        }
    }

    @Test fun anAnswerDoesNotReplaceSomethingNewerInTheList() {
        val answers = LinkedBlockingQueue<DownloadDto>()
        FakeServer { _, out -> out.reply(json.encodeToString(answers.remove())) }.use { server ->
            withDownloads(server) {
                fun listedAfter(answer: DownloadDto): DownloadDto {
                    answers.add(answer)
                    runBlocking { downloads.start("P", "u", "d") }
                    return downloads.list.value.single()
                }
                // The note that a download waits for room doesn't move `updated`.
                val waiting = row(1, status = "pending").copy(updated = 20, error = "Not enough disk space")
                assertEquals(waiting, listedAfter(waiting))
                assertEquals(waiting, listedAfter(waiting.copy(error = null)))
                assertEquals(waiting, listedAfter(waiting.copy(status = "failed", updated = 19)))
                val resolving = waiting.copy(status = "resolving", error = null, updated = 21)
                assertEquals(resolving, listedAfter(resolving))
            }
        }
    }

    @Test fun aSlowServerDoesNotKeepTheNextOneFromBeingAskedForItsTools() {
        val answer = CountDownLatch(1)
        fun status(version: String) = """{"building":false,"plugins":0,"loaded":0,"providers":0,"mpvRunning":false,"authed":true,"loopback":false,"downloads":{"enabled":true,"ytDlp":"$version"}}"""
        FakeServer { _, out ->
            answer.await(10, TimeUnit.SECONDS)
            out.reply(status("old"))
        }.use { slow ->
            FakeServer { _, out -> out.reply(status("new")) }.use { next ->
                withDownloads(slow) {
                    runBlocking {
                        val first = async(start = CoroutineStart.UNDISPATCHED) { downloads.refreshTools() }
                        await { slow.requests.size == 1 }
                        api.server = next.config
                        downloads.refreshTools()
                        assertEquals("new", downloads.tools.value?.ytDlp)
                        answer.countDown()
                        first.await()
                        assertEquals("new", downloads.tools.value?.ytDlp)
                    }
                }
            }
        }
    }
}

private class Request(val method: String, val path: String, val query: String, val body: String)

/** Answers each request with [answer], each on a thread of its own so one can be held back or left open. */
private class FakeServer(private val answer: (Request, OutputStream) -> Unit) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val config = ServerConfig("http://127.0.0.1:${socket.localPort}", "t")
    val requests = CopyOnWriteArrayList<Request>()

    init {
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val client = socket.accept()
                    thread(isDaemon = true) {
                        runCatching {
                            client.use {
                                val request = read(it.getInputStream())
                                requests.add(request)
                                answer(request, it.getOutputStream())
                            }
                        }
                    }
                }
            }
        }
    }

    private fun read(input: InputStream): Request {
        fun line() = buildString {
            while (true) {
                val c = input.read()
                if (c < 0 || c == '\n'.code) break
                if (c != '\r'.code) append(c.toChar())
            }
        }
        val (method, target) = line().split(' ')
        var length = 0
        while (true) {
            val header = line().ifEmpty { break }
            if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
        }
        val body = ByteArray(length)
        var at = 0
        while (at < length) at += input.read(body, at, length - at).also { check(it > 0) }
        return Request(method, target.substringBefore('?'), target.substringAfter('?', ""), String(body))
    }

    override fun close() = socket.close()
}

/** Ends the stream it is sent to, see [events]. */
private val CLOSE = "" to ""

/** Answers with an event stream: a queue is added to [streams], and what is put in that is sent. */
private fun OutputStream.events(streams: LinkedBlockingQueue<LinkedBlockingQueue<Pair<String, String>>>) {
    val frames = LinkedBlockingQueue<Pair<String, String>>()
    write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
    flush()
    streams.add(frames)
    while (true) {
        val (event, data) = frames.poll(10, TimeUnit.SECONDS)?.takeIf { it != CLOSE } ?: break
        write("event: $event\ndata: $data\n\n".toByteArray())
        flush()
    }
}

private fun OutputStream.reply(body: String, status: String = "200 OK") {
    val bytes = body.toByteArray()
    write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
    write(bytes)
    flush()
}
