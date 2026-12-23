package desktop.download

import desktop.api.DownloadDto
import desktop.api.Mapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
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
import java.util.concurrent.CopyOnWriteArraySet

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

    /** How long [resolve] itself may wait for slow providers before returning what it has; the caller's timeout adds to it. */
    val resolveWaitMs: Long get() = 0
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
    /** How long link loading (on top of what [DownloadLinks.resolveWaitMs] lets it wait) and preparing one link may take before the download fails (or moves to the next link). */
    private val resolveTimeoutMs: Long = 60_000,
    /** How long fetching one subtitle may take before it is skipped. */
    private val subtitleTimeoutMs: Long = 30_000,
) {
    private val log = LoggerFactory.getLogger(DownloadManager::class.java)
    private val mutex = Mutex()
    private val jobs = ConcurrentHashMap<Long, Job>()
    /** The status a cancelled job leaves behind (paused, stopped, or gone when deleted). Absent means shutdown: pending. */
    private val stopAs = ConcurrentHashMap<Long, String>()
    private val waiters = CopyOnWriteArraySet<Waiter>()
    private val live = ConcurrentHashMap<Long, ToolProgress>()
    /** Rows whose video is complete but still wait on subtitles: a pause/stop arriving then must not undo the finished file. */
    private val finished = ConcurrentHashMap<Long, File>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val _items = MutableStateFlow<List<DownloadDto>>(emptyList())
    val items: StateFlow<List<DownloadDto>> = _items
    @Volatile private var lastPublish = 0L
    /** The NSFW rows of the last [publish], so [list] needn't read the store for every subscriber and tick. */
    @Volatile private var nsfwIds: Set<Long> = emptySet()
    private val publishLock = Any()
    @Volatile private var started = false
    /** Set by [shutdown]: a link failing now is the server going away (its proxy stops first), not the link's fault. */
    @Volatile private var stopping = false

    fun start() {
        publish()
        scope.launch {
            // Tools left running by a crashed or killed server would write to the same partial files as the ones started below.
            withContext(Dispatchers.IO) { ToolLedger.reapOrphans() }
            // Before the plugins load: rows that were running have no job yet, so they must not show as resolving/downloading meanwhile.
            mutex.withLock {
                // Cloudstream's KEY_RESUME_IN_QUEUE: whatever was running when the server stopped goes back in the queue.
                store.all().filter { it.status in DownloadRow.ACTIVE }.forEach { store.save(it.copy(status = DownloadRow.PENDING)) }
            }
            publish(force = true)
            try {
                links.ready()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Rows then fail with "provider isn't loaded" (retryable) instead of the queue never starting.
                log.warn("Plugins didn't load; starting the download queue anyway", e)
            }
            mutex.withLock { started = true }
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

    /** Queues an item, or returns it as it is when it is running or already downloaded; [replace] downloads a finished one again. */
    suspend fun enqueue(provider: String, url: String, data: String, linkId: String?, showNsfw: Boolean, replace: Boolean = false): DownloadDto {
        unavailable()?.let { throw IllegalArgumentException(it) }
        val pinned = linkId?.let(links::pinned)
        val described = links.describe(provider, url, data, showNsfw)
        val withMode = { r: DownloadRow ->
            if (pinned != null) r.copy(mode = DownloadRow.MODE_MIRROR, pinnedSource = pinned.first, pinnedName = pinned.second, pinnedQuality = pinned.third)
            else r.copy(mode = DownloadRow.MODE_AUTO, pinnedSource = null, pinnedName = null, pinnedQuality = null)
        }
        val waiter = Waiter()
        var row: DownloadRow
        try {
            while (true) {
                var dying: Job? = null
                row = mutex.withLock {
                    val existing = store.find(described.provider, described.data)
                    val onDisk = existing?.status == DownloadRow.DONE && existing.filePath?.let { File(it).isFile } == true
                    when {
                        waiter.overruled -> existing ?: throw desktop.api.NotFound("The download was removed")
                        existing == null -> store.insert(withMode(described))
                        jobs.containsKey(existing.id) -> existing.also { dying = exiting(it, waiter) }
                        onDisk && !replace -> existing
                        else -> {
                            // Under the same hold of the lock as the reset, so the new download can't start while the old files go.
                            if (onDisk) deleteFiles(existing)
                            store.modify(existing.id) { cur ->
                                // A finished download whose file is gone starts over: its old path, link and target no longer describe anything on disk.
                                val gone = if (cur.status == DownloadRow.DONE) cur.copy(filePath = null, linkIndex = null, linkSource = null, linkQuality = null,
                                    linkSignature = null, bytesDone = 0, bytesTotal = 0, folder = null, fileBase = null) else cur
                                withMode(gone).copy(status = DownloadRow.PENDING, error = null, title = described.title,
                                    poster = described.poster, episodeName = described.episodeName, dub = described.dub)
                            } ?: store.insert(withMode(described))
                        }
                    }
                }
                // The row is being paused, stopped or deleted: wait for its job (outside the lock, which the job's end takes) and look
                // again, so the caller gets a queued row instead of one that is about to stop or vanish.
                dying?.join() ?: break
            }
        } finally {
            waiters -= waiter
        }
        publish(force = true)
        wake.trySend(Unit)
        return dto(row)
    }

    /**
     * A resume or enqueue waiting for the job of row [id] to end. A pause, stop or delete issued meanwhile is the newer wish
     * and [overruled] it. Registered until the call ends, since such an action can also land between the job's end and the next look.
     */
    private class Waiter(@Volatile var id: Long = 0) { @Volatile var overruled = false }

    /** Called under the lock by every pause, stop and delete. */
    private fun overrule(id: Long) = waiters.forEach { if (it.id == id) it.overruled = true }

    /** How a cancelled job should end; a delete already under way stays a delete (a later pause or stop must not undo it). */
    private fun markStop(id: Long, status: String) {
        if (stopAs[id] != GONE && stopAs[id] != GONE_WITH_FILES) stopAs[id] = status
    }

    /** [row]'s job when it is only finishing up (told to stop, or its result already written): the row can be queued again once it ends, which [waiter] is registered for. */
    private fun exiting(row: DownloadRow, waiter: Waiter): Job? =
        jobs[row.id]?.takeIf { stopAs.containsKey(row.id) || row.status !in DownloadRow.ACTIVE }?.also { waiter.id = row.id; waiters += waiter }

    suspend fun pause(id: Long) = act(id) { row ->
        overrule(id)
        when {
            jobs.containsKey(id) -> { markStop(id, DownloadRow.PAUSED); jobs[id]?.cancel() }
            row.status == DownloadRow.PENDING -> store.modify(id) { it.copy(status = DownloadRow.PAUSED) }
        }
    }

    /** Puts a paused, stopped or failed download back in the queue, once a job still pausing or stopping has ended. */
    suspend fun resume(id: Long) {
        val waiter = Waiter()
        try {
            while (true) {
                var dying: Job? = null
                act(id) { row ->
                    if (waiter.overruled) return@act
                    dying = exiting(row, waiter)
                    if (!jobs.containsKey(id) && row.status in setOf(DownloadRow.PAUSED, DownloadRow.STOPPED, DownloadRow.FAILED)) {
                        store.modify(id) { it.copy(status = DownloadRow.PENDING, error = null) }
                    }
                }
                dying?.join() ?: return
            }
        } finally {
            waiters -= waiter
        }
    }

    /** Cloudstream's Stop: ends the download and deletes what it had (partial video and subtitles). */
    suspend fun cancel(id: Long) {
        val job = act(id) { row ->
            overrule(id)
            if (jobs.containsKey(id)) { markStop(id, DownloadRow.STOPPED); jobs[id]?.cancel() }
            else if (row.status != DownloadRow.DONE) {
                // Files go (deleted from the row as it was), so the pinned name goes too: a retry picks a fresh one.
                store.modify(id) { it.copy(status = DownloadRow.STOPPED, bytesDone = 0, linkSignature = null, folder = null, fileBase = null) }
                deleteFiles(row)
            }
        }
        job?.join()
    }

    /** Removes the row; with [files], also the video, its subtitles and partial files. */
    suspend fun delete(id: Long, files: Boolean) {
        // Checked, marked and cleaned up under the mutex, so schedule() can't start a job on a row being deleted or give its file name away.
        val job = mutex.withLock {
            val row = store.get(id) ?: throw desktop.api.NotFound("No download $id")
            overrule(id)
            val running = jobs[id]
            if (running == null) remove(row, files)
            else {
                // Removed by the job's end ([settle]). Asked twice, the files go if either asked for that.
                stopAs[id] = if (files || stopAs[id] == GONE_WITH_FILES) GONE_WITH_FILES else GONE
                running.cancel()
            }
            running
        }
        job?.join()
        publish(force = true)
    }

    /** Drops [row] and its files, or only its partial ones (useless without their row) when [files] is false and it finished. */
    private fun remove(row: DownloadRow, files: Boolean) {
        store.delete(row.id)
        if (files) deleteFiles(row) else if (row.status != DownloadRow.DONE) deletePartials(row)
    }

    /**
     * One action on many rows ([PAUSE], [RESUME], [RETRY], [CANCEL] or [CLEAR]); returns how many it changed. Rows the action
     * doesn't apply to, or that are gone, are skipped. All rows are marked under one hold of the lock, so the slots that
     * pausing or stopping running downloads free can't start a waiting row that is about to be paused or stopped too.
     */
    suspend fun bulk(action: String, ids: List<Long>): Int {
        require(action in BULK_ACTIONS) { "Unknown action" }
        val waiting = mutableMapOf<Long, Waiter>()
        try {
            return bulk(action, ids, waiting)
        } finally {
            waiters -= waiting.values.toSet()
        }
    }

    private suspend fun bulk(action: String, ids: List<Long>, waiting: MutableMap<Long, Waiter>): Int {
        var changed = 0
        val running = mutableListOf<Job>()
        val leftovers = mutableListOf<DownloadRow>()
        val ending = mutableMapOf<Long, Job>()
        mutex.withLock {
            for (id in ids.distinct()) {
                val row = store.get(id) ?: continue
                if (waiting[id]?.overruled == true) continue
                if (action == PAUSE || action == CANCEL) overrule(id)
                val job = jobs[id]
                // Resuming or retrying a row whose job is still pausing or stopping waits for that job, below.
                val from = when (action) { RESUME -> setOf(DownloadRow.PAUSED); RETRY -> setOf(DownloadRow.FAILED, DownloadRow.STOPPED); else -> emptySet() }
                if ((stopAs[id] ?: row.status) in from) exiting(row, waiting.getOrPut(id) { Waiter() })?.let { ending[id] = it }
                val did = when (action) {
                    PAUSE -> when {
                        job != null -> { markStop(id, DownloadRow.PAUSED); job.cancel(); true }
                        row.status == DownloadRow.PENDING -> store.modify(id) { it.copy(status = DownloadRow.PAUSED) } != null
                        else -> false
                    }
                    RESUME, RETRY -> job == null && row.status in from &&
                        store.modify(id) { it.copy(status = DownloadRow.PENDING, error = null) } != null
                    CANCEL -> when {
                        job != null -> { markStop(id, DownloadRow.STOPPED); job.cancel(); running += job; true }
                        row.status in setOf(DownloadRow.PENDING, DownloadRow.PAUSED) -> {
                            store.modify(id) { it.copy(status = DownloadRow.STOPPED, bytesDone = 0, linkSignature = null, folder = null, fileBase = null) }
                            leftovers += row
                            true
                        }
                        else -> false
                    }
                    CLEAR -> if (job == null && row.status in setOf(DownloadRow.FAILED, DownloadRow.STOPPED)) {
                        overrule(id)
                        store.delete(id)
                        leftovers += row
                        true
                    } else false
                    else -> false
                }
                if (did) changed++
            }
            // One snapshot for all rows: each row's file name is checked against the others.
            val all = if (leftovers.isEmpty()) null else store.all()
            leftovers.forEach { deleteFiles(it, all) }
        }
        // A stopped job deletes its own files as it ends, and takes the lock to do so, so it is awaited outside the lock.
        running.joinAll()
        publish(force = true)
        wake.trySend(Unit)
        if (ending.isNotEmpty()) {
            ending.values.joinAll()
            changed += bulk(action, ending.keys.toList(), waiting)
        }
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
    fun file(id: Long): File? = store.get(id)?.let(::fileOf)

    private fun fileOf(row: DownloadRow): File? =
        row.filePath?.takeIf { row.status == DownloadRow.DONE }?.let(::File)?.takeIf { it.isFile && DownloadNames.isInside(root, it) }

    fun row(id: Long): DownloadRow? = store.get(id)

    /** The finished download of an episode (or movie) whose file is still on disk: what playback uses in place of remote links. */
    fun finished(provider: String, data: String): DownloadRow? =
        store.find(provider, data)?.takeIf { fileOf(it) != null }

    /** The finished downloads of one title (as the rows store its provider and url) whose files are still on disk, by season then episode. */
    fun finishedForTitle(provider: String, url: String): List<DownloadRow> =
        store.forTitle(provider, url)
            .filter { fileOf(it) != null }
            .sortedWith(compareBy({ it.season ?: Int.MAX_VALUE }, { it.episode ?: Int.MAX_VALUE }, { it.id }))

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
        var changed = false
        if (!started || stopping || unavailable() != null) return@withLock
        val free = concurrent().coerceAtLeast(1) - jobs.size
        if (free <= 0) return@withLock
        store.all().filter { it.status == DownloadRow.PENDING && !jobs.containsKey(it.id) }.take(free).forEach { row ->
            val saved = store.modify(row.id) { it.copy(status = DownloadRow.RESOLVING, error = null).withTarget() } ?: return@forEach
            changed = true
            // Moved off a name that turned out to be someone else's video: what this row had written beside it goes.
            if (row.linkSignature != null && row.fileBase != null && row.fileBase != saved.fileBase) deletePartials(row)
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
        if (changed) publish(force = true)
    }

    private suspend fun run(initial: DownloadRow) {
        val id = initial.id
        var cancelled = false
        try {
            currentCoroutineContext().ensureActive()
            download(initial)
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            log.warn("Download {} failed", id, e)
            store.modify(id) { it.copy(status = DownloadRow.FAILED, error = e.message ?: e.javaClass.simpleName) }
        } finally {
            withContext(NonCancellable) { mutex.withLock { settle(id, cancelled) } }
            publish(force = true)
            wake.trySend(Unit)
        }
    }

    /**
     * Ends the job of row [id] as it was last told to (paused, stopped, deleted). All in the one hold of the lock that frees the
     * job, so no enqueue finds a row about to vanish, no action is lost, and no other row gets the file name before the files are gone.
     */
    private fun settle(id: Long, cancelled: Boolean) {
        val stop = stopAs.remove(id)
        try {
            if (stop == GONE || stop == GONE_WITH_FILES) {
                // A video already complete (only subtitles were left) is the row's own, whatever its file time says.
                store.get(id)?.let { row -> remove(finished[id]?.let { done(row, it) } ?: row, files = stop == GONE_WITH_FILES) }
            } else if (cancelled || stop == DownloadRow.STOPPED) {
                // A download that finished just as it was cancelled stays done.
                val file = finished[id]
                val row = store.modify(id) { cur ->
                    if (cur.status == DownloadRow.DONE) cur
                    else if (file != null) done(cur, file)
                    else cur.copy(status = stop ?: DownloadRow.PENDING, bytesDone = live[id]?.done ?: cur.bytesDone, bytesTotal = live[id]?.total ?: cur.bytesTotal)
                }
                if (row?.status == DownloadRow.STOPPED) {
                    store.modify(id) { it.copy(bytesDone = 0, linkSignature = null, folder = null, fileBase = null) }
                    deleteFiles(row)
                }
            }
        } finally {
            jobs.remove(id); live.remove(id); finished.remove(id)
        }
    }

    /** One download from link loading to a finished file; returns the final row. */
    private suspend fun download(start: DownloadRow): DownloadRow = coroutineScope {
        var row = start
        val id = start.id
        // resolve waits up to resolveWaitMs for providers and then returns what it has; this must outlast that, or partial results are discarded.
        val resolved = timed(links.resolveWaitMs + resolveTimeoutMs, "loading the links") { links.resolve(row) }
        val candidates = order(row, resolved.links)
        if (candidates.isEmpty()) {
            return@coroutineScope update(id) { it.copy(status = DownloadRow.FAILED,
                error = resolved.error?.let { e -> "No links: $e" } ?: "No downloadable links match the download profile") }
        }
        val dir = DownloadNames.resolveInside(root, folderOf(row))
        val base = row.fileBase ?: baseFor(row)
        if (!dir.isDirectory && !dir.mkdirs()) {
            return@coroutineScope update(id) { it.copy(status = DownloadRow.FAILED, error = "Can't create $dir") }
        }
        // A subtitle problem never fails the video: the body swallows everything but cancellation.
        val subtitles = if (saveSubtitles()) async { softly { saveSubtitles(resolved.subtitles, dir, base) } } else null

        // Resume the link the partial files came from when it is still offered; otherwise start from the best.
        // Links before it are tried after the rest, so a retry after every link failed still reaches them (each at most once).
        val first = candidates.indexOfFirst { it.signature == row.linkSignature }.coerceAtLeast(0)
        var outcome: Outcome = Outcome.Failed("No link tried")
        for (index in (first until candidates.size) + (0 until first)) {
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
                finished[id] = o.file
                subtitles?.await()
                update(id) { done(it, o.file) }
            }
            else -> {
                subtitles?.cancel()
                update(id) { it.copy(status = DownloadRow.FAILED, error = o.message) }
            }
        }
    }

    private fun done(row: DownloadRow, file: File): DownloadRow = row.copy(status = DownloadRow.DONE, filePath = file.absolutePath, error = null,
        bytesDone = file.length(), bytesTotal = file.length().coerceAtLeast(live[row.id]?.total ?: 0))

    /** [store].modify for a row that must exist: when it's gone (deleted meanwhile) the download ends as if cancelled. */
    private fun update(id: Long, change: (DownloadRow) -> DownloadRow): DownloadRow =
        store.modify(id, change) ?: throw CancellationException("Download $id was removed")

    private class TimedOut(what: String) : Exception("Timed out $what")

    /** [block], failing with [TimedOut] (a plain failure, not a cancellation) when it takes longer than [ms] or cancels itself. */
    private suspend fun <T : Any> timed(ms: Long, what: String, block: suspend () -> T): T {
        try {
            return withTimeoutOrNull(ms) { block() } ?: throw TimedOut(what)
        } catch (e: CancellationException) {
            // Our own job still active: a timeout or cancellation from inside [block] (plugin code), not the download being cancelled.
            if (stopping || !currentCoroutineContext().isActive) throw e
            throw if (e is TimeoutCancellationException) TimedOut(what) else IllegalStateException("Cancelled while $what", e)
        }
    }

    /** Runs [block], turning every failure but the download's own cancellation into null. */
    private suspend fun <T : Any> softly(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        // Our own job still active: it came from inside [block], not from the download being cancelled.
        if (currentCoroutineContext().isActive) null else throw e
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

    private fun folderOf(row: DownloadRow): String = row.folder ?: DownloadNames.folder(row.type, row.title, row.episode != null || !row.episodeName.isNullOrBlank())

    /**
     * The file name (no extension) a row downloads to. Two rows can name the same file (same title and episode from different
     * providers); the later one gets its id appended so they never share a path, partial files or subtitles. A later row
     * only counts once its name is stored. With [fresh] a name whose complete video is already in the folder (kept when its
     * row was removed) is passed over too, since the tools would continue that file.
     */
    private fun baseFor(row: DownloadRow, all: List<DownloadRow>? = null, fresh: Boolean = false): String {
        val plain = plainBase(row)
        val folder = folderOf(row)
        val others = (all ?: store.all()).filter { it.id != row.id && folderOf(it).equals(folder, ignoreCase = true) }
            .mapNotNull { (it.fileBase ?: if (it.id < row.id) plainBase(it) else null)?.lowercase() }.toSet()
        val dir = File(root, folder)
        val names = sequenceOf(plain, DownloadNames.withId(plain, row.id)) + generateSequence(2) { it + 1 }.map { "$plain [${row.id}-$it]" }
        return names.first { it.lowercase() !in others && !(fresh && DownloadNames.finishedVideos(dir, it).isNotEmpty()) }
    }

    private fun plainBase(row: DownloadRow) = DownloadNames.baseName(row.title, row.episodeName, row.season, row.episode)

    /**
     * [this] with its folder and file name fixed, when it has none yet. They are kept from then on: recomputing them later
     * would orphan the partial files when an earlier row of the same name is deleted (`X [2]` becomes `X`) or a plugin
     * renames the title. Rows from before they were stored get them at their next start, which matches their partials.
     * A stored name whose complete video isn't this row's (server 0.0.12 didn't check when choosing it) is chosen again.
     */
    private fun DownloadRow.withTarget(): DownloadRow {
        val target = copy(folder = folderOf(this))
        return when {
            fileBase == null -> target.copy(fileBase = baseFor(this, fresh = true))
            ownsVideos(this, File(root, folderOf(this)), fileBase) -> target
            else -> target.copy(fileBase = baseFor(this, fresh = true), linkSignature = null, bytesDone = 0)
        }
    }

    /**
     * Whether every complete video called [base] in [dir] can have been written by the unfinished [row]. Its link is stored before
     * a tool first writes, so without one it wrote nothing; and a video older than the row was there before it.
     */
    private fun ownsVideos(row: DownloadRow, dir: File, base: String): Boolean =
        DownloadNames.finishedVideos(dir, base).all { row.linkSignature != null && it.lastModified() >= row.created }

    /** Where the row's files are: beside its finished file when it has one, else where it downloads. */
    private fun locate(row: DownloadRow, all: List<DownloadRow>? = null): Pair<File, String>? = runCatching {
        val done = row.filePath?.let(::File)?.takeIf { DownloadNames.isInside(root, it) && it.parentFile != null }
        if (done != null) done.parentFile to done.name.substringBeforeLast('.')
        else DownloadNames.resolveInside(root, folderOf(row)) to (row.fileBase ?: baseFor(row, all))
    }.getOrNull()

    private fun deletePartials(row: DownloadRow) {
        locate(row)?.let { (dir, base) -> deletePartials(dir, base) }
    }

    private fun deletePartials(dir: File, base: String) {
        DownloadNames.partialFiles(dir, base).forEach { it.delete() }
    }

    /** Deletes what [row] has on disk; called under the lock. A failure is logged, not thrown: the row's change must still be published. */
    private fun deleteFiles(row: DownloadRow, all: List<DownloadRow>? = null) {
        try {
            val video = row.filePath?.let(::File)?.takeIf { DownloadNames.isInside(root, it) }
            video?.delete()
            val (dir, base) = locate(row, all) ?: return
            // An unfinished row that never got to a link only has a name: a complete video there isn't its own.
            val own = video != null || row.status != DownloadRow.DONE && row.fileBase != null && row.linkSignature != null && ownsVideos(row, dir, base)
            if (own) DownloadNames.allFiles(dir, base).forEach { it.delete() } else deletePartials(dir, base)
            // A title folder left empty goes too, but never the type folder or the root, nor one a running download is about to write to.
            if (dir.parentFile?.canonicalFile != root.canonicalFile && dir.listFiles()?.isEmpty() == true && !inUse(dir, row.id)) dir.delete()
        } catch (e: Exception) {
            log.warn("Couldn't delete the files of download {}", row.id, e)
        }
    }

    /** Whether the running job of a row other than [except] downloads into [dir]; a row's folder is stored before its job starts. */
    private fun inUse(dir: File, except: Long): Boolean = jobs.keys.filter { it != except }.mapNotNull(store::get)
        .any { DownloadNames.resolveInside(root, folderOf(it)).path.equals(dir.canonicalPath, ignoreCase = true) }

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
        // Items first, then the ids: publish() writes them in the opposite order, so the ids are never older than the items.
        val items = _items.value
        if (showNsfw) return items
        val hidden = nsfwIds
        return items.filter { it.id !in hidden }
    }

    /** Progress callbacks publish at most once a second; state changes [force] it. */
    private fun publish(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPublish < 1_000) return
        lastPublish = now
        // Locked so two publishers can't leave newer ids beside older items (a deleted NSFW row would then show).
        synchronized(publishLock) {
            val rows = store.all()
            nsfwIds = rows.filter { it.nsfw }.mapTo(HashSet()) { it.id }
            _items.value = rows.map(::dto)
        }
    }

    companion object {
        const val MAX_SUBTITLES = 3
        private const val GONE = "gone"
        private const val GONE_WITH_FILES = "gone with files"
        const val PAUSE = "pause"
        const val RESUME = "resume"
        const val RETRY = "retry"
        const val CANCEL = "cancel"
        const val CLEAR = "clear"
        private val BULK_ACTIONS = setOf(PAUSE, RESUME, RETRY, CANCEL, CLEAR)
    }
}
