package desktop.device

import android.content.Context
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import com.lagradost.api.setContext
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.insecureApp
import com.lagradost.cloudstream3.UnsafeSSL
import com.lagradost.cloudstream3.utils.Qualities
import desktop.api.AuthStatus
import desktop.api.Catalog
import desktop.api.DownloadToolsDto
import desktop.api.HostStatus
import desktop.api.PluginSettingsDto
import desktop.api.Services
import desktop.api.apiRoutes
import desktop.api.commonErrors
import desktop.api.downloadRoutes
import desktop.api.installJson
import desktop.api.replace
import desktop.api.respondError
import desktop.compat.DesktopContext
import desktop.config.Settings
import desktop.db.Database
import desktop.db.Store
import desktop.device.download.DevicePartials
import desktop.device.download.DownloadNetwork
import desktop.device.download.FileEngine
import desktop.device.download.HlsEngine
import desktop.device.download.PickedFolder
import desktop.device.download.Turns
import desktop.device.local.PickedFolders
import desktop.device.local.VideoFrames
import desktop.download.DownloadManager
import desktop.download.DownloadStore
import desktop.download.PluginDownloadLinks
import desktop.download.ServerAddress
import desktop.links.ClientStreams
import desktop.links.LinkService
import desktop.links.LocalMedia
import desktop.links.StreamProxy
import desktop.local.LocalLibrary
import desktop.local.LocalProvider
import desktop.local.Thumbnails
import desktop.player.SkipTimes
import desktop.player.UpNext
import desktop.plugins.PluginHost
import desktop.plugins.Slots
import desktop.sync.FileHubAccess
import desktop.sync.LibraryPart
import desktop.sync.PluginSettingsPart
import desktop.sync.SettingsPart
import desktop.sync.SyncJournal
import desktop.sync.SyncService
import desktop.sync.WatchPart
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
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * A server for this app alone, inside its process: the same `/api` as the desktop's, less what only a desktop can do. One per
 * process, because the Cloudstream library keeps its providers in global lists.
 *
 * [stop] only closes the door. The plugins stay loaded, so that coming back is quick.
 */
object OnDeviceServer {
    /** Where the running server is. Both change with every start, and neither is written anywhere. */
    class Address(val url: String, val token: String)

    /** How the app encrypts what signs in elsewhere, before it is written to a file. To be set before the first [start]. */
    class Vault(val seal: (String) -> String, val open: (String) -> String)
    @Volatile var vault = Vault({ it }, { it })

