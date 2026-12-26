package desktop.api

import desktop.auth.Auth
import desktop.auth.authRoutes
import desktop.cast.DeviceHub
import desktop.cdp.Chromium
import desktop.config.Settings
import desktop.db.Store
import desktop.download.DownloadRow
import desktop.links.ClientStreams
import desktop.links.LinkService
import desktop.links.AudioConverter
import desktop.links.StreamProxy
import desktop.player.Playback
import desktop.player.SkipTimes
import desktop.player.UpNext
import desktop.player.Watched
import desktop.plugins.PluginHost
import desktop.plugins.RepoSource
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.defaultForFilePath
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.close
import io.ktor.websocket.CloseReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.Writer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

class Services(
    val host: PluginHost,
    val catalog: Catalog,
    val links: LinkService,
    val proxy: StreamProxy,
    val playback: Playback,
    val store: Store,
    val settings: Settings,
    val auth: Auth,
    val scope: CoroutineScope,
    val port: Int,
    val clientStreams: ClientStreams,
    val skipTimes: SkipTimes,
    val cast: DeviceHub,
    val downloads: desktop.download.DownloadManager,
    /** What this host adds to `/status`. */
    val hostStatus: (ApplicationCall) -> HostStatus,
    /** Whether the caller may see titles from [provider] although it hides NSFW: a device that shows them cast it one. */
    val nsfwGranted: (ApplicationCall, provider: String) -> Boolean,
    /** Whether the caller may change the setting [key], which decides what code this host runs. */
    val canChange: (ApplicationCall, key: String) -> Boolean,
    val downloadTools: () -> DownloadToolsDto = { DownloadToolsDto() },
    /** Looks for the download tools again. */
    val detectDownloadTools: suspend () -> DownloadToolsDto = { downloadTools() },
    val converter: AudioConverter = AudioConverter("ffmpeg", port),
    val upNext: UpNext = UpNext(scope, catalog, store),
)

/** The part of [StatusDto] that differs between hosts. */
class HostStatus(val mpvRunning: Boolean, val mpvAvailable: Boolean, val loopback: Boolean, val downloads: DownloadToolsDto)

@Serializable
data class EnabledRequest(val enabled: Boolean)

@Serializable
data class AddRepositoryRequest(val url: String)

@Serializable
data class RebuildRequest(val modules: List<String>? = null)

private const val EMBEDDED_POLL_MS = 20_000L

private val sseJson = Json { encodeDefaults = true }
private val castJson = Json { encodeDefaults = true; ignoreUnknownKeys = true; explicitNulls = false }

/**
 * This client's own "show NSFW" choice: the `X-Show-NSFW` header (`1` or `0`), or `?nsfw=` where headers can't be set
 * (EventSource). A client that sends neither (an older app, or a device that never chose) gets the server's default.
 */
internal fun showNsfw(header: String?, query: String?, default: Boolean): Boolean =
    when (header ?: query) {
        "1" -> true
        "0" -> false
        else -> default
    }

private fun ApplicationCall.showNsfw(s: Services): Boolean =
    showNsfw(request.headers["X-Show-NSFW"], request.queryParameters["nsfw"], s.settings.showNsfw)

/** [showNsfw], or a device that was cast a title from [provider] by one that could see it (see [Services.nsfwGranted]). */
private fun ApplicationCall.showNsfwFor(s: Services, provider: String): Boolean =
    showNsfw(s) || s.nsfwGranted(this, provider)

private fun ApplicationCall.param(name: String): String =
    request.queryParameters[name] ?: throw IllegalArgumentException("Missing parameter $name")

/** Server-sent events with serialized writes (several coroutines may emit at once). */
private suspend fun ApplicationCall.sse(block: suspend (emit: suspend (event: String, data: String) -> Unit) -> Unit) {
    response.cacheControl(CacheControl.NoCache(null))
    response.headers.append("X-Accel-Buffering", "no")
    respondTextWriter(ContentType.Text.EventStream) {
        val lock = Mutex()
        val writer: Writer = this
        block { event, data ->
            lock.withLock {
                writer.write("event: $event\ndata: $data\n\n")
                writer.flush()
            }
        }
    }
}

