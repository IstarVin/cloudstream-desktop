package desktop

import android.webkit.CookieManager
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.network.WebViewResolver
import desktop.cdp.Chromium
import desktop.cdp.Clearances
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real headless Chromium against local pages. Skipped where Chromium isn't installed. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChromiumTest {
    private val dataDir = createTempDirectory().toFile()

    @BeforeAll
    fun start() {
        Chromium.configure(Chromium.Options(mode = Chromium.Mode.HEADLESS, dataDir = dataDir, solveTimeoutMs = 20_000, manualWaitMs = 500))
        assumeTrue(Chromium.executable() != null, "Chromium isn't installed")
    }

    @AfterAll
    fun stop() {
        Chromium.stop()
    }

    @Test
    fun webViewResolverReturnsTheRequestsThePageMakes() {
        val userAgents = CopyOnWriteArrayList<String>()
        LocalServer { ex ->
            userAgents += ex.requestHeaders.getFirst("User-Agent")
            when (ex.requestURI.path) {
                "/" -> ex.respond(200, """<script>document.cookie = "seen=1; path=/"; fetch("/api/data?id=7")</script>""")
                else -> ex.respond(200, "{}", "application/json")
            }
        }.use { server ->
            val (request, extra) = runBlocking {
                WebViewResolver(Regex("/api/data"), additionalUrls = listOf(Regex("127\\.0\\.0\\.1")), userAgent = null, timeout = 20_000)
                    .resolveUsingWebView("${server.url}/")
            }
            assertEquals("${server.url}/api/data?id=7", request?.url.toString())
            assertTrue(extra.any { it.url.toString() == "${server.url}/" }, "the page itself matched additionalUrls")
            assertContains(CookieManager.getInstance().getCookie(server.url).orEmpty(), "seen=1")
            assertTrue(userAgents.none { "Headless" in it }, "headless Chromium doesn't announce itself: $userAgents")
            assertEquals(WebViewResolver.webViewUserAgent, userAgents.first())
        }
    }

    /** The library's default user agent is a Windows/Chrome 149 string; sent from this browser it contradicts the page's own platform. */
    @Test
    fun theLibrariesDefaultUserAgentIsNotForcedOntoThePage() {
        val userAgents = CopyOnWriteArrayList<String>()
        LocalServer { ex ->
            userAgents += ex.requestHeaders.getFirst("User-Agent")
            ex.respond(200, "<p>hi</p>")
        }.use { server ->
            runBlocking { WebViewResolver(Regex("/never"), timeout = 3_000).resolveUsingWebView("${server.url}/") }
            assertFalse(userAgents.isEmpty())
            assertEquals(WebViewResolver.webViewUserAgent, userAgents.first())
            assertFalse("Windows" in userAgents.first(), "the page got the library's Windows user agent: $userAgents")
        }
    }

    /**
     * Cloudflare's documented test site key that always shows the checkbox (`3x00000000000000000000FF`). Without a
     * click it never passes. The compact widget is taller, with the checkbox above its middle, where the click used to
     * land. Needs the network (challenges.cloudflare.com); skipped without it.
     */
    @Test
    fun anInteractiveTurnstileCheckboxIsClicked() {
        assumeTrue(
            runCatching { java.net.URI("https://challenges.cloudflare.com/turnstile/v0/api.js").toURL().openConnection().apply { connectTimeout = 3000 }.connect() }.isSuccess,
            "needs challenges.cloudflare.com",
        )
        LocalServer { ex ->
            when (ex.requestURI.path) {
                "/normal", "/compact" -> ex.respond(200, """
                    <script src="https://challenges.cloudflare.com/turnstile/v0/api.js" async defer></script>
                    <div style="height:120px"></div>
                    <div class="cf-turnstile" data-size="${ex.requestURI.path.drop(1)}" data-sitekey="3x00000000000000000000FF" data-callback="ok"></div>
                    <script>function ok(t) { fetch("/solved?t=" + encodeURIComponent(t)) }</script>
                """.trimIndent())
                else -> ex.respond(200, "{}", "application/json")
            }
        }.use { server ->
            val solved = runBlocking {
                listOf("normal", "compact").map { size ->
                    async { size to WebViewResolver(Regex("/solved"), userAgent = null, timeout = 40_000).resolveUsingWebView("${server.url}/$size").first }
                }.awaitAll()
            }
            solved.forEach { (size, request) -> assertNotNull(request, "the $size widget's callback ran, so its checkbox was clicked") }
        }
    }

    @Test
    fun aPageThatNeverFinishesIsOfferedAsAManualCheck() {
        LocalServer { ex -> ex.respond(200, "<p>waiting for a human</p>") }.use { server ->
            val (request, _) = runBlocking {
                WebViewResolver(Regex("never-matches"), userAgent = null, timeout = 1500).resolveUsingWebView("${server.url}/gate")
            }
            assertNull(request)
            val check = Chromium.challenges.value.single { it.kind == "page" }
            assertEquals("127.0.0.1", check.host)
            Chromium.dismiss(check.id)
        }
    }

    /**
     * A fake Cloudflare: a 403 from "cloudflare" whose page sets `cf_clearance` with JavaScript. The killer must
     * solve it in Chromium, retry with the cookie and Chromium's user agent, and replay it next time without a solve.
     */
    @Test
    fun cloudflareKillerSolvesInChromiumAndReplaysTheClearance() {
        val challenges = AtomicInteger()
        LocalServer { ex ->
            val cookie = ex.requestHeaders.getFirst("Cookie").orEmpty()
            val ua = ex.requestHeaders.getFirst("User-Agent").orEmpty()
            if ("cf_clearance=ok" in cookie && ua == WebViewResolver.webViewUserAgent) {
                ex.respond(200, "welcome")
            } else {
                challenges.incrementAndGet()
                ex.respond(403, """<title>Just a moment...</title><script>document.cookie = "cf_clearance=ok; path=/"</script>""",
                    headers = mapOf("Server" to "cloudflare", "cf-mitigated" to "challenge"))
            }
        }.use { server ->
            val host = "127.0.0.1"
            Clearances.hosts.remove(host)
            val client = app.baseClient.newBuilder().addInterceptor(CloudflareKiller()).build()
            fun get() = client.newCall(Request.Builder().url("${server.url}/page").build()).execute().use { it.code to it.body.string() }

            assertEquals(200 to "welcome", get())
            assertEquals("ok", Clearances.hosts[host]?.get("cf_clearance"))
            val afterSolve = challenges.get()
            assertEquals(200 to "welcome", get())
            assertEquals(afterSolve, challenges.get(), "the saved clearance is replayed without a new challenge")
            assertContains(File(dataDir, "clearances.json").readText(), "cf_clearance", message = "saved for the next start")
        }
    }

    /**
     * Cloudflare sets `cf_clearance` as a partitioned cookie, which `Network.deleteCookies` ignores unless it is given
     * the cookie's partition key. A refused clearance left in the profile then looked like a finished solve ("passed
     * in 0 s"), was replayed, refused again, and no check was ever solved. The solve must get a *new* clearance.
     */
    @Test
    fun aRefusedPartitionedClearanceInTheProfileIsNotMistakenForASolve() {
        val challenges = AtomicInteger()
        LocalServer { ex ->
            val cookie = ex.requestHeaders.getFirst("Cookie").orEmpty()
            when {
                ex.requestURI.path == "/seed" -> ex.respond(200, """<script>document.cookie = "cf_clearance=spent; path=/; Secure; SameSite=None; Partitioned"</script>""")
                "cf_clearance=fresh" in cookie -> ex.respond(200, "welcome")
                else -> {
                    challenges.incrementAndGet()
                    ex.respond(403, """<title>Just a moment...</title><script>setTimeout(() => { document.cookie = "cf_clearance=fresh; path=/; Secure; SameSite=None; Partitioned" }, 1200)</script>""",
                        headers = mapOf("Server" to "cloudflare", "cf-mitigated" to "challenge"))
                }
            }
        }.use { server ->
            val host = "127.0.0.1"
            runBlocking {
                Chromium.withTab { tab ->
                    tab.navigate("${server.url}/seed")
                    kotlinx.coroutines.delay(1_000)
                }
            }
            assertEquals("spent", runBlocking { Chromium.cookies(server.url) }["cf_clearance"], "the refused clearance sits in the profile")
            Clearances.hosts.remove(host)
            Clearances.hosts[host] = mapOf("cf_clearance" to "spent")

            val client = app.baseClient.newBuilder().addInterceptor(CloudflareKiller()).build()
            client.newCall(Request.Builder().url("${server.url}/page").build()).execute().use {
                assertEquals(200, it.code, "the refused clearance was replaced by a real solve")
            }
            assertEquals("fresh", Clearances.hosts[host]?.get("cf_clearance"))
            assertTrue(challenges.get() >= 1)
        }
    }

    /** Plugins give sources seconds; a solve the caller abandons still finishes and saves its clearance. */
    @Test
    fun aSolveOutlivesTheRequestThatStartedIt() {
        LocalServer { ex ->
            if ("cf_clearance=late" in ex.requestHeaders.getFirst("Cookie").orEmpty()) ex.respond(200, "welcome")
            else ex.respond(403, """<script>setTimeout(() => { document.cookie = "cf_clearance=late; path=/" }, 2500)</script>""",
                headers = mapOf("Server" to "cloudflare", "cf-mitigated" to "challenge"))
        }.use { server ->
            Clearances.hosts.remove("127.0.0.1")
            val impatient = app.baseClient.newBuilder().addInterceptor(CloudflareKiller())
                .callTimeout(1, java.util.concurrent.TimeUnit.SECONDS).build()
            runCatching { impatient.newCall(Request.Builder().url("${server.url}/a").build()).execute().close() }
            assertNull(Clearances.hosts["127.0.0.1"], "not solved yet when the caller gave up")
            Thread.sleep(5000)
            assertEquals("late", Clearances.hosts["127.0.0.1"]?.get("cf_clearance"))
        }
    }

    @Test
    fun anUnpassableCheckReturnsTheChallengeAndIsListed() {
        val requests = AtomicInteger()
        LocalServer { ex ->
            if (ex.requestHeaders.getFirst("X-Test-Caller") == "yes") requests.incrementAndGet()
            ex.respond(503, "<p>checking your browser</p>", headers = mapOf("Server" to "cloudflare", "cf-mitigated" to "challenge"))
        }.use { server ->
            Clearances.hosts.remove("127.0.0.1")
            val options = Chromium.options
            Chromium.configure(options.copy(solveTimeoutMs = 1500))
            try {
                val client = app.baseClient.newBuilder().addInterceptor(CloudflareKiller()).build()
                client.newCall(Request.Builder().url("${server.url}/x").header("X-Test-Caller", "yes").build()).execute().use {
                    assertEquals(503, it.code)
                    assertEquals("<p>checking your browser</p>", it.body.string())
                }
                assertEquals(1, requests.get(), "a failed solve must not replay the caller request")
                val check = Chromium.challenges.value.singleOrNull { it.kind == "cloudflare" }
                assertNotNull(check)
                assertFalse(check.solving)
                Chromium.dismiss(check.id)
            } finally {
                Chromium.configure(options)
            }
        }
    }

    @Test
    fun aChromiumLeftOverFromACrashedServerIsStopped() {
        Chromium.stop()
        val profile = File(dataDir, "chromium-profile")
        val orphan = ProcessBuilder(Chromium.executable(), "--headless", "--remote-debugging-port=0", "--user-data-dir=${profile.absolutePath}", "about:blank")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val lock = File(profile, "SingletonLock").toPath()
            val deadline = System.currentTimeMillis() + 10_000
            // An earlier test's Chromium leaves a stale SingletonLock behind, so wait for one that names this orphan.
            fun heldByOrphan() = runCatching { java.nio.file.Files.readSymbolicLink(lock).toString().endsWith("-${orphan.pid()}") }.getOrDefault(false)
            while (!heldByOrphan() && System.currentTimeMillis() < deadline) Thread.sleep(100)
            assertTrue(heldByOrphan(), "the orphan took the profile lock")
            assertTrue(orphan.isAlive, "the orphan holds the profile")
            assertEquals("about:blank", runBlocking { Chromium.withTab { it.evaluate("location.href")?.toString()?.trim('"') } })
            assertFalse(orphan.isAlive, "the orphan was stopped")
        } finally {
            orphan.destroyForcibly()
        }
    }

    /** GoPlay's own solve (GoPlaySession) against the live site, from a fresh profile. Opt in with LIVE_GOPLAY=1. */
    @Test
    fun goPlayTurnstilePassesInTheBackground() {
        assumeTrue(System.getenv("LIVE_GOPLAY") == "1", "live test; set LIVE_GOPLAY=1")
        val origin = "https://goplay.su"
        val started = System.currentTimeMillis()
        runBlocking {
            WebViewResolver(Regex(".^"), additionalUrls = listOf(Regex(".")), userAgent = null, timeout = 60_000)
                .resolveUsingWebView("$origin/") { "d=" in CookieManager.getInstance().getCookie(origin).orEmpty() }
        }
        val cookies = CookieManager.getInstance().getCookie(origin).orEmpty()
        assertContains(cookies, "d=", message = "GoPlay's session cookie after ${System.currentTimeMillis() - started} ms")
        val page = runBlocking { app.get("$origin/", headers = mapOf("User-Agent" to WebViewResolver.webViewUserAgent!!), cookies = CloudflareKiller.parseCookieMap(cookies)) }
        assertFalse("form-ts" in page.text || "Generating Access Token" in page.text, "plain HTTP with the cookies gets past the gate")
    }

    /**
     * javfc2.xyz answers every path with a managed challenge. Checks that a solve gets a clearance plain OkHttp is
     * served with, and that after the site refuses it (poisoned here) the next solve is a real one, not the refused
     * cookie handed back from Chromium's profile. Opt in with LIVE_JAVFC2=1.
     */
    @Test
    fun javfc2ManagedChallengePassesAndARefusedClearanceIsSolvedAgain() {
        assumeTrue(System.getenv("LIVE_JAVFC2") == "1", "live test; set LIVE_JAVFC2=1")
        val url = "https://javfc2.xyz/home/vids/0"
        fun get(timeout: Long) = runBlocking { app.get(url, interceptor = CloudflareKiller(), timeout = timeout) }
        Clearances.hosts.remove("javfc2.xyz")

        val started = System.currentTimeMillis()
        assertEquals(200, get(90).code, "first solve")
        assertTrue(System.currentTimeMillis() - started > 1_500, "a real solve takes seconds; an instant pass is a stale cookie")
        val earned = Clearances.hosts["javfc2.xyz"]!!.getValue("cf_clearance")

        val replayStart = System.currentTimeMillis()
        assertContains(get(30).text, "FC2", message = "the saved clearance is accepted over plain HTTP")
        assertTrue(System.currentTimeMillis() - replayStart < 5_000, "replayed without a new solve")

        // The state of a long-running server: the clearance it saved was refused, while the browser still holds it.
        Clearances.hosts["javfc2.xyz"] = mapOf("cf_clearance" to earned.reversed())
        val resolveStart = System.currentTimeMillis()
        assertEquals(200, get(90).code, "solved again after a refusal")
        assertTrue(System.currentTimeMillis() - resolveStart > 1_500, "the second solve was real")
        assertTrue(Clearances.hosts["javfc2.xyz"]!!.getValue("cf_clearance") != earned.reversed())
    }

    /** A site whose Cloudflare check PLAN.md (Phase 8) recorded as failing in headless Chromium, through CloudflareKiller. Opt in with LIVE_MKVBASE=1. */
    @Test
    fun mkvbaseCloudflareCheckPassesInTheBackground() {
        assumeTrue(System.getenv("LIVE_MKVBASE") == "1", "live test; set LIVE_MKVBASE=1")
        // The status is the origin's business (it has answered 522 while its check still passed); the clearance is ours.
        runBlocking { app.get("https://mkvbase.site/", interceptor = CloudflareKiller(), timeout = 90) }
        assertContains(Clearances.hosts["mkvbase.site"].orEmpty().keys, "cf_clearance", "the check passed without anyone's help")
    }
}
