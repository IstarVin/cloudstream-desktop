package desktop.download

import desktop.api.DownloadDto
import desktop.api.Mapper
import desktop.db.DatabaseException
import desktop.player.SubtitlePreference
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
import kotlinx.coroutines.delay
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
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong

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
    /** Whose server it is on (`example.com`), to tell links apart that have all of the above in common. */
    val host: String = "",
) {
    /** Names the link the partial files came from, so a resume never mixes bytes from two links. */
    val signature get() = "$type|$source|$name|$quality"
}

/** A subtitle that can be saved beside the video: its language label and a way to fetch it as (extension, bytes). */
class SubtitleCandidate(val lang: String, val fetch: suspend () -> Pair<String, ByteArray>)

/** [unreachable] says there are no links because the provider's site doesn't answer at all, so there may be some later. */
class Resolved(
    val links: List<Candidate>,
    val subtitles: List<SubtitleCandidate> = emptyList(),
    val error: String? = null,
    val unreachable: Boolean = false,
)

/** What the downloader needs from the plugins; [PluginDownloadLinks] in production, fakes in tests. */
interface DownloadLinks {
    /** Returns once the plugins have loaded, so a download resumed at startup finds its provider. */
    suspend fun ready()

    /** A new row for (provider, url, data) with the title's metadata, read on the server (never from the client). */
    suspend fun describe(provider: String, url: String, data: String, showNsfw: Boolean): DownloadRow

    /** The (source, name, quality) of a link from /api/links, for a mirror download. */
    fun pinned(linkId: String): Triple<String, String, Int>

    /**
     * The row's downloadable links, best first by the download profile, and its subtitles. With [fresh] the provider is
     * asked again rather than answered for with the links it gave a moment ago.
     */
    suspend fun resolve(row: DownloadRow, fresh: Boolean): Resolved

    /** How long [resolve] itself may wait for slow providers before returning what it has; the caller's timeout adds to it. */
    val resolveWaitMs: Long get() = 0
}

/**
 * The download queue, after Cloudstream's `DownloadQueueManager` and `VideoDownloadManager`: at most `concurrent`
 * downloads run; each loads its links, ranks them with the download profile (or takes the link the user picked), and
 * tries them in turn: an interrupted link is retried once with resume, a failed one hands over to the next.
 * Rows survive restarts; downloads that were running start again (resuming their partial files) once plugins load.
 *
 * Files: a row downloads into a hidden folder of its own ([DownloadNames.workDir]), where each link's files have their own
 * name, so nothing of one link ever continues another's. The video gets its proper name only once it is complete.
 * When links fail, the one that got furthest keeps its files, since it is the one worth going on with.
 *
 * When nothing works because the network, the host or the disk is the trouble, the row goes back in the queue and tries
 * again by itself after a while ([retryDelaysMs]) instead of failing: an outage must not empty the queue.
 */
