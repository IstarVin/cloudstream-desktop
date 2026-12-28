package desktop

import com.sun.management.OperatingSystemMXBean
import desktop.links.StreamProxy
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import java.io.DataInputStream
import java.lang.management.ManagementFactory
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/** A player with a full buffer leaves the proxy's connection unread for most of a video. */
class ProxyFullClientTest {
    /** Ktor 3.5.2 tried to write again without a pause for as long as the client read nothing, which took a whole core. */
    @Test
    fun waitingForAClientThatDoesNotReadCostsNoCpu() {
        val video = ByteArray(32 shl 20) { (it * 31 + (it shr 16)).toByte() }
        val system = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean
        val proxy = StreamProxy()
        val port = ServerSocket(0).use { it.localPort }
        val server = embeddedServer(CIO, port, "127.0.0.1") {
            routing { get("/proxy/{token}/{url}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["url"]!!) } }
        }.start()
        try {
            LocalServer { it.respond(200, video, "video/mp4") }.use { host ->
                Socket().use { client ->
                    // Set before connecting, or the system makes room for more of the video.
                    client.receiveBufferSize = 64 * 1024
                    client.soTimeout = 10_000
                    client.connect(InetSocketAddress("127.0.0.1", port))
                    client.getOutputStream().apply {
                        write("GET ${proxy.register("${host.url}/video.mp4", emptyMap(), null)} HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".toByteArray())
                        flush()
                    }
                    val input = DataInputStream(client.getInputStream().buffered())
                    while (readLine(input).isNotEmpty()) Unit

                    // Until everything between the host and the client is full.
                    Thread.sleep(1_000)
                    val cpu = system.processCpuTime
                    val clock = System.nanoTime()
                    Thread.sleep(2_000)
                    val share = (system.processCpuTime - cpu).toDouble() / (System.nanoTime() - clock)
                    assertTrue(share < 0.5, "waiting took ${(share * 100).toInt()}% of a core")

                    // It goes on where it was as soon as there is room again.
                    assertContentEquals(video, ByteArray(video.size).also(input::readFully))
                }
            }
        } finally {
            server.stop(0, 0)
        }
    }

    private fun readLine(input: DataInputStream) = buildString {
        while (true) when (val c = input.read()) {
            -1, '\n'.code -> break
            '\r'.code -> Unit
            else -> append(c.toChar())
        }
    }
}
