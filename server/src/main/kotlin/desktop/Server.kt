package desktop

import desktop.api.Catalog
import desktop.api.HostStatus
import desktop.api.PlayRequest
import desktop.api.Quality
import desktop.api.PlayerCommand
import desktop.api.NotFound
import desktop.api.PluginFailure
import desktop.api.Services
import desktop.api.apiRoutes
import desktop.api.webRoutes
import desktop.auth.Auth
import desktop.cast.DeviceHub
import desktop.cdp.ChromiumUnavailableException
import desktop.config.Config
import desktop.config.Settings
import desktop.db.Database
import desktop.db.Store
import desktop.api.DownloadToolsDto
import desktop.download.Aria2cEngine
import desktop.download.DownloadManager
import desktop.download.DownloadStore
import desktop.download.DownloadTools
import desktop.download.PluginDownloadLinks
import desktop.download.YtDlpEngine
import desktop.links.AudioConverter
import desktop.links.ClientStreams
import desktop.links.LinkService
import desktop.links.LocalMedia
import desktop.links.StreamProxy
import desktop.player.MpvManager
import desktop.player.MpvUnavailableException
import desktop.player.NoDisplayException
import desktop.player.Playback
import desktop.player.SkipTimes
import desktop.player.UpNext
import desktop.plugins.PluginHost
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStopPreparing
import io.ktor.server.application.install
import io.ktor.server.request.uri
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.condition
import io.ktor.server.plugins.compression.deflate
import io.ktor.server.plugins.compression.excludeContentType
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.matchContentType
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.compression.CompressionConfig
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.util.cio.ChannelWriteException
import io.ktor.utils.io.ClosedByteChannelException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.net.InetAddress
import kotlin.time.Duration.Companion.seconds

/**
 * Gzip/deflate for text-like responses of 1 KB or more. Never the `/proxy/` paths (media bytes and ranges), `/api/auth/`
 * (its responses carry tokens, so no compression side channel), server-sent events (they must reach the client
 * unbuffered) or binary types; Ktor itself skips websocket upgrades and responses that already carry a Content-Encoding.
 */
internal fun CompressionConfig.configureCompression() {
    gzip { priority = 1.0 }
    deflate { priority = 0.5 }
    minimumSize(1024)
    matchContentType(
        ContentType.Application.Json,
        ContentType("application", "manifest+json"),
        ContentType.Text.Html,
        ContentType.Text.JavaScript,
        ContentType.Application.JavaScript,
        ContentType.Text.CSS,
        ContentType.Image.SVG,
        ContentType.Text.Plain,
    )
    excludeContentType(ContentType.Text.EventStream, ContentType.Application.OctetStream)
    condition { !request.uri.startsWith("/proxy/") && !request.uri.startsWith("/api/auth/") }
}

