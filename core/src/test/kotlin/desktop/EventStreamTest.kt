package desktop

import desktop.api.getEvents
import desktop.api.sse
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import kotlinx.coroutines.awaitCancellation
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EventStreamTest {
    /** Nothing is written that could fail, so only the closed connection tells. */
    @Test
    fun aClientThatLeavesEndsAStreamThatIsSilent() {
        val ended = CountDownLatch(1)
        val port = ServerSocket(0).use { it.localPort }
        val server = embeddedServer(CIO, port, "127.0.0.1") {
            routing {
                getEvents("/events") {
                    call.sse { emit ->
                        emit("first", "{}")
                        try { awaitCancellation() } finally { ended.countDown() }
                    }
                }
            }
        }.start()
        try {
            Socket("127.0.0.1", port).use { client ->
                client.soTimeout = 5_000
                client.getOutputStream().apply { write("GET /events HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); flush() }
                val lines = client.getInputStream().bufferedReader()
                while (checkNotNull(lines.readLine()) != "event: first") Unit
                assertTrue(ended.count == 1L, "it goes on while the client is there")

                client.shutdownOutput()
                assertTrue(ended.await(5, TimeUnit.SECONDS), "the stream went on without its client")
                assertEquals(-1, generateSequence { lines.read() }.first { it < 0 }, "the server's side is closed as well")
            }
        } finally {
            server.stop(0, 0)
        }
    }
}
