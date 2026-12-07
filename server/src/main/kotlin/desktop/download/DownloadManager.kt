package desktop.download

import desktop.api.DownloadDto
import desktop.api.Mapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** A link a download can use, ready to hand to an engine. */
class Candidate(
    val source: String,
    val name: String,
    val quality: Int,
    /** VIDEO | M3U8 */
    val type: String,
    /** The URL and headers the tool should use (a proxy URL when the link needs the server's help). */
    val prepare: suspend () -> Pair<String, Map<String, String>>,
    /** The provider's `extractorVerifierJob`, kept running while this link downloads, as in Cloudstream. */
    val verifier: (suspend () -> Unit)? = null,
) {
    /** Names the link the partial files came from, so a resume never mixes bytes from two links. */
    val signature get() = "$type|$source|$name|$quality"
}

/** A subtitle that can be saved beside the video: its language label and a way to fetch it as (extension, bytes). */
class SubtitleCandidate(val lang: String, val fetch: suspend () -> Pair<String, ByteArray>)

class Resolved(val links: List<Candidate>, val subtitles: List<SubtitleCandidate> = emptyList(), val error: String? = null)

/** What the downloader needs from the plugins; [PluginDownloadLinks] in production, fakes in tests. */
interface DownloadLinks {
    /** Returns once the plugins have loaded, so a download resumed at startup finds its provider. */
    suspend fun ready()

    /** A new row for (provider, url, data) with the title's metadata, read on the server (never from the client). */
    suspend fun describe(provider: String, url: String, data: String, showNsfw: Boolean): DownloadRow

    /** The (source, name, quality) of a link from /api/links, for a mirror download. */
    fun pinned(linkId: String): Triple<String, String, Int>

    /** The row's downloadable links, best first by the download profile, and its subtitles. */
    suspend fun resolve(row: DownloadRow): Resolved
}

/**
 * The download queue, after Cloudstream's `DownloadQueueManager` and `VideoDownloadManager`: at most `concurrent`
 * downloads run; each loads its links, ranks them with the download profile (or takes the link the user picked), and
 * tries them in turn: an interrupted link is retried once with resume, a failed one hands over to the next.
 * Rows survive restarts; downloads that were running start again (resuming their partial files) once plugins load.
 */
