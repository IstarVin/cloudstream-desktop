package com.istarvin.cloudstream.player

import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.Collections
import kotlin.random.Random

class SequentialSessionTest {
    private lateinit var dir: File
    private val data = Random(7).nextBytes(300_000)
    private val http = OkHttpClient()

    /** Range headers of each request, in order (null when there was none). */
    private val ranges: MutableList<String?> = Collections.synchronizedList(ArrayList())

    @Before fun setUp() { dir = Files.createTempDirectory("session").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    /** A one-request-per-connection HTTP server; [answer] handles the n-th request (from 0). */
    private fun serve(answer: (n: Int, range: String?, out: OutputStream) -> Unit): Pair<String, ServerSocket> {
        val server = ServerSocket(0)
        Thread {
            var n = 0
            while (!server.isClosed) {
                val socket: Socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    val reader = it.getInputStream().bufferedReader()
                    var range: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
                    }
                    ranges.add(range)
                    runCatching { answer(n++, range, it.getOutputStream()) }
                }
            }
        }.apply { isDaemon = true; start() }
        return "http://127.0.0.1:${server.localPort}/video.mkv" to server
    }

    private fun OutputStream.head(status: String, length: Int, extra: String = "") {
        write("HTTP/1.1 $status\r\nContent-Length: $length\r\nConnection: close\r\n$extra\r\n".toByteArray())
    }

    private fun readAll(session: SequentialSession): ByteArray {
        session.start()
        session.awaitHeaders()
        val out = ByteArray(data.size)
        var pos = 0
        while (true) {
            val n = session.read(pos.toLong(), out, pos, minOf(8192, out.size - pos))
            if (n < 0) break
            pos += n
            if (pos == out.size) {
                assertEquals(-1, session.read(pos.toLong(), out, 0, 1))
                break
            }
        }
        assertEquals(data.size, pos)
        return out
    }

    @Test fun reconnectsAndSkipsWhatItHasWhenTheHostIgnoresRange() {
        val (url, server) = serve { n, _, out ->
            out.head("200 OK", data.size)
            // The first connection drops part way; the second sends the whole file again.
            out.write(data, 0, if (n == 0) 100_000 else data.size)
            out.flush()
        }
        val session = SequentialSession(url, http, emptyMap(), File(dir, "a"), retryDelayMs = 10)
        try {
            assertArrayEquals(data, readAll(session))
            assertEquals(null, ranges[0])
            assertTrue("asked for the rest: $ranges", ranges[1]!!.matches(Regex("bytes=\\d+-")))
        } finally {
            session.close()
            server.close()
        }
    }

    @Test fun reconnectsWithRangeWhenTheHostHonoursIt() {
        val (url, server) = serve { n, range, out ->
            if (n == 0) {
                out.head("200 OK", data.size)
                out.write(data, 0, 120_000)
            } else {
                val from = range!!.removePrefix("bytes=").removeSuffix("-").toInt()
                out.head("206 Partial Content", data.size - from, "Content-Range: bytes $from-${data.size - 1}/${data.size}\r\n")
                out.write(data, from, data.size - from)
            }
            out.flush()
        }
        val session = SequentialSession(url, http, emptyMap(), File(dir, "b"), retryDelayMs = 10)
        try {
            assertArrayEquals(data, readAll(session))
            assertEquals(2, ranges.size)
        } finally {
            session.close()
            server.close()
        }
    }

    @Test fun anErrorOnTheFirstRequestIsReportedWithoutRetrying() {
        val (url, server) = serve { _, _, out ->
            out.head("404 Not Found", 0)
            out.flush()
        }
        val session = SequentialSession(url, http, emptyMap(), File(dir, "c"), retryDelayMs = 10)
        try {
            session.start()
            session.awaitHeaders()
            fail("A 404 must be reported")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("404"))
            assertEquals(1, ranges.size)
        } finally {
            session.close()
            server.close()
        }
    }

    @Test fun givesUpAfterTheRetriesWhenNothingNewArrives() {
        val (url, server) = serve { n, _, out ->
            out.head("200 OK", data.size)
            if (n == 0) out.write(data, 0, 50_000)
            out.flush()
        }
        val session = SequentialSession(url, http, emptyMap(), File(dir, "d"), retries = 2, retryDelayMs = 10)
        try {
            session.start()
            session.awaitHeaders()
            val buf = ByteArray(8192)
            var pos = 0L
            try {
                while (true) {
                    val n = session.read(pos, buf, 0, buf.size)
                    if (n < 0) fail("A cut-off file must not end cleanly")
                    pos += n
                }
            } catch (e: IOException) {
                assertEquals(50_000L, pos)
            }
            assertEquals(3, ranges.size)
        } finally {
            session.close()
            server.close()
        }
    }
}
