package com.istarvin.cloudstream.data

import com.sun.net.httpserver.HttpServer
import desktop.api.ProgressRequest
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private val device = ServerConfig(ServerConfig.THIS_DEVICE, "")

    @Test fun thisDeviceIsAlwaysListedLastAndOnce() {
        val all = listOf(home, SavedServer(ServerConfig.THIS_DEVICE, "", "Old name"), away).withThisDevice()
        assertEquals(listOf(home.baseUrl, away.baseUrl, ServerConfig.THIS_DEVICE), all.map { it.baseUrl })
        assertEquals("This device", all.last().label)
        assertTrue(all.last().config.onDevice)
        assertEquals(all, all.withThisDevice())
    }

    /** Its port and token change with every start; the app only ever sees the fixed address. */
    @Test fun requestsForThisDeviceFollowItsServer() = serving(200) { first, firstSeen ->
        serving(200) { second, secondSeen ->
            var at = DeviceAddress(first, "one")
            val api = Api(device) { at }
            fun get(url: String) = api.http.newCall(okhttp3.Request.Builder().url(api.resolve(url)).build()).execute().use { it.code to it.request.url.toString() }
            assertEquals(200 to "http://this-device.invalid/proxy/a/b?x=1", get("/proxy/a/b?x=1"))
            at = DeviceAddress(second, "two")
            get("/api/status")
            assertEquals(listOf("/proxy/a/b Bearer one"), firstSeen.toList())
            assertEquals(listOf("/api/status Bearer two"), secondSeen.toList())
        }
    }

    @Test fun otherServersNeverGetThisDevicesToken() = serving(200) { url, seen ->
        val api = Api(ServerConfig(url, "theirs")) { error("not asked for") }
        api.http.newCall(okhttp3.Request.Builder().url(api.resolve("/api/status")).build()).execute().close()
        assertEquals(listOf("/api/status Bearer theirs"), seen.toList())
    }

    @Test fun otherHostsAreAskedAsABrowser() {
        val agents = CopyOnWriteArrayList<String>()
        val host = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        host.createContext("/") { ex ->
            agents += ex.requestHeaders.getFirst("User-Agent")
            ex.sendResponseHeaders(200, -1)
            ex.close()
        }
        host.start()
        try {
            val api = Api(home.config)
            val picture = okhttp3.Request.Builder().url("http://127.0.0.1:${host.address.port}/cover.jpg")
            api.http.newCall(picture.build()).execute().close()
            api.http.newCall(picture.header("User-Agent", "the plugin's").build()).execute().close()
            assertEquals(listOf(BROWSER_USER_AGENT, "the plugin's"), agents.toList())
        } finally { host.stop(0) }
    }

    @Test fun aRefusalByThisDeviceSignsNobodyOut() = serving(401) { url, _ ->
        val api = Api(device) { DeviceAddress(url, "t") }
        runBlocking {
            val refused = async(start = CoroutineStart.UNDISPATCHED) { api.unauthorized.first() }
            runCatching { api.status() }
            delay(200)
            assertFalse(refused.isCompleted)
            refused.cancel()
        }
    }

    /** There is no server to check the address of, so it must not read like a desktop that's away. */
    @Test fun thisDeviceNotAnsweringIsSaidDifferently() {
        val port = java.net.ServerSocket(0).use { it.localPort }
        val api = Api(device) { DeviceAddress("http://127.0.0.1:$port", "t") }
        val e = runCatching { runBlocking { api.status() } }.exceptionOrNull()
        assertTrue("$e", e is ThisDeviceException)
    }
}
