package desktop.cdp

import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.network.WebViewResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Logger

/** Chromium can't be used here (not installed, no display for a visible window, or it failed to start). */
class ChromiumUnavailableException(message: String) : IOException(message)

/**
 * One shared, long-lived Chromium with a persistent profile, driven over CDP. It starts on the first request that
 * needs a browser and stops after it has been idle for a while. Every resolve or solve gets its own tab.
 *
 * When a check can't be passed in the background (an interactive Turnstile, or a stricter site), it is listed in
 * [challenges]; [solveManually] opens it in a visible window, and whatever cookies that earns are reused.
 */
object Chromium {
    private val log = Logger.getLogger("desktop.cdp.Chromium")

    enum class Mode { HEADLESS, XVFB, HEADED;
        val id get() = name.lowercase()
        companion object {
            fun parse(s: String?) = entries.firstOrNull { it.id == s?.lowercase() } ?: HEADLESS
        }
    }

    data class Options(
        val path: String = "chromium",
        val mode: Mode = Mode.HEADLESS,
        /** Holds the profile, the saved clearances and chromium.log. */
        val dataDir: File = File(System.getProperty("java.io.tmpdir"), "cloudstream-desktop"),
        val idleMs: Long = 10 * 60_000L,
        /** How long a background Cloudflare solve may take before it is offered as a manual check. */
        val solveTimeoutMs: Long = 45_000L,
        /** How long a request then waits for someone to pass the check by hand. */
        val manualWaitMs: Long = 120_000L,
        /** Click the checkbox of a Cloudflare check that stays unsolved (see [ChallengeAssist]). */
        val autoClick: Boolean = true,
    )

    /** A check the background browser couldn't pass. [kind] is `cloudflare` or `page` (a WebViewResolver page). */
    data class Challenge(val id: String, val kind: String, val host: String, val url: String, val since: Long, val solving: Boolean = false)

    data class Status(
        val running: Boolean,
        val mode: String?,
        val configuredMode: String,
        val executable: String?,
        val userAgent: String?,
        val error: String?,
        val challenges: List<Challenge>,
        val clearances: List<String>,
    )

    class Tab internal constructor(private val conn: CdpConnection, val targetId: String, val sessionId: String) {
        internal val events = Channel<CdpEvent>(Channel.UNLIMITED)

        /** Called with the parameters of every session this tab auto-attaches. Runs on the socket's thread: hand it off. */
        @Volatile internal var onAttached: ((JsonObject) -> Unit)? = null

        suspend fun send(method: String, params: JsonObject = CdpConnection.EMPTY) = conn.send(method, params, sessionId)

        /** Sends to one of this tab's child sessions (an out-of-process iframe or a worker it auto-attached). */
        suspend fun sendTo(session: String, method: String, params: JsonObject = CdpConnection.EMPTY) = conn.send(method, params, session)

        /** Returns why the page couldn't be loaded (`net::ERR_…`), or null once it has started to. */
        suspend fun navigate(url: String, referrer: String? = null): String? =
            send("Page.navigate", buildJsonObject {
                put("url", url)
                referrer?.let { put("referrer", it) }
            })["errorText"]?.jsonPrimitive?.contentOrNull

        /** Runs [expression] in the page and returns its value (promises are awaited). */
        suspend fun evaluate(expression: String): JsonElement? =
            send("Runtime.evaluate", buildJsonObject {
                put("expression", expression)
                put("returnByValue", true)
                put("awaitPromise", true)
            })["result"]?.jsonObject?.get("value")

        /** The next event for this tab; null on timeout, [CLOSED] once the tab or the browser is gone. */
        suspend fun next(timeoutMs: Long): CdpEvent? = withTimeoutOrNull(timeoutMs.coerceAtLeast(1)) {
            events.receiveCatching().getOrNull() ?: CLOSED
        }

        companion object {
            val CLOSED = CdpEvent("desktop.closed", CdpConnection.EMPTY, null)
        }
    }

    private class Browser(val process: Process, val xvfb: Process?, val conn: CdpConnection, val mode: Mode) {
        val tabs = ConcurrentHashMap<String, Tab>()
        val alive get() = !conn.closed && process.isAlive
    }

    @Volatile var options = Options()
        private set
    @Volatile private var browser: Browser? = null
    @Volatile private var lastError: String? = null
    @Volatile private var lastUsed = 0L
    private val lock = Mutex()
    private val active = AtomicInteger()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val userAgents = ConcurrentHashMap<String, String>()
    private val ids = AtomicInteger()

    private val _challenges = MutableStateFlow<List<Challenge>>(emptyList())
    val challenges: StateFlow<List<Challenge>> = _challenges

    init {
        scope.launch {
            while (true) {
                delay(30_000)
                val b = browser ?: continue
                val idle = System.currentTimeMillis() - lastUsed > options.idleMs
                if (active.get() == 0 && idle && _challenges.value.none { it.solving }) {
                    log.info("Stopping Chromium after ${options.idleMs / 60_000} idle minutes")
                    lock.withLock { if (browser === b) shutdown(b) }
                }
                expireChallenges()
            }
        }
    }

    fun configure(o: Options) {
        options = o
        browserOnly.clear()
        resting.clear()
        unproven.clear()
        o.dataDir.mkdirs()
        Clearances.load(File(o.dataDir, "clearances.json"))
        Clearances.userAgent?.let { WebViewResolver.webViewUserAgent = it }
    }

    fun setMode(mode: Mode) {
        options = options.copy(mode = mode)
    }

    fun status() = Status(
        running = browser?.alive == true,
        mode = browser?.takeIf { it.alive }?.mode?.id,
        configuredMode = options.mode.id,
        executable = executable(),
        userAgent = WebViewResolver.webViewUserAgent,
        error = lastError,
        challenges = _challenges.value,
        clearances = Clearances.hosts.keys.sorted(),
    )

    /** Stops the browser. The next one (in another mode, perhaps) may try every check again. */
    fun stop() {
        resting.clear()
        runBlocking { lock.withLock { browser?.let(::shutdown) } }
    }