fun Route.apiRoutes(s: Services) {
    authRoutes(s.auth)

    get("/proxy/{token}/{encoded}/{name?}") {
        s.proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!)
    }

    route("/api") {
        get("/status") {
            val plugins = s.host.plugins
            val host = s.hostStatus(call)
            call.respond(StatusDto(
                building = s.host.building,
                plugins = plugins.size,
                loaded = plugins.count { it.status == PluginHost.Status.LOADED },
                providers = s.catalog.visibleProviders(call.showNsfw(s)).size,
                mpvRunning = host.mpvRunning,
                mpvAvailable = host.mpvAvailable,
                authed = true,
                loopback = host.loopback,
                downloads = host.downloads,
            ))
        }

        get("/providers") { call.respond(s.catalog.providerDtos(call.showNsfw(s))) }
        get("/providers/{name}/home") { call.respond(s.catalog.homeSections(call.parameters["name"]!!, call.showNsfw(s))) }
        get("/providers/{name}/home/{section}") {
            val page = call.request.queryParameters["page"]?.toIntOrNull() ?: 1
            call.respond(s.catalog.home(call.parameters["name"]!!, call.parameters["section"]!!.toInt(), page, call.showNsfw(s)))
        }

        get("/search") {
            val q = call.param("q")
            val only = call.request.queryParameters["providers"]?.split(',')?.filter { it.isNotBlank() }?.toSet()
            call.sse { emit ->
                s.catalog.search(q, only, call.showNsfw(s)) { provider, items, error ->
                    if (items != null) emit("results", sseJson.encodeToString(SearchResults(provider, items)))
                    else emit("error", sseJson.encodeToString(mapOf("provider" to provider, "error" to error)))
                }
                emit("done", "{}")
            }
        }

        get("/load") {
            val provider = call.param("provider")
            call.respond(s.catalog.details(provider, call.param("url"), call.showNsfwFor(s, provider)))
        }

        get("/links") {
            val name = call.param("provider")
            val data = call.param("data")
            val nsfw = call.showNsfwFor(s, name)
            // A downloaded episode plays without its plugin: with the provider gone, offer just the local file.
            val local = if (!s.catalog.isLoaded(name) && s.catalog.offlineRow(name, data, nsfw) != null) s.links.resolveLocal(name, data) else null
            val set = local ?: s.links.resolve(s.catalog.awaitProvider(name, nsfw), data, fresh = call.request.queryParameters["fresh"] == "1")
            call.sse { emit ->
                var sentLinks = 0
                var sentSubs = 0
                while (true) {
                    val v = set.version.value
                    while (sentLinks < set.links.size) emit("link", sseJson.encodeToString(s.links.dto(set.links[sentLinks++])))
                    while (sentSubs < set.subtitles.size) emit("subtitle", sseJson.encodeToString(set.subtitles[sentSubs++].dto()))
                    if (set.done && sentLinks == set.links.size && sentSubs == set.subtitles.size) break
                    withTimeoutOrNull(15_000) { set.version.first { it != v } } ?: emit("ping", "{}")
                }
                set.error?.let { emit("error", sseJson.encodeToString(mapOf("error" to it))) }
                emit("done", "{}")
            }
        }

        post("/play") {
            val req = call.receive<PlayRequest>()
            s.catalog.checkPlayable(req.provider, req.url, call.showNsfw(s)) // NSFW/visibility check
            s.playback.play(req)
            call.respond(mapOf("ok" to true))
        }
        post("/play-title") {
            val req = call.receive<PlayTitleRequest>()
            val details = s.catalog.details(req.provider, req.url, call.showNsfw(s))
            val data = desktop.player.NextUp.data(details) ?: throw IllegalArgumentException("${details.name} has nothing to play")
            s.cast.play(req.device ?: DeviceHub.MPV_ID, PlayRequest(details.provider, details.url, data), nsfw = details.nsfw)
            call.respond(JsonObject(mapOf("ok" to JsonPrimitive(true), "title" to JsonPrimitive(details.name))))
        }
        get("/player/state") { call.respond(s.playback.state.value) }
        post("/player/{cmd}") {
            val body = runCatching { call.receive<PlayerCommand>() }.getOrDefault(PlayerCommand())
            s.playback.command(call.parameters["cmd"]!!, body)
            call.respond(mapOf("ok" to true))
        }
        webSocket("/player/events") {
            val json = Json { encodeDefaults = true }
            s.playback.state.collect { st ->
                outgoing.send(Frame.Text(json.encodeToString(st)))
                delay(250)
            }
        }

        // ---- casting: playing on another device ----------------------------------------------------------------------
        route("/cast") {
            webSocket {
                val hello = (incoming.receive() as? Frame.Text)?.let { runCatching { castJson.decodeFromString<CastFrame>(it.readText()) }.getOrNull() }
                if (hello !is CastFrame.Hello) return@webSocket close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Say hello first"))
                val session = s.cast.connect(hello, s.auth.token(call))
                val sender = launch {
                    for (frame in session.outgoing) outgoing.send(Frame.Text(castJson.encodeToString<CastFrame>(frame)))
                    close(CloseReason(CloseReason.Codes.NORMAL, "Replaced by a newer connection"))
                }
                try {
                    for (frame in incoming) {
                        if (frame !is Frame.Text) continue
                        runCatching { castJson.decodeFromString<CastFrame>(frame.readText()) }.onSuccess { s.cast.receive(session, it) }
                    }
                } finally {
                    sender.cancel()
                    s.cast.disconnect(session)
                }
            }
            get("/devices") { call.respond(s.cast.devices.value) }
            get("/{device}/state") { call.respond(s.cast.state(call.parameters["device"]!!)) }
            post("/{device}/play") {
                val req = call.receive<PlayRequest>()
                val nsfw = s.catalog.checkPlayable(req.provider, req.url, call.showNsfw(s)) // NSFW/visibility check
                s.cast.play(call.parameters["device"]!!, req, call.request.queryParameters["from"], nsfw = nsfw)
                call.respond(mapOf("ok" to true))
            }
            post("/{device}/{cmd}") {
                val body = runCatching { call.receive<PlayerCommand>() }.getOrDefault(PlayerCommand())
                s.cast.command(call.parameters["device"]!!, call.parameters["cmd"]!!, body)
                call.respond(mapOf("ok" to true))
            }
        }

        downloadRoutes(s)

        get("/history") { call.respond(s.store.history()) }
        delete("/history") {
            s.store.deleteHistory(call.param("provider"), call.param("url"))
            call.respond(mapOf("ok" to true))
        }
        delete("/history/all") {
            s.store.clearHistory()
            call.respond(mapOf("ok" to true))
        }
        get("/continue") {
            // Next episodes still missing are there when it is asked again; a slow source mustn't hold up the rest.
            s.upNext.refresh()
            call.respond(s.store.continueWatching())
        }
        post("/progress") {
            val req = call.receive<ProgressRequest>()
            val position = req.position
            val duration = req.duration ?: 0.0
            if (position == null) {
                s.store.setWatched(req.provider, req.url, req.data, req.watched)
            } else {
                var image: String? = null
                if (s.store.progress(req.provider, req.data) == null) {
                    // The first save of a title played elsewhere puts it in the history, as starting it in mpv does.
                    val d = s.catalog.details(req.provider, req.url, call.showNsfwFor(s, req.provider))
                    s.store.touchHistory(d.provider, d.url, d.name, d.poster, d.type, d.nsfw, d.background)
                    image = d.episodeImage(req.data)
                } else if (!s.store.hasWideImages(req.provider, req.url, req.data)) {
                    // Started before they were kept, or marked before it was played. This runs every few seconds, so only a
                    // title already at hand is asked.
                    s.catalog.cachedDetails(req.provider, req.url, call.showNsfwFor(s, req.provider))?.let { d ->
                        d.background?.let { s.store.setBackground(req.provider, req.url, it) }
                        image = d.episodeImage(req.data)
                    }
                }
                s.store.saveProgress(req.provider, req.url, req.data, req.label, position, duration, req.watched || Watched.watched(position, duration), image)
            }
            call.respond(mapOf("ok" to true))
        }
        get("/resume") { call.respond(ResumeDto(s.store.resumePosition(call.param("provider"), call.param("data")))) }

        // ---- a client's own player (the Android app) ---------------------------------------------------------------
        get("/stream") {
            val direct = call.request.queryParameters["direct"] == "1"
            val decrypt = call.request.queryParameters["decrypt"] == "1"
            call.respond(s.clientStreams.stream(call.param("link"), direct, s.settings.bool(Settings.PROXY_ALL), decrypt))
        }
        get("/subtitle") {
            val (format, bytes) = s.clientStreams.subtitle(call.param("id"))
            call.respondBytes(bytes, ContentType.parse(format.mime + "; charset=utf-8"))
        }
        // A proxied file with its audio as AAC, for a browser that can't decode what's in it.
        get("/convert/info") { call.respond(s.converter.info(call.param("stream"))) }
        get("/convert") {
            val q = call.request.queryParameters
            s.converter.serve(call, call.param("stream"), q["start"]?.toDoubleOrNull() ?: 0.0, q["audio"]?.toIntOrNull() ?: 0, call.param("session"))
        }
        // Subtitles muxed into a Matroska stream, read from the bytes the proxy passes to the player. Long-polls: answers
        // once there's something past `since` (cues) / `v` (version), or after a while with nothing new.
        get("/embedded-subs") {
            val q = call.request.queryParameters
            val stream = call.param("stream")
            val since = q["since"]?.toIntOrNull() ?: 0
            val seen = q["v"]?.toIntOrNull() ?: 0
            val knownTracks = q["tracks"]?.toIntOrNull() ?: 0
            var subs = s.proxy.embeddedSubtitles(stream)
            if (subs == null) {
                // The player hasn't fetched the start of the file yet.
                withTimeoutOrNull(EMBEDDED_POLL_MS) { while (subs == null) { delay(250); subs = s.proxy.embeddedSubtitles(stream) } }
            }
            val found = subs ?: return@get call.respond(EmbeddedSubsDto(null, 0, since))
            if (found === StreamProxy.NOT_MATROSKA) return@get call.respond(EmbeddedSubsDto(false, 0, since))
            withTimeoutOrNull(EMBEDDED_POLL_MS) { found.version.first { it > seen } }
            val version = found.version.value
            val (cues, next) = found.since(since)
            val tracks = found.tracks.takeIf { it.size != knownTracks }?.map {
                EmbeddedTrackDto(it.number, it.codec, it.ass, it.language, it.name, it.header, it.default, it.forced)
            }
            call.respond(EmbeddedSubsDto(true, version, next, tracks, cues.map { EmbeddedCueDto(it.track, it.startMs, it.durationMs, it.text) }))
        }
        post("/links/report") {
            val req = call.receive<LinkReport>()
            val link = s.links.link(req.link) ?: throw ClientStreams.Gone("Unknown link")
            s.links.report(link, req.success)
            call.respond(mapOf("ok" to true))
        }
        get("/skips") {
            val q = call.request.queryParameters
            val episode = q["episode"]?.toIntOrNull() ?: throw IllegalArgumentException("Missing parameter episode")
            val duration = q["duration"]?.toDoubleOrNull() ?: 0.0
            val ranges = if (s.settings.string(Settings.SKIP_SEGMENTS) == "off") emptyList()
                else s.skipTimes.forEpisode(q["malId"]?.toIntOrNull(), q["aniListId"]?.toIntOrNull(), episode, duration, q["imdbId"], q["season"]?.toIntOrNull())
            call.respond(ranges)
        }
        get("/bookmarks") { call.respond(s.store.bookmarks(call.showNsfw(s))) }
        post("/bookmarks") {
            val req = call.receive<BookmarkRequest>()
            val show = call.showNsfwFor(s, req.provider)
            // An unloaded provider (plugin removed or off) still works from its downloads; removing a bookmark needs no provider at all.
            val nsfw = when {
                s.catalog.isLoaded(req.provider) -> s.catalog.provider(req.provider, show).nsfw
                else -> s.catalog.offlineDetails(req.provider, req.url, show)?.nsfw
                    ?: if (req.list == null) false else throw NotFound("No provider ${req.provider}")
            }
            s.store.setBookmark(req.provider, req.url, req.title, req.poster, req.type, nsfw || req.type == "NSFW", req.list)
            call.respond(mapOf("ok" to true))
        }

        get("/browser") { call.respond(browserStatus()) }
        post("/browser/checks/{id}/solve") {
            Chromium.solveManually(call.parameters["id"]!!)
            call.respond(browserStatus())
        }
        delete("/browser/checks/{id}") {
            Chromium.dismiss(call.parameters["id"]!!)
            call.respond(browserStatus())
        }
        post("/browser/stop") {
            withContext(Dispatchers.IO) { Chromium.stop() }
            call.respond(browserStatus())
        }
        delete("/browser/clearances") {
            Chromium.forget(call.param("host"))
            call.respond(browserStatus())
        }

        get("/settings") { call.respond(s.settings.all()) }
        put("/settings") {
            val values = call.receive<JsonObject>()
            if (values.keys.any { it in Settings.desktopOnly && !s.canChange(call, it) }) {
                return@put call.respond(HttpStatusCode.Forbidden, mapOf("error" to "The plugin source mode and mpv options can only be changed on the desktop"))
            }
            s.settings.update(values)
            call.respond(s.settings.all())
        }

        get("/plugins") {
            val nsfw = call.showNsfw(s)
            val enabled = s.settings.enabledPlugins
            val providers = s.host.providers().groupBy { it.plugin.id }
            val repo = s.host.source as? RepoSource
            call.respond(s.host.plugins.filter { nsfw || !it.info.nsfw }.map { r ->
                PluginDto(
                    id = r.id,
                    name = r.name,
                    version = r.info.version,
                    description = r.info.description,
                    status = r.status.name.lowercase(),
                    error = r.error,
                    nsfw = r.info.nsfw,
                    tvTypes = r.info.tvTypes,
                    enabled = s.host.isEnabled(r, enabled),
                    providers = providers[r.id].orEmpty().map { it.id },
                    lastUsed = r.lastUsed,
                    settingsFiles = r.loaded?.plugin?.openedPrefs?.sorted().orEmpty(),
                    linkage = r.linkage,
                    runtimeLinkage = r.runtimeLinkage,
                    available = repo?.available(r.id)?.takeIf { repo.installable(r.id) }?.version,
                    previous = repo?.installed(r.id)?.previous?.firstOrNull()?.entry?.version,
                    settingsSchema = r.loaded?.settingsSchema.orEmpty(),
                    iconUrl = r.info.iconUrl,
                    repo = r.info.repo,
                )
            })
        }
        get("/plugins/source") { call.respond(pluginSource(s)) }
        post("/plugins/repositories") {
            s.host.addRepository(call.receive<AddRepositoryRequest>().url)
            call.respond(pluginSource(s))
        }
        post("/plugins/check-updates") {
            s.host.checkUpdates()
            call.respond(pluginSource(s))
        }
        post("/plugins/update") {
            val req = runCatching { call.receive<RebuildRequest>() }.getOrDefault(RebuildRequest())
            val failed = s.host.update(req.modules)
            call.respond(UpdateResult(failed, pluginSource(s)))
        }
        post("/plugins/{name}/rollback") {
            s.host.rollback(call.parameters["name"]!!)
            call.respond(pluginSource(s))
        }
        post("/plugins/rebuild") {
            val req = runCatching { call.receive<RebuildRequest>() }.getOrDefault(RebuildRequest())
            if (!s.host.building) s.scope.launch { s.host.rebuild(req.modules) }
            call.respond(HttpStatusCode.Accepted, mapOf("ok" to true))
        }
        get("/plugins/build-log") { call.respondText(s.host.lastBuildOutput) }
        put("/plugins/{name}/enabled") {
            val ref = call.parameters["name"]!!
            val r = s.host.plugin(ref) ?: throw NotFound("No plugin $ref")
            val enabled = call.receive<EnabledRequest>().enabled
            val selected = s.settings.enabledPlugins.let { if (enabled) it + r.id else it - r.id }
            s.settings.update(JsonObject(mapOf(Settings.ENABLED_PLUGINS to JsonArray(selected.sorted().map { JsonPrimitive(it) }))))
            call.respond(mapOf("ok" to true))
        }
        get("/plugins/{name}/settings") { call.respond(pluginSettings(s, call.parameters["name"]!!)) }
        put("/plugins/{name}/settings") {
            val name = call.parameters["name"]!!
            val body = call.receive<PluginSettingsDto>()
            val allowed = prefFiles(s, name)
            for ((file, entries) in body.files) {
                require(file in allowed) { "$name doesn't use preference file $file" }
                val values = entries.filter { it.value != null }.associate { e ->
                    val v: Any = if (e.type == "stringSet") e.value!!.split(',').map(String::trim).filter(String::isNotEmpty) else e.value!!
                    e.key to (PrefTypes.typed(e.type, v) ?: throw IllegalArgumentException("${e.key} isn't a valid ${e.type}"))
                }
                s.host.prefs.replace(file, values)
            }
            call.respond(pluginSettings(s, name))
        }
    }
}

