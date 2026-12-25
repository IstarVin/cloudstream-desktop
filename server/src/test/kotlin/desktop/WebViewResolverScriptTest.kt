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
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The app runs a resolver's script on every request the page makes. Here it ran once, when the page had loaded, so a
 * script reading a player that starts later (LtxJav) never found it. Skipped where Chromium isn't installed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WebViewResolverScriptTest {
    @BeforeAll
    fun start() {
        Chromium.configure(Chromium.Options(dataDir = createTempDirectory().toFile()))
        assumeTrue(Chromium.executable() != null, "Chromium isn't installed")
    }

    @AfterAll
    fun stop() {
        Chromium.stop()
    }

    /** Resolves a page whose player is ready, and makes a request, only well after the page has loaded. */
    private fun resolve(script: String): Pair<String?, List<String>> {
        val results = CopyOnWriteArrayList<String>()
        return LocalServer { ex ->
            when (ex.requestURI.path) {
                "/" -> ex.respond(200, """<script>
                    addEventListener("load", () => setTimeout(() => { window.player = "#EXTM3U"; fetch("/segment") }, 1000))
                </script>""")
                else -> ex.respond(200, "ok", "text/plain")
            }
        }.use { server ->
            val (request, _) = runBlocking {
                WebViewResolver(
                    Regex("/done"), userAgent = null, useOkhttp = false,
                    script = script, scriptCallback = { results += it }, timeout = 8_000,
                ).resolveUsingWebView("${server.url}/")
            }
            request?.url?.encodedPath to results
        }
    }

    @Test
    fun aScriptRunsAgainUntilALatePlayerIsReady() {
        val (path, results) = resolve(
            """(function () { if (!window.player) return ""; setTimeout(() => fetch("/done"), 200); return window.player })()""",
        )
        assertEquals("/done", path, "the script saw the player: $results")
        assertContains(results, "\"#EXTM3U\"")
        assertContains(results, "\"\"", "it also ran before the player was ready")
    }

    /** The request ends the resolve while the script that made it is still waiting to return. */
    @Test
    fun theResultOfTheScriptThatEndsTheResolveIsDelivered() {
        val (path, results) = resolve(
            """(async function () { if (!window.player) return ""; await fetch("/done"); await new Promise(r => setTimeout(r, 300)); return window.player })()""",
        )
        assertNotNull(path)
        assertContains(results, "\"#EXTM3U\"")
    }
}