    // ---- tabs --------------------------------------------------------------------------------------------------

    /** Runs [block] with a fresh tab, starting Chromium if needed. [visible] switches to a visible window first. */
    suspend fun <T> withTab(visible: Boolean = false, block: suspend (Tab) -> T): T {
        active.incrementAndGet()
        lastUsed = System.currentTimeMillis()
        try {
            val b = ensure(visible)
            val tab = openTab(b)
            try {
                return block(tab)
            } finally {
                withContext(NonCancellable) {
                    b.tabs.remove(tab.sessionId)
                    runCatching { b.conn.send("Target.closeTarget", buildJsonObject { put("targetId", tab.targetId) }, timeoutMs = 5000) }
                }
            }
        } finally {
            active.decrementAndGet()
            lastUsed = System.currentTimeMillis()
        }
    }

    /** Open tabs (not counting their iframe and worker sessions); 0 when Chromium isn't running. */
    fun openTabs(): Int = browser?.tabs?.count { (session, tab) -> session == tab.sessionId } ?: 0

    /** Chromium's user agent for pages (what a WebView reports as `userAgentString`), without starting it. */
    fun pageUserAgent(): String = WebViewResolver.webViewUserAgent ?: executable()?.let(::userAgent)
        ?: "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36"

    private suspend fun openTab(b: Browser): Tab {
        val targetId = b.conn.send("Target.createTarget", buildJsonObject { put("url", "about:blank") })["targetId"]!!.jsonPrimitive.content
        val sessionId = b.conn.send("Target.attachToTarget", buildJsonObject {
            put("targetId", targetId)
            put("flatten", true)
        })["sessionId"]!!.jsonPrimitive.content
        val tab = Tab(b.conn, targetId, sessionId)
        b.tabs[sessionId] = tab
        tab.send("Page.enable")
        tab.send("Network.enable")
        // Only the foreground tab of a window is focused; a check running in another tab would see a page that
        // never has focus, which a real visitor's doesn't. This changes no property a page can read beyond focus.
        runCatching { tab.send("Emulation.setFocusEmulationEnabled", buildJsonObject { put("enabled", true) }) }
        return tab
    }

    private fun route(b: Browser, e: CdpEvent) {
        when {
            e.method == CdpConnection.DISCONNECTED -> b.tabs.values.forEach { it.events.close() }
            e.method == "Target.detachedFromTarget" -> e.params["sessionId"]?.jsonPrimitive?.content?.let { id ->
                // A child session (iframe, worker) going away only drops its route; the tab itself closes its channel.
                val tab = b.tabs.remove(id)
                if (tab?.sessionId == id) tab.events.close()
            }
            else -> {
                val tab = e.sessionId?.let { b.tabs[it] } ?: return
                // Sessions a tab auto-attaches (Target.setAutoAttach) route to the same tab, tagged with their own id.
                if (e.method == "Target.attachedToTarget") {
                    e.params["sessionId"]?.jsonPrimitive?.content?.let { b.tabs[it] = tab }
                    tab.onAttached?.invoke(e.params)
                }
                tab.events.trySend(e)
            }
        }
    }

    // ---- process ---------------------------------------------------------------------------------------------

    private suspend fun ensure(visible: Boolean): Browser = lock.withLock {
        val current = browser
        if (current != null && current.alive && (!visible || current.mode == Mode.HEADED)) return current
        current?.let(::shutdown)
        val mode = if (visible) Mode.HEADED else options.mode
        try {
            launch(mode).also {
                browser = it
                lastError = null
            }
        } catch (e: Exception) {
            lastError = e.message
            throw e as? ChromiumUnavailableException ?: ChromiumUnavailableException("Chromium failed to start: ${e.message}")
        }
    }

    private suspend fun launch(mode: Mode): Browser = withContext(Dispatchers.IO) {
        val o = options
        val exe = executable() ?: throw ChromiumUnavailableException(
            "Chromium isn't installed (looked for ${o.path}). Install it or set chromium.path in config.toml",
        )
        val profile = File(o.dataDir, "chromium-profile").apply { mkdirs() }
        killOrphan(profile)
        val ua = userAgent(exe)
        // A fixed port, not 0: Turnstile (GoPlay) never passes when Chromium picks its own debugging port.
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

        var xvfb: Process? = null
        val env = mutableMapOf<String, String>()
        val args = mutableListOf(
            exe,
            "--remote-debugging-address=127.0.0.1",
            "--remote-debugging-port=$port",
            "--user-data-dir=${profile.absolutePath}",
            "--no-first-run",
            "--no-default-browser-check",
            "--password-store=basic",
            "--disable-blink-features=AutomationControlled",
            "--disable-features=Translate,MediaRouter",
            "--mute-audio",
            // Without a GPU (a container, Xvfb) Chrome drops WebGL entirely, which real browsers never lack and
            // bot checks look for. This lets it fall back to the software renderer, and changes nothing where a
            // GPU is present (checked: the real GPU is still reported).
            "--enable-unsafe-swiftshader",
            // No --user-agent: the full browser already reports [ua] in every mode, and overriding it empties
            // navigator.userAgentData's brands and the Sec-CH-UA headers, which real Chrome never does.
            "--window-size=1100,850",
        )
        when (mode) {
            // The full browser drawing to no display. Turnstile stalls on its checkbox under `--headless` (the
            // separate headless shell), and passes on its own here. Without a screen size the headless platform
            // reports a 1x1 screen (smaller than the window), which bot checks flag.
            Mode.HEADLESS -> args += listOf("--ozone-platform=headless", "--ozone-override-screen-size=$SCREEN_W,$SCREEN_H")
            Mode.XVFB -> {
                val (process, display) = startXvfb()
                xvfb = process
                env["DISPLAY"] = display
                args += "--ozone-platform=x11"
            }
            Mode.HEADED -> if (!hasDisplay()) {
                throw ChromiumUnavailableException("No display for a visible browser window (DISPLAY/WAYLAND_DISPLAY unset)")
            }
        }
        args += "about:blank"

        log.info("Starting Chromium ($exe, ${mode.id})")
        // Asks for the zone, not for TZ: docker-compose.yml sets TZ to UTC when the user hasn't chosen one.
        if (inContainer() && java.time.ZoneId.systemDefault().id in UTC_IDS) {
            log.warning("Chromium runs in the UTC timezone. Cloudflare rejects a browser whose timezone doesn't match its IP's location: set the TZ environment variable on the container (e.g. TZ=Asia/Manila)")
        }
        val pb = ProcessBuilder(args).redirectErrorStream(true).redirectOutput(File(o.dataDir, "chromium.log"))
        pb.environment().putAll(env)
        if (mode == Mode.XVFB) pb.environment().remove("WAYLAND_DISPLAY")
        val process = pb.start()
        try {
            // Cold browser startup can be slow on shared CI hosts, even after DevTools starts listening.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            var endpoint: String? = null
            while (endpoint == null) {
                if (!process.isAlive) throw ChromiumUnavailableException("Chromium exited at startup: ${logTail()}")
                if (System.nanoTime() > deadline) throw ChromiumUnavailableException("Chromium's debugging endpoint wasn't ready within 60 seconds: ${logTail()}")
                endpoint = debuggerUrl(port) ?: run { delay(100); null }
            }
            val conn = CdpConnection.connect(endpoint)
            val b = Browser(process, xvfb, conn, mode)
            conn.onEvent { route(b, it) }
            Clearances.userAgent = ua
            WebViewResolver.webViewUserAgent = ua
            b
        } catch (e: Exception) {
            destroy(process)
            xvfb?.let(::destroy)
            throw e
        }
    }