fun serve(config: Config, db: Database, settings: Settings, host: PluginHost, scope: CoroutineScope) {
    val log = LoggerFactory.getLogger("desktop.Server")
    val store = Store(db)
    val catalog = Catalog(host, store)
    val links = LinkService(scope, store, host)
    val proxy = StreamProxy(scope)
    val mpv = MpvManager(config, settings)
    val skipTimes = SkipTimes(db)
    val playback = Playback(scope, host, catalog, links, proxy, mpv, store, settings, config.bindPort, skipTimes)
    val auth = Auth()
    val cast = DeviceHub(scope, object : DeviceHub.LocalPlayer {
        override val name = "mpv on " + (runCatching { InetAddress.getLocalHost().hostName }.getOrNull() ?: "the server")
        override val available get() = mpv.available
        override val state get() = playback.state
        override suspend fun play(req: PlayRequest) = playback.play(req)
        override suspend fun command(cmd: String, body: PlayerCommand) = playback.command(cmd, body)
    })
    val clientStreams = ClientStreams(links, proxy)
    val converter = AudioConverter(config.downloads.ffmpegPath, config.bindPort)
    val downloadTools = java.util.concurrent.atomic.AtomicReference<DownloadToolsDto?>(null)
    val downloads = DownloadManager(
        scope, DownloadStore(db), PluginDownloadLinks(host, catalog, links, proxy, clientStreams, settings, config.bindPort), config.downloads.dir,
        engine = { type ->
            val tools = downloadTools.get()
            when (type) {
                "VIDEO" -> Aria2cEngine(config.downloads.aria2cPath)
                "M3U8" -> YtDlpEngine(config.downloads.ytDlpPath, config.downloads.ffmpegPath.takeIf { tools?.ffmpeg != null })
                else -> null
            }
        },
        concurrent = { settings.long(Settings.DOWNLOAD_CONCURRENT).toInt() },
        connections = { settings.long(Settings.DOWNLOAD_CONNECTIONS).toInt() },
        saveSubtitles = { settings.bool(Settings.DOWNLOAD_SUBTITLES) },
        unavailable = {
            val tools = downloadTools.get()
            when {
                !config.downloads.enabled -> "Downloads are turned off in config.toml"
                tools == null -> "Still looking for yt-dlp and aria2c"
                !tools.available -> "Downloads need yt-dlp and aria2c on the server (missing: " +
                    listOfNotNull("yt-dlp".takeIf { tools.ytDlp == null }, "aria2c".takeIf { tools.aria2c == null }).joinToString() + ")"
                else -> null
            }
        },
    )
    // An episode that has been downloaded plays from disk: its file is offered as the first link (see LinkService.addLocal).
    catalog.downloadsForTitle = downloads::finishedForTitle
    catalog.downloadFor = downloads::finished
    links.local = { provider, data ->
        downloads.finished(provider, data)?.let { row ->
            LocalMedia(
                "http://127.0.0.1:${config.bindPort}/api/downloads/${row.id}/file",
                row.linkQuality ?: row.pinnedQuality ?: Quality.Unknown.value,
                mapOf(desktop.auth.Auth.INTERNAL_HEADER to desktop.auth.Auth.INTERNAL_TOKEN),
                downloads.subtitles(row),
            )
        }
    }
    // Looked up at startup and whenever a client asks, so installing a missing tool needs no restart.
    val detecting = Mutex()
    suspend fun detectTools(): DownloadToolsDto = detecting.withLock {
        DownloadTools.detect(config.downloads).also { downloadTools.set(it); downloads.refresh() }
    }
    fun currentTools() = downloadTools.get() ?: DownloadToolsDto(enabled = config.downloads.enabled)
    val upNext = UpNext(scope, catalog, store)
    store.onWatched = upNext::refresh
    val services = Services(host, catalog, links, proxy, playback, store, settings, auth, scope, config.bindPort,
        clientStreams, skipTimes, cast, downloads,
        hostStatus = { call -> HostStatus(playback.state.value.mpvRunning, playback.mpvAvailable, auth.isLoopback(call), currentTools()) },
        nsfwGranted = { call, provider -> cast.nsfwGranted(auth.token(call), provider) },
        canChange = { call, _ -> auth.isLoopback(call) },
        downloadTools = ::currentTools, detectDownloadTools = ::detectTools, converter = converter, upNext = upNext)
    scope.launch { detectTools() }
    downloads.start()
    settings.onChange { key -> if (key == Settings.DOWNLOAD_CONCURRENT) downloads.refresh() }

    // Plugins build and load in the background; the UI shows progress through /api/status.
    scope.launch { host.start(scope) }
    scope.launch { host.ready.await(); upNext.refresh() }
    Runtime.getRuntime().addShutdownHook(Thread { mpv.stop() })
    Runtime.getRuntime().addShutdownHook(Thread { downloads.shutdown() })
    Runtime.getRuntime().addShutdownHook(Thread { converter.shutdown() })

    log.info("Listening on http://{}:{}", config.bindHost, config.bindPort)
    log.info("Sign-in: {}", if (auth.backend.mode == "local") "on this server" else "through the Worker at ${auth.backend.workerUrl}")
    auth.claimBase = "http://127.0.0.1:${config.bindPort}"
    // A server bound to loopback can't be reached from a phone, so only advertise the LAN address when it is listening there.
    // Inside a container the interface address is the bridge's (172.17.x.x), which a phone can't reach either.
    if (!Auth.isLoopback(config.bindHost) && !Auth.inContainer()) auth.claimLanBase = Auth.lanOrigin(config.bindPort, config.bindHost)
    auth.announceClaim()
    embeddedServer(CIO, port = config.bindPort, host = config.bindHost) {
        // Before the proxy stops (JVM shutdown hooks run in no set order): downloads going through it would fail.
        monitor.subscribe(ApplicationStopPreparing) { downloads.shutdown() }
        install(Compression, CompressionConfig::configureCompression)
        install(ContentNegotiation) {
            json(Json { encodeDefaults = true; ignoreUnknownKeys = true; explicitNulls = false })
        }
        install(WebSockets) {
            // Notices a cast receiver that dropped off the network without closing its socket.
            pingPeriod = 15.seconds
            timeout = 30.seconds
        }
        install(Auth.plugin(auth))
        install(StatusPages) {
            exception<desktop.auth.AuthFailure> { call, e -> call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) }
            exception<NotFound> { call, e -> call.respond(HttpStatusCode.NotFound, mapOf("error" to e.message)) }
            exception<ClientStreams.Gone> { call, e -> call.respond(HttpStatusCode.Gone, mapOf("error" to e.message)) }
            exception<IllegalArgumentException> { call, e -> call.respond(HttpStatusCode.BadRequest, mapOf("error" to e.message)) }
            exception<BadRequestException> { call, e -> call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.cause?.message ?: e.message))) }
            exception<NoDisplayException> { call, e -> call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to e.message)) }
            exception<MpvUnavailableException> { call, e -> call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to e.message)) }
            exception<ChromiumUnavailableException> { call, e -> call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to e.message)) }
            exception<AudioConverter.Unavailable> { call, e -> call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to e.message)) }
            exception<PluginFailure> { call, e -> call.respond(HttpStatusCode.BadGateway, mapOf("error" to e.message)) }
            exception<TimeoutCancellationException> { call, _ -> call.respond(HttpStatusCode.GatewayTimeout, mapOf("error" to "The provider took too long")) }
            suspend fun failed(call: ApplicationCall, e: Throwable) {
                log.warn("Request {} failed", call.request.local.uri, e)
                call.respond(HttpStatusCode.InternalServerError, mapOf("error" to (e.message ?: e.javaClass.simpleName)))
            }
            // The client left while it was being answered (a closed tab with an event stream, a player that skips), or the
            // server is stopping: nothing went wrong, and nobody is there to hear about it.
            exception<ChannelWriteException> { _, _ -> }
            exception<ClosedByteChannelException> { _, _ -> }
            exception<CancellationException> { call, e -> if (call.isActive) failed(call, e) }
            exception<Throwable> { call, e -> failed(call, e) }
        }
        routing {
            apiRoutes(services)
            webRoutes()
        }
    }.start(wait = true)
}