private fun browserStatus(): BrowserStatusDto {
    val st = Chromium.status()
    return BrowserStatusDto(
        running = st.running,
        mode = st.mode,
        configuredMode = st.configuredMode,
        executable = st.executable,
        userAgent = st.userAgent,
        error = st.error,
        checks = st.challenges.map { BrowserCheckDto(it.id, it.kind, it.host, it.url, it.since, it.solving) },
        clearances = st.clearances,
    )
}

private fun pluginSource(s: Services): PluginSourceDto {
    val src = s.host.source
    val repo = src as? RepoSource
    return PluginSourceDto(
        mode = if (repo != null) "repo" else "dev",
        devPath = s.host.dev?.path.orEmpty(),
        devAvailable = s.host.dev?.let { it.error == null } ?: false,
        repoUrls = s.settings.repoUrls(),
        repoName = repo?.repoName,
        checkedAt = repo?.checkedAt ?: 0,
        error = src.error,
        updates = repo?.updates().orEmpty(),
        repos = repo?.repos().orEmpty().map { RepoDto(it.url, it.name, it.error, it.iconUrl) },
    )
}

/** The preference files the plugin opened, plus any its settings schema names. */
private fun prefFiles(s: Services, name: String): Set<String> {
    val r = s.host.plugin(name) ?: throw NotFound("No plugin $name")
    val opened = r.loaded?.plugin?.openedPrefs?.toSet().orEmpty()
    val declared = r.loaded?.settingsSchema.orEmpty().mapNotNull { it.file }
    return (opened + declared).ifEmpty { setOf(name) }
}