    private fun shutdown(b: Browser) {
        if (browser === b) browser = null
        log.info("Stopping Chromium")
        runCatching { runBlocking { b.conn.send("Browser.close", timeoutMs = 3000) } }
        b.conn.close()
        destroy(b.process)
        b.xvfb?.let(::destroy)
    }

    private fun destroy(p: Process) {
        val children = p.toHandle().descendants().toList()
        p.destroy()
        if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly()
        children.filter { it.isAlive }.forEach { it.destroyForcibly() }
    }

    /** A Chromium left over from a crashed server still holds the profile; a new one would just hand off to it. */
    private fun killOrphan(profile: File) {
        val lock = File(profile, "SingletonLock").toPath()
        val target = runCatching { Files.readSymbolicLink(lock).toString() }.getOrNull() ?: return
        val pid = target.substringAfterLast('-').toLongOrNull() ?: return
        // The lock is "<hostname>-<pid>". One from another host is stale: a recreated container (new hostname, same
        // data volume) would otherwise make Chromium ask whether to take the profile over, with no display to ask on.
        val host = target.substringBeforeLast('-')
        if (host != localHostName()) {
            log.info("Removing a stale Chromium profile lock from host $host")
            listOf("SingletonLock", "SingletonCookie", "SingletonSocket").forEach { runCatching { Files.deleteIfExists(File(profile, it).toPath()) } }
            return
        }
        ProcessHandle.of(pid).filter { h -> h.isAlive && commandLine(h).contains(profile.absolutePath) }
            .ifPresent { h ->
                log.info("Stopping a leftover Chromium (pid $pid) that holds the profile")
                val children = h.descendants().toList()
                children.forEach { it.destroy() }
                h.destroy()
                runCatching { h.onExit().get(5, TimeUnit.SECONDS) }.onFailure { h.destroyForcibly().also { h.onExit().get(5, TimeUnit.SECONDS) } }
                children.filter { it.isAlive }.forEach { it.destroyForcibly() }
            }
    }

