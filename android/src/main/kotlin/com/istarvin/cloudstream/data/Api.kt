package com.istarvin.cloudstream.data

import desktop.api.AuthResult
import desktop.api.DeviceAuthorization
import desktop.api.DeviceRequest
import desktop.api.PendingDevice
import desktop.api.AuthStatus
import desktop.api.Bookmark
import desktop.api.BrowserStatusDto
import desktop.api.DeviceInfo
import desktop.api.DownloadBulkRequest
import desktop.api.DownloadBulkResult
import desktop.api.DownloadChanges
import desktop.api.DownloadDto
import desktop.api.DownloadRequest
import desktop.api.PlayRequest
import desktop.api.PlayerCommand
import desktop.api.BookmarkRequest
import desktop.api.ContinueEntry
import desktop.api.Details
import desktop.api.HistoryEntry
import desktop.api.HomePage
import desktop.api.HomeSection
import desktop.api.LinkDto
import desktop.api.LinkReport
import desktop.api.LocalFolderChange
import desktop.api.LocalFolderRequest
import desktop.api.LocalLibraryDto
import desktop.api.LocalMatchDto
import desktop.api.LocalMatchRequest
import desktop.api.LocalPlaceDto
import desktop.api.LocalTitleDto
import desktop.api.PluginDto
import desktop.api.PluginSettingsDto
import desktop.api.PluginSourceDto
import desktop.api.MarksRequest
import desktop.api.ProgressRequest
import desktop.api.ProviderDto
import desktop.api.ResumeDto
import desktop.api.SearchResults
import desktop.api.StatusDto
import desktop.api.StreamDto
import desktop.api.SubtitleDto
import desktop.api.SyncConnectRequest
import desktop.api.SyncJoinRequest
import desktop.api.SyncRestoreRequest
import desktop.api.SyncStatusDto
import desktop.api.UpdateResult
import desktop.player.SkipRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; encodeDefaults = true }

/** The chosen server and this device's session token. */
@Serializable
data class ServerConfig(val baseUrl: String, val token: String) {
    val url: HttpUrl get() = baseUrl.toHttpUrl()
    /** The server in the app itself ([ThisDevice]), which has no downloads, casting, browser checks or sign-in. */
    val onDevice: Boolean get() = baseUrl == THIS_DEVICE

    companion object {
        /** Stands for the server in the app, wherever it listens. `.invalid` is reserved, so no real server has this name. */
        const val THIS_DEVICE = "http://this-device.invalid"

        /** Normalize a server address; credentials never come from URLs. */
        fun parse(text: String, token: String? = null): ServerConfig? {
            val raw = text.trim().let { if ("://" in it) it else "http://$it" }
            val url = runCatching { raw.toHttpUrl() }.getOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.encodedPath !in listOf("", "/") || url.query != null || url.fragment != null) return null
            val t = token?.trim().orEmpty()
            val base = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')
            return ServerConfig(base, t)
        }
    }
}

class ApiException(val code: Int, message: String) : IOException(message)

/**
 * What hosts other than the server are told is asking, unless a request names something else (a title's `posterHeaders`).
 * Some image hosts, such as javdb's, answer 403 to OkHttp's own User-Agent; Cloudstream sends a browser's too.
 */
internal const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"

/** How many requests to the server may be under way, see `Api.calls`. */
private const val CALLS_AT_ONCE = 16

/** One server-sent event. */
data class SseEvent(val event: String, val data: String)

/**
 * The `/api` of the server in use, the desktop's or the one in the app, over the same OkHttp client that loads posters, subtitles and video, so every request
 * to the server carries this device's session token.
 */
class Api(initial: ServerConfig?, thisDevice: () -> DeviceAddress = { throw IOException("There is no server on this device") }) {
    @Volatile var server: ServerConfig? = initial
    /** Whether the app runs on its own server now. */
    val onDevice: Boolean get() = server?.onDevice == true

    private val _showNsfw = MutableStateFlow<Boolean?>(null)
    /**
     * This device's "show NSFW" choice, sent with every request to the server. `null` until the user picks one: the
     * device then sends nothing and follows the server's default (`show_nsfw`). Screens watch it to reload.
     */
    val showNsfwChoice: StateFlow<Boolean?> = _showNsfw
    var showNsfw: Boolean?
        get() = _showNsfw.value
        set(value) { _showNsfw.value = value }

