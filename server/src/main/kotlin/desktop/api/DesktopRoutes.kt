package desktop.api

import desktop.auth.Auth
import desktop.auth.authRoutes
import desktop.cast.DeviceHub
import desktop.cdp.Chromium
import desktop.download.DownloadManager
import desktop.links.AudioConverter
import desktop.player.Playback
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.defaultForFilePath
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** What the desktop's own routes need besides [Services]. */
class DesktopServices(
    val shared: Services,
    val playback: Playback,
    val auth: Auth,
    val cast: DeviceHub,
    val downloads: DownloadManager,
    /** Looks for the download tools again. */
    val detectDownloadTools: suspend () -> DownloadToolsDto,
    val converter: AudioConverter,
    val scope: CoroutineScope,
)

private val castJson = Json { encodeDefaults = true; ignoreUnknownKeys = true; explicitNulls = false }

/** The routes only the desktop has (and [downloadRoutes], which the app does without so far): sign-in, mpv, casting, sound conversion, Chromium and building plugins. */
fun Route.desktopRoutes(d: DesktopServices) {
    val s = d.shared
    authRoutes(d.auth)

    route("/api") {
        downloadRoutes(s, d.downloads, d.auth::isInternal, d.detectDownloadTools)

        post("/play") {
            val req = call.receive<PlayRequest>()
            s.catalog.checkPlayable(req.provider, req.url, call.showNsfw(s)) // NSFW/visibility check
            d.playback.play(req)
            call.respond(mapOf("ok" to true))
        }
        post("/play-title") {
            val req = call.receive<PlayTitleRequest>()
            val details = s.catalog.details(req.provider, req.url, call.showNsfw(s))
            val data = desktop.player.NextUp.data(details) ?: throw IllegalArgumentException("${details.name} has nothing to play")
            d.cast.play(req.device ?: DeviceHub.MPV_ID, PlayRequest(details.provider, details.url, data), nsfw = details.nsfw)
            call.respond(JsonObject(mapOf("ok" to JsonPrimitive(true), "title" to JsonPrimitive(details.name))))
        }
        get("/player/state") { call.respond(d.playback.state.value) }
        post("/player/{cmd}") {
            val body = runCatching { call.receive<PlayerCommand>() }.getOrDefault(PlayerCommand())
            d.playback.command(call.parameters["cmd"]!!, body)
            call.respond(mapOf("ok" to true))
        }
        webSocket("/player/events") {
            val json = Json { encodeDefaults = true }
            d.playback.state.collect { st ->
                outgoing.send(Frame.Text(json.encodeToString(st)))
                delay(250)
            }
        }

        // ---- casting: playing on another device ----------------------------------------------------------------------
        route("/cast") {
            webSocket {
                val hello = (incoming.receive() as? Frame.Text)?.let { runCatching { castJson.decodeFromString<CastFrame>(it.readText()) }.getOrNull() }
                if (hello !is CastFrame.Hello) return@webSocket close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Say hello first"))
                val session = d.cast.connect(hello, d.auth.token(call))
                val sender = launch {
                    for (frame in session.outgoing) outgoing.send(Frame.Text(castJson.encodeToString<CastFrame>(frame)))
                    close(CloseReason(CloseReason.Codes.NORMAL, "Replaced by a newer connection"))
                }
                try {
                    for (frame in incoming) {
                        if (frame !is Frame.Text) continue
                        runCatching { castJson.decodeFromString<CastFrame>(frame.readText()) }.onSuccess { d.cast.receive(session, it) }
                    }
                } finally {
                    sender.cancel()
                    d.cast.disconnect(session)
                }
            }
            get("/devices") { call.respond(d.cast.devices.value) }
            get("/{device}/state") { call.respond(d.cast.state(call.parameters["device"]!!)) }
            post("/{device}/play") {
                val req = call.receive<PlayRequest>()
                val nsfw = s.catalog.checkPlayable(req.provider, req.url, call.showNsfw(s)) // NSFW/visibility check
                d.cast.play(call.parameters["device"]!!, req, call.request.queryParameters["from"], nsfw = nsfw)
                call.respond(mapOf("ok" to true))
            }
            post("/{device}/{cmd}") {
                val body = runCatching { call.receive<PlayerCommand>() }.getOrDefault(PlayerCommand())
                d.cast.command(call.parameters["device"]!!, call.parameters["cmd"]!!, body)
                call.respond(mapOf("ok" to true))
            }
        }

        // A proxied file with its audio as AAC, for a browser that can't decode what's in it.
        get("/convert/info") { call.respond(d.converter.info(call.param("stream"))) }
        get("/convert") {
            val q = call.request.queryParameters
            d.converter.serve(call, call.param("stream"), q["start"]?.toDoubleOrNull() ?: 0.0, q["audio"]?.toIntOrNull() ?: 0, call.param("session"))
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

        post("/plugins/rebuild") {
            val req = runCatching { call.receive<RebuildRequest>() }.getOrDefault(RebuildRequest())
            if (!s.host.building) d.scope.launch { s.host.rebuild(req.modules) }
            call.respond(HttpStatusCode.Accepted, mapOf("ok" to true))
        }
        get("/plugins/build-log") { call.respondText(s.host.lastBuildOutput) }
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

/** A web UI file held in memory with its strong ETag. */
private class WebAsset(val bytes: ByteArray) {
    val etag: String = '"' + MessageDigest.getInstance("SHA-256").digest(bytes).take(16).joinToString("") { "%02x".format(it) } + '"'
}

private val webAssets = ConcurrentHashMap<String, WebAsset>()

/** Packaged resources never change while the server runs, so they're read once; dev `file:` resources change on rebuild. */
private fun webAsset(key: String, res: java.net.URL): WebAsset =
    if (res.protocol == "file") WebAsset(res.readBytes()) else webAssets.getOrPut(key) { WebAsset(res.readBytes()) }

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
        val loader = DesktopServices::class.java.classLoader
        val res = path.takeIf { it.isNotEmpty() && !it.contains("..") }?.let { loader.getResource("web/$it") }
            ?.takeIf { it.protocol != "file" || java.io.File(it.toURI()).isFile }
        if (res != null) {
            if (path.startsWith("_app/immutable/")) call.response.cacheControl(CacheControl.MaxAge(31536000))
            return@get call.respondWeb(webAsset(path, res), ContentType.defaultForFilePath(path).let { if (it.match(ContentType.Text.Plain)) it.withCharset(Charsets.UTF_8) else it })
        }
        val index = loader.getResource("web/index.html")
            ?: return@get call.respondText("The web UI isn't built. Run `vp build` in web/ (or ./gradlew :server:run).", status = HttpStatusCode.NotFound)
        call.response.cacheControl(CacheControl.NoCache(null))
        call.respondWeb(webAsset("index.html", index), ContentType.Text.Html)
    }
}