class DownloadManager(
    private val scope: CoroutineScope,
    private val store: DownloadStore,
    private val links: DownloadLinks,
    private val root: File,
    private val engine: (type: String) -> DownloadEngine?,
    private val concurrent: () -> Int,
    private val connections: () -> Int,
    private val saveSubtitles: () -> Boolean,
    /** Null when downloading is possible; otherwise why not (tools missing, turned off). */
    private val unavailable: () -> String? = { null },
    /** How long link loading and preparing one link may take before the download fails (or moves to the next link). */
    private val resolveTimeoutMs: Long = 60_000,
    /** How long fetching one subtitle may take before it is skipped. */
    private val subtitleTimeoutMs: Long = 30_000,
) {
    private val log = LoggerFactory.getLogger(DownloadManager::class.java)
    private val mutex = Mutex()
    private val jobs = ConcurrentHashMap<Long, Job>()
    /** The status a cancelled job leaves behind (paused, stopped, or gone when deleted). Absent means shutdown: pending. */
    private val stopAs = ConcurrentHashMap<Long, String>()
    private val live = ConcurrentHashMap<Long, ToolProgress>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val _items = MutableStateFlow<List<DownloadDto>>(emptyList())
    val items: StateFlow<List<DownloadDto>> = _items
    @Volatile private var lastPublish = 0L
    @Volatile private var started = false
    /** Set by [shutdown]: a link failing now is the server going away (its proxy stops first), not the link's fault. */
    @Volatile private var stopping = false

    fun start() {
        publish()
        scope.launch {
            links.ready()
            mutex.withLock {
                // Cloudstream's KEY_RESUME_IN_QUEUE: whatever was running when the server stopped goes back in the queue.
                store.all().filter { it.status in DownloadRow.ACTIVE }.forEach { store.save(it.copy(status = DownloadRow.PENDING)) }
                started = true
            }
            publish()
            wake.trySend(Unit)
            for (signal in wake) {
                try {
                    schedule()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("Scheduling downloads failed", e)
                }
            }
        }
    }

    // ---- queue actions ------------------------------------------------------------------------------------------

    suspend fun enqueue(provider: String, url: String, data: String, linkId: String?, showNsfw: Boolean): DownloadDto {
        unavailable()?.let { throw IllegalArgumentException(it) }
        val pinned = linkId?.let(links::pinned)
        val described = links.describe(provider, url, data, showNsfw)
        val row = mutex.withLock {
            val existing = store.find(described.provider, described.data)
            val withMode = { r: DownloadRow ->
                if (pinned != null) r.copy(mode = DownloadRow.MODE_MIRROR, pinnedSource = pinned.first, pinnedName = pinned.second, pinnedQuality = pinned.third)
                else r.copy(mode = DownloadRow.MODE_AUTO, pinnedSource = null, pinnedName = null, pinnedQuality = null)
            }
            when {
                existing == null -> store.insert(withMode(described))
                jobs.containsKey(existing.id) -> existing
                existing.status == DownloadRow.DONE && existing.filePath?.let { File(it).isFile } == true -> existing
                else -> store.modify(existing.id) { cur ->
                    // A finished download whose file is gone starts over: its old path and link no longer describe anything on disk.
                    val gone = if (cur.status == DownloadRow.DONE) cur.copy(filePath = null, linkSignature = null, bytesDone = 0, bytesTotal = 0) else cur
                    withMode(gone).copy(status = DownloadRow.PENDING, error = null, title = described.title,
                        poster = described.poster, episodeName = described.episodeName)
                } ?: store.insert(withMode(described))
            }
        }
        publish(force = true)
        wake.trySend(Unit)
        return dto(row)
    }

    suspend fun pause(id: Long) = act(id) { row ->
        when {
            jobs.containsKey(id) -> { stopAs[id] = DownloadRow.PAUSED; jobs[id]?.cancel() }
            row.status == DownloadRow.PENDING -> store.modify(id) { it.copy(status = DownloadRow.PAUSED) }
        }
    }

    /** Puts a paused, stopped or failed download back in the queue. */
    suspend fun resume(id: Long) = act(id) { row ->
        if (!jobs.containsKey(id) && row.status in setOf(DownloadRow.PAUSED, DownloadRow.STOPPED, DownloadRow.FAILED)) {
            store.modify(id) { it.copy(status = DownloadRow.PENDING, error = null) }
        }
    }

    /** Cloudstream's Stop: ends the download and deletes what it had (partial video and subtitles). */
    suspend fun cancel(id: Long) {
        val job = act(id) { row ->
            if (jobs.containsKey(id)) { stopAs[id] = DownloadRow.STOPPED; jobs[id]?.cancel() }
            else if (row.status != DownloadRow.DONE) {
                store.modify(id) { it.copy(status = DownloadRow.STOPPED, bytesDone = 0, linkSignature = null) }
                deleteFiles(row)
            }
        }
        job?.join()
    }

    /** Removes the row; with [files], also the video, its subtitles and partial files. */
    suspend fun delete(id: Long, files: Boolean) {
        // Checked and marked under the mutex, so schedule() can't start a job on a row being deleted.
        val (row, job) = mutex.withLock {
            val r = store.get(id) ?: throw desktop.api.NotFound("No download $id")
            val j = jobs[id]
            if (j != null) { stopAs[id] = GONE; j.cancel() } else store.delete(id)
            r to j
        }
        if (job != null) {
            job.join()
            mutex.withLock { store.delete(id) }
        }
        if (files) deleteFiles(row)
        publish(force = true)
    }

    /**
     * One action on many rows ([PAUSE], [RESUME], [RETRY], [CANCEL] or [CLEAR]); returns how many it changed. Rows the action
     * doesn't apply to, or that are gone, are skipped. All rows are marked under one hold of the lock, so the slots that
     * pausing or stopping running downloads free can't start a waiting row that is about to be paused or stopped too.
     */
    suspend fun bulk(action: String, ids: List<Long>): Int {
        require(action in BULK_ACTIONS) { "Unknown action" }
        var changed = 0
        val running = mutableListOf<Job>()
        val leftovers = mutableListOf<DownloadRow>()
        mutex.withLock {
            for (id in ids.distinct()) {
                val row = store.get(id) ?: continue
                val job = jobs[id]
                val did = when (action) {
                    PAUSE -> when {
                        job != null -> { stopAs[id] = DownloadRow.PAUSED; job.cancel(); true }
                        row.status == DownloadRow.PENDING -> store.modify(id) { it.copy(status = DownloadRow.PAUSED) } != null
                        else -> false
                    }
                    RESUME -> job == null && row.status == DownloadRow.PAUSED &&
                        store.modify(id) { it.copy(status = DownloadRow.PENDING, error = null) } != null
                    RETRY -> job == null && row.status in setOf(DownloadRow.FAILED, DownloadRow.STOPPED) &&
                        store.modify(id) { it.copy(status = DownloadRow.PENDING, error = null) } != null
                    CANCEL -> when {
                        job != null -> { stopAs[id] = DownloadRow.STOPPED; job.cancel(); running += job; true }
                        row.status in setOf(DownloadRow.PENDING, DownloadRow.PAUSED) -> {
                            store.modify(id) { it.copy(status = DownloadRow.STOPPED, bytesDone = 0, linkSignature = null) }
                            leftovers += row
                            true
                        }
                        else -> false
                    }
                    CLEAR -> if (job == null && row.status in setOf(DownloadRow.FAILED, DownloadRow.STOPPED)) {
                        store.delete(id)
                        leftovers += row
                        true
                    } else false
                    else -> false
                }
                if (did) changed++
            }
        }
        // A stopped job deletes its own files as it ends, and takes the lock to do so, so it is awaited outside the lock.
        running.joinAll()
        leftovers.forEach(::deleteFiles)
        publish(force = true)
        wake.trySend(Unit)
        return changed
    }

    /** Looks at the queue again (the tools were found, a setting changed). */
    fun refresh() {
        publish(force = true)
        wake.trySend(Unit)
    }

    fun reorder(ids: List<Long>) {
        store.reorder(ids)
        publish(force = true)
        wake.trySend(Unit)
    }

    /** The finished file of [id], when it is still there and inside the downloads folder. */
    fun file(id: Long): File? {
        val row = store.get(id)?.takeIf { it.status == DownloadRow.DONE } ?: return null
        return row.filePath?.let(::File)?.takeIf { it.isFile && DownloadNames.isInside(root, it) }
    }

    fun row(id: Long): DownloadRow? = store.get(id)

    /** The finished download of an episode (or movie) whose file is still on disk: what playback uses in place of remote links. */
    fun finished(provider: String, data: String): DownloadRow? =
        store.find(provider, data)?.takeIf { it.status == DownloadRow.DONE && file(it.id) != null }

    /** Stops running downloads so they resume next start; for the JVM shutdown hook. */
    fun shutdown() = runBlocking {
        stopping = true
        val running = jobs.values.toList()
        running.forEach { it.cancel() }
        withTimeoutOrNull(8_000) { running.joinAll() }
    }

    private suspend fun act(id: Long, block: (DownloadRow) -> Unit): Job? {
        val job = mutex.withLock {
            val row = store.get(id) ?: throw desktop.api.NotFound("No download $id")
            block(row)
            jobs[id]
        }
        publish(force = true)
        wake.trySend(Unit)
        return job
    }

    // ---- running ------------------------------------------------------------------------------------------------

    @OptIn(DelicateCoroutinesApi::class)
    private suspend fun schedule() = mutex.withLock {
        if (!started || stopping || unavailable() != null) return@withLock
        val free = concurrent().coerceAtLeast(1) - jobs.size
        if (free <= 0) return@withLock
        store.all().filter { it.status == DownloadRow.PENDING && !jobs.containsKey(it.id) }.take(free).forEach { row ->
            val saved = store.modify(row.id) { it.copy(status = DownloadRow.RESOLVING, error = null) } ?: return@forEach
            try {
                // ATOMIC: the body always starts, even when pause/cancel/delete cancels the job first, so run()'s cleanup always runs.
                jobs[row.id] = scope.launch(start = CoroutineStart.ATOMIC) { run(saved) }
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                log.warn("Couldn't start download {}", row.id, e)
                jobs.remove(row.id)
                store.modify(row.id) { it.copy(status = DownloadRow.PENDING) }
                if (e is CancellationException) throw e
            }
        }
        publish(force = true)
    }

    private suspend fun run(initial: DownloadRow) {
        val id = initial.id
        var row = initial
        try {
            currentCoroutineContext().ensureActive()
            row = download(row)
        } catch (e: CancellationException) {
            val next = stopAs.remove(id) ?: DownloadRow.PENDING
            if (next != GONE) {
                // A download that finished just as it was cancelled stays done.
                val current = store.modify(id) { cur ->
                    if (cur.status == DownloadRow.DONE) cur
                    else cur.copy(status = next, bytesDone = live[id]?.done ?: cur.bytesDone, bytesTotal = live[id]?.total ?: cur.bytesTotal)
                }
                if (current != null) row = current
                if (next == DownloadRow.STOPPED && current?.status == DownloadRow.STOPPED) {
                    deleteFiles(row)
                    store.modify(id) { it.copy(bytesDone = 0, linkSignature = null) }
                }
            }
            throw e
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            log.warn("Download {} failed", id, e)
            store.modify(id) { it.copy(status = DownloadRow.FAILED, error = e.message ?: e.javaClass.simpleName) }
        } finally {
            // stopAs goes too: a pause that lost the race to a finishing download must not mislabel a later shutdown.
            withContext(NonCancellable) { mutex.withLock { jobs.remove(id); live.remove(id); stopAs.remove(id) } }
            publish(force = true)
            wake.trySend(Unit)
        }
    }

    /** One download from link loading to a finished file; returns the final row. */
    private suspend fun download(start: DownloadRow): DownloadRow = coroutineScope {
        var row = start
        val id = start.id
        val resolved = timed(resolveTimeoutMs, "loading the links") { links.resolve(row) }
        val candidates = order(row, resolved.links)
        if (candidates.isEmpty()) {
            return@coroutineScope update(id) { it.copy(status = DownloadRow.FAILED,
                error = resolved.error?.let { e -> "No links: $e" } ?: "No downloadable links match the download profile") }
        }
        val dir = DownloadNames.resolveInside(root, DownloadNames.folder(row.type, row.title))
        val base = baseFor(row)
        if (!dir.isDirectory && !dir.mkdirs()) {
            return@coroutineScope update(id) { it.copy(status = DownloadRow.FAILED, error = "Can't create $dir") }
        }
        // A subtitle problem never fails the video: the body swallows everything but cancellation.
        val subtitles = if (saveSubtitles()) async { softly { saveSubtitles(resolved.subtitles, dir, base) } } else null

        // Resume the link the partial files came from when it is still offered; otherwise start from the best.
        val first = candidates.indexOfFirst { it.signature == row.linkSignature }.coerceAtLeast(0)
        var outcome: Outcome = Outcome.Failed("No link tried")
        for (index in first until candidates.size) {
            val c = candidates[index]
            val newLink = c.signature != row.linkSignature
            if (newLink) deletePartials(dir, base)
            row = update(id) { it.copy(status = DownloadRow.DOWNLOADING, linkIndex = index, linkSource = c.source, linkQuality = c.quality,
                linkSignature = c.signature, error = null, bytesDone = if (newLink) 0 else it.bytesDone, bytesTotal = if (newLink) 0 else it.bytesTotal) }
            publish(force = true)
            val engine = engine(c.type)
            outcome = if (engine == null) Outcome.Invalid("Can't download ${c.type} links") else {
                val verifier = c.verifier?.let { v -> launch { runCatching { v() } } }
                try {
                    var result = attempt(id, engine, c, dir, base)
                    if (result.retrySame) {
                        log.info("Download {}: {} was cut off ({}); retrying once", row.id, c.source, result.message)
                        result = attempt(id, engine, c, dir, base)
                    }
                    result
                } finally {
                    verifier?.cancel()
                }
            }
            if (outcome is Outcome.Success) break
            // Keep this link and its partial files for the next start rather than blaming it and moving on.
            if (stopping) throw CancellationException("Server stopping")
            log.info("Download {}: {} {} failed: {}", row.id, c.source, Mapper.qualityLabel(c.quality), outcome.message)
            if (!outcome.tryNext) break
        }
        when (val o = outcome) {
            is Outcome.Success -> {
                subtitles?.await()
                val p = live[id]
                update(id) { it.copy(status = DownloadRow.DONE, filePath = o.file.absolutePath, error = null,
                    bytesDone = o.file.length(), bytesTotal = o.file.length().coerceAtLeast(p?.total ?: 0)) }
            }
            else -> {
                subtitles?.cancel()
                update(id) { it.copy(status = DownloadRow.FAILED, error = o.message) }
            }
        }
    }

    /** [store].modify for a row that must exist: when it's gone (deleted meanwhile) the download ends as if cancelled. */
    private fun update(id: Long, change: (DownloadRow) -> DownloadRow): DownloadRow =
        store.modify(id, change) ?: throw CancellationException("Download $id was removed")

    private class TimedOut(what: String) : Exception("Timed out $what")

    /** [block], failing with [TimedOut] (a plain failure, not a cancellation) when it takes longer than [ms]. */
    private suspend fun <T : Any> timed(ms: Long, what: String, block: suspend () -> T): T {
        try {
            return withTimeoutOrNull(ms) { block() } ?: throw TimedOut(what)
        } catch (e: TimeoutCancellationException) {
            // Our own job still active: a timeout from inside [block], not the download being cancelled.
            if (currentCoroutineContext().isActive) throw TimedOut(what) else throw e
        }
    }

    /** Runs [block], turning every failure but cancellation (and an inner timeout) into null. */
    private suspend fun <T : Any> softly(block: suspend () -> T?): T? = try {
        block()
    } catch (e: TimeoutCancellationException) {
        // Our own job still active: the timeout came from inside [block], not from the download being cancelled.
        if (currentCoroutineContext().isActive) null else throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.info("{}", e.toString())
        null
    }

    private suspend fun attempt(id: Long, engine: DownloadEngine, c: Candidate, dir: File, base: String): Outcome {
        live.remove(id)
        val (url, headers) = try {
            timed(resolveTimeoutMs, "preparing the link") { c.prepare() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Outcome.Failed(e.message ?: "Couldn't prepare the link")
        }
        // Progress arrives on the tool's output thread and can trail the attempt's end: once it is over (cancelled, finished)
        // late reports are dropped, so they can't resurrect live[id] or overwrite what pause/stop/failure wrote.
        val gate = Any()
        var active = true
        var lastSaved = 0L
        try {
            return engine.download(EngineRequest(url, headers, dir, base, connections())) { p ->
                synchronized(gate) {
                    if (active) {
                        live[id] = p
                        val now = System.currentTimeMillis()
                        if (now - lastSaved > 5_000) {
                            lastSaved = now
                            store.updateProgress(id, p.done, p.total)
                        }
                        publish()
                    }
                }
            }
        } finally {
            synchronized(gate) { active = false }
        }
    }

    /** Mirror downloads take only the picked link while it is offered (Cloudstream's "download mirror"); otherwise the profile's order. */
    private fun order(row: DownloadRow, ranked: List<Candidate>): List<Candidate> {
        if (row.mode != DownloadRow.MODE_MIRROR) return ranked
        val pinned = ranked.firstOrNull { it.source == row.pinnedSource && it.name == row.pinnedName && it.quality == row.pinnedQuality }
            ?: ranked.firstOrNull { it.source == row.pinnedSource && it.quality == row.pinnedQuality }
        return if (pinned != null) listOf(pinned) else ranked
    }

    /** Cloudstream saves up to three subtitles in the preferred languages, named after the video. */
    private suspend fun saveSubtitles(subs: List<SubtitleCandidate>, dir: File, base: String): Int {
        var saved = 0
        val used = mutableSetOf<String>()
        for (sub in subs.filter { desktop.player.SubtitlePreference.preferredLanguage(it.lang) }.take(MAX_SUBTITLES)) {
            val result = softly { timed(subtitleTimeoutMs, "fetching a subtitle") { sub.fetch() } } ?: continue
            val (rawExt, bytes) = result
            // Only extensions cleanup knows (DownloadNames.allFiles) are written, so deleting a download never leaves one behind.
            val ext = rawExt.lowercase().takeIf { it in DownloadNames.SUBTITLE_EXTENSIONS } ?: continue
            val label = DownloadNames.truncateBytes(DownloadNames.sanitize(sub.lang).replace(' ', '_').replace('.', '_'), 40)
            var name = "$base.$label.$ext"
            var n = 2
            while (!used.add(name)) name = "$base.$label$n.$ext".also { n++ }
            runCatching { File(dir, name).writeBytes(bytes); saved++ }
                .onFailure { log.info("Couldn't save subtitle {}: {}", name, it.toString()) }
        }
        return saved
    }

    /**
     * The file name (no extension) a row downloads to. Two rows can name the same file (same title and episode from different
     * providers); the later one gets its id appended so they never share a path, partial files or subtitles.
     */
    private fun baseFor(row: DownloadRow): String {
        val plain = DownloadNames.baseName(row.title, row.episodeName, row.season, row.episode)
        val folder = DownloadNames.folder(row.type, row.title).lowercase()
        val taken = store.all().any { o ->
            o.id < row.id && DownloadNames.folder(o.type, o.title).lowercase() == folder &&
                DownloadNames.baseName(o.title, o.episodeName, o.season, o.episode).equals(plain, ignoreCase = true)
        }
        return if (taken) DownloadNames.withId(plain, row.id) else plain
    }

    /** Where the row's files are: beside its finished file when it has one, else where it would download. */
    private fun locate(row: DownloadRow): Pair<File, String>? = runCatching {
        val done = row.filePath?.let(::File)?.takeIf { DownloadNames.isInside(root, it) && it.parentFile != null }
        if (done != null) done.parentFile to done.name.substringBeforeLast('.')
        else DownloadNames.resolveInside(root, DownloadNames.folder(row.type, row.title)) to baseFor(row)
    }.getOrNull()

    private fun deletePartials(row: DownloadRow) {
        locate(row)?.let { (dir, base) -> deletePartials(dir, base) }
    }

    private fun deletePartials(dir: File, base: String) {
        DownloadNames.partialFiles(dir, base).forEach { it.delete() }
    }

    private fun deleteFiles(row: DownloadRow) {
        row.filePath?.let(::File)?.takeIf { DownloadNames.isInside(root, it) }?.delete()
        val (dir, base) = locate(row) ?: return
        DownloadNames.allFiles(dir, base).forEach { it.delete() }
        // A title folder left empty goes too, but never the type folder or the root.
        if (dir.parentFile?.canonicalFile != root.canonicalFile && dir.listFiles()?.isEmpty() == true) dir.delete()
    }

    // ---- state for the UI ---------------------------------------------------------------------------------------

    private fun dto(r: DownloadRow): DownloadDto {
        val p = live[r.id]?.takeIf { r.status == DownloadRow.DOWNLOADING }
        return DownloadDto(
            id = r.id, provider = r.provider, url = r.url, data = r.data, title = r.title, poster = r.poster, type = r.type,
            season = r.season, episode = r.episode, episodeName = r.episodeName, mode = r.mode, status = r.status,
            source = r.linkSource ?: r.pinnedSource, quality = (r.linkQuality ?: r.pinnedQuality)?.let(Mapper::qualityLabel),
            bytesDone = p?.done ?: r.bytesDone, bytesTotal = p?.total ?: r.bytesTotal, speed = p?.speed ?: 0, eta = p?.eta,
            error = r.error, fileName = r.filePath?.let { File(it).name }, position = r.position, created = r.created, updated = r.updated,
        )
    }

    /** Rows with NSFW ones left out unless [showNsfw]. */
    fun list(showNsfw: Boolean): List<DownloadDto> {
        val hidden = if (showNsfw) emptySet() else store.all().filter { it.nsfw }.map { it.id }.toSet()
        return _items.value.filter { it.id !in hidden }
    }

    /** Progress callbacks publish at most once a second; state changes [force] it. */
    private fun publish(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPublish < 1_000) return
        lastPublish = now
        _items.value = store.all().map(::dto)
    }

    companion object {
        const val MAX_SUBTITLES = 3
        private const val GONE = "gone"
        const val PAUSE = "pause"
        const val RESUME = "resume"
        const val RETRY = "retry"
        const val CANCEL = "cancel"
        const val CLEAR = "clear"
        private val BULK_ACTIONS = setOf(PAUSE, RESUME, RETRY, CANCEL, CLEAR)
    }
}