class DownloadManager(
    private val scope: CoroutineScope,
    private val store: DownloadStore,
    private val links: DownloadLinks,
    private val root: File,
    private val engine: (type: String) -> DownloadEngine?,
    private val partials: PartialFiles,
    private val concurrent: () -> Int,
    private val connections: () -> Int,
    private val saveSubtitles: () -> Boolean,
    /** Null when downloading is possible; otherwise why not (tools missing, turned off). */
    private val unavailable: () -> String? = { null },
    /** How long link loading (on top of what [DownloadLinks.resolveWaitMs] lets it wait) and preparing one link may take before the download fails (or moves to the next link). */
    private val resolveTimeoutMs: Long = 60_000,
    /** How long fetching one subtitle may take before it is skipped. */
    private val subtitleTimeoutMs: Long = 30_000,
    /** The wait before each try a row makes by itself; after the last it fails. Getting further with one starts them again. */
    private val retryDelaysMs: List<Long> = listOf(1, 3, 10, 30, 60).map { it * 60_000L },
    /** Links older than this are loaded again before a well-advanced one is given up: hosts sign them for a few hours only. */
    private val linkAgeMs: Long = 60_000,
    /** Free bytes for files in a folder, null when that can't be told. */
    private val space: (File) -> Long? = ::spaceLeft,
    /**
     * Why nothing may be downloaded for now (no Wi-Fi), null when it may. What runs goes back in the queue, to go on where it was as
     * soon as this is over. Whoever knows that it changed calls [refresh].
     */
    private val hold: () -> String? = { null },
    /** Where finished downloads go from [root], if the host has such a place. They are whole and playable before, during and after. */
    private val elsewhere: FinishedFolder? = null,
    /** How often to look whether what holds the queue up is over: a full disk, a database that can't be written, a folder that isn't there. */
    private val checkMs: Long = 60_000,
    /** Runs before anything is downloaded: what a killed server left running must not write to the same files. */
    private val cleanUp: () -> Unit = {},
) {
    private val log = LoggerFactory.getLogger(DownloadManager::class.java)
    private val mutex = Mutex()
    private val jobs = ConcurrentHashMap<Long, Job>()
    /** The status a cancelled job leaves behind (paused, stopped, or gone when deleted). Absent means shutdown: pending. */
    private val stopAs = ConcurrentHashMap<Long, String>()
    private val waiters = CopyOnWriteArraySet<Waiter>()
    private val live = ConcurrentHashMap<Long, ToolProgress>()
    /** Rows that will try again by themselves. Kept in memory: a restarted server tries them at once. */
    private val waits = ConcurrentHashMap<Long, Wait>()
    /** Why no queued row may start now (the disk is full, or [hold] says so), null when they may. */
    @Volatile private var held: String? = null
    /** Whether [hold] was the reason when that was last looked at; only [schedule] touches it. */
    private var onHold = false
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val mover = Channel<Unit>(Channel.CONFLATED)
    /** The file being copied to [elsewhere] now. */
    @Volatile private var move: Move? = null
    /** How often moving a row failed in a way that waiting doesn't cure, so that a film isn't copied for nothing every minute. */
    private val failedMoves = ConcurrentHashMap<Long, Int>()
    /** The rows whose file can't be moved now. */
    @Volatile private var stuck: Set<Long> = emptySet()
    private val _moving = MutableStateFlow(0)
    /** How many finished downloads are being moved or are about to be; those that have to wait don't count. */
    val moving: StateFlow<Int> = _moving
    private val _resting = MutableStateFlow(false)
    /**
     * Nothing runs, and what is queued only waits for its next try or for room on the disk: whoever keeps the process alive for the
     * downloads needn't do so for that. Not while [hold] is the reason, whose end can come at any moment.
     */
    val resting: StateFlow<Boolean> = _resting
    /** Wakes the queue when the next waiting row is due; only the loop in [start] touches it. */
    private var timer: Job? = null
    private val _items = MutableStateFlow<List<DownloadDto>>(emptyList())
    val items: StateFlow<List<DownloadDto>> = _items
    @Volatile private var lastPublish = 0L
    /** The NSFW rows of the last [publish], so [list] needn't read the store for every subscriber and tick. */
    @Volatile private var nsfwIds: Set<Long> = emptySet()
    private val publishLock = Any()
    @Volatile private var files = FileCheck(0, emptySet())
    private val lastFileCheck = AtomicLong()
    @Volatile private var started = false
    /** Set by [shutdown]: a link failing now is the server going away (its proxy stops first), not the link's fault. */
    @Volatile private var stopping = false

    /** Row to be tried again at [until], after [tries] tries in a row that got no further than [reached] bytes. */
    private class Wait(val tries: Int, val until: Long, val reached: Long)

    /** Copying the file of row [id]; [off] once that file is no longer wanted. */
    private class Move(val id: Long) { @Volatile var off = false }

    /** The finished rows whose file was [gone] when that was looked at. */
    private class FileCheck(val at: Long, val gone: Set<Long>)

    /** [block] under the lock every change to the queue takes, on a thread that may wait for the disk. */
    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    /** [locked], then shows the result and looks at the queue again, even if the caller has gone away by then. */
    private suspend fun <T> change(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            mutex.withLock { block() }.also { publish(force = true) }
        } finally {
            // Also when [block] failed (the database can't be written on a full disk): the job it was the end of is over all the same.
            wake.trySend(Unit)
        }
    }

    /**
     * [row]'s status. One that is running without a job is waiting like a queued one: the server was stopped while it ran
     * (Cloudstream's KEY_RESUME_IN_QUEUE), or writing its end to the database failed.
     */
    private fun statusOf(row: DownloadRow): String =
        if (row.status in DownloadRow.ACTIVE && !jobs.containsKey(row.id)) DownloadRow.PENDING else row.status

    fun start() {
        publish(force = true)
        if (elsewhere != null) scope.launch(Dispatchers.IO) {
            mover.trySend(Unit)
            var again: Job? = null
            for (signal in mover) {
                again?.cancel()
                stuck = try {
                    moveAll(elsewhere)
                } catch (e: DatabaseException) {
                    log.warn("Moving finished downloads failed", e)
                    leaving().mapTo(HashSet()) { it.id }
                }
                publish(force = true)
                if (stuck.isNotEmpty()) again = launch { delay(checkMs); mover.trySend(Unit) }
            }
        }
        scope.launch {
            withContext(Dispatchers.IO) { cleanUp() }
            checkFiles()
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
                    // Nothing else would wake the queue again.
                    wakeAfter(checkMs)
                }
            }
        }
    }

    // ---- queue actions ------------------------------------------------------------------------------------------

    /** Queues an item, or returns it as it is when it is running or already downloaded; [replace] downloads a finished one again. */
    suspend fun enqueue(provider: String, url: String, data: String, linkId: String?, showNsfw: Boolean, replace: Boolean = false): DownloadDto {
        unavailable()?.let { throw IllegalArgumentException(it) }
        val pinned = linkId?.let(links::pinned)
        val described = try {
            links.describe(provider, url, data, showNsfw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The title can't be loaded now (its plugin or site is gone), but what was asked for is already here.
            return store.find(provider, data)?.takeIf { !replace && (showNsfw || !it.nsfw) && fileOf(it) != null }?.let(::dto) ?: throw e
        }
        val withMode = { r: DownloadRow ->
            if (pinned != null) r.copy(mode = DownloadRow.MODE_MIRROR, pinnedSource = pinned.first, pinnedName = pinned.second, pinnedQuality = pinned.third)
            else r.copy(mode = DownloadRow.MODE_AUTO, pinnedSource = null, pinnedName = null, pinnedQuality = null)
        }
        val waiter = Waiter()
        try {
            while (true) {
                var dying: Job? = null
                val row = change {
                    val existing = store.find(described.provider, described.data)
                    val onDisk = existing?.let(::fileOf) != null
                    when {
                        waiter.overruled -> existing ?: throw desktop.api.NotFound("The download was removed")
                        existing == null -> store.insert(withMode(described))
                        // Its job may still be fetching the subtitles, which is nothing to wait for.
                        onDisk && !replace && !stopAs.containsKey(existing.id) -> existing
                        jobs.containsKey(existing.id) -> existing.also {
                            if (it.status == DownloadRow.DONE) jobs[it.id]?.cancel()
                            dying = exiting(it, waiter)
                        }
                        else -> {
                            // Under the same hold of the lock as the reset, so the new download can't start while the old files go.
                            if (onDisk) deleteFiles(existing)
                            waits.remove(existing.id)
                            store.modify(existing.id) { cur ->
                                // A finished download whose file is gone starts over: its old path, link and target no longer describe anything on disk.
                                val gone = if (cur.status == DownloadRow.DONE) cur.copy(filePath = null, linkIndex = null, linkSource = null, linkQuality = null,
                                    linkSignature = null, bytesDone = 0, bytesTotal = 0, folder = null, fileBase = null, leaving = null) else cur
                                withMode(gone).copy(status = DownloadRow.PENDING, error = null, title = described.title,
                                    poster = described.poster, episodeName = described.episodeName, dub = described.dub)
                            } ?: store.insert(withMode(described))
                        }
                    }
                }
                // The row is being paused, stopped or deleted: wait for its job (outside the lock, which the job's end takes) and look
                // again, so the caller gets a queued row instead of one that is about to stop or vanish.
                dying?.join() ?: return dto(row)
            }
        } finally {
            waiters -= waiter
        }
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

    suspend fun pause(id: Long): Unit = act(id) { row ->
        overrule(id)
        when {
            // Finished: its job only fetches the subtitles any more.
            row.status == DownloadRow.DONE -> {}
            jobs.containsKey(id) -> { markStop(id, DownloadRow.PAUSED); jobs[id]?.cancel() }
            statusOf(row) == DownloadRow.PENDING -> paused(id)
        }
    }

    private fun paused(id: Long) = store.modify(id) { it.copy(status = DownloadRow.PAUSED, error = null) }.also { waits.remove(id) }

    /** Marks row [id] stopped and forgets how far it was; its files go separately ([deleteFiles], from the row as it was). */
    private fun stopped(id: Long) = store.modify(id) {
        it.copy(status = DownloadRow.STOPPED, error = null, bytesDone = 0, linkSignature = null, folder = null, fileBase = null)
    }.also { waits.remove(id) }

    /** Puts a paused, stopped or failed download back in the queue, once a job still pausing or stopping has ended. */
    suspend fun resume(id: Long) {
        val waiter = Waiter()
        try {
            while (true) {
                var dying: Job? = null
                act(id) { row ->
                    // A finished row has nothing to resume, and its subtitles are nothing to wait for.
                    if (waiter.overruled || row.status == DownloadRow.DONE) return@act
                    dying = exiting(row, waiter)
                    // A row waiting to try again by itself does so now.
                    if (statusOf(row) == DownloadRow.PENDING) waits.remove(id)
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
        val ending = act(id) { row ->
            overrule(id)
            val job = jobs[id]
            when {
                row.status == DownloadRow.DONE -> null
                job != null -> job.also { markStop(id, DownloadRow.STOPPED); it.cancel() }
                else -> {
                    stopped(id)
                    deleteFiles(row)
                    null
                }
            }
        }
        ending?.join()
    }

    /** Removes the row; with [files], also the video, its subtitles and partial files. */
    suspend fun delete(id: Long, files: Boolean) {
        // Checked, marked and cleaned up under the mutex, so schedule() can't start a job on a row being deleted or give its file name away.
        val job = change {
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
    }

    /** Drops [row], with its files when [files] says so or it isn't finished: what it has so far is useless without it. */
    private fun remove(row: DownloadRow, files: Boolean) {
        store.delete(row.id)
        waits.remove(row.id)
        if (files || row.status != DownloadRow.DONE) deleteFiles(row)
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
        change {
            for (id in ids.distinct()) {
                val row = store.get(id) ?: continue
                if (waiting[id]?.overruled == true) continue
                if (action == PAUSE || action == CANCEL) overrule(id)
                // A finished row's job only fetches its subtitles any more: nothing to pause or stop.
                val job = jobs[id]?.takeIf { row.status != DownloadRow.DONE }
                // Resuming or retrying a row whose job is still pausing or stopping waits for that job, below.
                val from = when (action) { RESUME -> setOf(DownloadRow.PAUSED); RETRY -> setOf(DownloadRow.FAILED, DownloadRow.STOPPED); else -> emptySet() }
                if ((stopAs[id] ?: row.status) in from) exiting(row, waiting.getOrPut(id) { Waiter() })?.let { ending[id] = it }
                val did = when (action) {
                    PAUSE -> when {
                        job != null -> { markStop(id, DownloadRow.PAUSED); job.cancel(); true }
                        statusOf(row) == DownloadRow.PENDING -> paused(id) != null
                        else -> false
                    }
                    RESUME, RETRY -> job == null && row.status in from &&
                        store.modify(id) { it.copy(status = DownloadRow.PENDING, error = null) } != null
                    CANCEL -> when {
                        job != null -> { markStop(id, DownloadRow.STOPPED); job.cancel(); running += job; true }
                        statusOf(row) in setOf(DownloadRow.PENDING, DownloadRow.PAUSED) -> {
                            stopped(id)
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
            leftovers.forEach(::deleteFiles)
        }
        // A stopped job deletes its own files as it ends, and takes the lock to do so, so it is awaited outside the lock.
        running.joinAll()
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
        mover.trySend(Unit)
    }

    /** Another folder was picked for finished downloads, or none. */
    fun folderChanged() {
        failedMoves.clear()
        stuck = emptySet()
        refresh()
    }

    fun reorder(ids: List<Long>) {
        store.reorder(ids)
        publish(force = true)
        wake.trySend(Unit)
    }

    /** The finished file of [id], when it is still there and inside the downloads folder (or where it was moved to). */
    fun file(id: Long): SavedFile? = store.get(id)?.let(::fileOf)

    private fun fileOf(row: DownloadRow): SavedFile? {
        val path = row.filePath?.takeIf { row.status == DownloadRow.DONE } ?: return null
        if (elsewhere?.owns(path) == true) return elsewhere.find(path)
        return File(path).takeIf { it.isFile && DownloadNames.isInside(root, it) }?.let(::PlainFile)
    }

    fun row(id: Long): DownloadRow? = store.get(id)

    /** The finished download of an episode (or movie) whose file is still on disk: what playback uses in place of remote links. */
    fun finished(provider: String, data: String): DownloadRow? =
        store.find(provider, data)?.takeIf { fileOf(it) != null }

    /** The subtitles saved beside a finished download, by the language they were offered as. */
    fun subtitles(row: DownloadRow): List<Pair<String, SavedFile>> {
        val found = subtitleFiles(row)
        // A player keeps these for as long as it plays, and the files may be moved in the meantime.
        return found.map { (label, file) -> label.replace('_', ' ') to if (row.leaving == null) file else Followed(file) { store.get(row.id)?.let(::subtitleFiles)?.firstOrNull { it.first == label }?.second } }
    }

    private fun subtitleFiles(row: DownloadRow): List<Pair<String, SavedFile>> = when (val video = fileOf(row)) {
        null -> emptyList()
        is PlainFile -> DownloadNames.subtitles(video.file.parentFile, video.file.nameWithoutExtension).map { (label, file) -> label to PlainFile(file) }
        else -> elsewhere?.subtitles(row.filePath!!).orEmpty()
    }

    /** [file], or where it is [now] when it's no longer there. */
    private class Followed(private val file: SavedFile, private val now: () -> SavedFile?) : SavedFile by file {
        override fun read(from: Long): InputStream = try { file.read(from) } catch (e: IOException) { (now() ?: throw e).read(from) }
    }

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

    private suspend fun <T> act(id: Long, block: (DownloadRow) -> T): T = change {
        block(store.get(id) ?: throw desktop.api.NotFound("No download $id"))
    }

    // ---- running ------------------------------------------------------------------------------------------------

    private suspend fun schedule() {
        val changed = locked {
            if (!started || stopping || unavailable() != null) return@locked false
            val now = System.currentTimeMillis()
            val outside = hold()
            // What it went wrong with before may well have been the same thing, so nothing has to wait for its next try.
            if (onHold && outside == null) waits.replaceAll { _, w -> Wait(w.tries, now, w.reached) }
            onHold = outside != null
            if (outside != null) backToQueue()
            val queued = store.all().filter { statusOf(it) == DownloadRow.PENDING && !jobs.containsKey(it.id) }
            val due = queued.filter { (waits[it.id]?.until ?: 0) <= now }
            val why = outside ?: NO_SPACE.takeIf { due.isNotEmpty() && (space(root) ?: Long.MAX_VALUE) < MIN_FREE }
            val free = (concurrent().coerceAtLeast(1) - jobs.size).coerceAtLeast(0)
            val begun = if (why != null) 0 else due.take(free).count(::begin)
            val nextDue = queued.mapNotNull { waits[it.id]?.until }.filter { it > now }.minOrNull()?.let { it - now }
            wakeAfter(listOfNotNull(nextDue, checkMs.takeIf { why != null }).minOrNull())
            _resting.value = outside == null && queued.isNotEmpty() && jobs.isEmpty()
            (begun > 0 || why != held).also { held = why }
        }
        if (changed) publish(force = true)
    }

    /** Cancels what is running without a word on how it should end, which leaves it queued ([settle]). A finished one keeps getting its subtitles. */
    private fun backToQueue() = jobs.forEach { (id, job) ->
        if (!stopAs.containsKey(id) && store.get(id)?.status != DownloadRow.DONE) job.cancel()
    }

    private fun wakeAfter(ms: Long?) {
        timer?.cancel()
        timer = ms?.let { scope.launch { delay(it); wake.trySend(Unit) } }
    }

    /** Starts [row]'s job; called under the lock. */
    @OptIn(DelicateCoroutinesApi::class)
    private fun begin(row: DownloadRow): Boolean {
        val saved = store.modify(row.id) { it.copy(status = DownloadRow.RESOLVING, error = null, folder = folderOf(it), fileBase = oldBase(it)) } ?: return false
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
        return true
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
        } catch (e: OutOfMemoryError) {
            // It would still be queued without this, but start again at once, and run out of memory again.
            runCatching { giveUp(id, listOf(Outcome.Failed("There wasn't enough memory", transient = true))) }
            throw e
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            log.warn("Download {} failed", id, e)
            if (e is DatabaseException) {
                // Its disk is full, most likely, and so this can't be written either: the row then waits as it is, see [statusOf].
                runCatching { giveUp(id, listOf(Outcome.Failed("The server's database can't be written", transient = true))) }
            } else {
                waits.remove(id)
                store.modify(id) { it.copy(status = DownloadRow.FAILED, error = e.message ?: e.javaClass.simpleName) }
            }
        } finally {
            withContext(NonCancellable) { change { settle(id, cancelled) } }
        }
    }

    /**
     * Ends the job of row [id] as it was last told to (paused, stopped, deleted). All in the one hold of the lock that frees the
     * job, so no enqueue finds a row about to vanish and no action is lost.
     */
    private fun settle(id: Long, cancelled: Boolean) {
        val stop = stopAs.remove(id)
        try {
            val row = store.get(id) ?: return
            when {
                stop == GONE || stop == GONE_WITH_FILES -> remove(row, files = stop == GONE_WITH_FILES)
                // A download that finished just as it was cancelled stays done.
                row.status == DownloadRow.DONE -> {}
                stop == DownloadRow.STOPPED -> { stopped(id); deleteFiles(row) }
                // Paused just as it went back in the queue by itself: the pause is what the user wants.
                stop == DownloadRow.PAUSED && row.status == DownloadRow.PENDING -> paused(id)
                cancelled -> {
                    waits.remove(id)
                    store.modify(id) { it.copy(status = stop ?: DownloadRow.PENDING, bytesDone = live[id]?.done ?: it.bytesDone, bytesTotal = live[id]?.total ?: it.bytesTotal) }
                }
            }
            if (store.get(id)?.status != DownloadRow.DONE) dropEmptyFolders(row)
        } finally {
            jobs.remove(id)
            live.remove(id)
            // With its subtitles there, a finished one can go where it belongs.
            mover.trySend(Unit)
        }
    }

    /** One link of a row's list, with the [stem] its files are called by. */
    private class Try(val link: Candidate, val index: Int, val signature: String, val stem: String)

    /** The links row may use, in the order to try them. */
    private fun tries(row: DownloadRow, links: List<Candidate>): List<Try> {
        val ordered = order(row, links)
        val alike = ordered.groupingBy { it.signature }.eachCount()
        val seen = HashMap<String, Int>()
        return ordered.mapIndexed { i, link ->
            // A source can list several hosts by one name, and in another order the next time. Only on one host does the order
            // have to tell them apart. A link on its own goes without its host, which may change every time.
            val name = if (alike.getValue(link.signature) == 1) link.signature else "${link.signature}|${link.host}"
            val n = seen.merge(name, 1, Int::plus)!!
            val signature = if (n == 1) name else "$name|$n"
            Try(link, i, signature, stem(row, signature))
        }
    }

    private fun stem(row: DownloadRow, signature: String) = DownloadNames.stem("${row.provider}\n${row.data}", signature)

    /** One download from link loading to a finished file. */
    private suspend fun download(start: DownloadRow): Unit = coroutineScope {
        val id = start.id
        var row = start
        // Links this row tried before may have expired, or be the dead ones the provider gave a moment ago.
        val resolved = try {
            resolve(row, fresh = row.linkSignature != null)
        } catch (e: TimedOut) {
            return@coroutineScope giveUp(id, listOf(Outcome.Failed(e.message, transient = true)))
        }
        var loadedAt = System.currentTimeMillis()
        val links = tries(row, resolved.links)
        if (links.isEmpty()) {
            val why = resolved.error?.let { "No links: $it" } ?: "No downloadable links match the download profile"
            return@coroutineScope giveUp(id, listOf(Outcome.Failed(why, transient = resolved.unreachable)))
        }
        val dir = DownloadNames.resolveInside(root, folderOf(row))
        val work = DownloadNames.workDir(dir, id)
        val ready = locked {
            // Under the lock: another row's clean-up removes a title folder it finds empty.
            (work.isDirectory || work.mkdirs()).also { if (it) adoptPartials(row, dir, work) }
        }
        if (!ready) return@coroutineScope giveUp(id, listOf(if ((space(dir) ?: Long.MAX_VALUE) < MIN_FREE) Outcome.NoSpace() else Outcome.BadConfig("Can't create $dir")))
        // Now, not when the video is there: their links expire too. A subtitle problem never fails the video.
        val subtitles = if (saveSubtitles()) async { softly { fetchSubtitles(resolved.subtitles) } } else null

        // The link that got furthest goes first, to go on with its files; without any, the link this row stopped on. Links before
        // it are tried after the rest, so a retry after every link failed still reaches them (each at most once).
        val furthest = links.maxBy { partials.resumable(work, it.stem) }.takeIf { partials.resumable(work, it.stem) > 0 }
        val first = furthest?.index ?: links.indexOfFirst { it.signature == row.linkSignature }.coerceAtLeast(0)
        val queue = ArrayDeque(links.drop(first) + links.take(first))
        val tried = HashMap<String, Try>()
        val failures = mutableListOf<Outcome>()
        /** How far each link was when it was last loaded again. */
        val reloadedAt = HashMap<String, Long>()
        while (queue.isNotEmpty()) {
            val t = queue.removeFirst()
            tried[t.stem] = t
            row = update(id) { it.copy(status = DownloadRow.DOWNLOADING, linkIndex = t.index, linkSource = t.link.source, linkQuality = t.link.quality,
                linkSignature = t.signature, error = null, bytesDone = partials.resumable(work, t.stem), bytesTotal = if (t.signature == it.linkSignature) it.bytesTotal else 0) }
            publish(force = true)
            var outcome = tryLink(id, t, work)
            // Room taken by the files of a link that failed earlier is better spent on this one.
            if (outcome is Outcome.NoSpace && keepOnly(work, t.stem)) outcome = tryLink(id, t, work)
            if (outcome is Outcome.Success) {
                val video = finish(id, outcome.file, dir, work)
                // Done and playable from here on; stopping now only costs the subtitles that aren't there yet.
                subtitles?.await()?.let { saveSubtitles(it, video) }
                return@coroutineScope
            }
            // Keep this link and its partial files for the next start rather than blaming it and moving on.
            if (stopping) throw CancellationException("Server stopping")
            log.info("Download {}: {} {} failed: {}", id, t.link.source, Mapper.qualityLabel(t.link.quality), outcome.message)
            failures += outcome
            if (!outcome.tryNext) break
            keepOnly(work, furthestIn(work))
            // The link may only have expired: the same one, loaded again, goes on where it stopped. A large file can take several.
            val reached = partials.resumable(work, t.stem)
            if (reached - (reloadedAt[t.stem] ?: 0) >= WORTH_RELOADING && System.currentTimeMillis() - loadedAt > linkAgeMs) {
                reloadedAt[t.stem] = reached
                val again = softly { resolve(row, fresh = true) } ?: continue
                loadedAt = System.currentTimeMillis()
                val (same, others) = tries(row, again.links).filter { it.stem == t.stem || it.stem !in tried }.partition { it.stem == t.stem }
                if (same.isNotEmpty()) log.info("Download {}: going on with {} through a fresh link", id, t.link.source)
                queue.clear()
                queue += same + others
            }
        }
        subtitles?.cancel()
        val kept = furthestIn(work)
        val reached = kept?.let { partials.resumable(work, it) } ?: 0
        giveUp(id, failures, reached) {
            // What the row shows is what it has: the link that got furthest, not the one that failed last.
            val t = tried[kept]
            if (t == null || t.signature == it.linkSignature) it.copy(bytesDone = reached)
            else it.copy(linkIndex = t.index, linkSource = t.link.source, linkQuality = t.link.quality, linkSignature = t.signature, bytesDone = reached, bytesTotal = 0)
        }
    }

    private suspend fun resolve(row: DownloadRow, fresh: Boolean): Resolved =
        // resolve waits up to resolveWaitMs for providers and then returns what it has; this must outlast that, or partial results are discarded.
        timed(links.resolveWaitMs + resolveTimeoutMs, "loading the links") { links.resolve(row, fresh) }

    /**
     * Ends a run that got no video: failed, or back in the queue to try again by itself when that may help (any of the
     * [failures] was the network's, the host's or the disk's). [reached] is how many bytes its links got, 0 when none was
     * tried, and [record] notes that on the row.
     */
    private fun giveUp(id: Long, failures: List<Outcome>, reached: Long = 0, record: (DownloadRow) -> DownloadRow = { it }) {
        val passing = failures.lastOrNull { it.transient }
        val before = waits[id]
        val tries = if (before == null || reached > before.reached) 0 else before.tries
        val delay = retryDelaysMs.getOrNull(tries)
        if (passing != null && delay != null) {
            waits[id] = Wait(tries + 1, System.currentTimeMillis() + delay, maxOf(reached, before?.reached ?: 0))
            update(id) { record(it).copy(status = DownloadRow.PENDING, error = passing.message) }
        } else {
            waits.remove(id)
            update(id) { record(it).copy(status = DownloadRow.FAILED, error = failures.last().message) }
        }
    }

    /** The stem in [work] with the most to go on from, null when there is nothing. */
    private fun furthestIn(work: File): String? = work.list().orEmpty().map { it.substringBefore('.') }.distinct()
        .maxByOrNull { partials.resumable(work, it) }?.takeIf { partials.resumable(work, it) > 0 }

    /** Deletes the files in [work] of every link but the one called [stem]; whether that freed anything worth another try. */
    private fun keepOnly(work: File, stem: String?): Boolean {
        val others = work.listFiles().orEmpty().filter { it.name.substringBefore('.') != stem }
        return others.sumOf { file -> file.length().also { file.delete() } } > 0
    }

    /** Gives the finished [video] its own name in [dir] and marks row [id] done, in one hold of the lock so no other row takes the name. */
    private suspend fun finish(id: Long, video: File, dir: File, work: File): File = withContext(NonCancellable) {
        change {
            val row = store.get(id) ?: throw CancellationException("Download $id was removed")
            val target = File(dir, "${freeBase(row, dir)}.${video.extension}")
            Files.move(video.toPath(), target.toPath())
            try {
                store.modify(id) { it.copy(status = DownloadRow.DONE, filePath = target.absolutePath, fileBase = target.nameWithoutExtension, error = null,
                    leaving = target.absolutePath.takeIf { elsewhere?.chosen == true },
                    bytesDone = target.length(), bytesTotal = target.length()) }
            } catch (e: DatabaseException) {
                // Where the next run finds it. Under its own name it would be nobody's, and the video would be downloaded again beside it.
                Files.move(target.toPath(), video.toPath())
                throw e
            }
            work.deleteRecursively()
            waits.remove(id)
            target
        }
    }

    // ---- moving finished files ----------------------------------------------------------------------------------

    /** Finished rows with a file to move, or to delete because it was. One whose job still fetches subtitles isn't ready. */
    private fun leaving() = store.all().filter { it.leaving != null && it.status == DownloadRow.DONE }

    /** Moves what is to be moved to [to], one after the other; returns the rows that have to wait. */
    private suspend fun moveAll(to: FinishedFolder): Set<Long> {
        val waiting = HashSet<Long>()
        // Looked up again each time: more may finish while a large one is copied.
        while (true) {
            val row = locked { leaving().firstOrNull { it.id !in waiting && !jobs.containsKey(it.id) } } ?: return waiting
            if ((failedMoves[row.id] ?: 0) >= MOVE_TRIES || !moved(row, to)) waiting += row.id
        }
    }

    /** False when that has to wait. The copying is done without the lock, so the queue goes on; the row is the copy's only once it's whole. */
    private suspend fun moved(row: DownloadRow, to: FinishedFolder): Boolean {
        val video = File(row.leaving!!)
        // Copied by a process that ended before it could delete the file.
        if (row.filePath != row.leaving) return change { leave(row.id, video); true }
        // The app's own folder is where they stay now, or there is nothing left to move.
        if (!to.chosen || !video.isFile) return change { store.modify(row.id) { it.copy(leaving = null) }; true }
        val copying = Move(row.id).also { move = it }
        try {
            val subtitles = DownloadNames.subtitles(video.parentFile, video.nameWithoutExtension).map { it.second }
            val copy = to.copy(row.id, video, subtitles, folderOf(row), base = { names -> freeBase(row, names, to) }, going = { !copying.off && scope.isActive })
            var kept = false
            try {
                change {
                    if (copying.off || store.get(row.id)?.let { it.status == DownloadRow.DONE && it.filePath == row.filePath } != true) return@change
                    store.modify(row.id) { it.copy(filePath = copy, fileBase = to.nameOf(copy).substringBeforeLast('.')) }
                    kept = true
                    leave(row.id, video)
                }
            } finally {
                if (!kept) to.delete(copy, andFolder = inOwnFolder(row))
            }
            failedMoves.remove(row.id)
            return true
        } catch (e: IOException) {
            // Deleted meanwhile: nothing went wrong, and the row isn't found again.
            if (copying.off) return true
            log.info("Couldn't move download {} to its folder: {}", row.id, e.toString())
            if (e !is FolderNotReady) failedMoves.merge(row.id, 1, Int::plus)
            return false
        } finally {
            move = null
        }
    }

    /** Deletes [video], of which row [id] has its copy by now, with its subtitles; called under the lock. */
    private fun leave(id: Long, video: File) {
        deleteVideo(video)
        store.get(id)?.let(::dropEmptyFolders)
        store.modify(id) { it.copy(leaving = null) }
    }

    private fun deleteVideo(video: File) {
        video.delete()
        DownloadNames.subtitles(video.parentFile, video.nameWithoutExtension).forEach { (_, file) -> file.delete() }
    }

    /** Whether [row]'s folder is for its title alone, and not the one for the type. */
    private fun inOwnFolder(row: DownloadRow) = '/' in folderOf(row)

    /** [store].modify for a row that must exist: when it's gone (deleted meanwhile) the download ends as if cancelled. */
    private fun update(id: Long, change: (DownloadRow) -> DownloadRow): DownloadRow =
        store.modify(id, change) ?: throw CancellationException("Download $id was removed")

    private class TimedOut(what: String) : Exception() { override val message = "Timed out $what" }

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

    /** Downloads through one link, twice when the first attempt was cut off on its way. */
    private suspend fun tryLink(id: Long, t: Try, work: File): Outcome = coroutineScope {
        val engine = engine(t.link.type) ?: return@coroutineScope Outcome.Invalid("Can't download ${t.link.type} links")
        val verifier = t.link.verifier?.let { v -> launch { runCatching { v() } } }
        try {
            val result = attempt(id, engine, t, work)
            if (!result.retrySame || stopping) return@coroutineScope result
            log.info("Download {}: {} was cut off ({}); retrying once", id, t.link.source, result.message)
            attempt(id, engine, t, work)
        } finally {
            verifier?.cancel()
        }
    }

    private suspend fun attempt(id: Long, engine: DownloadEngine, t: Try, work: File): Outcome {
        live.remove(id)
        val (url, headers) = try {
            timed(resolveTimeoutMs, "preparing the link") { t.link.prepare() }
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
        var tooBig: Outcome? = null
        var stopTool = {}
        fun report(p: ToolProgress) {
            synchronized(gate) {
                if (!active) return
                live[id] = p
                val now = System.currentTimeMillis()
                if (now - lastSaved > 5_000) {
                    lastSaved = now
                    store.updateProgress(id, p.done, p.total)
                }
                publish()
                // One that can't fit would first fill the disk, and whatever else is on it would fail too. aria2c knows the size from
                // the start. yt-dlp guesses it, badly at first, so a stream may go on until there is little room; it takes its size
                // twice, for the fragments and for the video they are joined to.
                if (tooBig == null) space(work)?.let { room ->
                    val left = p.total - p.done
                    if (t.link.type == "VIDEO") {
                        if (left > room) tooBig = Outcome.NoSpace("$NO_SPACE: ${gigabytes(left)} to go, ${gigabytes(room)} free")
                    } else if (left * 2 > room && room < LITTLE_ROOM) tooBig = Outcome.NoSpace()
                    if (tooBig != null) stopTool()
                }
            }
        }
        try {
            return coroutineScope {
                val tool = async(start = CoroutineStart.LAZY) { engine.download(EngineRequest(url, headers, work, t.stem, connections()), ::report) }
                stopTool = { tool.cancel() }
                try {
                    tool.await()
                } catch (e: CancellationException) {
                    ensureActive()
                    tooBig ?: throw e
                }
            }
        } finally {
            synchronized(gate) { active = false }
        }
    }

    private fun gigabytes(bytes: Long) = "%.1f GB".format(Locale.ROOT, bytes / 1e9)

    /** Mirror downloads take only the picked link while it is offered (Cloudstream's "download mirror"); otherwise the profile's order. */
    private fun order(row: DownloadRow, ranked: List<Candidate>): List<Candidate> {
        if (row.mode != DownloadRow.MODE_MIRROR) return ranked
        val pinned = ranked.firstOrNull { it.source == row.pinnedSource && it.name == row.pinnedName && it.quality == row.pinnedQuality }
            ?: ranked.firstOrNull { it.source == row.pinnedSource && it.quality == row.pinnedQuality }
        return if (pinned != null) listOf(pinned) else ranked
    }

    /** Up to three subtitles in the preferred languages, as Cloudstream saves them: what follows the video's name ("English.srt") and the text. */
    private suspend fun fetchSubtitles(subs: List<SubtitleCandidate>): List<Pair<String, ByteArray>> {
        val fetched = mutableListOf<Pair<String, ByteArray>>()
        val used = mutableSetOf<String>()
        // The next ones make up for those that can't be had, up to a point: each that a dead host is asked for takes half a minute.
        for (sub in subs.filter { SubtitlePreference.preferredLanguage(it.lang) }.take(3 * MAX_SUBTITLES)) {
            if (fetched.size == MAX_SUBTITLES) break
            val (rawExt, bytes) = softly { timed(subtitleTimeoutMs, "fetching a subtitle") { sub.fetch() } } ?: continue
            // What a host in trouble may send as if it were the subtitle.
            if (bytes.isEmpty() || isPage(bytes)) continue
            // Only extensions that [DownloadNames.subtitles] finds again, so deleting a download never leaves one behind.
            val ext = rawExt.lowercase().takeIf { it in DownloadNames.SUBTITLE_EXTENSIONS } ?: continue
            val label = DownloadNames.truncateBytes(DownloadNames.sanitize(sub.lang).replace(' ', '_').replace('.', '_'), 40)
            var name = "$label.$ext"
            var n = 2
            while (!used.add(name)) name = "$label$n.$ext".also { n++ }
            fetched += name to bytes
        }
        return fetched
    }

    private suspend fun saveSubtitles(subtitles: List<Pair<String, ByteArray>>, video: File) = withContext(Dispatchers.IO) {
        for ((name, bytes) in subtitles) {
            runCatching { File(video.parentFile, "${video.nameWithoutExtension}.$name").writeBytes(bytes) }
                .onFailure { log.info("Couldn't save subtitle {}: {}", name, it.toString()) }
        }
    }

    private fun folderOf(row: DownloadRow): String = row.folder ?: DownloadNames.folder(row.type, row.title, row.episode != null || !row.episodeName.isNullOrBlank())

    private fun plainBase(row: DownloadRow) = DownloadNames.baseName(row.title, row.episodeName, row.season, row.episode)

    /**
     * The name (no extension) [row]'s video gets in [dir]: the plain one, or one with the row's id when a video there has
     * that already (two providers' copies of an episode, or a file kept when its row was removed) or another finished row
     * was called so, whose file may be back tomorrow (an unmounted disk).
     */
    private fun freeBase(row: DownloadRow, dir: File): String {
        val others = store.all().filter { it.id != row.id }.mapNotNull { it.filePath?.let(::File) }.filter { it.parentFile == dir }
            .mapTo(HashSet()) { it.nameWithoutExtension.lowercase() }
        return bases(row).first { it.lowercase() !in others && !DownloadNames.taken(dir, it) }
    }

    /** The same for [row]'s folder in [to], which has [names] in it. */
    private fun freeBase(row: DownloadRow, names: List<String>, to: FinishedFolder): String {
        val others = store.all().filter { it.id != row.id && folderOf(it) == folderOf(row) }.mapNotNull { it.filePath }.filter(to::owns)
            .mapTo(HashSet()) { to.nameOf(it).substringBeforeLast('.').lowercase() }
        return bases(row).first { it.lowercase() !in others && !DownloadNames.taken(names, it) }
    }

    private fun bases(row: DownloadRow): Sequence<String> {
        val plain = plainBase(row)
        return sequenceOf(plain, DownloadNames.withId(plain, row.id)) + generateSequence(2) { it + 1 }.map { "$plain [${row.id}-$it]" }
    }

    /** What the tools of an earlier server called an unfinished [row]'s files (before [DownloadNames.workDir]); null when it has none. */
    private fun oldBase(row: DownloadRow): String? = when {
        row.status == DownloadRow.DONE -> null
        row.fileBase != null -> row.fileBase
        // Older still: the name wasn't stored. A row with a link had started.
        else -> plainBase(row).takeIf { row.folder == null && row.linkSignature != null }
    }

    /** Takes over what an earlier server had of [row]: what can be continued goes on from [work], the rest goes. */
    private fun adoptPartials(row: DownloadRow, dir: File, work: File) {
        val base = oldBase(row) ?: return
        val old = DownloadNames.partialFiles(dir, base)
        row.linkSignature?.let { partials.adopt(old, work, stem(row, it)) }
        old.forEach { it.delete() }
        store.modify(row.id) { it.copy(fileBase = null) }
    }

    /** Deletes what [row] has on disk; called under the lock. A failure is logged, not thrown: the row's change must still be published. */
    private fun deleteFiles(row: DownloadRow) {
        try {
            move?.takeIf { it.id == row.id }?.off = true
            val location = row.filePath?.takeIf { elsewhere?.owns(it) == true }
            if (location != null) {
                elsewhere?.delete(location, andFolder = inOwnFolder(row))
                row.leaving?.let { deleteVideo(File(it)) }
                return dropEmptyFolders(row)
            }
            val video = row.filePath?.let(::File)
            val dir = if (video != null) video.parentFile?.takeIf { DownloadNames.isInside(root, video) } ?: return
                else DownloadNames.resolveInside(root, folderOf(row))
            if (video != null) deleteVideo(video)
            DownloadNames.workDir(dir, row.id).deleteRecursively()
            oldBase(row)?.let { DownloadNames.partialFiles(dir, it) }?.forEach { it.delete() }
            dropEmptyFolders(row)
        } catch (e: Exception) {
            log.warn("Couldn't delete the files of download {}", row.id, e)
        }
    }

    /** Removes [row]'s folders where nothing is left in them (deleting a folder that isn't empty does nothing), but never the type folder. */
    private fun dropEmptyFolders(row: DownloadRow) {
        val dir = runCatching { DownloadNames.resolveInside(root, folderOf(row)) }.getOrNull() ?: return
        DownloadNames.workDir(dir, row.id).delete()
        if (dir.parentFile != root.canonicalFile) dir.delete()
    }

    // ---- state for the UI ---------------------------------------------------------------------------------------

    private fun dto(r: DownloadRow): DownloadDto {
        val status = statusOf(r)
        val p = live[r.id]?.takeIf { status == DownloadRow.DOWNLOADING }
        return DownloadDto(
            id = r.id, provider = r.provider, url = r.url, data = r.data, title = r.title, poster = r.poster, type = r.type,
            season = r.season, episode = r.episode, episodeName = r.episodeName, dub = r.dub, mode = r.mode, status = status,
            source = r.linkSource ?: r.pinnedSource, quality = (r.linkQuality ?: r.pinnedQuality)?.let(Mapper::qualityLabel),
            bytesDone = p?.done ?: r.bytesDone, bytesTotal = p?.total ?: r.bytesTotal, speed = p?.speed ?: 0, eta = p?.eta,
            error = r.error ?: held.takeIf { status == DownloadRow.PENDING }, fileName = r.filePath?.let { if (elsewhere?.owns(it) == true) elsewhere.nameOf(it) else File(it).name },
            // A row that finished after the look isn't among those it is about.
            missing = status == DownloadRow.DONE && r.id in files.gone && r.updated < files.at,
            position = r.position, created = r.created, updated = r.updated,
        )
    }

    /** Looks which finished downloads are still on disk, for [DownloadDto.missing]. Called whenever a client opens the list. */
    fun checkFiles() {
        val now = System.currentTimeMillis()
        val last = lastFileCheck.get()
        if (now - last < FILE_CHECK_MS || !lastFileCheck.compareAndSet(last, now)) return
        scope.launch(Dispatchers.IO) {
            files = FileCheck(now, store.all().filter { it.status == DownloadRow.DONE && fileOf(it) == null }.mapTo(HashSet()) { it.id })
            publish(force = true)
        }
        mover.trySend(Unit)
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
            if (!force) {
                // Progress is all that changed since the last state change, so the rows needn't be read again.
                _items.value = _items.value.map { d ->
                    val p = live[d.id]?.takeIf { d.status == DownloadRow.DOWNLOADING } ?: return@map d
                    d.copy(bytesDone = p.done, bytesTotal = p.total, speed = p.speed, eta = p.eta)
                }
                return
            }
            val rows = store.all()
            nsfwIds = rows.filter { it.nsfw }.mapTo(HashSet()) { it.id }
            // Before the items, so that whoever keeps the process alive for the queue never sees nothing to do between the two.
            _moving.value = if (elsewhere?.chosen == true) rows.count { it.leaving != null && it.status == DownloadRow.DONE && it.id !in stuck } else 0
            _items.value = rows.map(::dto)
        }
    }

    companion object {
        const val MAX_SUBTITLES = 3
        private const val MOVE_TRIES = 3
        private const val NO_SPACE = "Not enough disk space"
        /** With less than this left on the disk nothing new starts: a full one breaks more than the downloads. */
        private const val MIN_FREE = 100L shl 20
        /** What a stream that won't fit leaves free when it is stopped. */
        private const val LITTLE_ROOM = 50L shl 20
        private const val FILE_CHECK_MS = 5_000L
        /** What a failed link must have got since its links were last loaded to be worth loading them again for. */
        private const val WORTH_RELOADING = 1L shl 20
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
