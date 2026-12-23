@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.istarvin.cloudstream.data

import desktop.api.DownloadDto
import desktop.api.DownloadRequest
import desktop.api.DownloadToolsDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.timeout
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// The download queue lives on the server and keeps going when this app closes. These are the same rules the web UI
// uses (web/src/lib/downloads.svelte.ts), so a download reads the same on every screen.

/** Statuses where the download is still going, or waiting its turn. */
val ActiveDownloadStatuses = setOf("pending", "resolving", "downloading")

/** Bytes as KB/MB/GB. */
fun formatBytes(n: Long): String {
    if (n < 1024) return "$n B"
    val units = listOf("KB", "MB", "GB", "TB")
    fun text(v: Double): String {
        val one = String.format(Locale.ROOT, "%.1f", v)
        return if (one.toDouble() >= 100) String.format(Locale.ROOT, "%.0f", v) else one
    }
    var v = n / 1024.0
    var i = 0
    // Carry on when the rounded text would read 1024, so 1048575 is "1.0 MB" and not "1024 KB".
    while (i < units.lastIndex && text(v).toDouble() >= 1024) {
        v /= 1024
        i++
    }
    return "${text(v)} ${units[i]}"
}

/** Seconds as "45s", "12 min" or "2 h 5 min", rounded once so the parts never carry over (7199 s is "2 h"). */
fun formatEta(seconds: Double): String {
    val s = seconds.roundToLong()
    if (s < 60) return "${s}s"
    val m = (s / 60.0).roundToLong()
    if (m < 60) return "$m min"
    val rest = m % 60
    return if (rest != 0L) "${m / 60} h $rest min" else "${m / 60} h"
}

/** 0–1 when the size is known, else null. */
fun DownloadDto.fraction(): Float? {
    if (status == "done") return 1f
    return if (bytesTotal > 0) (bytesDone.toDouble() / bytesTotal).coerceAtMost(1.0).toFloat() else null
}

/** "S1 E2 · Name", or the title for a movie. */
fun DownloadDto.label(): String {
    if (episode == null) return episodeName?.takeIf { it.isNotEmpty() } ?: title
    val where = listOfNotNull(season?.let { "S$it" }, "E$episode").joinToString(" ")
    return if (!episodeName.isNullOrEmpty()) "$where · $episodeName" else where
}

fun DownloadDto.statusText(): String = when (status) {
    "pending" -> "Queued"
    "resolving" -> "Loading links…"
    "downloading" -> buildList {
        add(formatBytes(bytesDone) + if (bytesTotal > 0) " of ${formatBytes(bytesTotal)}" else "")
        if (speed > 0) add("${formatBytes(speed)}/s")
        eta?.takeIf { it > 0 }?.let { add("${formatEta(it.toDouble())} left") }
    }.joinToString(" · ")
    "paused" -> if (bytesDone > 0) "Paused · ${formatBytes(bytesDone)}" else "Paused"
    "done" -> if (bytesDone > 0) "Downloaded · ${formatBytes(bytesDone)}" else "Downloaded"
    "failed" -> if (!error.isNullOrEmpty()) "Failed: $error" else "Failed"
    "stopped" -> "Stopped"
    else -> status
}

/** Whether an episode still needs queuing: it has no download, or its download was stopped. */
fun List<DownloadDto>.needsDownload(provider: String, data: String): Boolean {
    val d = firstOrNull { it.provider == provider && it.data == data }
    return d == null || d.status == "stopped"
}

/** The status as one word or two, without the live numbers, for a screen reader's state. */
fun DownloadDto.statusName(): String = when (status) {
    "pending" -> "Queued"
    "resolving" -> "Loading links"
    "downloading" -> "Downloading"
    "paused" -> "Paused"
    "done" -> "Downloaded"
    "failed" -> "Failed"
    "stopped" -> "Stopped"
    else -> status
}

/** Downloads by (provider, data), the key a download is found again by. */
typealias DownloadIndex = Map<Pair<String, String>, DownloadDto>

/** [needsDownload] for a [DownloadIndex]. */
fun DownloadIndex.needsDownload(provider: String, data: String): Boolean {
    val d = get(provider to data)
    return d == null || d.status == "stopped"
}

fun List<DownloadDto>.find(provider: String, data: String): DownloadDto? = firstOrNull { it.provider == provider && it.data == data }

/** What each "all" control on the Downloads screen acts on: the server skips rows in any other status the same way. */
enum class BulkAction(val wire: String, val statuses: Set<String>, val done: String) {
    Pause("pause", setOf("pending", "resolving", "downloading"), "Paused"),
    Resume("resume", setOf("paused"), "Resumed"),
    Retry("retry", setOf("failed", "stopped"), "Retrying"),
    Stop("cancel", setOf("pending", "resolving", "downloading", "paused"), "Stopped"),
    Clear("clear", setOf("failed", "stopped"), "Removed"),
}

/** The downloads an "all" control would change. */
fun List<DownloadDto>.targets(action: BulkAction): List<DownloadDto> = filter { it.status in action.statuses }

