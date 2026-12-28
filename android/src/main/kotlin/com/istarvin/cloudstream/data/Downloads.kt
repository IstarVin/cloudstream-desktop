@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.istarvin.cloudstream.data

import desktop.api.DownloadDto
import desktop.api.DownloadRequest
import desktop.api.DownloadToolsDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// The download queue lives on the server and keeps going when this app closes (for the app's own server, see DownloadKeeper). These are the same rules the web UI
// uses (web/src/lib/downloads.svelte.ts), so a download reads the same on every screen.

/** Statuses where the download is still going, or waiting its turn. */
val ActiveDownloadStatuses = setOf("pending", "resolving", "downloading")

/** Whether it has settled on a link, which the server leaves it on; one that is still waiting changes to the one picked. */
fun DownloadDto.running(): Boolean = status == "resolving" || status == "downloading"

/** Why another source can't be picked for a [running] download. */
fun DownloadDto.alreadyRunning(): String =
    "Already downloading" + (source?.takeIf { it.isNotEmpty() }?.let { " from $it" } ?: "") + ". Stop it first to switch."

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

/** "S1 E2 · Name", or the title for a movie; then "Dubbed" or "Subbed", since both versions can be downloaded. */
fun DownloadDto.label(): String {
    val name = if (episode == null) episodeName?.takeIf { it.isNotEmpty() } ?: title else {
        val where = listOfNotNull(season?.let { "S$it" }, "E$episode").joinToString(" ")
        if (!episodeName.isNullOrEmpty()) "$where · $episodeName" else where
    }
    return if (!dub.isNullOrEmpty()) "$name · $dub" else name
}

/**
 * The link it is saved from, such as "Pickle 1080p". Without what says nothing: a source named like the provider, which
 * the page already shows, and "Auto", which stands for a quality nobody knows.
 */
fun DownloadDto.linkName(): String =
    listOfNotNull(source.takeIf { it != provider }, quality.takeIf { it != "Auto" }).filter { it.isNotEmpty() }.joinToString(" ")