private fun pluginSettings(s: Services, name: String): PluginSettingsDto {
    val files = prefFiles(s, name).sorted().associateWith { file ->
        val all = s.host.prefs.all(file)
        val requested = s.host.prefs.requested(file)
        val keys = (all.keys + requested.keys).sorted()
        keys.map { k ->
            val v = all[k]
            PrefEntry(
                key = k,
                type = v?.let(PrefTypes::typeOf) ?: "string",
                value = when (v) {
                    null -> null
                    is Set<*> -> v.joinToString(",")
                    else -> v.toString()
                },
                default = requested[k],
            )
        }
    }
    return PluginSettingsDto(files)
}

/** A web UI file held in memory with its strong ETag. */
private class WebAsset(val bytes: ByteArray) {
    val etag: String = '"' + MessageDigest.getInstance("SHA-256").digest(bytes).take(16).joinToString("") { "%02x".format(it) } + '"'
}

private val webAssets = ConcurrentHashMap<String, WebAsset>()

/** Packaged resources never change while the server runs, so they're read once; dev `file:` resources change on rebuild. */
private fun webAsset(key: String, res: java.net.URL): WebAsset =
    if (res.protocol == "file") WebAsset(res.readBytes()) else webAssets.getOrPut(key) { WebAsset(res.readBytes()) }

