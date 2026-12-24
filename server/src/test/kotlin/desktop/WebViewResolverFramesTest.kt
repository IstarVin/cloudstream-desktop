package desktop

import com.lagradost.cloudstream3.network.WebViewResolver
import desktop.cdp.Chromium
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Android's WebView reports the requests of every frame of a page. Chromium gives a cross-site iframe (most embedded
 * players) and a worker a session of their own, so theirs were never seen. Skipped where Chromium isn't installed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WebViewResolverFramesTest {
    private val agents = CopyOnWriteArrayList<Pair<String, String>>()

    @BeforeAll
    fun start() {
        Chromium.configure(Chromium.Options(dataDir = createTempDirectory().toFile()))
        assumeTrue(Chromium.executable() != null, "Chromium isn't installed")
    }

    @AfterAll
    fun stop() {
        Chromium.stop()
    }

    /** 127.0.0.1 and localhost are different sites, so each iframe runs in a process of its own. */
    private fun <T> page(block: (String) -> T): T {
        var other = ""
        var self = ""
        val handler: (com.sun.net.httpserver.HttpExchange) -> Unit = { ex ->
            agents += ex.requestURI.path to ex.requestHeaders.getFirst("User-Agent")
            when (ex.requestURI.path) {
                "/" -> ex.respond(200, """<iframe src="$other/embed"></iframe><script>new Worker("/top.js")</script>""")
                "/embed" -> ex.respond(200, """<script>fetch("/hls/embed.m3u8"); new Worker("/embed.js")</script><iframe src="$self/nested"></iframe>""")
                "/nested" -> ex.respond(200, """<script>fetch("/hls/nested.m3u8")</script>""")
                "/top.js" -> ex.respond(200, """fetch("/hls/top-worker.m3u8")""", "text/javascript")
                "/embed.js" -> ex.respond(200, """fetch("/hls/embed-worker.m3u8")""", "text/javascript")
                else -> ex.respond(200, "#EXTM3U", "application/vnd.apple.mpegurl")
            }
        }
        return LocalServer("localhost", handler).use { b ->
            LocalServer(handler = handler).use { a ->
                other = b.url
                self = a.url
                block("${a.url}/")
            }
        }
    }

    @Test
    fun requestsOfEveryFrameAndWorkerAreSeen() = page { url ->
        val want = setOf("embed", "nested", "top-worker", "embed-worker")
        val found = mutableSetOf<String>()
        val name = Regex("""/hls/([\w-]+)\.m3u8""")
        runBlocking {
            WebViewResolver(Regex(".^"), additionalUrls = listOf(name), userAgent = null, timeout = 6_000)
                .resolveUsingWebView(url) { r -> name.find(r.url.toString())?.let { found += it.groupValues[1] }; found.containsAll(want) }
        }
        assertEquals(want, found)
    }

    @Test
    fun aPlaylistInsideAnEmbeddedPlayerEndsTheResolve() = page { url ->
        val (request, _) = runBlocking { WebViewResolver(Regex("""/hls/embed\.m3u8"""), userAgent = null, timeout = 6_000).resolveUsingWebView(url) }
        assertTrue(request?.url.toString().endsWith("/hls/embed.m3u8"), "$request")
        assertEquals("localhost", request?.url?.host)
    }

    @Test
    fun aPluginsUserAgentReachesTheFramesToo() = page { url ->
        agents.clear()
        runBlocking { WebViewResolver(Regex("""/hls/nested\.m3u8"""), userAgent = "Plugin/1.0", timeout = 6_000).resolveUsingWebView(url) }
        val embed = agents.first { it.first == "/hls/embed.m3u8" }.second
        assertEquals("Plugin/1.0", embed, "an iframe announcing another browser than its page gives the page away")
    }
}