    private fun localHostName(): String =
        runCatching { File("/proc/sys/kernel/hostname").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("")

    /** Chromium rewrites its process title, which leaves Java's `ProcessHandle.info()` without its arguments. */
    private fun commandLine(h: ProcessHandle): String =
        runCatching { File("/proc/${h.pid()}/cmdline").readText().replace('\u0000', ' ') }.getOrNull()
            ?: h.info().commandLine().orElse("")

    /** Whether a window can be shown here, for the visible mode and for passing a check by hand. */
    private fun hasDisplay() = !System.getenv("WAYLAND_DISPLAY").isNullOrBlank() || !System.getenv("DISPLAY").isNullOrBlank()

    private fun inContainer() = !System.getenv("CLOUDSTREAM_CONTAINER").isNullOrEmpty() || File("/.dockerenv").exists()

    private suspend fun startXvfb(): Pair<Process, String> {
        val exe = which("Xvfb") ?: throw ChromiumUnavailableException("Xvfb isn't installed: install it or pick another browser mode")
        val n = (99..199).first { !File("/tmp/.X11-unix/X$it").exists() && !File("/tmp/.X$it-lock").exists() }
        val process = ProcessBuilder(exe, ":$n", "-screen", "0", "${SCREEN_W}x${SCREEN_H}x24", "-nolisten", "tcp")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        val socket = File("/tmp/.X11-unix/X$n")
        repeat(50) {
            if (socket.exists()) return process to ":$n"
            if (!process.isAlive) throw ChromiumUnavailableException("Xvfb exited at startup")
            delay(100)
        }
        destroy(process)
        throw ChromiumUnavailableException("Xvfb didn't start")
    }

    fun executable(): String? {
        val configured = options.path
        if ('/' in configured) return configured.takeIf { File(it).canExecute() }
        return (listOf(configured) + FALLBACKS).firstNotNullOfOrNull(::which)
    }

    /** Chrome's reduced user agent for this build: what the full browser itself reports in every mode. */
    private fun userAgent(exe: String): String = userAgents.getOrPut(exe) {
        val version = runCatching {
            val p = ProcessBuilder(exe, "--version").redirectErrorStream(true).start()
            p.waitFor(10, TimeUnit.SECONDS)
            p.inputStream.bufferedReader().readText()
        }.getOrDefault("")
        val major = Regex("""(\d+)\.\d+\.\d+""").find(version)?.groupValues?.get(1) ?: "149"
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
    }

    private fun logTail() = runCatching { File(options.dataDir, "chromium.log").readLines().takeLast(3).joinToString(" | ") }.getOrDefault("")

    /** The browser's WebSocket once its debugging [port] answers (with a fixed port it writes no DevToolsActivePort). */
    private fun debuggerUrl(port: Int): String? = runCatching {
        val c = URI("http://127.0.0.1:$port/json/version").toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 500
        c.readTimeout = 2000
        val body = c.inputStream.use { it.bufferedReader().readText() }
        Json.parseToJsonElement(body).jsonObject["webSocketDebuggerUrl"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    private fun which(name: String): String? = System.getenv("PATH").orEmpty().split(File.pathSeparator)
        .map { File(it, name) }.firstOrNull { it.canExecute() }?.absolutePath

    /** The screen every mode reports: a common desktop size, larger than the window. */
    private const val SCREEN_W = 1920
    private const val SCREEN_H = 1080

    private val FALLBACKS = listOf("chromium", "chromium-browser", "google-chrome-stable", "google-chrome")

    // ---- cookies -----------------------------------------------------------------------------------------------

    /** Cookies Chromium would send to [url]. Starts Chromium when [start] is set; otherwise empty if it isn't running. */
    suspend fun cookies(url: String, start: Boolean = false): Map<String, String> {
        val b = if (start) ensure(false) else browser?.takeIf { it.alive } ?: return emptyMap()
        // One name can be there twice, partitioned and not; the one that expires last is the newer.
        return jar(b, url).sortedBy { it.text("expires")?.toDoubleOrNull() ?: 0.0 }.associate { it.text("name")!! to it.text("value")!! }
    }

    /** The cookies in [b]'s jar that it would send to [url], as CDP reports them (with `partitionKey` where set). */
    private suspend fun jar(b: Browser, url: String): List<JsonObject> {
        val uri = URI(url)
        return b.conn.send("Storage.getCookies")["cookies"]?.jsonArray.orEmpty().map { it.jsonObject }.filter { matches(it, uri) }
    }

    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull

    /**
     * Removes every `cf_clearance` Chromium would send to [url] and returns their values: they are spent, since a
     * solve only runs after the site refused what we had. Cloudflare sets the cookie *partitioned*, and
     * `Network.deleteCookies` ignores such a cookie unless it is given the cookie's own `partitionKey` (deleting by
     * `url`, or by name, domain and path alone, reports success and removes nothing).
     */
    private suspend fun dropClearances(tab: Tab, url: String): Set<String> {
        val b = browser?.takeIf { it.alive } ?: return emptySet()
        val spent = jar(b, url).filter { it.text("name") == CLEARANCE }
        spent.forEach { c ->
            val domain = c.text("domain") ?: return@forEach
            runCatching {
                tab.send("Network.deleteCookies", buildJsonObject {
                    put("name", CLEARANCE)
                    put("domain", domain)
                    put("path", c.text("path") ?: "/")
                    c["partitionKey"]?.let { put("partitionKey", it) }
                })
            }
        }
        return spent.mapNotNull { it.text("value") }.toSet()
    }

    /**
     * [url]'s cookies once the jar holds a `cf_clearance` that isn't one of the [spent] values, else null. The jar can
     * hold several at once (partitioned and not), so this looks at each, not at the one a name lookup would give.
     */
    private suspend fun earnedClearance(url: String, spent: Set<String>): Map<String, String>? {
        val b = browser?.takeIf { it.alive } ?: return null
        val all = jar(b, url)
        val fresh = all.filter { it.text("name") == CLEARANCE }.mapNotNull { it.text("value") }.firstOrNull { it !in spent } ?: return null
        return all.associate { it["name"]!!.jsonPrimitive.content to it["value"]!!.jsonPrimitive.content } + (CLEARANCE to fresh)
    }

    /** Applies a `Set-Cookie`-style [header] for [url] (as `CookieManager.setCookie` does). */
    suspend fun setCookie(url: String, header: String) {
        val target = url.toHttpUrl()
        val parsed = Cookie.parse(target, header) ?: return
        val b = ensure(false)
        val cookie = buildJsonObject {
            put("name", parsed.name)
            put("value", parsed.value)
            put("url", url)
            if (!parsed.hostOnly) put("domain", parsed.domain)
            put("path", parsed.path)
            if (parsed.secure) put("secure", true)
            if (parsed.httpOnly) put("httpOnly", true)
            SAME_SITE[parsed.sameSite?.lowercase()]?.let { put("sameSite", it) }
            // A time in the past removes the cookie, but only one with the same partition.
            if (parsed.persistent) put("expires", (parsed.expiresAt / 1000.0).coerceAtLeast(1.0))
            if (header.split(';').drop(1).any { it.trim().equals("Partitioned", true) }) putJsonObject("partitionKey") {
                put("topLevelSite", "${target.scheme}://${target.topPrivateDomain() ?: target.host}")
                put("hasCrossSiteAncestor", false)
            }
        }
        b.conn.send("Storage.setCookies", buildJsonObject { put("cookies", buildJsonArray { add(cookie) }) })
    }

    private fun matches(cookie: JsonObject, uri: URI): Boolean {
        val host = uri.host ?: return false
        val raw = cookie["domain"]?.jsonPrimitive?.contentOrNull ?: return false
        val domain = raw.removePrefix(".")
        val domainOk = host.equals(domain, true) || (raw.startsWith(".") && host.endsWith(".$domain", true))
        val path = cookie["path"]?.jsonPrimitive?.contentOrNull ?: "/"
        val expired = cookie["expires"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
            ?.let { it > 0 && it < System.currentTimeMillis() / 1000.0 } ?: false
        return domainOk && uri.path.ifEmpty { "/" }.startsWith(path) && !expired
    }

    // ---- resolving pages (WebViewResolver) ---------------------------------------------------------------------

    /**
     * Loads [request] in a tab and watches the requests the page makes: returns the first matching [interceptUrl]
     * and every one matching [additionalUrls], as the app's WebView resolver does.
     */
    suspend fun resolve(
        request: Request,
        interceptUrl: Regex,
        additionalUrls: List<Regex>,
        userAgent: String?,
        script: String?,
        scriptCallback: ((String) -> Unit)?,
        timeoutMs: Long,
        callback: (Request) -> Boolean,
    ): Pair<Request?, List<Request>> = withTab { tab ->
        // WebViewResolver's default user agent is the library's fixed Windows/Chrome 149 string. Sent from this browser
        // it contradicts navigator.platform and the real version, and (without client hints) empties
        // navigator.userAgentData, so Turnstile fails and the clearance wouldn't match the one replayed over HTTP.
        // A plugin's own choice is still honoured.
        val ownAgent = userAgent?.takeIf { it != USER_AGENT }?.let { buildJsonObject { put("userAgent", it) } }
        ownAgent?.let { tab.send("Network.setUserAgentOverride", it) }
        // Android's WebView reports the requests of every frame. Here an iframe from another site (most embedded
        // players) and a worker have a session of their own, held until its requests are watched too.
        tab.onAttached = { params -> scope.launch { watchChild(tab, params, ownAgent) } }
        tab.send("Target.setAutoAttach", AUTO_ATTACH)
        val skip = setOf("user-agent", "cookie", "referer", "host")
        val extra = request.headers.filter { it.first.lowercase() !in skip }
        if (extra.isNotEmpty()) tab.send("Network.setExtraHTTPHeaders", buildJsonObject {
            putJsonObject("headers") { extra.forEach { (k, v) -> put(k, v) } }
        })
        request.header("Cookie")?.let { header ->
            val cookies = header.split(';').mapNotNull { c -> c.split('=', limit = 2).takeIf { it.size == 2 } }
            if (cookies.isNotEmpty()) tab.send("Network.setCookies", buildJsonObject {
                put("cookies", buildJsonArray {
                    cookies.forEach { (k, v) -> add(buildJsonObject { put("name", k.trim()); put("value", v.trim()); put("url", request.url.toString()) }) }
                })
            })
        }
        tab.navigate(request.url.toString(), request.header("Referer"))

        var fixed: Request? = null
        val seen = mutableListOf<Request>()
        var done = false
        val deadline = System.currentTimeMillis() + timeoutMs
        coroutineScope {
            val assist = if (options.autoClick) launch { ChallengeAssist.assist(tab, timeoutMs) { done } } else null
            // The app runs the script on every request the page makes, so plugins write scripts that find nothing until
            // the player is ready. Requests made during a run share the next one. It runs beside this loop, which must
            // keep watching requests while a script is slow to answer.
            val scriptRuns = Channel<Unit>(Channel.CONFLATED)
            val scriptRunner = script?.let {
                launch {
                    for (run in scriptRuns) {
                        val value = try {
                            tab.evaluate(it)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        runCatching { scriptCallback?.invoke(value?.toString() ?: "null") }
                    }
                }
            }
            while (!done) {
                val e = tab.next(deadline - System.currentTimeMillis()) ?: break
                when (e.method) {
                    Tab.CLOSED.method -> break
                    "Network.requestWillBeSent" -> {
                        scriptRuns.trySend(Unit)
                        val r = e.params["request"]?.jsonObject?.let(::toRequest) ?: continue
                        val url = r.url.toString()
                        if (interceptUrl.containsMatchIn(url)) {
                            fixed = r
                            runCatching { callback(r) }
                            done = true
                        }
                        if (additionalUrls.any { it.containsMatchIn(url) }) {
                            seen += r
                            if (runCatching { callback(r) }.getOrDefault(false)) done = true
                        }
                    }
                    "Page.loadEventFired" -> scriptRuns.trySend(Unit)
                }
                if (System.currentTimeMillis() >= deadline) break
            }
            assist?.cancel()
            // The request that ends the resolve may come from the script itself, before its result has arrived.
            scriptRuns.close()
            if (done) withTimeoutOrNull(SCRIPT_RESULT_MS) { scriptRunner?.join() }
            scriptRunner?.cancel()
        }
        if (!done && options.mode != Mode.HEADED) addChallenge("page", request.url.toString())
        fixed to seen
    }

    /** Watches the requests of a frame or worker [tab] just attached, then lets it start. */
    private suspend fun watchChild(tab: Tab, params: JsonObject, userAgent: JsonObject?) {
        val child = params.text("sessionId") ?: return
        // Each on its own: a worker lacks some of these, and must be let go whatever happens.
        runCatching { tab.sendTo(child, "Network.enable") }
        userAgent?.let { runCatching { tab.sendTo(child, "Network.setUserAgentOverride", it) } }
        runCatching { tab.sendTo(child, "Target.setAutoAttach", AUTO_ATTACH) }
        runCatching { tab.sendTo(child, "Runtime.runIfWaitingForDebugger") }
    }

    /** How long a finished resolve waits for the result of a script that is still running. */
    private const val SCRIPT_RESULT_MS = 1_000L

    private val AUTO_ATTACH = buildJsonObject {
        put("autoAttach", true)
        put("waitForDebuggerOnStart", true)
        put("flatten", true)
    }

    private val SAME_SITE = mapOf("strict" to "Strict", "lax" to "Lax", "none" to "None")

    private fun toRequest(r: JsonObject): Request? = runCatching {
        val url = r["url"]!!.jsonPrimitive.content
        if (!url.startsWith("http")) return null
        val method = r["method"]?.jsonPrimitive?.contentOrNull ?: "GET"
        val headers = Headers.Builder().apply {
            r["headers"]?.jsonObject?.forEach { (k, v) -> runCatching { add(k, v.jsonPrimitive.content) } }
        }.build()
        val body = r["postData"]?.jsonPrimitive?.contentOrNull?.toRequestBody()
            ?: if (method in BODY_METHODS) ByteArray(0).toRequestBody() else null
        Request.Builder().url(url).headers(headers).method(method, body).build()
    }.getOrNull()

    private val UTC_IDS = setOf("UTC", "Etc/UTC", "Z", "GMT", "Etc/GMT")

    private val BODY_METHODS = setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")

    // ---- Cloudflare ------------------------------------------------------------------------------------------

    /** How a host's check ended. */
    sealed interface CheckResult {
        /** The browser earned cookies that plain HTTP can replay with its user agent. */
        class Cleared(val cookies: Map<String, String>) : CheckResult

        /** The site lets the browser in without a clearance (ouo.io): only [fetch] gets through, nothing can be replayed. */
        data object BrowserOnly : CheckResult

        /** There is no check to pass: the site turns the browser away as well, or the browser can't be used or reach it. */
        data object Refused : CheckResult

        /** Not passed in time, or not waited for. */
        data object Unsolved : CheckResult
    }

    /**
     * Gets past the Cloudflare check on [url]'s host: with a clearance another request just earned, a background solve
     * in Chromium, or (failing that) a manual solve from the UI while the request waits. [stale] is a clearance the
     * site just refused.
     *
     * There is one background solve per host, and it outlives the request that started it: plugins give a source
     * only seconds, and a solve cancelled halfway would leave nothing for the next request. After one that failed, or
     * one whose clearance the site refused ([refused]), the host is left alone for a while ([rest]).
     */
    suspend fun solveCloudflare(url: String, stale: Map<String, String>?, canceled: () -> Boolean): CheckResult {
        val host = URI(url).host
        // Kept while the host rests: nothing better is coming, and it may still count for the host's other pages.
        if (stale != null && !isResting(host) && Clearances.hosts[host] == stale) Clearances.hosts.remove(host)
        // Decided inside compute, where no solve for this host can start or finish: one that just did has left its result.
        val solve = solves.compute(host) { _, running ->
            running?.takeIf { it.isActive } ?: when {
                // A second solve would discard the clearance someone is earning by hand.
                fresh(host, stale) != null || isResting(host) || byHand(host) { it.solving } -> null
                else -> scope.async { backgroundSolve(url, host, stale?.get(CLEARANCE)) }
            }
        }
        if (solve != null) {
            // When the caller gives up, the solve carries on.
            val result = awaitUnless(canceled, solve) ?: return CheckResult.Unsolved
            if (result != CheckResult.Unsolved || !hasDisplay()) return result
        } else {
            fresh(host, stale)?.let { return it }
            if (!byHand(host) { it.solving }) return CheckResult.Unsolved
        }
        // Wait for someone to pass it by hand, for as long as it is on offer.
        poll(options.manualWaitMs, { canceled() || !byHand(host) }) { fresh(host, stale) }?.let { return it }
        return fresh(host, stale) ?: if (isBrowserOnly(host)) CheckResult.BrowserOnly else CheckResult.Unsolved
    }

    private suspend fun backgroundSolve(url: String, host: String, refused: String?): CheckResult {
        log.info("Solving the Cloudflare check for $host in Chromium")
        val start = System.currentTimeMillis()
        try {
            val result = withTab { tab ->
                // A solve only runs after the site refused what we had, so a clearance still in Chromium's jar is
                // spent; left there, it would look solved at once. If one can't be removed it is still never accepted.
                val spent = dropClearances(tab, url) + listOfNotNull(refused)
                if (options.mode != Mode.HEADED) runCatching { tab.send("Page.bringToFront") }
                // Aborted isn't a failure: it is what a file download looks like here.
                tab.navigate(url)?.takeIf { it != "net::ERR_ABORTED" }?.let { error ->
                    log.info("Chromium couldn't load $host: $error")
                    return@withTab CheckResult.Refused
                }
                coroutineScope {
                    val assist = if (options.autoClick) launch { ChallengeAssist.assist(tab, options.solveTimeoutMs) { false } } else null
                    watchCheck(tab, url, spent, options.solveTimeoutMs).also { assist?.cancel() }
                }
            }
            val took = "%.1f s".format((System.currentTimeMillis() - start) / 1000.0)
            when (result) {
                is CheckResult.Cleared -> log.info("Passed the Cloudflare check for $host in $took")
                CheckResult.BrowserOnly -> log.info("$host lets Chromium in without a clearance ($took): its requests go through the browser")
                CheckResult.Refused -> log.info("There is no check to pass for $host: Chromium doesn't get in either ($took)")
                CheckResult.Unsolved -> log.info("The Cloudflare check for $host needs a manual solve")
            }
            settle(host, url, result)
            return result
        } catch (e: ChromiumUnavailableException) {
            log.warning("Can't solve the Cloudflare check for $host: ${e.message}")
            return CheckResult.Refused
        } catch (e: Exception) {
            // Without this the Deferred just fails: nothing is logged and no check is listed.
            log.warning("The Cloudflare solve for $host failed: $e")
            settle(host, url, CheckResult.Unsolved)
            return CheckResult.Unsolved
        } finally {
            // Last: a request that finds no solve running must find its result, or it would start another.
            solves.remove(host)
        }
    }

    /** Keeps what a check's [result] means for the next requests to [host]. */
    private fun settle(host: String, url: String, result: CheckResult) {
        when (result) {
            is CheckResult.Cleared -> {
                // Before the clearance itself, which another request may pick up at once.
                result.cookies[CLEARANCE]?.let { unproven[host] = it }
                Clearances.hosts[host] = result.cookies
            }
            CheckResult.BrowserOnly -> setBrowserOnly(host)
            CheckResult.Refused -> rest(host)
            CheckResult.Unsolved -> {
                rest(host)
                addChallenge("cloudflare", url)
            }
        }
        if (result is CheckResult.Cleared || result == CheckResult.BrowserOnly) {
            // The failures still count until a request gets through ([passed]).
            resting.computeIfPresent(host) { _, last -> Rest(0, last.failures) }
            removeChallenges("cloudflare", host)
        }
    }

    /**
     * Watches [tab] load [url] until its check is decided. [spent] are clearances the site has refused, which don't
     * count. With [stayWhenRefused] a refusal is left on screen for whoever is looking at the window.
     */
    private suspend fun watchCheck(tab: Tab, url: String, spent: Set<String>, timeoutMs: Long, stayWhenRefused: Boolean = false): CheckResult {
        val deadline = System.currentTimeMillis() + timeoutMs
        var nextLook = 0L
        var letIn = 0L
        var cached = false
        while (true) {
            if (System.currentTimeMillis() >= nextLook) {
                earnedClearance(url, spent)?.let { return CheckResult.Cleared(it) }
                nextLook = System.currentTimeMillis() + JAR_POLL_MS
            }
            val now = System.currentTimeMillis()
            // A page that isn't a check can still earn a clearance with a script it runs, so that gets a moment.
            if (letIn != 0L && now - letIn >= GRACE_MS) return CheckResult.BrowserOnly
            if (now >= deadline) return CheckResult.Unsolved
            val e = tab.next(minOf(nextLook, deadline) - now) ?: continue
            when {
                e === Tab.CLOSED -> return CheckResult.Unsolved
                e.method == "Network.responseReceivedExtraInfo" ->
                    if (e.params["headers"]?.jsonObject.orEmpty().any { (k, v) -> k.equals("Set-Cookie", true) && CLEARANCE in v.jsonPrimitive.content }) nextLook = 0
                e.method == "Network.responseReceived" && e.params.text("type") == "Document" && e.params.text("frameId") == tab.targetId ->
                    // A copy from an earlier visit says nothing about what the site answers now.
                    if (e.params["response"]?.jsonObject?.get("fromDiskCache")?.jsonPrimitive?.booleanOrNull == true) {
                        cached = true
                    } else when (judge(tab, e.params)) {
                        CheckResult.BrowserOnly -> letIn = System.currentTimeMillis()
                        CheckResult.Refused -> if (!stayWhenRefused) return CheckResult.Refused
                        else -> letIn = 0
                    }
                // Not when it answers: until the page is there, Chromium has none to reload.
                cached && e.method == "Page.frameNavigated" && e.params["frame"]?.jsonObject?.text("id") == tab.targetId -> {
                    cached = false
                    reload(tab, deadline)
                }
            }
        }
    }

    /** Loads [tab]'s page again past the cache. Chromium may say that the page is there a moment before it lets go of the last one. */
    private suspend fun reload(tab: Tab, deadline: Long) {
        while (true) {
            try {
                tab.send("Page.reload", buildJsonObject { put("ignoreCache", true) })
                return
            } catch (e: CdpException) {
                if ("Not attached to an active page" !in e.message.orEmpty() || System.currentTimeMillis() >= deadline) throw e
            }
            delay(50)
        }
    }

    /** What the page's own document says: let in, turned away, or (Unsolved) still being checked. */
    private suspend fun judge(tab: Tab, params: JsonObject): CheckResult {
        val response = params["response"]?.jsonObject ?: return CheckResult.Unsolved
        val headers = response["headers"]?.jsonObject.orEmpty().entries.associate { it.key.lowercase() to it.value.jsonPrimitive.content }
        if (headers["cf-mitigated"].equals("challenge", true)) return CheckResult.Unsolved
        if (response["status"]?.jsonPrimitive?.intOrNull !in REFUSALS || headers["server"]?.startsWith("cloudflare", true) != true) return CheckResult.BrowserOnly
        // Older checks don't say so in a header, but their page does. Its text is there once it has loaded.
        val html = poll(3_000, { false }) {
            runCatching { tab.send("Network.getResponseBody", buildJsonObject { put("requestId", params.text("requestId")) }).text("body") }.getOrNull()
        } ?: return CheckResult.Unsolved
        return if (CHECK_PAGE.any { it in html }) CheckResult.Unsolved else CheckResult.Refused
    }

    private fun fresh(host: String, stale: Map<String, String>?) =
        Clearances.hosts[host]?.takeIf { it != stale && CLEARANCE in it }?.let { CheckResult.Cleared(it) }

    private val solves = ConcurrentHashMap<String, Deferred<CheckResult>>()

    private const val JAR_POLL_MS = 500L
    private const val GRACE_MS = 1_500L
    private val REFUSALS = setOf(403, 429, 503)
    private val CHECK_PAGE = listOf("_cf_chl_opt", "cf-chl-", "challenge-form")

    // ---- hosts plain HTTP can't get through to -----------------------------------------------------------------

    /** Until when a host's requests go straight to the browser, before plain HTTP gets another try. */
    private val browserOnly = ConcurrentHashMap<String, Long>()

    fun isBrowserOnly(host: String) = (browserOnly[host] ?: 0L) > System.currentTimeMillis()

    fun setBrowserOnly(host: String) {
        browserOnly[host] = System.currentTimeMillis() + BROWSER_ONLY_MS
    }

    /** Sends [request] from the browser (see [BrowserFetch]) and returns its answer. Null if it couldn't, or was [canceled]. */
    suspend fun fetch(request: Request, canceled: () -> Boolean): Response? {
        val answer = scope.async {
            runCatching { withTab { tab -> BrowserFetch.send(tab, request) } }
                .onFailure { log.info("Chromium couldn't fetch from ${request.url.host}: ${it.message}") }.getOrNull()
        }
        // Nothing is left to cancel when it has finished, with or without an answer.
        return awaitUnless(canceled, answer).also { answer.cancel() }
    }

    /** A host whose check failed: until when it is left alone, and how many times in a row it has. */
    private class Rest(val until: Long, val failures: Int)
    private val resting = ConcurrentHashMap<String, Rest>()

    private fun isResting(host: String) = (resting[host]?.until ?: 0L) > System.currentTimeMillis()

    /** Another try right after a failed one fails too, holds up every request that waits for it, and looks like an attack. */
    private fun rest(host: String, maxDoublings: Int = 2) {
        resting.compute(host) { _, last ->
            // Several requests can wait for one solve, and each reports the same failure.
            if (last != null && last.until > System.currentTimeMillis()) return@compute last
            val failures = (last?.failures ?: 0) + 1
            Rest(System.currentTimeMillis() + (REST_MS shl (failures - 1).coerceAtMost(maxDoublings)), failures)
        }
    }

    /** The clearance last earned for a host, until a request has shown whether the site accepts it. */
    private val unproven = ConcurrentHashMap<String, String>()

    /** Whether [clearance] was earned for [host] and no request has got through with it yet. */
    fun isUnproven(host: String, clearance: String) = unproven[host] == clearance

    /** A request got past [host]'s check, so the failures before it no longer count. */
    fun passed(host: String) {
        unproven.remove(host)
        // A rest that has just begun stays: another request was refused with the same clearance.
        resting.computeIfPresent(host) { _, last -> last.takeIf { it.until > System.currentTimeMillis() } }
    }

    /**
     * [host] still asks for a check right after one was passed, in the browser as well. Solving it again would end the
     * same way, but every request would start another solve.
     */
    fun refused(host: String) {
        unproven.remove(host)
        if (isResting(host)) return
        rest(host, REFUSED_DOUBLINGS)
        log.info("$host refuses the clearance it just gave: its check is left alone for a while")
    }

    /** Starts over with [host]: no clearance, and nothing remembered about how its checks went. */
    fun forget(host: String) {
        Clearances.hosts.remove(host)
        browserOnly.remove(host)
        resting.remove(host)
        unproven.remove(host)
    }

    private const val BROWSER_ONLY_MS = 30 * 60_000L
    /** Doubles with every failure in a row, up to 8 minutes. */
    private const val REST_MS = 2 * 60_000L
    /** Up to 32 minutes for a refused clearance: each try is a whole solve, and Chromium would never stop for being idle. */
    private const val REFUSED_DOUBLINGS = 4

    /** [job]'s result as soon as it is there; null once the caller is [canceled]. The job itself isn't stopped. */
    private suspend fun <T> awaitUnless(canceled: () -> Boolean, job: Deferred<T>): T? {
        while (!canceled()) {
            withTimeoutOrNull(250) { job.join() }
            if (job.isCompleted) return job.await()
        }
        return null
    }

    private suspend fun <T> poll(timeoutMs: Long, canceled: () -> Boolean, check: suspend () -> T?): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !canceled()) {
            check()?.let { return it }
            delay(500)
        }
        return null
    }

    // ---- manual checks -----------------------------------------------------------------------------------------

    private fun addChallenge(kind: String, url: String) {
        val host = runCatching { URI(url).host }.getOrNull() ?: return
        _challenges.update { list ->
            if (list.any { it.kind == kind && it.host == host }) list
            else list + Challenge("c" + ids.incrementAndGet(), kind, host, url, System.currentTimeMillis())
        }
    }

    /** Whether [host]'s check is listed for a manual solve (and [matches]). */
    private fun byHand(host: String, matches: (Challenge) -> Boolean = { true }) =
        _challenges.value.any { it.kind == "cloudflare" && it.host == host && matches(it) }

    private fun removeChallenges(kind: String, host: String) {
        _challenges.update { list -> list.filterNot { it.kind == kind && it.host == host } }
    }

    private fun expireChallenges() {
        val cutoff = System.currentTimeMillis() - 30 * 60_000L
        _challenges.update { list -> list.filter { it.solving || it.since > cutoff } }
    }

    fun dismiss(id: String) {
        _challenges.update { list -> list.filterNot { it.id == id } }
    }

    /**
     * Opens [id]'s page in a visible window (switching Chromium to one if it runs headless). A Cloudflare check is
     * done once the site lets the browser in; a page check once the tab is closed. Returns without waiting.
     */
    fun solveManually(id: String) {
        val challenge = _challenges.value.firstOrNull { it.id == id } ?: throw IllegalArgumentException("No such check")
        if (challenge.solving) return
        if (!hasDisplay()) {
            throw IllegalArgumentException("A manual check needs a display on the server; this server has no DISPLAY or WAYLAND_DISPLAY")
        }
        _challenges.update { list -> list.map { if (it.id == id) it.copy(solving = true) else it } }
        scope.launch {
            var solved = false
            try {
                withTab(visible = true) { tab ->
                    // The check is listed because the clearance we had was refused; it must not count as the solve.
                    val spent = if (challenge.kind == "cloudflare") dropClearances(tab, challenge.url) else emptySet()
                    tab.navigate(challenge.url)
                    runCatching { tab.send("Page.bringToFront") }
                    if (challenge.kind == "cloudflare") {
                        val result = watchCheck(tab, challenge.url, spent, MANUAL_SOLVE_MS, stayWhenRefused = true)
                        solved = result is CheckResult.Cleared || result == CheckResult.BrowserOnly
                        if (solved) settle(challenge.host, challenge.url, result)
                    } else {
                        solved = poll(MANUAL_SOLVE_MS, { false }) { true.takeIf { tab.next(1000) === Tab.CLOSED } } ?: false
                    }
                }
            } catch (e: Exception) {
                lastError = e.message
                log.warning("Manual check for ${challenge.host} failed: ${e.message}")
            } finally {
                if (solved) removeChallenges(challenge.kind, challenge.host)
                else _challenges.update { list -> list.map { if (it.id == id) it.copy(solving = false) else it } }
            }
        }
    }

    private const val MANUAL_SOLVE_MS = 10 * 60_000L

    /** Blocking forms for the plugin-facing classes (CookieManager, interceptors). */
    fun cookiesBlocking(url: String, start: Boolean) = runBlocking { cookies(url, start) }
    fun setCookieBlocking(url: String, header: String) = runBlocking { setCookie(url, header) }

    const val CLEARANCE = "cf_clearance"
}
