package desktop

import desktop.links.StreamProxy
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What a client of the proxy sees when the upstream connection dies in the middle of a body. It has to look broken: yt-dlp
 * and aria2c only fetch a segment again when they can tell it isn't whole. On the real engine, because the framing
 * (chunked, Content-Length) is what tells them.
 */
class ProxyCutOffTest {
    /** A host that gives each request the next of its [answers], and from then on the last one, then drops the connection. */
    private class DroppingHost(private vararg val answers: ByteArray) : AutoCloseable {
        constructor(head: String, body: ByteArray, tail: ByteArray = ByteArray(0)) : this((head + "\r\n\r\n").toByteArray() + body + tail)

        private val socket = ServerSocket(0)
        val url = "http://127.0.0.1:${socket.localPort}"
        val asked = AtomicInteger()

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = try { socket.accept() } catch (_: IOException) { break }
                    thread(isDaemon = true) {
                        client.use {
                            val reader = it.getInputStream().bufferedReader()
                            while (reader.readLine()?.isNotEmpty() == true) Unit
                            it.getOutputStream().apply { write(answers[asked.getAndIncrement().coerceAtMost(answers.size - 1)]); flush() }
                        }
                    }
                }
            }
        }

        override fun close() = socket.close()
    }

    /** How one response of the proxy ended for a client on a plain socket. */
    private class Seen(val head: String, val bytes: Int, val closed: Boolean, val finalChunk: Boolean)

    private fun fetch(proxy: StreamProxy, url: String, signed: Boolean = false, header: String = ""): Seen =
        serving(proxy) { port -> ask(port, proxy, url, signed, header) }

    /** Runs [block] with the port of a server for [proxy]. */
    private fun <T> serving(proxy: StreamProxy, block: (Int) -> T): T {
        val port = ServerSocket(0).use { it.localPort }
        val server = embeddedServer(CIO, port, "127.0.0.1") {
            routing { get("/proxy/{token}/{url}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["url"]!!) } }
        }.start()
        try {
            return block(port)
        } finally {
            server.stop(0, 0)
        }
    }

    private fun ask(port: Int, proxy: StreamProxy, url: String, signed: Boolean = false, header: String = ""): Seen =
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 3_000
            s.getOutputStream().apply { write("GET ${proxy.register(url, emptyMap(), null, decryptHls = signed, signed = signed)} HTTP/1.1\r\nHost: x\r\n$header\r\n".toByteArray()); flush() }
            read(s.getInputStream())
        }

    private fun read(input: InputStream): Seen {
        val all = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var closed = false
        while (true) {
            val n = try { input.read(buffer) } catch (_: SocketTimeoutException) { break } catch (_: IOException) { closed = true; break }
            if (n < 0) { closed = true; break }
            all.write(buffer, 0, n)
        }
        val text = all.toString(Charsets.ISO_8859_1)
        val body = text.substringAfter("\r\n\r\n")
        return Seen(text.substringBefore("\r\n\r\n"), body.length, closed, body.endsWith("0\r\n\r\n"))
    }

    private val half = ByteArray(200_000) { if (it % 188 == 0) 0x47 else it.toByte() }

    /** What ffmpeg asks for a segment with. */
    private val ffmpeg = "Range: bytes=0-\r\nIcy-MetaData: 1\r\nConnection: close\r\n"

    @Test
    fun aChunkedBodyCutOffUpstreamIsNotPassedOffAsWhole() {
        val chunk = "%x\r\n".format(half.size).toByteArray() + half + "\r\n".toByteArray()
        DroppingHost("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nTransfer-Encoding: chunked", chunk).use { host ->
            val seen = fetch(StreamProxy(), "${host.url}/seg5.ts")
            assertFalse(seen.finalChunk, "the last chunk says the segment is complete, but half of it is missing")
            assertTrue(seen.closed, "the client must be told by a closed connection")
        }
    }

    @Test
    fun aBodyShorterThanItsLengthClosesTheConnection() {
        DroppingHost("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${half.size * 2}", half).use { host ->
            val seen = fetch(StreamProxy(), "${host.url}/seg5.ts")
            assertTrue(seen.closed, "the client would wait for the missing bytes until it times out")
        }
    }

    /**
     * The end comes so soon after the data here that Ktor, once it has warmed up, may not have passed anything on yet. It would then
     * leave the connection open for 45 seconds.
     */
    @Test
    fun aSmallBodyThatBreaksOffClosesTheConnectionToo() {
        val part = half.copyOf(4_000)
        val chunk = "%x\r\n".format(part.size).toByteArray() + part + "\r\n".toByteArray()
        val clients = Executors.newFixedThreadPool(12)
        val proxy = StreamProxy()
        for ((framing, body) in listOf("Content-Length: 9000" to part, "Transfer-Encoding: chunked" to chunk)) {
            DroppingHost("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\n$framing", body).use { host ->
                val open = serving(proxy) { port ->
                    List(180) { clients.submit<Seen> { ask(port, proxy, "${host.url}/seg$it.ts") } }.count { !it.get().closed }
                }
                assertEquals(0, open, "$framing: the client would wait for the rest until it gives up")
            }
        }
        clients.shutdown()
    }

    @Test
    fun aDownloadGivesFfmpegAWholeSegmentOrNone() {
        // It takes what it got for all there is when the length isn't known, and leaves the rest of the segment out.
        val chunk = "%x\r\n".format(half.size).toByteArray() + half + "\r\n".toByteArray()
        val chunked = "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nTransfer-Encoding: chunked"
        for (host in listOf(DroppingHost(chunked, chunk), DroppingHost("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${half.size * 2}", half))) host.use {
            val seen = fetch(StreamProxy(segmentRetryMs = listOf(10)), "${host.url}/seg5.ts", signed = true, header = ffmpeg)
            assertTrue(seen.head.startsWith("HTTP/1.1 502"), seen.head)
        }
        DroppingHost(chunked, chunk, "0\r\n\r\n".toByteArray()).use { host ->
            val seen = fetch(StreamProxy(), "${host.url}/seg5.ts", signed = true, header = ffmpeg)
            assertTrue(seen.head.startsWith("HTTP/1.1 200") && "content-length: ${half.size}" in seen.head.lowercase(), seen.head)
            assertEquals(half.size, seen.bytes)
            // yt-dlp notices by itself, and gives up on one that stays silent for as long as a slow host may need for all of it.
            assertTrue("chunked" in fetch(StreamProxy(), "${host.url}/seg5.ts", signed = true).head.lowercase())
        }
    }

    @Test
    fun aHostInTroubleIsAskedAgainForFfmpegWhichNeverDoes() {
        val head = "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${half.size}\r\n\r\n".toByteArray()
        val (cutOff, whole) = head + half.copyOf(1_000) to head + half
        val busy = "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n".toByteArray()
        val gone = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()
        val page = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 28\r\n\r\n<html>Try again later</html>".toByteArray()
        val nothing = "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: 0\r\n\r\n".toByteArray()
        val noContent = "HTTP/1.1 204 No Content\r\n\r\n".toByteArray()
        fun ask(host: DroppingHost, header: String, signed: Boolean = true) =
            fetch(StreamProxy(segmentRetryMs = listOf(10, 10)), "${host.url}/seg5.ts", signed, header).head.substringBefore("\r\n") to host.asked.get()
        DroppingHost(cutOff, busy, whole).use { assertEquals("HTTP/1.1 200 OK" to 3, ask(it, ffmpeg)) }
        DroppingHost(page, nothing, whole).use { assertEquals("HTTP/1.1 200 OK" to 3, ask(it, ffmpeg)) }
        // Not for ever, and what the host says in the end is passed on.
        DroppingHost(busy).use { assertEquals("HTTP/1.1 503 Service Unavailable" to 3, ask(it, ffmpeg)) }
        for (answer in listOf(page, nothing, noContent)) DroppingHost(answer).use { assertEquals("HTTP/1.1 502 Bad Gateway" to 3, ask(it, ffmpeg)) }
        DroppingHost(gone, whole).use { assertEquals("HTTP/1.1 404 Not Found" to 1, ask(it, ffmpeg)) }
        // yt-dlp asks again by itself. And a player, which has ffmpeg in it as well, is better off with what there is right now.
        DroppingHost(busy, whole).use { assertEquals("HTTP/1.1 503 Service Unavailable" to 1, ask(it, "Connection: close\r\n")) }
        DroppingHost(busy, whole).use { assertEquals("HTTP/1.1 503 Service Unavailable" to 1, ask(it, ffmpeg, signed = false)) }
    }

    @Test
    fun aWholeBodyStillEndsNormally() {
        val chunk = "%x\r\n".format(half.size).toByteArray() + half + "\r\n".toByteArray()
        DroppingHost("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nTransfer-Encoding: chunked", chunk, "0\r\n\r\n".toByteArray()).use { host ->
            val seen = fetch(StreamProxy(), "${host.url}/seg5.ts")
            assertTrue(seen.finalChunk)
        }
        DroppingHost("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${half.size}", half).use { host ->
            assertEquals(half.size, fetch(StreamProxy(), "${host.url}/seg5.ts").bytes)
        }
    }
}
