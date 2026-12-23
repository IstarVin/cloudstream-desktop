package com.istarvin.cloudstream.data

import com.sun.net.httpserver.HttpServer
import desktop.api.ProgressRequest
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class ServersTest {
    private val home = SavedServer("http://192.168.1.10:6969", "home-token", "Living room")
    private val away = SavedServer("https://stream.example", "away-token")

    @Test fun signingInAgainRenewsTheSessionInPlace() {
        val list = listOf(home, away).with(ServerConfig(home.baseUrl, "new-token"))
        assertEquals(listOf(home.copy(token = "new-token"), away), list)
    }

    @Test fun aNewAddressIsAddedLast() {
        assertEquals(listOf(home, away), listOf(home).with(away.config))
    }

    @Test fun unnamedServersShowTheirAddress() {
        assertEquals("Living room", home.label)
        assertEquals("192.168.1.10:6969", home.address)
        assertEquals("https://stream.example", away.label)
    }

    /** A server that records each request's path and session, and answers [status]. */
    private fun <T> serving(status: Int, block: (String, List<String>) -> T): T {
        val seen = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { ex ->
            seen += "${ex.requestURI.path} ${ex.requestHeaders.getFirst("Authorization")}"
            ex.requestBody.readBytes()
            ex.sendResponseHeaders(status, 2)
            ex.responseBody.use { it.write("{}".toByteArray()) }
        }
        server.start()
        return try { block("http://127.0.0.1:${server.address.port}", seen) } finally { server.stop(0) }
    }

    @Test fun progressGoesToTheServerTheTitleCameFrom() = serving(200) { oldUrl, oldSeen ->
        serving(200) { newUrl, newSeen ->
            val old = ServerConfig(oldUrl, "old")
            val api = Api(old)
            api.server = ServerConfig(newUrl, "new")
            runBlocking { api.saveProgress(ProgressRequest("P", "u", "d", position = 1.0, duration = 2.0), old) }
            assertEquals(listOf("/api/progress Bearer old"), oldSeen.toList())
            assertEquals(emptyList<String>(), newSeen.toList())
        }
    }

    @Test fun aRefusalNamesTheSessionItBelongsTo() = serving(401) { oldUrl, _ ->
        val old = ServerConfig(oldUrl, "old")
        val api = Api(old)
        api.server = away.config
        runBlocking {
            val refused = async(start = CoroutineStart.UNDISPATCHED) { api.unauthorized.first() }
            runCatching { api.saveProgress(ProgressRequest("P", "u", "d", position = 1.0, duration = 2.0), old) }
            assertEquals(old, withTimeout(5_000) { refused.await() })
        }
    }
}