    private val log = LoggerFactory.getLogger(OnDeviceServer::class.java)
    private val mutex = Mutex()
    private var services: Services? = null
    // Plugin code runs in here too. On the desktop a coroutine that fails logs an error; Android would end the app.
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> log.error("Background work failed", e) })
    private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    private val running = MutableStateFlow<Address?>(null)
    /** Null while the server is stopped. */
    val address: Address? get() = running.value

    /** The queue, once the server has been started for the first time. It goes on as long as the process does. */
    private val queue = MutableStateFlow<DownloadManager?>(null)
    /** The app has left this server, but its downloads may still need it. */
    private var leaving: Job? = null
    private val wifiOnly = MutableStateFlow(true)
    private val round = DownloadRound()
    private val rest = MutableStateFlow<DownloadRest?>(null)

    /** The network transports that count as Wi-Fi for downloads, see [NetworkCapabilities]. */
    val WIFI: List<Int> get() = DownloadNetwork.WIFI

    /**
     * What the queue is doing, null while there is nothing to do, for whoever keeps the process alive meanwhile. Says nothing before
     * the server has been started.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val downloading: Flow<DownloadWork?> = queue.filterNotNull()
        .flatMapLatest { q -> combine(q.items, q.moving, wifiOnly, q.resting, round.ids) { all, moving, wifi, resting, ids -> DownloadWork.of(all, q.list(showNsfw = false), wifi, moving, resting, ids) } }
        .distinctUntilChanged()

    /** What came of the downloads when [downloading] has nothing more to say. Says nothing before the server has been started either. */
    val downloadRest: Flow<DownloadRest> = rest.filterNotNull()

    /** The app's players that show a video now, from this server or another. */
    private val players: MutableSet<Any> = ConcurrentHashMap.newKeySet()

    val isPlaying: Boolean get() = players.isNotEmpty()

    /** Says whether [player] is showing a video, which downloads then leave most of the device to. */
    fun playing(player: Any, on: Boolean) {
        if (on) players += player else players -= player
    }

    /** Whether the server has been started since the process began, and so goes on with its downloads. */
    val hasQueue: Boolean get() = queue.value != null

    /** Looks at the queue again. Its own timer stands still while the device sleeps. */
    fun checkDownloads() {
        queue.value?.refresh()
    }

    /** Whether downloads could use the network the device is on, and each time that changes. Doesn't need the server. */
    fun networkFits(context: Context, wifiOnly: Boolean): Flow<Boolean> = DownloadNetwork.fits(context, wifiOnly)

    /** Pauses everything that is running or waiting its turn. */
    suspend fun pauseDownloads() {
        val downloads = queue.value ?: return
        downloads.bulk(DownloadManager.PAUSE, downloads.items.value.map { it.id })
    }

    /** Puts those of [ids] that are paused back in the queue. */
    suspend fun resumeDownloads(ids: List<Long>) {
        queue.value?.bulk(DownloadManager.RESUME, ids)
    }

    /** Stops [ids] and deletes what they have so far. */
    suspend fun cancelDownloads(ids: List<Long>) {
        queue.value?.bulk(DownloadManager.CANCEL, ids)
    }

    /**
     * Starts the server unless it runs already. The first time it waits for the installed plugins, so that the first screen has them;
     * those that take longer, and what a repo adds, come later, see `/api/status`. A caller that is cancelled doesn't end the start.
     */
    suspend fun start(context: Context): Address = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            leaving?.cancel()
            leaving = null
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
                Address("http://$LOOPBACK:$port", token).also { running.value = it }
            }
        }
    }

    /** The app went to the background, where Android may end it: what other servers should know goes out now. */
    fun sendChanges() {
        val sync = services?.sync ?: return
        background.launch { sync.flush() }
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

    /** Whether anything in the queue is running or waiting its turn. */
    private fun DownloadManager.busy() = items.map { all -> all.any(DownloadWork::isGoing) }.distinctUntilChanged()

    /**
     * Takes no new requests and gives the open ones a moment to finish. It does so for a cancelled caller too, or the port would stay
     * open. While there are downloads, which go through it, it stays open until they are over, unless [start] comes first.
     */
    suspend fun stop() = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            val downloads = queue.value
            if (downloads == null || !downloads.busy().first()) close()
            else if (leaving == null) leaving = background.launch {
                downloads.busy().first { !it }
                // Not when the app came back just now: that cancels this under the same lock.
                mutex.withLock { ensureActive(); leaving = null; withContext(NonCancellable) { close() } }
            }
        }
    }

    private suspend fun close() {
        running.value = null
        val old = engine
        engine = null
        old?.stop(gracePeriodMillis = 3000, timeoutMillis = 5000)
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
            // Everyone who gets here is the app.
            route("/api") { downloadRoutes(shared, checkNotNull(queue.value), isInternal = { true }) { DOWNLOADS } }
        }
    }

    private fun services(context: Context): Services {
        val prefs = DevicePrefs(context)
        prepareLibrary(context, prefs)
        val dir = File(context.filesDir, "server").apply { mkdirs() }
        val scope = background
        val db = Database(BundledSqlite(File(dir, "cloudstream.db")))
        val settings = Settings(db, DEFAULTS)
        // Files go without the address too, like those of the downloads below.
        // In the cache, which Android may empty: they are made again.
        val thumbnails = Thumbnails(File(context.cacheDir, "thumbnails"), VideoFrames(context))
        val local = LocalLibrary(db, settings, PickedFolders(context), thumbnails = thumbnails) { LocalLibrary.Address("/api/local/files/$it") }
        val host = PluginHost(settings, dir, DexPluginLoader(context, prefs, File(dir, "loading")), DexPackage, updatesAfterMs = UPDATES_AFTER_MS, builtIn = local::providers)
        val journal = SyncJournal(db)
        val store = Store(db, journal)
        val catalog = Catalog(host, store, Slots(SEARCHES, SEARCH_SLOT_MS))
        val links = LinkService(scope, store, host)
        val proxy = StreamProxy(scope)
        val clientStreams = ClientStreams(links, proxy)
        val downloads = downloads(context, db, settings, PluginDownloadLinks(host, catalog, links, proxy, clientStreams, settings) {
            // Not there yet when the queue goes on with what the last process left, and another one after a stop.
            withTimeout(ADDRESS_MS) { running.filterNotNull().first() }.let { ServerAddress(it.url, mapOf("Authorization" to "Bearer ${it.token}")) }
        })
        catalog.downloadsForTitle = downloads::finishedForTitle
        catalog.downloadFor = downloads::finished
        links.local = { provider, data ->
            downloads.finished(provider, data)?.let { row ->
                // Without the address, which is another one after every start.
                LocalMedia("/api/downloads/${row.id}/file", row.linkQuality ?: row.pinnedQuality ?: Qualities.Unknown.value, emptyMap(), downloads.subtitles(row))
            }
        }
        links.subtitleFile = local::subtitle
        local.onChanged = { catalog.forget(LocalProvider.ID) }
        local.start(scope)
        val upNext = UpNext(scope, catalog, store)
        store.onWatched = upNext::refresh
        val sync = SyncService(
            scope, db, journal, listOf(WatchPart(db, upNext::refresh), LibraryPart(db), SettingsPart(db, settings, journal) { !host.repoMode() }, PluginSettingsPart(db, settings, journal, host, scope)),
            FileHubAccess(File(dir, "sync.json"), vault.seal, vault.open), "${Build.MANUFACTURER} ${Build.MODEL}", File(dir, "sync-backups"),
        )
        queue.value = downloads
        downloads.start()
        // Not before the start, which reads what the last process left.
        scope.launch { combine(downloads.items, downloads.moving) { all, moving -> round.look(all, downloads.list(showNsfw = false), moving) }.collect { rest.value = it } }
        wifiOnly.value = settings.bool(Settings.DOWNLOAD_WIFI_ONLY)
        settings.onChange { key ->
            if (key == Settings.DOWNLOAD_WIFI_ONLY) wifiOnly.value = settings.bool(key)
            if (key == Settings.DOWNLOAD_FOLDER) downloads.folderChanged()
            if (key == Settings.DOWNLOAD_CONCURRENT || key == Settings.DOWNLOAD_WIFI_ONLY) downloads.refresh()
        }
        scope.launch { host.start(scope) }
        scope.launch { host.ready.await(); upNext.refresh() }
        sync.start()
        return Services(
            host, catalog, links, proxy, store, settings, clientStreams, SkipTimes(db), upNext, sync, local,
            hostStatus = { HostStatus(mpvRunning = false, mpvAvailable = false, loopback = false, downloads = DOWNLOADS) },
            nsfwGranted = { _, _ -> false },
            canChange = { _, _ -> false },
        )
    }

    private fun downloads(context: Context, db: Database, settings: Settings, links: PluginDownloadLinks): DownloadManager {
        // Room for videos that needs no permission. Without any shared storage they go beside the database.
        val root = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(context.filesDir, "downloads")
        // Without the library's cache: a film would push everything else out of it.
        val http by lazy { app.baseClient.newBuilder().cache(null).callTimeout(0, TimeUnit.SECONDS).connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }
        val turns = Turns(::isPlaying)
        val files = FileEngine({ http }, turns = turns)
        val streams = HlsEngine({ http }, turns = turns)
        val network = DownloadNetwork(context, { settings.bool(Settings.DOWNLOAD_WIFI_ONLY) }) { queue.value?.refresh() }
        network.watch()
        return DownloadManager(
            background, DownloadStore(db), links, root,
            engine = { type -> when (type) { "VIDEO" -> files; "M3U8" -> streams; else -> null } },
            partials = DevicePartials,
            concurrent = { settings.long(Settings.DOWNLOAD_CONCURRENT).toInt() },
            connections = { settings.long(Settings.DOWNLOAD_CONNECTIONS).toInt() },
            saveSubtitles = { settings.bool(Settings.DOWNLOAD_SUBTITLES) },
            hold = network::hold,
            elsewhere = PickedFolder(context) { settings.string(Settings.DOWNLOAD_FOLDER) },
        )
    }

    // insecureApp is only given the same guard as app here; nothing is requested with it.
    @OptIn(UnsafeSSL::class)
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
    private const val ADDRESS_MS = 30_000L
    private const val UPDATES_AFTER_MS = 30_000L
    /** A search mostly waits for its site, so more can go at once than there are processors: 8 on a TV box, 12 on most phones. */
    private val SEARCHES = (Runtime.getRuntime().availableProcessors() * 2).coerceIn(4, 12)
    private const val SEARCH_SLOT_MS = 2_000L
    private val DOWNLOADS = DownloadToolsDto(enabled = true, builtIn = true)

    /** A value for every key [Settings] reads, also for what this server doesn't do. */
    private val DEFAULTS = mapOf(
        Settings.PLUGIN_SOURCE to "repo",
        Settings.PLUGIN_REPO_URLS to emptyList<String>(),
        Settings.ENABLED_PLUGINS to emptyList<String>(),
        Settings.DISABLED_PLUGINS to emptyList<String>(),
        Settings.AUTO_UPDATE_PLUGINS to true,
        Settings.SYNC_PLUGIN_SETTINGS to true,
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
        Settings.DOWNLOAD_WIFI_ONLY to true,
        Settings.DOWNLOAD_FOLDER to "",
    ) + Settings.localDefaults
}