private fun Details.episodeImage(data: String): String? = episodes.firstOrNull { it.data == data }?.poster

private fun etagMatches(header: String?, etag: String): Boolean =
    header != null && header.split(',').map { it.trim().removePrefix("W/") }.any { it == etag || it == "*" }

private suspend fun ApplicationCall.respondWeb(asset: WebAsset, type: ContentType) {
    response.header(HttpHeaders.ETag, asset.etag)
    if (etagMatches(request.header(HttpHeaders.IfNoneMatch), asset.etag)) return respond(HttpStatusCode.NotModified)
    respondBytes(asset.bytes, type)
}

/** The built web UI from resources, falling back to index.html for client-side routes. */
fun Route.webRoutes() {
    get("/{path...}") {
        val path = call.parameters.getAll("path")?.joinToString("/").orEmpty()
        if (path.startsWith("api/") || path.startsWith("proxy/")) return@get call.respond(HttpStatusCode.NotFound)
        val loader = Services::class.java.classLoader
        val res = path.takeIf { it.isNotEmpty() && !it.contains("..") }?.let { loader.getResource("web/$it") }
            ?.takeIf { it.protocol != "file" || java.io.File(it.toURI()).isFile }
        if (res != null) {
            if (path.startsWith("_app/immutable/")) call.response.cacheControl(CacheControl.MaxAge(31536000))
            return@get call.respondWeb(webAsset(path, res), ContentType.defaultForFilePath(path))
        }
        val index = loader.getResource("web/index.html")
            ?: return@get call.respondText("The web UI isn't built. Run `vp build` in web/ (or ./gradlew :server:run).", status = HttpStatusCode.NotFound)
        call.response.cacheControl(CacheControl.NoCache(null))
        call.respondWeb(webAsset("index.html", index), ContentType.Text.Html)
    }
}

