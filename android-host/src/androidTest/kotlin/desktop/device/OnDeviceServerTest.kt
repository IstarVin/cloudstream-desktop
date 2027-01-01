package desktop.device

import android.os.Environment
import android.provider.DocumentsContract
import android.webkit.CookieManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lagradost.cloudstream3.UnsafeSSL
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.insecureApp
import com.lagradost.cloudstream3.network.CloudflareKiller
import desktop.api.PluginSettingsDto
import desktop.api.PrefEntry
import desktop.plugins.RepoSource
import desktop.plugins.RequestedPref
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.Socket
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The app's own server from adding a repo to reading a stream, with a repo and a site that run on this device too. */
@RunWith(AndroidJUnit4::class)
class OnDeviceServerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext.applicationContext
    private val http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
    private val site = MockWebServer()
    private val base get() = site.url("/").toString().removeSuffix("/")
    private val plugin = instrumentation.context.assets.open("TestPlugin.cs3").use { it.readBytes() }
    /** Real video, so that a download can make a file of it. */
    private val segment = instrumentation.context.assets.open("hls/ts/0.ts").use { it.readBytes() }
    /** How long the site takes for a segment. */
    @Volatile private var segmentMs = 0L
    private val checks = AtomicInteger()
    /** The cookie value that opens "/protected". */
    @Volatile private var clearance = "passed"

    @Before
    fun open() {
        site.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        site.start()
    }

    @After
    fun close() {
        runBlocking { OnDeviceServer.stop() }
        site.close()
    }

    private fun answer(request: RecordedRequest): MockResponse {
        val cookie = request.headers["Cookie"].orEmpty()
        return when (val path = request.url.encodedPath) {
            "/repo.json" -> text("""{"name":"Test repo","manifestVersion":1,"pluginLists":["$base/plugins.json"]}""")
            "/plugins.json" -> {
                val hash = MessageDigest.getInstance("SHA-256").digest(plugin).joinToString("") { "%02x".format(it) }
                text("""[{"internalName":"TestPlugin","name":"TestPlugin","version":1,"tvTypes":["Movie"],"status":1,"url":"$base/TestPlugin.cs3","fileHash":"sha256-$hash","fileSize":${plugin.size}}]""")
            }
            "/TestPlugin.cs3" -> bytes(plugin)
            "/movie" -> text("Test Movie")
            "/links" -> text("$base/stream.m3u8")
            "/en.vtt" -> text("WEBVTT\n\n00:01.000 --> 00:02.000\nHello\n")
            // The player can't send this header, only the proxy knows it.
            "/stream.m3u8", "/segment.ts" -> when {
                request.headers["X-Key"] != "secret" -> text("no", 403)
                path == "/segment.ts" -> { Thread.sleep(segmentMs); bytes(segment) }
                else -> text("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nsegment.ts\n#EXT-X-ENDLIST\n")
            }
            // As Cloudflare does it: a page whose script earns a cookie, without which the address stays shut.
            "/protected" ->
                if ("cf_clearance=$clearance" in cookie) text("welcome")
                else {
                    checks.incrementAndGet()
                    MockResponse.Builder().code(403).setHeader("Content-Type", "text/html").setHeader("Server", "cloudflare").setHeader("cf-mitigated", "challenge")
                        .body("<title>Just a moment</title><script>setTimeout(() => { document.cookie = 'cf_clearance=$clearance; path=/' }, 500)</script>").build()
                }
            "/redirect" -> MockResponse.Builder().code(302).setHeader("Location", "$base/protected").build()
            // A hub that always has the same two things, see docs/SYNC.md.
            "/api/server/sync/status" -> text("""{"generation":"g","seq":2,"now":${System.currentTimeMillis()},"counts":{"history":1,"plugin-setting":1}}""")
            "/api/server/sync" -> text(
                """{"generation":"g","seq":2,"now":${System.currentTimeMillis()},"more":false,"changes":[
                    {"kind":"history","key":"[\"P\",\"far\"]","value":"{\"title\":\"From afar\",\"at\":5}","changed":5},
                    {"kind":"plugin-setting","key":"[\"Synced\",\"login\"]","value":"{\"type\":\"string\",\"value\":\"me\"}","changed":5}]}""",
            )
            else -> text("nothing here", 404)
        }
    }

    private fun text(body: String, code: Int = 200) = MockResponse.Builder().code(code).body(body).build()
    private fun bytes(body: ByteArray) = MockResponse.Builder().body(Buffer().write(body)).build()

    private fun call(address: OnDeviceServer.Address, path: String, method: String = "GET", body: String? = null, token: String? = address.token): Pair<Int, String> {
        val request = Request.Builder().url(address.url + path).method(method, body?.toRequestBody("application/json".toMediaType()))
        if (token != null) request.header("Authorization", "Bearer $token")
        return http.newCall(request.build()).execute().use { it.code to it.body.string() }
    }

    private fun ok(address: OnDeviceServer.Address, path: String, method: String = "GET", body: String? = null): String {
        val (code, text) = call(address, path, method, body)
        assertEquals(200, code, "$method $path: $text")
        return text
    }

    private fun events(text: String, kind: String) = Regex("event: $kind\ndata: (.*)").findAll(text).map { JSONObject(it.groupValues[1]) }.toList()
    private fun q(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun plugin(address: OnDeviceServer.Address) = JSONArray(ok(address, "/api/plugins")).getJSONObject(0)

    /** The app stops listening whenever its last screen with downloads goes. The next ping, 15 s on, would be the first to notice. */
    @Test
    fun anEventStreamThatIsLeftClosesAtOnce() = runBlocking<Unit> {
        val server = OnDeviceServer.start(context)
        val address = server.url.toHttpUrl()
        Socket(address.host, address.port).use { client ->
            client.soTimeout = 5_000
            client.getOutputStream().apply {
                write("GET /api/downloads/events?delta=1 HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer ${server.token}\r\n\r\n".toByteArray())
                flush()
            }
            val lines = client.getInputStream().bufferedReader()
            while ("event: downloads" !in checkNotNull(lines.readLine())) {}
            client.shutdownOutput()
            lines.readText()
        }
    }

    @Test
    fun itTakesWhatAHubHas() = runBlocking<Unit> {
        val address = "http://127.0.0.1:" + base.toHttpUrl().port
        val key = "csk_" + "a".repeat(64)
        val server = OnDeviceServer.start(context)
        fun state() = JSONObject(ok(server, "/api/sync")).getString("state")
        assertEquals("off", state())
        try {
            ok(server, "/api/sync/connect", "POST", """{"url":"$address","key":"$key"}""")
            assertEquals("choose", state())
            assertFalse(key in ok(server, "/api/sync"))
            ok(server, "/api/sync/join", "POST", """{"use":"hub"}""")
            assertEquals("joined", state())
            assertEquals("From afar", JSONArray(ok(server, "/api/history")).getJSONObject(0).getString("title"))
            assertEquals("me", DevicePrefs(context).open("Synced").getString("login", null))
        } finally {
            ok(server, "/api/sync/disconnect", "POST", "{}")
            ok(server, "/api/history/all", "DELETE")
        }
        assertEquals("off", state())
    }

    @Test
    fun aPluginFromARepoGivesAStreamThroughTheProxy() = runBlocking<Unit> {
        val server = OnDeviceServer.start(context)
        // Only the app gets in: not without the token, and not with another.
        for (path in listOf("/api/status", "/api/auth/status", "/api/settings", "/proxy/a/b", "/nothing")) {
            assertEquals(401, call(server, path, token = null).first, path)
            assertEquals(401, call(server, path, token = "x".repeat(64)).first, path)
        }
        assertTrue(JSONObject(ok(server, "/api/auth/status")).getBoolean("authed"))
        assertEquals(403, call(server, "/api/settings", "PUT", """{"plugin_source":"dev"}""").first)
        assertEquals(401, call(server, "/api/downloads", token = null).first)
        assertEquals(0, JSONArray(ok(server, "/api/downloads")).length())
        assertTrue(JSONObject(ok(server, "/api/status")).getJSONObject("downloads").getBoolean("builtIn"))

        ok(server, "/api/plugins/repositories", "POST", """{"url":"$base/repo.json"}""")
        val id = RepoSource.idOf("TestPlugin", "$base/repo.json")
        assertEquals(id, plugin(server).getString("id"))
        ok(server, "/api/plugins/${q(id)}/enabled", "PUT", """{"enabled":true}""")
        withTimeout(20_000) { while (plugin(server).getString("status") != "loaded") delay(100) }
        assertEquals("Test", JSONArray(ok(server, "/api/providers")).getJSONObject(0).getString("name"))

        // The form offers a setting the plugin has read but nobody ever saved.
        ok(server, "/api/search?q=x")
        val setting = JSONObject(ok(server, "/api/plugins/${q(id)}/settings")).getJSONObject("files").getJSONArray("TestPlugin").getJSONObject(0)
        assertEquals("site", setting.getString("key"))
        assertEquals("http://unset.invalid", setting.getString("default"))
        ok(server, "/api/plugins/${q(id)}/settings", "PUT", """{"files":{"TestPlugin":[{"key":"site","type":"string","value":"$base"}]}}""")

        val found = events(ok(server, "/api/search?q=x"), "results").single().getJSONArray("items").getJSONObject(0)
        assertEquals("$base/movie", found.getString("url"))
        val details = JSONObject(ok(server, "/api/load?provider=Test&url=${q(found.getString("url"))}"))
        assertEquals("Test Movie", details.getString("name"))
        val data = details.getString("movieData")
        val links = ok(server, "/api/links?provider=Test&data=${q(data)}")
        val stream = JSONObject(ok(server, "/api/stream?link=${events(links, "link").single().getString("id")}"))
        val playlist = ok(server, stream.getString("url"))
        val part = playlist.lines().single { it.startsWith("/proxy/") }
        assertEquals(401, call(server, part, token = null).first)
        val video = http.newCall(Request.Builder().url(server.url + part).header("Authorization", "Bearer ${server.token}").build()).execute().use { it.body.bytes() }
        assertTrue(segment.contentEquals(video), "the segment arrives whole")
        assertTrue("Hello" in ok(server, "/api/subtitle?id=${events(links, "subtitle").single().getString("id")}"))

        ok(server, "/api/progress", "POST", """{"provider":"Test","url":"$base/movie","data":"$data","position":60.0,"duration":600.0}""")
        assertEquals("Test Movie", JSONArray(ok(server, "/api/history")).getJSONObject(0).getString("title"))

        // Settings copied from a desktop reach a plugin that is loaded, too.
        OnDeviceServer.replacePrefs(context, PluginSettingsDto(mapOf("TestPlugin" to listOf(PrefEntry("site", "string", "http://copied.invalid")))))
        assertEquals("http://copied.invalid/movie", events(ok(server, "/api/search?q=x"), "results").single().getJSONArray("items").getJSONObject(0).getString("url"))
        assertEquals("loaded", plugin(server).getString("status"))

        // The app leaves this server with a download on its way: the server stays until that is over.
        segmentMs = 3000
        val download = JSONObject(ok(server, "/api/downloads", "POST", """{"provider":"Test","url":"$base/movie","data":"$data"}""")).getLong("id")
        OnDeviceServer.stop()
        assertEquals(server, OnDeviceServer.address)
        // Coming back meanwhile finds the same server, and leaving again is still remembered.
        assertEquals(server, OnDeviceServer.start(context))
        OnDeviceServer.stop()
        withTimeout(30_000) { while (OnDeviceServer.address != null) delay(100) }
        withTimeout(10_000) { while (runCatching { call(server, "/api/status") }.isSuccess) delay(100) }
        assertFailsWith<IOException> { call(server, "/api/status") }
        segmentMs = 0
        val again = OnDeviceServer.start(context)
        assertNotEquals(server.token, again.token)
        assertEquals(401, call(again, "/api/status", token = server.token).first)
        assertEquals("loaded", plugin(again).getString("status"), "the plugins stay while the server is stopped")
        assertEquals(60.0, JSONObject(ok(again, "/api/resume?provider=Test&data=${q(data)}")).getDouble("position"))

        val done = JSONArray(ok(again, "/api/downloads")).getJSONObject(0)
        assertEquals("done", done.getString("status"), done.toString())
        val copy = events(ok(again, "/api/links?provider=Test&data=${q(data)}"), "link").single { it.getString("source") == "Downloaded" }
        // An address that is still right after the next start.
        val file = JSONObject(ok(again, "/api/stream?link=${copy.getString("id")}")).getString("url")
        assertEquals("/api/downloads/$download/file", file)
        assertEquals(401, call(again, file, token = null).first)
        val head = http.newCall(Request.Builder().url(again.url + file).header("Authorization", "Bearer ${again.token}").header("Range", "bytes=4-7").build())
            .execute().use { it.code to it.body.string() }
        assertEquals(206 to "ftyp", head)
        ok(again, "/api/downloads/$download?files=1", "DELETE")
        assertEquals(404, call(again, file).first)
        assertEquals(emptyList(), context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)!!.walk().filter { it.isFile }.toList())

        // With a folder picked for them, downloads end up there and are played from there.
        val picked = File(context.cacheDir, "picked").apply { deleteRecursively(); mkdirs() }
        TestDocuments.root = picked
        TestDocuments.plain = true
        TestDocuments.away = false
        ok(again, "/api/settings", "PUT", """{"download_folder":"${DocumentsContract.buildTreeDocumentUri("desktop.device.test.documents", "/")}"}""")
        val moved = JSONObject(ok(again, "/api/downloads", "POST", """{"provider":"Test","url":"$base/movie","data":"$data"}""")).getLong("id")
        fun videos() = picked.walk().filter { it.extension == "mp4" }.toList()
        withTimeout(30_000) { while (videos().isEmpty() || context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)!!.walk().any { it.isFile }) delay(100) }
        val length = videos().single().length()
        for ((range, expected) in listOf("bytes=4-7" to 4L, "bytes=100-" to length - 100, "bytes=-10" to 10L)) {
            http.newCall(Request.Builder().url("${again.url}/api/downloads/$moved/file").header("Authorization", "Bearer ${again.token}").header("Range", range).build()).execute().use {
                assertEquals(206 to expected, it.code to it.body.bytes().size.toLong(), range)
            }
        }
        assertEquals(length, http.newCall(Request.Builder().url("${again.url}/api/downloads/$moved/file").header("Authorization", "Bearer ${again.token}").build()).execute().use { it.body.bytes().size.toLong() })
        ok(again, "/api/downloads/$moved?files=1", "DELETE")
        assertEquals(emptyList(), picked.walk().filter { it.isFile }.toList())
        ok(again, "/api/settings", "PUT", """{"download_folder":""}""")
    }

    @Test
    fun aBrowserCheckIsPassedOnceForEveryRequestThatWaits() = runBlocking {
        OnDeviceServer.start(context)
        val killer = CloudflareKiller()
        killer.savedCookies.clear()
        val answers = (1..4).map { async { app.get("$base/protected", interceptor = killer, timeout = 60) } }.awaitAll()
        assertEquals(List(4) { "welcome" }, answers.map { it.text })
        val sofar = checks.get()
        assertEquals("welcome", app.get("$base/protected", interceptor = killer).text)
        assertEquals(sofar, checks.get(), "the cookie is kept")
        assertTrue("cf_clearance=passed" in killer.getCookieHeaders("$base/x")["cookie"].orEmpty())
    }

    /** The WebView keeps its cookies on disk, and a clearance runs out. */
    @Test
    fun anOldClearanceIsReplaced() = runBlocking {
        OnDeviceServer.start(context)
        val killer = CloudflareKiller()
        killer.savedCookies.clear()
        clearance = "new"
        withContext(Dispatchers.Main) { CookieManager.getInstance().setCookie(base, "cf_clearance=old; path=/") }
        assertEquals("welcome", app.get("$base/protected", interceptor = killer, timeout = 60).text)
        clearance = "newer"
        assertEquals("welcome", app.get("$base/protected", interceptor = killer, timeout = 60).text)
    }

    @Test
    fun aClearanceBehindARedirectIsReplacedToo() = runBlocking {
        OnDeviceServer.start(context)
        val killer = CloudflareKiller()
        killer.savedCookies.clear()
        val other = "http://${if (site.hostName == "localhost") "127.0.0.1" else "localhost"}:${site.port}/redirect"
        for (value in listOf("one", "two")) {
            clearance = value
            assertEquals("welcome", app.get(other, interceptor = killer, timeout = 60).text, value)
        }
    }

    @OptIn(UnsafeSSL::class)
    @Test
    fun aFailingInterceptorFailsItsRequestOnly() = runBlocking {
        OnDeviceServer.start(context)
        for (requests in listOf(app, insecureApp)) {
            val e = assertFailsWith<IOException> { requests.get("$base/movie", interceptor = Interceptor { error("broken plugin") }) }
            assertTrue("broken plugin" in e.message.orEmpty(), e.toString())
            assertEquals("Test Movie", requests.get("$base/movie").text)
        }
    }

    /** As when the screen that used the server is gone already. */
    @Test
    fun aCancelledCallerStillStopsTheServer() = runBlocking {
        val server = OnDeviceServer.start(context)
        val screen = launch { try { awaitCancellation() } finally { OnDeviceServer.stop() } }
        delay(100)
        screen.cancelAndJoin()
        assertNull(OnDeviceServer.address)
        assertFailsWith<IOException> { call(server, "/api/status") }
        Unit
    }

    /** What happens to the app is only known at the next start: each loader here is one. */
    @Test
    fun aPluginThatTakesTheAppDownIsLeftOut() {
        val dir = File(context.cacheDir, "loader").apply { deleteRecursively(); mkdirs() }
        val marker = File(dir, "loading")
        val id = "TestPlugin@x"
        var n = 0
        fun start() = DexPluginLoader(context, DevicePrefs(context), marker)
        fun DexPluginLoader.open() = open(File(dir, "${++n}.cs3").apply { writeBytes(plugin) }, id, "TestPlugin")
        fun DexPluginLoader.refuses() = repeat(2) { assertTrue("closed while" in assertFailsWith<IllegalStateException> { open() }.message!!) }

        start().open()
        assertEquals(id, marker.readText(), "named until it has loaded")
        // The host asks again within the same start; the answer must not change.
        start().refuses()
        // It may have been the system, so the next start tries once more.
        start().open()
        start().refuses()
        // Twice in a row: it stays out, until it's turned off and on.
        start().refuses()
        start().apply { turnedOff(id) }.open().also { assertEquals("testplugin.TestPlugin", it.instance.javaClass.name) }

        start().refuses()
        // Damaged, the count starts over instead of keeping the server from starting.
        File(marker.path + "-strikes").writeText("a=\\u12")
        start().open().load()
        start().open()
        start().refuses()
        // One that loads after all has a clean slate.
        start().open().load()
        assertTrue(!marker.exists())
        start().open()
        start().refuses()
        start().open()
        assertFailsWith<IllegalStateException> { start().apply { turnedOff(id) }.open(File(dir, "bad.cs3").apply { writeText("not a zip") }, "Bad@x", "Bad") }
        assertTrue(!marker.exists(), "a plugin that merely fails isn't held against it")
    }

    /** The desktop does the same; a form that saved a switch as text must not break the plugin. */
    @Test
    fun aSettingOfAnotherTypeReadsAsTheDefault() {
        val prefs = DevicePrefs(context)
        prefs.replace("Types", mapOf("a" to "true", "b" to 1))
        assertEquals(true, prefs.open("Types").getBoolean("a", true))
        assertEquals("x", prefs.open("Types").getString("b", "x"))
        assertEquals(1, prefs.open("Types").getInt("b", 2))
        assertEquals(mapOf("a" to RequestedPref("boolean", "true"), "b" to RequestedPref("string", "x")), prefs.requested("Types"))
    }
}
