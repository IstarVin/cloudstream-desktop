package desktop.device

import android.content.Context
import com.lagradost.api.setContext
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.insecureApp
import desktop.api.AuthStatus
import desktop.api.Catalog
import desktop.api.DownloadToolsDto
import desktop.api.HostStatus
import desktop.api.PluginSettingsDto
import desktop.api.Services
import desktop.api.apiRoutes
import desktop.api.commonErrors
import desktop.api.installJson
import desktop.api.replace
import desktop.api.respondError
import desktop.compat.DesktopContext
import desktop.config.Settings
import desktop.db.Database
import desktop.db.Store
import desktop.links.ClientStreams
import desktop.links.LinkService
import desktop.links.StreamProxy
import desktop.player.SkipTimes
import desktop.player.UpNext
import desktop.plugins.PluginHost
import desktop.plugins.PluginLibrary
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * A server for this app alone, inside its process: the same `/api` as the desktop's, less what only a desktop can do. One per
 * process, because the Cloudstream library keeps its providers in global lists.
 *
 * [stop] only closes the door. The plugins stay loaded, so that coming back is quick.
 */
object OnDeviceServer {
    /** Where the running server is. Both change with every start, and neither is written anywhere. */
    class Address(val url: String, val token: String)

    private val log = LoggerFactory.getLogger(OnDeviceServer::class.java)
    private val mutex = Mutex()
    private var services: Services? = null
    private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    /** Null while the server is stopped. */
    @Volatile var address: Address? = null
        private set

    /**
     * Starts the server unless it runs already. The first time it waits for the installed plugins, so that the first screen has them;
     * those that take longer, and what a repo adds, come later, see `/api/status`. A caller that is cancelled doesn't end the start.
     */
    suspend fun start(context: Context): Address = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            address ?: run {
                val shared = services ?: services(context.applicationContext).also {
                    services = it
                    withTimeoutOrNull(PLUGINS_MS) { it.host.installed.await() }
                }
                val token = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
                val server = listen(shared, token)
                engine = server
                val port = server.engine.resolvedConnectors().first().port
                log.info("Listening on {}:{}", LOOPBACK, port)
                Address("http://$LOOPBACK:$port", token).also { address = it }
            }
        }
    }

    /** Makes [settings] all there is in the plugins' preference files they name, also for plugins that aren't installed yet. */
    suspend fun replacePrefs(context: Context, settings: PluginSettingsDto) {
        start(context)
        val host = checkNotNull(services).host
        withContext(Dispatchers.IO) {
            host.prefs.replace(settings)
            host.reloadUsing(settings.files.keys)
        }
    }

    /** Takes no new requests and gives the open ones a moment to finish. It does so for a cancelled caller too, or the port would stay open. */
    suspend fun stop() = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            address = null
            val running = engine
            engine = null
            running?.stop(gracePeriodMillis = 3000, timeoutMillis = 5000)
            Unit
        }
    }

    /**
     * Only this device can reach the address, but every app on it can: the token is what keeps them out. (Its own function, because
     * where there is a coroutine scope Ktor makes the server a child of it, and the scope then never ends.)
     */
    private fun listen(shared: Services, token: String) = embeddedServer(CIO, port = 0, host = LOOPBACK) { api(shared, token) }.start(wait = false)

    private fun Application.api(shared: Services, token: String) {
        install(createApplicationPlugin("Token") {
            val expected = "Bearer $token".toByteArray()
            onCall { call ->
                val given = call.request.headers["Authorization"].orEmpty().toByteArray()
                if (!MessageDigest.isEqual(given, expected)) call.respondError(HttpStatusCode.Unauthorized, "This server is for the Cloudstream app only")
            }
        })
        installJson()
        install(StatusPages) { commonErrors() }
        routing {
            // How the app asks any server whether it's up and whether its session still counts.
            get("/api/auth/status") { call.respond(AuthStatus(authed = true, loopback = false, serverName = "This device", mode = "local")) }
            apiRoutes(shared)
        }
    }

    private fun services(context: Context): Services {
        val prefs = DevicePrefs(context)
        prepareLibrary(context, prefs)
        val dir = File(context.filesDir, "server").apply { mkdirs() }
        // Plugin code runs in here too. On the desktop a coroutine that fails logs an error; Android would end the app.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> log.error("Background work failed", e) })
        val db = Database(BundledSqlite(File(dir, "cloudstream.db")))
        val settings = Settings(db, DEFAULTS)
        val host = PluginHost(settings, dir, DexPluginLoader(context, prefs, File(dir, "loading")), DexPackage)
        val store = Store(db)
        val catalog = Catalog(host, store)
        val links = LinkService(scope, store, host)
        val proxy = StreamProxy(scope)
        val upNext = UpNext(scope, catalog, store)
        store.onWatched = upNext::refresh
        scope.launch { host.start(scope) }
        scope.launch { host.ready.await(); upNext.refresh() }
        return Services(
            host, catalog, links, proxy, store, settings, ClientStreams(links, proxy), SkipTimes(db), upNext,
            hostStatus = { HostStatus(mpvRunning = false, mpvAvailable = false, loopback = false, downloads = DownloadToolsDto(enabled = false)) },
            nsfwGranted = { _, _ -> false },
            canChange = { _, _ -> false },
        )
    }

    private fun prepareLibrary(context: Context, prefs: DevicePrefs) {
        setContext(context)
        DesktopContext.app = PluginContext(context, prefs)
        // OkHttp passes on an IOException and throws anything else on a thread of its own, which on Android ends the app.
        for (requests in listOf(app, insecureApp)) requests.baseClient = requests.baseClient.newBuilder().apply {
            interceptors().add(0) { chain ->
                try {
                    chain.proceed(chain.request())
                } catch (e: IOException) {
                    throw e
                } catch (t: Throwable) {
                    throw IOException(t.message ?: t.javaClass.simpleName, t)
                }
            }
        }.build()
        PluginLibrary.limitRequestsPerHost(2)
        PluginLibrary.setSyncIdPrefixes()
    }

    private const val LOOPBACK = "127.0.0.1"
    private const val PLUGINS_MS = 10_000L

    /** A value for every key [Settings] reads, also for what this server doesn't do. */
    private val DEFAULTS = mapOf(
        Settings.PLUGIN_SOURCE to "repo",
        Settings.PLUGIN_REPO_URLS to emptyList<String>(),
        Settings.ENABLED_PLUGINS to emptyList<String>(),
        Settings.DISABLED_PLUGINS to emptyList<String>(),
        Settings.AUTO_UPDATE_PLUGINS to true,
        Settings.AUTOPLAY_BEST to true,
        Settings.AUTOPLAY_NEXT to true,
        Settings.SKIP_SEGMENTS to "prompt",
        Settings.SHOW_NSFW to false,
        Settings.PROXY_ALL to false,
        Settings.MPV_EXTRA_ARGS to emptyList<String>(),
        Settings.CHROMIUM_MODE to "headless",
        Settings.DOWNLOAD_CONCURRENT to 3L,
        Settings.DOWNLOAD_CONNECTIONS to 4L,
        Settings.DOWNLOAD_SUBTITLES to true,
    )
}