/** How a bulk queue ended: how many went in, of how many wanted, and the error that stopped it, if any. */
data class BulkResult(val queued: Int, val wanted: Int, val error: Throwable? = null)

/**
 * The server's downloads, kept current over server-sent events while a screen that shows them is open ([use]). Downloads
 * run on the server, so leaving the screen (or the app) doesn't stop them; only the live view stops.
 */
class Downloads(private val api: Api, scope: CoroutineScope) {
    private val _list = MutableStateFlow<List<DownloadDto>>(emptyList())
    val list: StateFlow<List<DownloadDto>> = _list

    private val _loaded = MutableStateFlow(false)
    /** Set by the first snapshot from the server, so a screen can tell "still loading" from "nothing yet". */
    val loaded: StateFlow<Boolean> = _loaded

    /** The list by (provider, data), built once per snapshot so a row's control doesn't search the whole list. */
    val index: StateFlow<DownloadIndex> = _list
        .map { all -> buildMap { for (d in all) putIfAbsent(d.provider to d.data, d) } }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** How many downloads are running or waiting, for the badge on the Downloads tab; changes only when the count does. */
    val activeCount: StateFlow<Int> = _list
        .map { all -> all.count { it.status in ActiveDownloadStatuses } }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, 0)

    private val _connected = MutableStateFlow(true)
    /** Whether the live stream is up; false while it reconnects. */
    val connected: StateFlow<Boolean> = _connected

    private val _denied = MutableStateFlow(false)
    /** The server refused this device (signed out), so following stopped; [retry] tries again. */
    val denied: StateFlow<Boolean> = _denied

    private val restarts = MutableStateFlow(0)

    private val _tools = MutableStateFlow<DownloadToolsDto?>(null)
    val tools: StateFlow<DownloadToolsDto?> = _tools

    private val _bulkBusy = MutableStateFlow(false)
    /** True while [startMany] runs, so a second tap doesn't queue the same episodes twice. */
    val bulkBusy: StateFlow<Boolean> = _bulkBusy

    private val users = MutableStateFlow(0)
    private val foreground = MutableStateFlow(true)
    /** The server the list was read from, so a different pairing doesn't show the old one's rows. */
    private var listServer: ServerConfig? = null
    @Volatile private var fetchingTools = false

    init {
        // A short grace before stopping, so handing the stream from one screen to the next doesn't reopen it.
        val following = combine(users, foreground) { u, f -> u > 0 && f }.distinctUntilChanged()
            .transformLatest { on -> if (!on) delay(1_000); emit(on) }.distinctUntilChanged()
        scope.launch {
            // The NSFW choice filters the list on the server, so changing it reopens the stream.
            combine(following, api.showNsfwChoice, restarts) { on, nsfw, n -> Triple(on, nsfw, n) }.distinctUntilChanged()
                .collectLatest { (on, _, _) -> if (on) follow() }
        }
    }

    /** Whether the server can download (yt-dlp and aria2c found). */
    val available: Boolean get() = _tools.value?.available == true

    /** Why downloading isn't possible, for a disabled button; empty when it is. */
    fun unavailableReason(): String {
        val t = _tools.value ?: return "Checking the server…"
        if (!t.enabled) return "Downloads are turned off in the server's config.toml"
        val missing = listOfNotNull("yt-dlp".takeIf { t.ytDlp == null }, "aria2c".takeIf { t.aria2c == null }).joinToString(" and ")
        return if (missing.isNotEmpty()) "Install $missing on the server to download" else ""
    }

    /** The download for one episode or movie right now, as the first value for [watch]. */
    fun current(provider: String, data: String): DownloadDto? = index.value[provider to data]

    /** A flow of one download, which only emits when that download changes. */
    fun watch(provider: String, data: String): Flow<DownloadDto?> = index.map { it[provider to data] }.distinctUntilChanged()

    /** Opens the live stream again after it was refused or couldn't connect. */
    fun retry() { restarts.update { it + 1 } }

    /** The app is on screen (or not); the live stream only runs while it is. */
    fun setForeground(on: Boolean) { foreground.value = on }

    /**
     * Starts following the list; call the returned function when the screen goes away. Also re-checks the server's
     * tools while downloading isn't available yet, so installing one doesn't need a restart.
     */
    fun use(scope: CoroutineScope): () -> Unit {
        syncServer()
        users.update { it + 1 }
        if (!available) scope.launch { refreshTools() }
        var released = false
        return {
            if (!released) {
                released = true
                users.update { it - 1 }
            }
        }
    }

    /** Asks the server which tools it has. A failure leaves the last answer, so the next call tries again. */
    suspend fun refreshTools() {
        if (fetchingTools) return
        fetchingTools = true
        try {
            syncServer()
            val asked = api.server
            val found = api.status().downloads
            // The pairing changed while asking: that answer belongs to the old server.
            if (api.server == asked) _tools.value = found
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline or signed out: keep what we knew.
        } finally {
            fetchingTools = false
        }
    }

    /** Forgets what was read from another server, so a new pairing never shows the old one's downloads or tools. */
    private fun syncServer() {
        val server = api.server
        if (server == listServer) return
        listServer = server
        _list.value = emptyList()
        _loaded.value = false
        _tools.value = null
    }

    @OptIn(FlowPreview::class)
    private suspend fun follow() {
        syncServer()
        if (api.server == null) return
        // Connecting counts as connected, so the "lost the connection" notice from the last run doesn't flash on return.
        _connected.value = true
        _denied.value = false
        var wait = 1000L
        while (true) {
            val opened = TimeSource.Monotonic.markNow()
            try {
                // Decoding a snapshot is off the main thread: one arrives about every second while anything downloads.
                // A bad frame is skipped. The server pings every 15 s, so silence for 40 s means a half-open connection.
                api.downloadEvents()
                    .map { ev -> ev to (if (ev.event == "downloads") runCatching { ev.downloads() }.getOrNull() else null) }
                    .flowOn(Dispatchers.Default)
                    .timeout(40.seconds)
                    .collect { (ev, snapshot) ->
                        when (ev.event) {
                            "downloads" -> if (snapshot != null) {
                                // Keep the instance of a download that didn't change, so its row doesn't recompose.
                                val before = _list.value.associateBy { it.id }
                                _list.value = snapshot.map { d -> before[d.id]?.takeIf { it == d } ?: d }
                                _loaded.value = true
                                _connected.value = true
                            }
                            "ping" -> _connected.value = true
                        }
                    }
            } catch (_: TimeoutCancellationException) {
                // Silent too long: reconnect below.
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                // A signed-out device is handled by the app (it goes back to pairing); retrying would only repeat it.
                if (e.code == 401 || e.code == 403) {
                    _denied.value = true
                    return
                }
            } catch (_: Exception) {
                // Dropped or refused: reconnect below.
            }
            // Only a stream that stayed up for a while starts the backoff over, so a proxy that drops after one frame isn't retried every second.
            if (opened.elapsedNow() >= 10.seconds) wait = 1000L
            _connected.value = false
            delay(wait)
            wait = (wait * 2).coerceAtMost(15_000L)
        }
    }

    /** Starts downloading one episode or movie; with [linkId] (from the sources list) that link is downloaded. */
    suspend fun start(provider: String, url: String, data: String, linkId: String? = null): DownloadDto {
        val d = api.download(DownloadRequest(provider, url, data, linkId))
        upsert(d)
        return d
    }

    /**
     * Queues several episodes of one title, in order. Episodes already queued, running, paused, failed or done are left
     * alone (retrying those is a choice for the Downloads screen). Stops at the first error, since one failure (the
     * title gone, the server's tools missing) would repeat for the rest.
     */
    suspend fun startMany(provider: String, url: String, data: List<String>): BulkResult {
        if (!_bulkBusy.compareAndSet(expect = false, update = true)) return BulkResult(0, 0)
        val todo = data.filter { _list.value.needsDownload(provider, it) }
        var queued = 0
        try {
            for (x in todo) {
                upsert(api.download(DownloadRequest(provider, url, x)))
                queued++
            }
            return BulkResult(queued, todo.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return BulkResult(queued, todo.size, e)
        } finally {
            _bulkBusy.value = false
        }
    }

    suspend fun action(d: DownloadDto, action: String) = api.downloadAction(d.id, action)

    /** A download the server no longer has counts as removed, so retrying after a partial failure gets past it. */
    suspend fun remove(d: DownloadDto, files: Boolean) {
        try {
            api.deleteDownload(d.id, files)
        } catch (e: ApiException) {
            if (e.code != 404) throw e
        }
        _list.value = _list.value.filter { it.id != d.id }
    }

    /**
     * Removes [targets] one after another (the server deletes one download per call). Stops at the first failure, so the
     * rest stay in the list and the same action can be retried; the result says how many went and what stopped it.
     */
    suspend fun removeMany(targets: List<DownloadDto>, files: Boolean): BulkResult {
        var removed = 0
        try {
            for (d in targets) {
                remove(d, files)
                removed++
            }
            return BulkResult(removed, targets.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return BulkResult(removed, targets.size, e)
        }
    }

    suspend fun reorder(ids: List<Long>) = api.reorderDownloads(ids)

    /**
     * Applies [action] to [targets] on the server in one step, so a slot freed by pausing can't start a download that is
     * about to be paused too. Returns how many it changed.
     */
    suspend fun bulk(action: BulkAction, targets: List<DownloadDto>): Int {
        if (targets.isEmpty()) return 0
        val changed = api.bulkDownloads(action.wire, targets.map { it.id })
        if (action == BulkAction.Clear) {
            val gone = targets.mapTo(HashSet()) { it.id }
            _list.value = _list.value.filter { it.id !in gone }
        }
        return changed
    }

    private fun upsert(d: DownloadDto) {
        val now = _list.value
        _list.value = if (now.any { it.id == d.id }) now.map { if (it.id == d.id) d else it } else now + d
    }
}