/** Extensions a finished download is served as; the `.ts` entry is explicit because MIME tables often say TypeScript. */
private val DOWNLOAD_TYPES: Map<String, ContentType> = mapOf(
    "mp4" to ContentType("video", "mp4"), "m4v" to ContentType("video", "mp4"),
    "mkv" to ContentType("video", "x-matroska"), "webm" to ContentType("video", "webm"),
    "mov" to ContentType("video", "quicktime"), "avi" to ContentType("video", "x-msvideo"),
    "ts" to ContentType("video", "mp2t"), "m2ts" to ContentType("video", "mp2t"),
    "mp3" to ContentType("audio", "mpeg"), "m4a" to ContentType("audio", "mp4"),
)

/** `Content-Disposition` with an ASCII `filename` fallback and the real name as RFC 5987 `filename*`. */
private fun contentDisposition(kind: String, name: String): String {
    val ascii = buildString {
        for (c in name) append(if (c.code in 0x20..0x7e && c != '"' && c != '\\' && c != '%') c else '_')
    }
    val encoded = buildString {
        for (b in name.toByteArray(Charsets.UTF_8)) {
            val c = (b.toInt() and 0xff).toChar()
            if (c.isLetterOrDigit() && c.code < 0x80 || c in "!#$&+-.^_`|~") append(c)
            else append('%').append("%02X".format(b.toInt() and 0xff))
        }
    }
    return "$kind; filename=\"$ascii\"; filename*=UTF-8''$encoded"
}