fun DownloadDto.statusText(): String = when (status) {
    // An error here isn't a failure: the server tries again by itself.
    "pending" -> if (!error.isNullOrEmpty()) "Waiting: $error" else "Queued"
    "resolving" -> "Loading links…"
    "downloading" -> buildList {
        add(formatBytes(bytesDone) + if (bytesTotal > 0) " of ${formatBytes(bytesTotal)}" else "")
        if (speed > 0) add("${formatBytes(speed)}/s")
        eta?.takeIf { it > 0 }?.let { add("${formatEta(it.toDouble())} left") }
    }.joinToString(" · ")
    "paused" -> if (bytesDone > 0) "Paused · ${formatBytes(bytesDone)}" else "Paused"
    "done" -> if (missing) "The file can't be found" else if (bytesDone > 0) "Downloaded · ${formatBytes(bytesDone)}" else "Downloaded"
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

/** How far [Downloads.startMany] has got, and for which title. */
data class Queuing(val provider: String, val url: String, val done: Int, val wanted: Int)

/**
 * The list as one stream's events describe it. `changes` apply to what the server last sent, never to the list on
 * screen, which can hold a guess (a row dropped that the server kept) that no later change would put right.
 */
private class DownloadStream {
    private var rows: Map<Long, DownloadDto>? = null

    /**
     * The whole list after [event], or null when it says nothing about it. Throws when changes can't be applied: the
     * stream then has to be opened again, since the list would stay wrong.
     */
    fun read(event: SseEvent): List<DownloadDto>? = when (event.event) {
        "downloads" -> {
            val all = runCatching { event.downloads() }.getOrNull()
            // Without this snapshot, later changes have nothing to apply to.
            rows = all?.associateBy { it.id }
            all
        }
        "changes" -> {
            val changes = event.downloadChanges()
            val next = checkNotNull(rows) { "Changes without a list" }.toMutableMap()
            changes.removed.forEach(next::remove)
            changes.rows.forEach { next[it.id] = it }
            rows = next
            next.values.sortedWith(compareBy<DownloadDto>({ it.position }, { it.id }))
        }
        else -> null
    }
}

/**
 * The server's downloads, kept current over server-sent events while a screen that shows them is open ([use]). Downloads
 * run on the server, so leaving the screen (or the app) doesn't stop them; only the live view stops.
 */
class Downloads(private val api: Api, private val scope: CoroutineScope) {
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

    private val _queuing = MutableStateFlow<Queuing?>(null)
    /** Set while [startMany] runs, so a second tap doesn't queue the same episodes twice. */
    val queuing: StateFlow<Queuing?> = _queuing
    private var queuingJob: Job? = null
    @Volatile private var stopQueuing = false
    /** The download that was being added when [startMany] was told to stop. */
    @Volatile private var lastQueued: Long? = null

    private val users = MutableStateFlow(0)
    private val foreground = MutableStateFlow(true)
    /** The server the list was read from, so a different pairing doesn't show the old one's rows. */
    private var listServer: ServerConfig? = null
    /** The servers being asked for their tools: a slow one mustn't keep the next server from being asked. */
    private val fetchingTools = ConcurrentHashMap.newKeySet<ServerConfig>()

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

    /** Whether the server can download: yt-dlp and aria2c found, or a downloader of its own. */
    val available: Boolean get() = _tools.value?.available == true

    /** Why downloading isn't possible, for a disabled button; empty when it is. */
    fun unavailableReason(): String {
        val t = _tools.value ?: return "Checking the server…"
        if (!t.enabled) return "Downloads are turned off in the server's config.toml"
        if (t.builtIn) return ""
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
        syncServer()
        val asked = api.server ?: return
        if (!fetchingTools.add(asked)) return
        try {
            val found = api.status().downloads
            // The pairing changed while asking: that answer belongs to the old server.
            if (api.server == asked) _tools.value = found
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline or signed out: keep what we knew.
        } finally {
            fetchingTools.remove(asked)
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
        /** Whether there was a connection before this one. */
        var again = false
        while (true) {
            val opened = TimeSource.Monotonic.markNow()
            val stream = DownloadStream()
            var silent = true
            try {
                // Decoding a snapshot is off the main thread: one arrives about every second while anything downloads.
                // A bad snapshot is skipped. The server pings every 15 s, so silence for 40 s means a half-open connection.
                api.downloadEvents()
                    .map { ev -> ev to stream.read(ev) }
                    .flowOn(Dispatchers.Default)
                    .timeout(40.seconds)
                    .collect { (ev, all) ->
                        if (all != null) show(all)
                        if (all != null || ev.event == "ping") _connected.value = true
                        // It may have been restarted because the tools have been installed.
                        if (silent && again && !available) scope.launch { refreshTools() }
                        silent = false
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
            again = true
            delay(wait)
            wait = (wait * 2).coerceAtMost(15_000L)
        }
    }

    private fun show(all: List<DownloadDto>) {
        // Keep the instance of a download that didn't change, so its row doesn't recompose.
        val before = _list.value.associateBy { it.id }
        _list.value = all.map { d -> before[d.id]?.takeIf { it == d } ?: d }
        _loaded.value = true
    }

    /** After a change on the server: a connected stream sends it, so this fetches only without one. */
    private suspend fun catchUp() {
        if (_connected.value) return
        val asked = api.server
        try {
            val all = api.downloads()
            // A stream that came back meanwhile is newer than this.
            if (!_connected.value && api.server == asked) show(all)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The change went through; the stream brings the list when it is back.
        }
    }

    /**
     * Has the server look whether the finished files are still there, as it does when asked for the list: the badge can
     * have had the stream open for hours. The stream brings what it finds. Nothing to do while the first list is on its way.
     */
    suspend fun checkFiles() {
        if (!_loaded.value) return
        try {
            api.downloads()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The rows stay as they are.
        }
    }

    /** Runs a request a control made in the app's scope: a row that scrolls away mustn't take the answer with it. */
    fun launch(block: suspend () -> Unit): Job = scope.launch { block() }

    /**
     * Starts downloading one episode or movie; with [linkId] (from the sources list) that link is downloaded. A
     * finished download stays as it is unless [replace] is set.
     */
    suspend fun start(provider: String, url: String, data: String, linkId: String? = null, replace: Boolean = false): DownloadDto {
        val server = api.server
        val d = api.download(DownloadRequest(provider, url, data, linkId, replace))
        if (api.server == server) upsert(d)
        return d
    }

    /**
     * Queues several episodes of one title, in order. Episodes already queued, running, paused, failed or done are left
     * alone (retrying those is a choice for the Downloads screen). Stops at the first error, since one failure (the
     * title gone, the server's tools missing) would repeat for the rest.
     *
     * Runs in the app's scope, as a long season outlasts the page that asked for it; [report] gets the result there.
     * Pausing or stopping in [bulk] ends it, and so does pairing with another server.
     */
    fun startMany(provider: String, url: String, data: List<String>, report: (BulkResult) -> Unit = {}): Deferred<BulkResult> {
        val todo = data.filter { _list.value.needsDownload(provider, it) }
        if (todo.isEmpty() || !_queuing.compareAndSet(null, Queuing(provider, url, 0, todo.size))) return CompletableDeferred(BulkResult(0, 0))
        val server = api.server
        stopQueuing = false
        lastQueued = null
        return scope.async {
            var queued = 0
            var failure: Throwable? = null
            try {
                for (x in todo) {
                    if (stopQueuing || api.server != server) break
                    val d = api.download(DownloadRequest(provider, url, x))
                    queued++
                    // The answer of a server that was left doesn't belong in the new one's list.
                    if (api.server != server) break
                    upsert(d)
                    if (stopQueuing) lastQueued = d.id
                    _queuing.value = Queuing(provider, url, queued, todo.size)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            } finally {
                _queuing.value = null
            }
            BulkResult(queued, todo.size, failure).also(report)
        }.also { queuingJob = it }
    }

    /** Ends [startMany] once its request in flight has been answered, and says which download that one added. */
    private suspend fun endQueuing(): Long? {
        val job = queuingJob?.takeIf { it.isActive } ?: return null
        stopQueuing = true
        job.join()
        return lastQueued
    }

    suspend fun action(d: DownloadDto, action: String) {
        api.downloadAction(d.id, action)
        catchUp()
    }

    /** A download the server no longer has counts as removed, so retrying after a partial failure gets past it. */
    suspend fun remove(d: DownloadDto, files: Boolean) {
        val server = api.server
        try {
            api.deleteDownload(d.id, files)
        } catch (e: ApiException) {
            if (e.code != 404) throw e
        }
        if (api.server == server) drop(setOf(d.id))
    }

    private fun drop(ids: Set<Long>) { _list.value = _list.value.filter { it.id !in ids } }

    /** Fails once the app has left [server]: the same ids are other downloads on the next one. (An IOException would be shown as a server that can't be reached.) */
    private fun requireStill(server: ServerConfig?) = check(api.server == server) { "The app is connected to another server now" }

    /**
     * Removes [targets] one after another (the server deletes one download per call). Stops at the first failure, so the
     * rest stay in the list and the same action can be retried; the result says how many went and what stopped it.
     */
    suspend fun removeMany(targets: List<DownloadDto>, files: Boolean): BulkResult {
        val server = api.server
        var removed = 0
        try {
            for (d in targets) {
                requireStill(server)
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

    /** [removeMany] in the app's scope, so leaving or rotating the screen doesn't end it half way; [report] gets the result there. */
    fun removeInBackground(targets: List<DownloadDto>, files: Boolean, report: (BulkResult) -> Unit = {}): Deferred<BulkResult> =
        scope.async { removeMany(targets, files).also(report) }

    suspend fun reorder(ids: List<Long>) {
        api.reorderDownloads(ids)
        catchUp()
    }

    /**
     * Applies [action] to [targets] on the server in one step, so a slot freed by pausing can't start a download that is
     * about to be paused too. Returns how many it changed.
     */
    suspend fun bulk(action: BulkAction, targets: List<DownloadDto>): Int = scope.async {
        val server = api.server
        // What is still being queued would start right after the others were paused or stopped.
        val late = if (action == BulkAction.Pause || action == BulkAction.Stop) endQueuing() else null
        requireStill(server)
        val ids = (targets.map { it.id } + listOfNotNull(late)).toSet()
        if (ids.isEmpty()) return@async 0
        val changed = api.bulkDownloads(action.wire, ids.toList())
        // Fewer when some have moved on since, which the server leaves alone. It says itself which are gone.
        if (action == BulkAction.Clear && changed == ids.size && api.server == server) drop(ids)
        catchUp()
        changed
    }.await()

    /** Lists the answer to a request, unless the stream was faster: what it brought about the row is at least as new. */
    private fun upsert(d: DownloadDto) {
        val now = _list.value
        val listed = now.find { it.id == d.id }
        if (listed != null && listed.updated >= d.updated) return
        _list.value = if (listed != null) now.map { if (it.id == d.id) d else it } else now + d
    }
}