    /** Goes up when the titles or sections of the source "Local" have changed here. Screens watch it to reload. */
    val localChanges = MutableStateFlow(0)

    private val _bookmarkChanges = MutableStateFlow(0)
    /** Counts the changes this device has made to the bookmark lists, for the screens that mark saved titles. */
    val bookmarkChanges: StateFlow<Int> = _bookmarkChanges

    private val _unauthorized = MutableSharedFlow<ServerConfig>(extraBufferCapacity = 1)
    /** Fires with the refused session when it expires or is revoked; it may belong to a server the app has since left. */
    val unauthorized: SharedFlow<ServerConfig> = _unauthorized

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request()
            // A request bound to one server keeps its session even if the app switches before it goes out.
            val s = req.tag(ServerConfig::class.java) ?: server
            // Only the paired server gets the token; direct stream hosts and image CDNs don't.
            val toServer = s != null && req.url.scheme == s.url.scheme && req.url.host == s.url.host && req.url.port == s.url.port
            val sent = when {
                toServer -> req.newBuilder().apply { sessionHeaders(s).forEach { (name, value) -> header(name, value) } }.build()
                req.header("User-Agent") == null -> req.newBuilder().header("User-Agent", BROWSER_USER_AGENT).build()
                else -> req
            }
            val res = chain.proceed(sent)
            if (res.code == 401 && s != null && !s.onDevice && toServer) _unauthorized.tryEmit(s)
            res
        }
        .addInterceptor(toThisDevice(thisDevice))
        .build()

    /**
     * [http] for the server's own answers. Many of them wait for a plugin, and streams of events last as long as they are listened
     * to: with OkHttp's five at a time, a title would wait until Home's rows have loaded. Pictures and video keep that limit, and
     * aren't held up by these.
     */
    private val calls: OkHttpClient = http.newBuilder().dispatcher(Dispatcher().apply { maxRequestsPerHost = CALLS_AT_ONCE }).build()

    /**
     * The headers that say who this device is and what it wants shown. Every request to [to] needs them, including one
     * made outside [http], such as the system downloader's.
     */
    fun sessionHeaders(to: ServerConfig? = server): Map<String, String> = buildMap {
        to?.token?.takeIf { it.isNotEmpty() }?.let { put("Authorization", "Bearer $it") }
        showNsfw?.let { put("X-Show-NSFW", if (it) "1" else "0") }
    }

    /** A server path (or a root-relative `/proxy/…` URL from the API) as an absolute URL. */
    fun resolve(path: String): String {
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        val base = server?.baseUrl ?: throw IOException("Not paired with a server")
        return base + (if (path.startsWith('/')) path else "/$path")
    }

    private fun url(path: String, query: Map<String, Any?> = emptyMap()): HttpUrl =
        resolve(path).toHttpUrl().newBuilder().apply {
            query.forEach { (k, v) -> if (v != null) addQueryParameter(k, v.toString()) }
        }.build()

    private val authHttp = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).addInterceptor(toThisDevice(thisDevice)).build()

    private suspend fun call(request: Request, client: OkHttpClient = calls): String = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                // OkHttp swallows what a callback throws: a body cut short has to be passed on, or the caller waits forever.
                val body = try {
                    response.use { it.body.string() }
                } catch (e: IOException) {
                    return cont.resumeWithException(e)
                }
                if (response.isSuccessful) cont.resume(body)
                else cont.resumeWithException(ApiException(response.code, errorMessage(body) ?: "Server answered ${response.code}"))
            }
        })
    }

    private fun errorMessage(body: String): String? =
        runCatching { json.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()

    private suspend inline fun <reified T> get(path: String, query: Map<String, Any?> = emptyMap()): T {
        val body = call(Request.Builder().url(url(path, query)).build())
        // Screens ask from the main thread, and a show with a thousand episodes would hold up their frames.
        return withContext(Dispatchers.Default) { json.decodeFromString<T>(body) }
    }

    private fun body(value: String): RequestBody = value.toRequestBody("application/json".toMediaType())

    private suspend inline fun <reified B> send(method: String, path: String, value: B, query: Map<String, Any?> = emptyMap()): String =
        call(Request.Builder().url(url(path, query)).method(method, body(json.encodeToString(value))).build())

    private suspend fun delete(path: String, query: Map<String, Any?> = emptyMap()) {
        call(Request.Builder().url(url(path, query)).delete().build())
    }

    /** Whether the server answers. A gateway in front of it that can't reach it doesn't count. */
    suspend fun reachable(): Boolean = withTimeoutOrNull(5_000) {
        try {
            call(Request.Builder().url(url("/api/auth/status")).build())
            true
        } catch (e: ApiException) {
            e.code !in 502..504
        } catch (e: IOException) {
            false
        }
    } ?: false

    /** Server-sent events from [path], until the server sends `done` or the collector stops. */
    fun sse(path: String, query: Map<String, Any?>): Flow<SseEvent> = callbackFlow {
        val request = Request.Builder().url(url(path, query)).header("Accept", "text/event-stream").build()
        val client = calls.newBuilder().readTimeout(0, TimeUnit.SECONDS).build()
        val source = EventSources.createFactory(client).newEventSource(request, object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                trySend(SseEvent(type ?: "message", data))
                if (type == "done") channel.close()
            }

            override fun onClosed(eventSource: EventSource) { channel.close() }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                val err = when {
                    // Reading the body can fail in turn, and OkHttp swallows what is thrown here: the collector would wait forever.
                    response != null && !response.isSuccessful ->
                        ApiException(response.code, runCatching { response.body.string() }.getOrNull()?.let(::errorMessage) ?: "Server answered ${response.code}")
                    else -> t ?: IOException("Connection lost")
                }
                channel.close(err)
            }
        })
        awaitClose { source.cancel() }
        // Without a limit: an event that found the buffer full would be lost, and what only says what changed can't be made up for.
    }.buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO)

    // ---- endpoints ----------------------------------------------------------------------------------------------

    private suspend inline fun <reified T> authRequest(baseUrl: String, path: String, values: Map<String, String>? = null): T {
        val request = Request.Builder().url(baseUrl + "/api/auth/" + path)
        if (values != null) request.post(body(json.encodeToString(values)))
        return json.decodeFromString(call(request.build(), authHttp))
    }

    suspend fun authStatus(config: ServerConfig): AuthStatus {
        val req = Request.Builder().url(config.baseUrl + "/api/auth/status")
            .header("Authorization", "Bearer ${config.token}").build()
        return json.decodeFromString(call(req, authHttp))
    }
    suspend fun startSignIn(baseUrl: String, deviceName: String): DeviceAuthorization =
        authRequest(baseUrl, "device", mapOf("deviceName" to deviceName))
    suspend fun pollSignIn(baseUrl: String, deviceCode: String): AuthResult =
        authRequest(baseUrl, "device/poll?client=android", mapOf("deviceCode" to deviceCode))
    /** A server in local mode has no username; pass an empty one. */
    suspend fun login(baseUrl: String, username: String, password: String, deviceName: String): AuthResult =
        authRequest(baseUrl, "login?client=android", buildMap {
            if (username.isNotEmpty()) put("username", username)
            put("password", password); put("deviceName", deviceName)
        })
    /** Approving another device's sign-in code from this signed-in one (servers in local mode). */
    suspend fun lookupDevice(userCode: String): DeviceRequest =
        json.decodeFromString(send("POST", "/api/auth/device/lookup", mapOf("userCode" to userCode)))
    suspend fun approveDevice(userCode: String, approve: Boolean) {
        send("POST", "/api/auth/device/approve", buildJsonObject { put("userCode", userCode); put("approve", approve) })
    }
    /** Sign-ins waiting for someone to pick their code (local mode; a 404 means this server doesn't offer them). */
    suspend fun pendingDevices(): List<PendingDevice> = get("/api/auth/device/pending")
    /** Approve a pending sign-in by picking the code its screen shows; a wrong pick declines it (410). Returns the device's name. */
    suspend fun confirmDevice(id: String, userCode: String): String {
        val body = send("POST", "/api/auth/device/confirm", buildJsonObject { put("id", id); put("userCode", userCode) })
        return runCatching { json.parseToJsonElement(body).jsonObject["deviceName"]?.jsonPrimitive?.content }.getOrNull().orEmpty()
    }
    suspend fun declineDevice(id: String) {
        send("POST", "/api/auth/device/confirm", buildJsonObject { put("id", id); put("decline", true) })
    }
    /** Trade the one-time link from the server's log for a session (first sign-in, nobody else signed in yet). */
    suspend fun claim(origin: String, code: String, deviceName: String): AuthResult =
        authRequest(origin, "claim?client=android", mapOf("code" to code, "deviceName" to deviceName))
    suspend fun logout() { send("POST", "/api/auth/logout", emptyMap<String, String>()) }

    suspend fun status(): StatusDto = get("/api/status")
    suspend fun providers(): List<ProviderDto> = get("/api/providers")
    suspend fun homeSections(provider: String): List<HomeSection> = get("/api/providers/${enc(provider)}/home")
    suspend fun home(provider: String, section: Int, page: Int = 1): HomePage =
        get("/api/providers/${enc(provider)}/home/$section", mapOf("page" to page))

    fun search(q: String, providers: List<String>?): Flow<SseEvent> =
        sse("/api/search", mapOf("q" to q, "providers" to providers?.joinToString(",")))

    /** With [play], the data of what's about to be played, a downloaded episode is answered at once ([Details.partial]). */
    suspend fun details(provider: String, url: String, play: String? = null): Details =
        get("/api/load", mapOf("provider" to provider, "url" to url, "play" to play))

    /** [fresh] makes the server run the plugin's `loadLinks` again instead of reusing its cached set. */
    fun links(provider: String, data: String, fresh: Boolean = false): Flow<SseEvent> =
        sse("/api/links", mapOf("provider" to provider, "data" to data, "fresh" to if (fresh) 1 else null))

    suspend fun stream(link: String, direct: Boolean): StreamDto =
        // Decrypt on the server: device ClearKey can fail, and Media3 ignores identity SAMPLE-AES in fMP4 HLS.
        get("/api/stream", mapOf("link" to link, "direct" to if (direct) 1 else null, "decrypt" to 1))

    fun subtitleUrl(sub: SubtitleDto): String = url("/api/subtitle", mapOf("id" to sub.id)).toString()

    suspend fun report(link: String, success: Boolean) {
        send("POST", "/api/links/report", LinkReport(link, success))
    }

    suspend fun resume(provider: String, data: String): Double? =
        get<ResumeDto>("/api/resume", mapOf("provider" to provider, "data" to data)).position

    /** [to] is the server the title plays from, which the app may have left by the time the last save is sent. */
    suspend fun saveProgress(req: ProgressRequest, to: ServerConfig? = server) {
        val target = to ?: throw IOException("Not paired with a server")
        call(Request.Builder().url(target.baseUrl + "/api/progress").tag(ServerConfig::class.java, target).post(body(json.encodeToString(req))).build())
    }

    /** Several episodes of a title at once, such as a season. */
    suspend fun saveMarks(req: MarksRequest) {
        send("POST", "/api/progress/marks", req)
    }

    suspend fun skips(malId: Int?, aniListId: Int?, episode: Int, duration: Double, imdbId: String? = null, season: Int? = null): List<SkipRange> =
        get("/api/skips", mapOf("malId" to malId, "aniListId" to aniListId, "episode" to episode, "duration" to duration, "imdbId" to imdbId, "season" to season))

    suspend fun history(): List<HistoryEntry> = get("/api/history")
    suspend fun forget(provider: String, url: String) = delete("/api/history", mapOf("provider" to provider, "url" to url))
    suspend fun clearHistory() = delete("/api/history/all")
    suspend fun continueWatching(): List<ContinueEntry> = get("/api/continue")
    suspend fun bookmarks(): List<Bookmark> = get("/api/bookmarks")
    suspend fun setBookmark(req: BookmarkRequest) {
        send("POST", "/api/bookmarks", req)
        _bookmarkChanges.update { it + 1 }
    }

    // ---- downloads, which run on the server ----------------------------------------------------------------------

    suspend fun downloads(): List<DownloadDto> = get("/api/downloads")
    suspend fun download(req: DownloadRequest): DownloadDto = json.decodeFromString(send("POST", "/api/downloads", req))
    /** [action] is pause | resume | retry | cancel. */
    suspend fun downloadAction(id: Long, action: String) { post("/api/downloads/$id/$action") }
    /** Where a finished download's file is served as an attachment; fetching it needs [sessionHeaders]. */
    fun downloadFileUrl(id: Long): String = url("/api/downloads/$id/file", mapOf("download" to 1)).toString()
    suspend fun deleteDownload(id: Long, files: Boolean) = delete("/api/downloads/$id", mapOf("files" to if (files) 1 else null))
    suspend fun reorderDownloads(ids: List<Long>) { send("PUT", "/api/downloads/order", ids) }
    /** [action] is pause | resume | retry | cancel | clear; returns how many downloads it changed. */
    suspend fun bulkDownloads(action: String, ids: List<Long>): Int = json.decodeFromString<DownloadBulkResult>(send("POST", "/api/downloads/bulk", DownloadBulkRequest(action, ids))).changed
    /**
     * The whole list (`downloads` events), then what changed in it (`changes`), with a `ping` now and then. An older
     * server ignores `delta` and keeps sending the whole list.
     */
    fun downloadEvents(): Flow<SseEvent> = sse("/api/downloads/events", mapOf("delta" to 1))

    suspend fun settings(): ServerSettings = json.decodeFromString(call(Request.Builder().url(url("/api/settings")).build()))

    /** The same with every key the server has, also those this app doesn't know. */
    suspend fun settingsJson(): JsonObject = get("/api/settings")

    /** Saves some settings (`/api/settings` takes partial updates) and returns them all. */
    suspend fun updateSettings(values: JsonObject): ServerSettings =
        json.decodeFromString(call(Request.Builder().url(url("/api/settings")).put(body(values.toString())).build()))

    suspend fun plugins(): List<PluginDto> = get("/api/plugins")
    suspend fun setPluginEnabled(name: String, enabled: Boolean) {
        send("PUT", "/api/plugins/${enc(name)}/enabled", JsonObject(mapOf("enabled" to JsonPrimitive(enabled))))
    }

    suspend fun pluginSource(): PluginSourceDto = get("/api/plugins/source")
    suspend fun addRepository(url: String): PluginSourceDto = json.decodeFromString(post("/api/plugins/repositories", JsonObject(mapOf("url" to JsonPrimitive(url))).toString()))

    private suspend fun post(path: String, payload: String = "{}"): String =
        call(Request.Builder().url(url(path)).post(body(payload)).build())

    suspend fun checkPluginUpdates(): PluginSourceDto = json.decodeFromString(post("/api/plugins/check-updates"))

    /** Updates the named plugins (null: every one with an update); returns the ones that failed, with why. */
    suspend fun updatePlugins(modules: List<String>? = null): UpdateResult {
        val body = JsonObject(if (modules == null) emptyMap() else mapOf("modules" to kotlinx.serialization.json.JsonArray(modules.map(::JsonPrimitive))))
        return json.decodeFromString(post("/api/plugins/update", body.toString()))
    }

    suspend fun rollbackPlugin(name: String): PluginSourceDto = json.decodeFromString(post("/api/plugins/${enc(name)}/rollback"))

    suspend fun pluginSettings(name: String): PluginSettingsDto = get("/api/plugins/${enc(name)}/settings")

    suspend fun savePluginSettings(name: String, settings: PluginSettingsDto): PluginSettingsDto =
        json.decodeFromString(call(Request.Builder().url(url("/api/plugins/${enc(name)}/settings")).put(body(json.encodeToString(settings))).build()))

    suspend fun rebuildPlugins() {
        post("/api/plugins/rebuild")
    }

    suspend fun buildLog(): String = call(Request.Builder().url(url("/api/plugins/build-log")).build())

    // ---- sharing with other servers through a hub -----------------------------------------------------------------

    suspend fun sync(): SyncStatusDto = get("/api/sync")
    suspend fun syncConnect(url: String, key: String): SyncStatusDto = syncPost("connect", SyncConnectRequest(url, key))
    suspend fun syncJoin(use: String, keepProfiles: Boolean = false): SyncStatusDto = syncPost("join", SyncJoinRequest(use, keepProfiles))
    suspend fun syncRestore(id: String): SyncStatusDto = syncPost("restore", SyncRestoreRequest(id))
    /** `now`, `replace-hub` or `disconnect`. */
    suspend fun syncDo(what: String): SyncStatusDto = json.decodeFromString(post("/api/sync/$what"))
    private suspend inline fun <reified B> syncPost(what: String, value: B): SyncStatusDto = json.decodeFromString(send("POST", "/api/sync/$what", value))

    // ---- the files on the server, for the source "Local" ---------------------------------------------------------

    suspend fun local(): LocalLibraryDto = get("/api/local")
    suspend fun scanLocal(): LocalLibraryDto = json.decodeFromString(post("/api/local/scan"))
    suspend fun addLocalFolder(location: String, kind: String): LocalLibraryDto = json.decodeFromString(send("POST", "/api/local/folders", LocalFolderRequest(location, kind = kind)))
    suspend fun changeLocalFolder(id: Long, change: LocalFolderChange): LocalLibraryDto = json.decodeFromString(send("PUT", "/api/local/folders/$id", change))
    suspend fun orderLocalFolders(ids: List<Long>): LocalLibraryDto = json.decodeFromString(send("PUT", "/api/local/folders/order", ids))
    suspend fun removeLocalFolder(id: Long): LocalLibraryDto =
        json.decodeFromString(call(Request.Builder().url(url("/api/local/folders/$id")).delete().build()))
    /** The folders in the one at [at], null for where to start. */
    suspend fun browseLocal(at: String?): LocalPlaceDto = get("/api/local/browse", mapOf("at" to at))
    suspend fun localTitles(): List<LocalTitleDto> = get("/api/local/titles")
    /** What the title could be in TMDB; without a [query] by its own name. */
    suspend fun localMatches(id: Long, query: String): List<LocalMatchDto> = get("/api/local/titles/$id/matches", mapOf("q" to query.ifBlank { null }))
    suspend fun matchLocal(id: Long, match: LocalMatchRequest): LocalLibraryDto = json.decodeFromString(send("PUT", "/api/local/titles/$id/match", match))

    // ---- the desktop's background browser (Cloudflare checks) ----------------------------------------------------

    suspend fun browser(): BrowserStatusDto = get("/api/browser")
    suspend fun solveCheck(id: String): BrowserStatusDto = json.decodeFromString(post("/api/browser/checks/${enc(id)}/solve"))
    suspend fun dismissCheck(id: String): BrowserStatusDto =
        json.decodeFromString(call(Request.Builder().url(url("/api/browser/checks/${enc(id)}")).delete().build()))
    suspend fun stopBrowser(): BrowserStatusDto = json.decodeFromString(post("/api/browser/stop"))
    suspend fun forgetClearance(host: String): BrowserStatusDto =
        json.decodeFromString(call(Request.Builder().url(url("/api/browser/clearances", mapOf("host" to host))).delete().build()))

    // ---- casting: the same play and commands, on any connected device ("mpv" is the desktop's) ------------------

    suspend fun castDevices(): List<DeviceInfo> = get("/api/cast/devices")

    suspend fun castPlay(device: String, req: PlayRequest, from: String?) {
        send("POST", "/api/cast/${enc(device)}/play", req, mapOf("from" to from))
    }

    suspend fun castCommand(device: String, cmd: String, body: PlayerCommand = PlayerCommand()) {
        send("POST", "/api/cast/${enc(device)}/${enc(cmd)}", body)
    }

    /** The casting socket. Pings keep it alive through idle Wi-Fi and notice a desktop that went away. */
    fun castSocket(listener: WebSocketListener): WebSocket =
        http.newBuilder().readTimeout(0, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()
            .newWebSocket(Request.Builder().url(url("/api/cast")).build(), listener)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/** Decodes a `link` event of `/api/links`. */
fun SseEvent.link(): LinkDto = json.decodeFromString(data)
fun SseEvent.subtitle(): SubtitleDto = json.decodeFromString(data)
fun SseEvent.results(): SearchResults = json.decodeFromString(data)
fun SseEvent.downloads(): List<DownloadDto> = json.decodeFromString(data)
fun SseEvent.downloadChanges(): DownloadChanges = json.decodeFromString(data)
fun SseEvent.error(): String? = runCatching { json.parseToJsonElement(data).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
fun SseEvent.provider(): String? = runCatching { json.parseToJsonElement(data).jsonObject["provider"]?.jsonPrimitive?.content }.getOrNull()