/** What turns the list [before] into [now]. */
internal fun downloadChanges(before: List<DownloadDto>, now: List<DownloadDto>): DownloadChanges {
    val old = before.associateBy { it.id }
    val kept = now.mapTo(HashSet()) { it.id }
    return DownloadChanges(now.filter { it != old[it.id] }, before.map { it.id }.filter { it !in kept })
}

/** Server-side downloads (desktop.download): the queue, its live state, and finished files. */
private fun Route.downloadRoutes(s: Services) = route("/downloads") {
    get {
        s.downloads.checkFiles()
        call.respond(s.downloads.list(call.showNsfw(s)))
    }
    // The whole list, then again whenever it changes (at most once a second while downloads report progress); for a client
    // that asks for them (`delta=1`) only the changes, since a long list is mostly finished rows that never change.
    get("/events") {
        val delta = call.request.queryParameters["delta"] == "1"
        s.downloads.checkFiles()
        call.sse { emit ->
            var last: List<DownloadDto>? = null
            var sent = System.nanoTime()
            while (true) {
                // Read the version before the snapshot: an update published in between then still differs from it.
                val current = s.downloads.items.value
                // Read per emit, so turning NSFW off takes effect on streams already open.
                val now = s.downloads.list(call.showNsfw(s))
                if (now != last) {
                    val before = last.takeIf { delta }
                    if (before == null) emit("downloads", sseJson.encodeToString(now))
                    else emit("changes", sseJson.encodeToString(downloadChanges(before, now)))
                    last = now
                    sent = System.nanoTime()
                } else if (System.nanoTime() - sent >= 15_000_000_000) {
                    // By time since the last event, not since the last change: changes to rows hidden from the caller send
                    // nothing, and the client takes a long silence for a dead connection.
                    emit("ping", "{}")
                    sent = System.nanoTime()
                }
                withTimeoutOrNull(15_000) { s.downloads.items.first { it !== current } }
            }
        }
    }
    post {
        val req = call.receive<DownloadRequest>()
        call.respond(s.downloads.enqueue(req.provider, req.url, req.data, req.linkId, call.showNsfw(s), req.replace))
    }
    // For someone who has just installed a missing tool.
    post("/tools") { call.respond(s.detectDownloadTools()) }
    // Rows hidden from the caller (NSFW) look like they don't exist, for actions as for the list.
    fun ApplicationCall.visibleDownload(): DownloadRow {
        val id = parameters["id"]?.toLongOrNull() ?: throw IllegalArgumentException("Bad download id")
        // The server's own player fetching a downloaded file holds no session; it asked for the link, which was already checked.
        return s.downloads.row(id)?.takeIf { !it.nsfw || showNsfw(s) || s.auth.isInternal(this) } ?: throw NotFound("No download $id")
    }
    put("/order") {
        val show = call.showNsfw(s)
        val ids = call.receive<List<Long>>().filter { id -> s.downloads.row(id)?.let { !it.nsfw || show } == true }
        s.downloads.reorder(ids)
        call.respond(mapOf("ok" to true))
    }
    // One action on the rows the client was showing; hidden (NSFW) rows are left out as for /order.
    post("/bulk") {
        val req = call.receive<DownloadBulkRequest>()
        val show = call.showNsfw(s)
        val ids = req.ids.filter { id -> s.downloads.row(id)?.let { !it.nsfw || show } == true }
        call.respond(DownloadBulkResult(s.downloads.bulk(req.action, ids)))
    }
    post("/{id}/{action}") {
        val id = call.visibleDownload().id
        when (call.parameters["action"]) {
            "pause" -> s.downloads.pause(id)
            "resume", "retry" -> s.downloads.resume(id)
            "cancel" -> s.downloads.cancel(id)
            else -> throw NotFound("Unknown action")
        }
        call.respond(mapOf("ok" to true))
    }
    delete("/{id}") {
        val id = call.visibleDownload().id
        s.downloads.delete(id, files = call.request.queryParameters["files"] == "1")
        call.respond(mapOf("ok" to true))
    }
    route("/{id}/file") {
        install(PartialContent)
        get {
            val row = call.visibleDownload()
            val file = s.downloads.file(row.id) ?: throw NotFound("That download hasn't finished or its file is gone")
            // Only known video/audio types are served as themselves; anything else (a plugin-chosen extension, say .html)
            // can't be rendered by the browser from this origin.
            val type = DOWNLOAD_TYPES[file.extension.lowercase()] ?: ContentType.Application.OctetStream
            val disposition = if (call.request.queryParameters["download"] == "1") "attachment" else "inline"
            call.response.header("X-Content-Type-Options", "nosniff")
            call.response.header(HttpHeaders.ContentDisposition, contentDisposition(disposition, file.name))
            call.respond(LocalFileContent(file, type))
        }
    }
}
