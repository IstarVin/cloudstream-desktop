package desktop

import android.webkit.CookieManager
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.network.WebViewResolver
import com.sun.net.httpserver.HttpExchange
import desktop.cdp.Chromium
import desktop.cdp.Clearances
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ways a Cloudflare check ends other than with a clearance plain HTTP can replay, against a fake Cloudflare that
 * tells Chromium from OkHttp by a header only browsers send. Skipped where Chromium isn't installed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BrowserPassTest {
    private val options = Chromium.Options(dataDir = createTempDirectory().toFile(), solveTimeoutMs = 6_000, manualWaitMs = 500)
    private val client by lazy { app.baseClient.newBuilder().addInterceptor(CloudflareKiller()).build() }
    private val challenge = mapOf("Server" to "cloudflare", "cf-mitigated" to "challenge")

    @BeforeAll
    fun start() {
        Chromium.configure(options)
        assumeTrue(Chromium.executable() != null, "Chromium isn't installed")
    }

    /** Every test server is 127.0.0.1, so what one test taught about the host must not reach the next. */
    @BeforeEach
    fun forget() {
        Chromium.configure(options)
        listOf("127.0.0.1", "localhost").forEach { Chromium.forget(it) }
        Chromium.challenges.value.forEach { Chromium.dismiss(it.id) }
    }

    @AfterAll
    fun stop() {
        forget()
        Chromium.stop()
    }

    private val HttpExchange.fromBrowser get() = requestHeaders.getFirst("Sec-Fetch-Mode") != null
    private val HttpExchange.cookies get() = CloudflareKiller.parseCookieMap(requestHeaders.getFirst("Cookie").orEmpty())
    private fun get(url: String): Response = client.newCall(Request.Builder().url(url).build()).execute()
    private fun <T> timed(block: () -> T): Pair<T, Long> = System.currentTimeMillis().let { start -> block() to System.currentTimeMillis() - start }

    /** ouo.io: plain HTTP gets a challenge, a browser gets the page and never a clearance to wait for. */
    @Test
    fun aSiteThatOnlyChallengesPlainHttpIsServedThroughTheBrowser() {
        val pageLoads = AtomicInteger()
        LocalServer { ex ->
            if (ex.requestHeaders.getFirst("Sec-Fetch-Mode") == "navigate") pageLoads.incrementAndGet()
            if (ex.fromBrowser) ex.respond(200, "<p>the page</p>", headers = mapOf("Set-Cookie" to "visit=1; path=/; HttpOnly"))
            else ex.respond(403, "checking", headers = challenge)
        }.use { server ->
            get("${server.url}/a").use {
                assertEquals(200 to "<p>the page</p>", it.code to it.body.string())
                assertNull(it.networkResponse, "the browser answered, not OkHttp")
                assertEquals("visit=1; path=/; HttpOnly", it.header("Set-Cookie"), "the plugin can read the cookies the answer set")
            }
            val (code, ms) = timed { get("${server.url}/b").use { it.code } }
            assertEquals(200, code)
            assertTrue(ms < 3_000, "the next request goes straight through the browser ($ms ms)")
            assertEquals(1, pageLoads.get(), "only the check itself loads the site's page")
            assertTrue(Chromium.challenges.value.isEmpty(), "nothing to solve by hand")
        }
    }

    /** A clearance Cloudflare accepts only from the browser that earned it: the request itself moves into the browser. */
    @Test
    fun aClearanceRefusedOverPlainHttpIsUsedFromTheBrowser() {
        val body = ByteArray(256) { it.toByte() }
        val seen = CopyOnWriteArrayList<Pair<String, Map<String, String?>>>()
        LocalServer { ex ->
            val sent = ex.requestBody.readBytes().decodeToString()
            when {
                !ex.fromBrowser || ex.cookies["cf_clearance"] != "bound" ->
                    ex.respond(403, """<script>document.cookie = "cf_clearance=bound; path=/"</script>""", headers = challenge)
                else -> {
                    val names = listOf("Content-Type", "X-Requested-With", "Referer", "User-Agent", "Origin", "Sec-CH-UA")
                    seen += "${ex.requestMethod} ${ex.requestURI} $sent" to names.associateWith { ex.requestHeaders.getFirst(it) } + ex.cookies.mapKeys { "cookie:${it.key}" }
                    ex.respond(201, body, "application/octet-stream", mapOf("X-Api" to "yes"))
                }
            }
        }.use { server ->
            val request = Request.Builder().url("${server.url}/api?q=1").post("""{"id":"ü"}""".toRequestBody("application/json".toMediaType()))
                .header("X-Requested-With", "XMLHttpRequest").header("Referer", "https://other.example/watch")
                .header("User-Agent", "the plugin's").header("Cookie", "sid=mine").build()
            client.newCall(request).execute().use {
                assertEquals(201, it.code)
                assertEquals("yes", it.header("X-Api"))
                assertContentEquals(body, it.body.bytes(), "a binary answer arrives unchanged")
                assertEquals("${server.url}/api?q=1", it.request.url.toString())
            }
            val (line, headers) = seen.last()
            assertEquals("""POST /api?q=1 {"id":"ü"}""", line)
            assertEquals("application/json", headers["Content-Type"]?.substringBefore(";"))
            assertEquals("XMLHttpRequest", headers["X-Requested-With"])
            assertEquals("https://other.example/watch", headers["Referer"])
            assertEquals(server.url, headers["Origin"])
            assertEquals("mine", headers["cookie:sid"], "the plugin's own cookies go along")
            assertEquals(WebViewResolver.webViewUserAgent, headers["User-Agent"], "the browser stays itself")
            assertTrue(headers["Sec-CH-UA"].orEmpty().contains("Chrom"), "with its client hints: ${headers["Sec-CH-UA"]}")
        }
    }

    @Test
    fun redirectsAreFollowedInTheBrowserAndBackOut() {
        LocalServer("localhost") { ex -> ex.respond(200, "outside ${ex.fromBrowser} ${ex.cookies.keys}") }.use { outside ->
            LocalServer { ex ->
                when {
                    !ex.fromBrowser -> ex.respond(403, "checking", headers = challenge)
                    ex.requestURI.path == "/in" -> ex.respond(302, "", headers = mapOf("Location" to "/page"))
                    ex.requestURI.path == "/out" -> ex.respond(302, "", headers = mapOf("Location" to "${outside.url}/x"))
                    else -> ex.respond(200, "inside")
                }
            }.use { server ->
                get("${server.url}/in").use { assertEquals("${server.url}/page" to "inside", it.request.url.toString() to it.body.string()) }
                get("${server.url}/out").use { assertEquals("${outside.url}/x" to "outside false []", it.request.url.toString() to it.body.string()) }
                app.baseClient.newBuilder().followRedirects(false).addInterceptor(CloudflareKiller()).build()
                    .newCall(Request.Builder().url("${server.url}/in").build()).execute().use {
                        assertEquals(302 to "/page", it.code to it.header("Location"), "a client that reads redirects itself still can")
                    }
            }
        }
    }

    /** Sites move domains all the time: the plugin's address redirects, and the new host is the one with the check. */
    @Test
    fun aCheckBehindARedirectIsSolvedForTheHostThatAsksForIt() {
        LocalServer("localhost") { ex ->
            if (ex.cookies["cf_clearance"] == "new-home") ex.respond(200, "moved here")
            else ex.respond(403, """<script>document.cookie = "cf_clearance=new-home; path=/"</script>""", headers = challenge)
        }.use { new ->
            LocalServer { ex -> ex.respond(301, "", headers = mapOf("Location" to "${new.url}${ex.requestURI}")) }.use { old ->
                get("${old.url}/title?id=1").use {
                    assertEquals(200 to "moved here", it.code to it.body.string())
                    assertEquals("${new.url}/title?id=1", it.request.url.toString())
                }
                assertEquals("new-home", Clearances.hosts["localhost"]?.get("cf_clearance"))
                assertEquals(null, Clearances.hosts["127.0.0.1"], "the old host asked for nothing")
            }
        }
    }

    /** A block is the site saying no, not a check: there is nothing to wait for or to solve by hand. */
    @Test
    fun aBlockPageIsReturnedWithoutWaitingForAClearance() {
        val block = """<title>Attention Required! | Cloudflare</title><script src="/cdn-cgi/challenge-platform/scripts/jsd/main.js"></script><div id="cf-error-details">Sorry, you have been blocked</div>"""
        LocalServer { ex -> ex.respond(403, block, headers = mapOf("Server" to "cloudflare")) }.use { server ->
            val (code, ms) = timed { get("${server.url}/x").use { it.code } }
            assertEquals(403, code)
            assertTrue(ms < 4_000, "gave up as soon as the browser was refused too ($ms ms)")
            assertTrue(Chromium.challenges.value.isEmpty(), "no manual check is offered")
        }
    }

    /** Every request used to start a new 45 s solve of a check that had just failed. */
    @Test
    fun aCheckThatJustFailedIsNotTriedAgainRightAway() {
        val browserLoads = AtomicInteger()
        LocalServer { ex ->
            if (ex.fromBrowser && ex.requestURI.path != "/favicon.ico") browserLoads.incrementAndGet()
            ex.respond(403, "<p>checking your browser</p>", headers = challenge)
        }.use { server ->
            Chromium.configure(options.copy(solveTimeoutMs = 1_500))
            get("${server.url}/x").use { assertEquals(403, it.code) }
            val loads = browserLoads.get()
            val (code, ms) = timed { get("${server.url}/x").use { it.code } }
            assertEquals(403, code)
            assertTrue(ms < 1_000, "answered at once ($ms ms)")
            assertEquals(loads, browserLoads.get(), "without asking the site again")
            Chromium.stop()
            get("${server.url}/x").use { assertEquals(403, it.code) }
            assertTrue(browserLoads.get() > loads, "a restarted browser (in another mode, say) gets a try at once")
        }
    }

    /** mkvbase.site: the browser earns a clearance every time, and the site asks again all the same. Every request solved it again. */
    @Test
    fun aClearanceTheSiteRefusesAtOnceIsNotEarnedAgainRightAway() {
        val solves = AtomicInteger()
        LocalServer { ex ->
            if (ex.requestHeaders.getFirst("Sec-Fetch-Mode") == "navigate") solves.incrementAndGet()
            ex.respond(403, """<script>document.cookie = "cf_clearance=c${solves.get()}; path=/"</script>""", headers = challenge)
        }.use { server ->
            get("${server.url}/search/one").use { assertEquals(403, it.code) }
            assertEquals(1, solves.get())
            val (code, ms) = timed { get("${server.url}/search/two").use { it.code } }
            assertEquals(403, code)
            assertTrue(ms < 1_000, "answered at once ($ms ms)")
            assertEquals(1, solves.get(), "another page of the host isn't worth a solve either")
            assertFalse(Chromium.isBrowserOnly("127.0.0.1"), "the browser is no way in, so requests don't go through it")
            assertTrue(Chromium.challenges.value.isEmpty(), "a solve by hand would end the same way")
            Chromium.forget("127.0.0.1")
            get("${server.url}/search/one").use { assertEquals(403, it.code) }
            assertEquals(2, solves.get(), "starting over with the host tries again")
        }
    }

    /** Resting stops new solves, not the pages the clearance does open. */
    @Test
    fun aHostThatRefusesOnePageKeepsItsClearanceForTheOthers() {
        val solves = AtomicInteger()
        LocalServer { ex ->
            if (ex.requestHeaders.getFirst("Sec-Fetch-Mode") == "navigate") solves.incrementAndGet()
            if (ex.requestURI.path == "/open" && ex.cookies["cf_clearance"] == "ok") ex.respond(200, "open")
            else ex.respond(403, """<script>document.cookie = "cf_clearance=ok; path=/"</script>""", headers = challenge)
        }.use { server ->
            repeat(2) {
                get("${server.url}/closed").use { assertEquals(403, it.code) }
                get("${server.url}/open").use { assertEquals(200 to "open", it.code to it.body.string()) }
            }
            assertEquals(1, solves.get())
        }
    }

    /** Sources get seconds, so the request that started a solve has often left before anyone learns what it was worth. */
    @Test
    fun aRefusalIsNoticedWhenTheRequestThatStartedTheSolveHasLeft() {
        val solves = AtomicInteger()
        var accepts = false
        LocalServer { ex ->
            if (ex.requestHeaders.getFirst("Sec-Fetch-Mode") == "navigate") solves.incrementAndGet()
            if (accepts && ex.fromBrowser && ex.cookies["cf_clearance"] == "late2") ex.respond(200, "in the browser")
            else ex.respond(403, """<script>setTimeout(() => { document.cookie = "cf_clearance=late${solves.get()}; path=/" }, 1500)</script>""", headers = challenge)
        }.use { server ->
            val impatient = client.newBuilder().callTimeout(1, TimeUnit.SECONDS).build()
            fun abandonedSolve(earned: String) {
                runCatching { impatient.newCall(Request.Builder().url("${server.url}/x").build()).execute().close() }
                val deadline = System.currentTimeMillis() + 10_000
                while (Clearances.hosts["127.0.0.1"] == null && System.currentTimeMillis() < deadline) Thread.sleep(100)
                assertEquals(earned, Clearances.hosts["127.0.0.1"]?.get("cf_clearance"))
            }
            abandonedSolve("late1")
            repeat(2) { get("${server.url}/x").use { assertEquals(403, it.code) } }
            assertEquals(1, solves.get(), "the first use of the clearance settles it, without another solve")

            Chromium.forget("127.0.0.1")
            accepts = true
            abandonedSolve("late2")
            get("${server.url}/x").use { assertEquals(200 to "in the browser", it.code to it.body.string()) }
            assertEquals(2, solves.get(), "a clearance that only counts in the browser is used there, without another solve")
        }
    }

    @Test
    fun aPageTheBrowserCannotLoadIsNotWaitedFor() {
        LocalServer { ex -> if (ex.fromBrowser) ex.close() else ex.respond(403, "checking", headers = challenge) }.use { server ->
            val (code, ms) = timed { get("${server.url}/x").use { it.code } }
            assertEquals(403, code)
            assertTrue(ms < 4_000, "$ms ms")
            assertTrue(Chromium.challenges.value.isEmpty(), "no manual check is offered")
        }
    }

    /** A file isn't passed through the browser, and asking for one doesn't start a new check each time. */
    @Test
    fun aLargeFileFromABrowserOnlySiteKeepsItsChallenge() {
        val pageLoads = AtomicInteger()
        LocalServer { ex ->
            if (ex.requestHeaders.getFirst("Sec-Fetch-Mode") == "navigate") pageLoads.incrementAndGet()
            when {
                !ex.fromBrowser -> ex.respond(403, "checking", headers = challenge)
                ex.requestURI.path == "/movie.mp4" -> ex.sendResponseHeaders(200, 100L * 1024 * 1024)
                else -> ex.respond(200, "page")
            }
        }.use { server ->
            get("${server.url}/page").use { assertEquals(200, it.code) }
            repeat(2) { get("${server.url}/movie.mp4").use { assertEquals(403 to "checking", it.code to it.body.string()) } }
            assertEquals(1, pageLoads.get())
        }
    }

    /** The profile outlives restarts, so the page behind the check may still be in the browser's cache. */
    @Test
    fun aCachedCopyOfThePageIsNotTakenForAnAnswer() {
        var guarded = false
        LocalServer { ex ->
            if (!guarded || ex.cookies["cf_clearance"] == "real") ex.respond(200, "page", headers = mapOf("Cache-Control" to "max-age=3600"))
            else ex.respond(403, """<script>document.cookie = "cf_clearance=real; path=/"</script>""", headers = challenge)
        }.use { server ->
            runBlocking { Chromium.withTab { it.navigate("${server.url}/page"); delay(500) } }
            guarded = true
            get("${server.url}/page").use { assertEquals(200 to "page", it.code to it.body.string()) }
            assertEquals("real", Clearances.hosts["127.0.0.1"]?.get("cf_clearance"))
        }
    }

    /**
     * How OnlyKDrama drops a refused clearance. Cloudflare's is partitioned, and stayed in the browser's jar: it was
     * let in with it and never got the new one the plugin waits for.
     */
    @Test
    fun cookieManagerRemovesAPartitionedCookie() {
        LocalServer { ex ->
            ex.respond(200, """<script>document.cookie = "cf_clearance=old; path=/; max-age=600; Secure; SameSite=None; Partitioned"; document.cookie = "sid=keep; path=/"</script>""")
        }.use { server ->
            val manager = CookieManager.getInstance()
            runBlocking { Chromium.withTab { it.navigate(server.url); delay(500) } }
            fun cookies() = CloudflareKiller.parseCookieMap(manager.getCookie(server.url).orEmpty()).filterKeys { it in setOf("cf_clearance", "sid") }
            assertEquals(mapOf("cf_clearance" to "old", "sid" to "keep"), cookies())
            manager.setCookie(server.url, "cf_clearance=deleted; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Secure; SameSite=None; Partitioned")
            assertEquals(mapOf("sid" to "keep"), cookies())
        }
    }

    /**
     * The browser route against a real site behind Cloudflare. ouo.io challenged OkHttp but not Chromium in December
     * 2026, though not every day, so the host is marked by hand. Opt in with LIVE_OUO=1.
     */
    @Test
    fun aRealSiteAnswersThroughTheBrowser() {
        assumeTrue(System.getenv("LIVE_OUO") == "1", "live test; set LIVE_OUO=1")
        Chromium.setBrowserOnly("ouo.io")
        get("https://ouo.io/").use {
            assertEquals(200, it.code)
            assertNull(it.networkResponse, "the browser answered, not OkHttp")
            assertEquals("cloudflare", it.header("Server"))
            assertContains(it.body.string(), "ouo.io")
        }
    }

    /**
     * "Solve" in the UI: a request waits while someone passes the check in a window. Opens that window, so it is opt-in:
     * HEADED=1, under Xvfb to keep it off the screen (`env -u WAYLAND_DISPLAY DISPLAY=:95 XDG_SESSION_TYPE=x11 HEADED=1`).
     */
    @Test
    fun aRequestWaitsForACheckPassedByHand() {
        assumeTrue(System.getenv("HEADED") == "1", "opens a window; set HEADED=1")
        for (withClearance in listOf(true, false)) {
            Chromium.configure(options.copy(solveTimeoutMs = 1_500, manualWaitMs = 30_000))
            Chromium.forget("127.0.0.1")
            var someoneIsThere = false
            val browserLoads = AtomicInteger()
            LocalServer { ex ->
                if (ex.requestHeaders.getFirst("Sec-Fetch-Mode") == "navigate") browserLoads.incrementAndGet()
                when {
                    ex.cookies["cf_clearance"] == "by-hand" || (someoneIsThere && !withClearance && ex.fromBrowser) -> ex.respond(200, "in")
                    someoneIsThere && withClearance -> ex.respond(403, """<script>setTimeout(() => { document.cookie = "cf_clearance=by-hand; path=/" }, 1500)</script>""", headers = challenge)
                    else -> ex.respond(403, "checking", headers = challenge)
                }
            }.use { server ->
                val waiting = CompletableFuture.supplyAsync { get("${server.url}/a").use { it.code to it.body.string() } }
                val listed = System.currentTimeMillis() + 15_000
                while (Chromium.challenges.value.isEmpty() && System.currentTimeMillis() < listed) Thread.sleep(50)
                assertEquals(1, browserLoads.get())
                assertFalse(waiting.isDone, "the request waits for a person")
                someoneIsThere = true
                Chromium.solveManually(Chromium.challenges.value.single().id)
                // A request that comes in meanwhile waits too; a solve of its own would discard the clearance being earned.
                val second = CompletableFuture.supplyAsync { get("${server.url}/b").use { it.code to it.body.string() } }
                assertEquals(200 to "in", waiting.get(25, TimeUnit.SECONDS), "clearance: $withClearance")
                assertEquals(200 to "in", second.get(25, TimeUnit.SECONDS), "clearance: $withClearance")
                assertEquals(2, browserLoads.get(), "the background try and the window, nothing else")
                assertTrue(Chromium.challenges.value.isEmpty(), "no longer listed")
            }
        }
        Chromium.stop()
    }

    /**
     * filecrypt sets a session cookie next to the clearance, and MkvDrama's client keeps its cookies in a jar: every
     * request used to solve the check again. Opt in with LIVE_FILECRYPT=1.
     */
    @Test
    fun filecryptIsSolvedOnceForAClientWithACookieJar() {
        assumeTrue(System.getenv("LIVE_FILECRYPT") == "1", "live test; set LIVE_FILECRYPT=1")
        val jar = object : okhttp3.CookieJar {
            val held = mutableMapOf<String, okhttp3.Cookie>()
            override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) { cookies.forEach { held[it.name] = it } }
            override fun loadForRequest(url: okhttp3.HttpUrl) = held.values.filter { it.matches(url) }
        }
        val client = okhttp3.OkHttpClient.Builder().cookieJar(jar).addInterceptor(CloudflareKiller()).build()
        val clearances = (1..3).map {
            client.newCall(Request.Builder().url("https://www.filecrypt.cc/").header("User-Agent", USER_AGENT).build()).execute().use { r -> assertEquals(200, r.code, "request $it") }
            Clearances.hosts["www.filecrypt.cc"]?.get("cf_clearance")
        }
        assertTrue("PHPSESSID" in jar.held.keys, "the site's session cookie is in the jar: ${jar.held.keys}")
        assertEquals(1, clearances.toSet().size, "one solve served all three requests")
    }
}
