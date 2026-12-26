package desktop.plugins

import com.lagradost.cloudstream3.network.WebViewResolver
import desktop.cdp.Chromium
import desktop.config.Config
import desktop.config.Paths
import desktop.config.Settings
import org.slf4j.LoggerFactory
import java.io.File

/**
 * Process-wide setup of what plugins run on: the shared HTTP client's limits, the sync-id keys and the Chromium
 * behind tier C.
 */
object PluginRuntime {
    private val log = LoggerFactory.getLogger(PluginRuntime::class.java)

    fun configure(config: Config, settings: Settings) {
        checkWebViewResolver()

        PluginLibrary.limitRequestsPerHost(config.maxRequestsPerHost)
        PluginLibrary.setSyncIdPrefixes()

        Chromium.configure(
            Chromium.Options(
                path = config.chromiumPath,
                mode = Chromium.Mode.parse(settings.string(Settings.CHROMIUM_MODE)),
                dataDir = File(Paths.dataDir, "chromium"),
                idleMs = config.chromiumIdleMinutes * 60_000,
                autoClick = config.chromiumAutoClick,
            ),
        )
        settings.onChange { key ->
            if (key == Settings.CHROMIUM_MODE) {
                Chromium.setMode(Chromium.Mode.parse(settings.string(key)))
                // The next request that needs a browser starts it in the new mode.
                Chromium.stop()
            }
        }
        Runtime.getRuntime().addShutdownHook(Thread { Chromium.stop() })
    }

    /**
     * The library ships a WebViewResolver of the same name whose resolve is a `TODO()`. The compat jar's must come
     * first on the classpath; if it doesn't, every tier C plugin would fail with `NotImplementedError`.
     */
    private fun checkWebViewResolver() {
        val cls = WebViewResolver::class.java
        val desktop = cls.declaredFields.any { it.name == "DESKTOP_IMPLEMENTATION" }
        val from = cls.protectionDomain?.codeSource?.location
        if (!desktop) error("WebViewResolver was loaded from $from (the library's), not compat/webview-cdp: fix the classpath order")
        log.debug("WebViewResolver from {}", from)
    }
}
