package desktop.api

import desktop.config.Settings
import desktop.db.Store
import desktop.links.ClientStreams
import desktop.links.LinkService
import desktop.links.StreamProxy
import desktop.local.LocalLibrary
import desktop.player.SkipTimes
import desktop.player.UpNext
import desktop.player.Watched
import desktop.plugins.PluginHost
import desktop.plugins.PluginPrefs
import desktop.plugins.RepoSource
import desktop.sync.SyncService
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.http.HttpRequestLifecycle
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingHandler
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.Writer

/** What the routes every host has work with. */
class Services(
    val host: PluginHost,
    val catalog: Catalog,
    val links: LinkService,
    val proxy: StreamProxy,
    val store: Store,
    val settings: Settings,
    val clientStreams: ClientStreams,
    val skipTimes: SkipTimes,
    val upNext: UpNext,
    val sync: SyncService,
    /** The library of files on this server, null for a host without one. */
    val local: LocalLibrary?,
    /** What this host adds to `/status`. */
    val hostStatus: (ApplicationCall) -> HostStatus,
    /** Whether the caller may see titles from [provider] although it hides NSFW: a device that shows them cast it one. */
    val nsfwGranted: (ApplicationCall, provider: String) -> Boolean,
    /** Whether the caller may change the setting [key], which decides what code this host runs. */
    val canChange: (ApplicationCall, key: String) -> Boolean,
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

/** For the data of server-sent events. */
val sseJson = Json { encodeDefaults = true }


/**
 * This client's own "show NSFW" choice: the `X-Show-NSFW` header (`1` or `0`), or `?nsfw=` where headers can't be set
 * (EventSource). A client that sends neither (an older app, or a device that never chose) gets the server's default.
 */
fun showNsfw(header: String?, query: String?, default: Boolean): Boolean =
    when (header ?: query) {
        "1" -> true
        "0" -> false
        else -> default
    }

fun ApplicationCall.showNsfw(s: Services): Boolean =
    showNsfw(request.headers["X-Show-NSFW"], request.queryParameters["nsfw"], s.settings.showNsfw)

/** [showNsfw], or a device that was cast a title from [provider] by one that could see it (see [Services.nsfwGranted]). */
private fun ApplicationCall.showNsfwFor(s: Services, provider: String): Boolean =
    showNsfw(s) || s.nsfwGranted(this, provider)

fun ApplicationCall.param(name: String): String =
    request.queryParameters[name] ?: throw IllegalArgumentException("Missing parameter $name")

/**
 * A `get` for [sse], cancelled as soon as the client leaves. Otherwise that shows only when an event can't be written, and until
 * then the server keeps the connection. On Android a dead one wakes Ktor's selector without end, which takes two cores.
 */
fun Route.getEvents(path: String, body: RoutingHandler) {
    get(path, body).install(HttpRequestLifecycle) { cancelCallOnClose = true }
}

/** Server-sent events with serialized writes (several coroutines may emit at once). For a route made with [getEvents]. */
suspend fun ApplicationCall.sse(block: suspend (emit: suspend (event: String, data: String) -> Unit) -> Unit) {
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

/** The routes every host has. A host adds its own beside them, and whatever decides who may call them. */
fun Route.apiRoutes(s: Services) {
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

        getEvents("/search") {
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
            call.respond(s.catalog.details(provider, call.param("url"), call.showNsfwFor(s, provider), play = call.request.queryParameters["play"]))
        }

        getEvents("/links") {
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

        get("/history") {
            s.sync.fresh()
            call.respond(s.store.history())
        }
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
            s.sync.fresh()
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
        post("/progress/marks") {
            val req = call.receive<MarksRequest>()
            // For the order of the episodes. A source that doesn't answer mustn't keep them from being marked.
            val episodes = try {
                s.catalog.details(req.provider, req.url, call.showNsfwFor(s, req.provider)).episodes
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            s.store.setWatched(req.provider, req.url, req.data, req.watched, episodesAfter(episodes, req.data))
            call.respond(mapOf("ok" to true))
        }
        get("/resume") {
            s.sync.fresh()
            call.respond(ResumeDto(s.store.resumePosition(call.param("provider"), call.param("data"))))
        }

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
        get("/bookmarks") {
            s.sync.fresh()
            call.respond(s.store.bookmarks(call.showNsfw(s)))
        }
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
        put("/plugins/{name}/enabled") {
            val ref = call.parameters["name"]!!
            val r = s.host.plugin(ref) ?: throw NotFound("No plugin $ref")
            val enabled = call.receive<EnabledRequest>().enabled
            s.settings.setPluginEnabled(r.id, enabled)
            call.respond(mapOf("ok" to true))
        }
        syncRoutes(s.sync)
        s.local?.let { localRoutes(it) }
        get("/plugins/{name}/settings") { call.respond(pluginSettings(s, call.parameters["name"]!!)) }
        put("/plugins/{name}/settings") {
            val name = call.parameters["name"]!!
            val body = call.receive<PluginSettingsDto>()
            val allowed = prefFiles(s, name)
            body.files.keys.forEach { file -> require(file in allowed) { "$name doesn't use preference file $file" } }
            s.host.savePrefs(body)
            call.respond(pluginSettings(s, name))
        }
    }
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

/** Saves [settings] as all there is in their files. */
fun PluginPrefs.replace(settings: PluginSettingsDto) {
    val typed = settings.files.mapValues { (_, entries) ->
        entries.filter { it.value != null }.associate { e ->
            val v: Any = if (e.type == "stringSet") e.value!!.split(',').map(String::trim).filter(String::isNotEmpty) else e.value!!
            e.key to (PrefTypes.typed(e.type, v) ?: throw IllegalArgumentException("${e.key} isn't a valid ${e.type}"))
        }
    }
    for ((file, values) in typed) replace(file, values)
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
                type = v?.let(PrefTypes::typeOf) ?: requested[k]?.type ?: "string",
                value = when (v) {
                    null -> null
                    is Set<*> -> v.joinToString(",")
                    else -> v.toString()
                },
                default = requested[k]?.default,
            )
        }
    }
    return PluginSettingsDto(files)
}

private fun Details.episodeImage(data: String): String? = episodes.firstOrNull { it.data == data }?.poster

/** The episodes that play after all of [marked], in their audio version. */
internal fun episodesAfter(episodes: List<Episode>, marked: List<String>): List<String> {
    val set = marked.toSet()
    val dub = episodes.firstOrNull { it.data == marked.lastOrNull() }?.dub
    val version = episodes.filter { it.dub == dub }
    val last = version.indexOfLast { it.data in set }
    return if (last < 0) emptyList() else version.drop(last + 1).map { it.data }.filter { it !in set }
}
