package com.istarvin.cloudstream.data

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread

class ApiCallTest {
    /** Runs [block] with a server that gives its first caller [answer], word for word, and hangs up. */
    private fun <T> answering(answer: String, block: suspend (Api) -> T): T = ServerSocket(0).use { server ->
        thread(isDaemon = true) {
            server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                while (!reader.readLine().isNullOrEmpty()) Unit
                socket.getOutputStream().write(answer.toByteArray())
            }
        }
        runBlocking { withTimeout(10_000) { block(Api(ServerConfig("http://127.0.0.1:${server.localPort}", ""))) } }
    }

    private fun cutShort(status: String) = "HTTP/1.1 $status\r\nContent-Length: 100\r\nConnection: close\r\n\r\n{\"cut\":"

    @Test fun `a body cut short fails the call instead of leaving it waiting`() {
        val error = answering(cutShort("200 OK")) { api -> runCatching { api.status() }.exceptionOrNull() }
        assertTrue("$error", error is IOException)
    }

    @Test fun `an error cut short ends a stream of events`() {
        val error = answering(cutShort("500 Internal Server Error")) { api -> runCatching { api.links("P", "d").toList() }.exceptionOrNull() }
        assertEquals("$error", 500, (error as? ApiException)?.code)
    }

    @Test fun `a server is there when it answers itself`() {
        fun reachable(status: String) = answering("HTTP/1.1 $status\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}") { it.reachable() }
        assertTrue(reachable("200 OK"))
        assertTrue(reachable("401 Unauthorized"))
        assertFalse("only the gateway answers", reachable("502 Bad Gateway"))
        val gone = ServerSocket(0).use { it.localPort }
        assertFalse(runBlocking { Api(ServerConfig("http://127.0.0.1:$gone", "")).reachable() })
    }
}
