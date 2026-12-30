package desktop.sync

import desktop.api.SyncBackupDto
import desktop.api.SyncStatusDto
import desktop.auth.Secrets
import desktop.db.Database
import desktop.db.DatabaseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.slf4j.LoggerFactory
import java.io.File

/** Where a host keeps what this server signs in to the hub with. */
interface HubAccessStore {
    /** Set from outside, say by environment variables, so it can't be changed here. */
    val fixed: Boolean
    fun load(): HubAccess?
    /** Null to forget it. */
    fun save(access: HubAccess?)
}

/** When a [SyncService] exchanges with the hub, in milliseconds. */
class SyncTiming(
    /** After the last change. */
    val settle: Long = 5_000,
    /** Between positions while something plays. */
    val playing: Long = 30_000,
    /** After the last position, when it seems to have been paused or stopped. Players save every 5 seconds. */
    val quiet: Long = 8_000,
    /** Between looks for the changes of others, as long as a client asked for something shared in the last [inUse]. */
    val every: Long = 60_000,
    val inUse: Long = 5 * 60_000,
    /** A client that asks gets what is here if the last exchange was this recent; otherwise it waits for one, up to [wait]. */
    val fresh: Long = 20_000,
    val wait: Long = 1_500,
    /** For everything there is to be known, before putting this server's data together with others'. */
    val ready: Long = 60_000,
    val retry: Long = 60_000,
    val retryMax: Long = 15 * 60_000,
)

/**
 * Keeps this server's part of what is shared in step with the hub, see docs/SYNC.md. Everything works on what is stored here;
 * without the hub, changes wait in the [journal].
 */
class SyncService(
    private val scope: CoroutineScope,
    private val db: Database,
    private val journal: SyncJournal,
    private val parts: List<SyncPart>,
    private val accessStore: HubAccessStore,
    private val serverName: String,
    private val backupDir: File,
    private val timing: SyncTiming = SyncTiming(),
    private val connect: (HubAccess) -> HubClient = { HubClient(it, serverName) },
) {
    private val log = LoggerFactory.getLogger(SyncService::class.java)
    /** One exchange with the hub, or one change to being part of it, at a time. */
    private val mutex = Mutex()

    @Volatile private var access: HubAccess? = null
    @Volatile private var hubCounts: Map<String, Int>? = null
    @Volatile private var error: String? = null
    @Volatile private var lastSync = 0L
    /** The clocks were compared since this process started, so times can be trusted enough to send them. */
    @Volatile private var contacted = false

    // ---- when to exchange ----------------------------------------------------------------------------------------

    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var lastUsed = 0L
    /** When the first change since the last exchange was noted, and the last one; 0 for none. */
    @Volatile private var firstMark = 0L
    @Volatile private var lastMark = 0L
    /** Something other than a position changed. Positions change every few seconds while something plays. */
    @Volatile private var notable = false
    private var failures = 0
    private var retryAt = 0L
    @Volatile private var running: Job? = null

    init {
        journal.onMarked = { kind ->
            val now = System.currentTimeMillis()
            if (firstMark == 0L) firstMark = now
            lastMark = now
            if (kind != SyncKind.POSITION) notable = true
            wake.trySend(Unit)
        }
    }

    private val joined get() = access != null && journal.active

    /** Begins exchanging, if this server has a hub. */
    fun start() {
        access = accessStore.load()
        // Another hub was put in the environment, or none: what is known is about a hub that is gone.
        if (journal.state(HUB) != access?.url) {
            journal.end()
            journal.setState(HUB, access?.url)
            journal.setState(ASK, null)
        }
        if (journal.pending() > 0) journal.onMarked(SyncKind.HISTORY)
        scope.launch {
            while (true) {
                val wait = nextAt() - System.currentTimeMillis()
                if (wait > 0) {
                    withTimeoutOrNull(wait) { wake.receive() }
                    continue
                }
                exchange()
            }
        }
    }

    private fun nextAt(): Long {
        if (access == null || (!joined && hubCounts != null)) return Long.MAX_VALUE / 2
        val marked = when {
            firstMark == 0L -> Long.MAX_VALUE / 2
            notable -> lastMark + timing.settle
            // While something plays, now and then; soon after it was paused or stopped, when no more positions come.
            else -> minOf(firstMark + timing.playing, lastMark + timing.quiet)
        }
        val asked = if (System.currentTimeMillis() - lastUsed < timing.inUse || !contacted) lastSync + timing.every else Long.MAX_VALUE / 2
        return maxOf(minOf(marked, asked), retryAt)
    }

    /**
     * Someone is about to look at what is shared. Asks the hub when that was a while ago, and waits a moment for the answer;
     * a slow or missing hub doesn't hold anyone up.
     */
    suspend fun fresh() {
        lastUsed = System.currentTimeMillis()
        wake.trySend(Unit)
        if (!joined || error != null || lastUsed - lastSync < timing.fresh) return
        val job = running?.takeIf { it.isActive } ?: scope.launch { exchange() }.also { running = it }
        withTimeoutOrNull(timing.wait) { job.join() }
    }

    /** Sends what waits at once, for a host whose process may not live until it would be sent. */
    suspend fun flush() {
        if (joined && journal.pending() > 0) exchange()
    }

    /** Exchanges now; true when that worked. */
    suspend fun exchange(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val access = access ?: return@withLock false
            try {
                val hub = connect(access)
                if (journal.active) exchangeLocked(hub) else lookLocked(hub)
                error = null
                failures = 0
                retryAt = 0
                lastSync = System.currentTimeMillis()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (error == null) log.warn("Couldn't sync: {}", e.message)
                journal.reload()
                // What waits was taken off the schedule when this exchange began.
                if (firstMark == 0L && journal.active && journal.pending() > 0) journal.onMarked(SyncKind.HISTORY)
                error = e.message ?: e.javaClass.simpleName
                retryAt = System.currentTimeMillis() + minOf(timing.retry shl failures.coerceAtMost(4), timing.retryMax)
                failures++
                false
            }
        }
    }

    // ---- the exchange --------------------------------------------------------------------------------------------

    private fun kinds(): Set<String> = parts.flatMapTo(sortedSetOf()) { it.kinds }
    private fun part(kind: String): SyncPart? = parts.firstOrNull { kind in it.kinds }

    private fun compareClocks(before: Long, hubNow: Long) {
        val ahead = hubNow - (before + System.currentTimeMillis()) / 2
        // Less is only how long the request took.
        journal.offset = if (ahead in -1000..1000) 0 else ahead
        contacted = true
    }

    private suspend fun status(hub: HubClient): HubClient.Status {
        val before = System.currentTimeMillis()
        return hub.status().also { compareClocks(before, it.now); hubCounts = it.counts }
    }

    private suspend fun exchangeLocked(hub: HubClient) {
        joinNewKinds(hub)
        firstMark = 0
        notable = false
        var sending = contacted
        while (true) {
            val generation = checkNotNull(journal.state(SyncJournal.GENERATION))
            val since = journal.state(SyncJournal.SINCE)?.toLong() ?: 0
            val batch = if (sending) nextBatch() else Batch(emptyList(), more = true)
            val before = System.currentTimeMillis()
            val answer = hub.sync(generation, since, batch.changes)
            compareClocks(before, answer.now)
            if (answer.replaced) return replacedElsewhere(hub)
            val applied = db.transaction {
                val kinds = answer.changes.filter(::take).mapTo(HashSet()) { it.kind }
                batch.changes.forEach { journal.sent(it.kind, it.key, it.changed) }
                journal.setState(SyncJournal.SINCE, answer.seq.toString())
                kinds
            }
            tellApplied(applied)
            if (!answer.more && !batch.more) return
            sending = true
        }
    }

    private class Batch(val changes: List<Change>, val more: Boolean)

    private fun nextBatch(): Batch = db.transaction {
        val changes = ArrayList<Change>()
        var bytes = 0
        val entries = journal.dirty(BATCH_ITEMS + 1)
        for (e in entries) {
            if (changes.size == BATCH_ITEMS) return@transaction Batch(changes, more = true)
            // Not shared at the moment. It stays noted in case it is again.
            val part = part(e.kind) ?: continue
            val value = if (e.deleted) null else part.value(e.kind, e.key)
            // Gone without a note, or more than the hub takes: there is nothing to send.
            if ((!e.deleted && value == null) || e.key.length + (value?.length ?: 0) > ITEM_CHARS) {
                if (value != null) log.warn("Not shared, because it is too large: {} {}", e.kind, e.key.take(100))
                journal.sent(e.kind, e.key, e.changed)
                continue
            }
            val size = size(e.key, value)
            if (changes.isNotEmpty() && bytes + size > BATCH_BYTES) return@transaction Batch(changes, more = true)
            bytes += size
            changes += Change(e.kind, e.key, value, e.changed)
        }
        Batch(changes, more = false)
    }

    /** About what it takes as JSON, on the safe side: quotes in the value are escaped. */
    private fun size(key: String, value: String?): Int =
        listOf(key, value.orEmpty()).sumOf { s -> s.encodeToByteArray().size + s.count { it == '"' || it == '\\' } } + 100

    /** Puts [change] in place, unless what was changed here and not sent yet is newer. */
    private fun take(change: Change): Boolean {
        val part = part(change.kind) ?: return false
        val own = journal.entry(change.kind, change.key)
        if (own != null && own.dirty && own.changed > change.changed) return false
        applySafely(part, change)
        journal.record(change)
        return true
    }

    /** One thing this version can't read must not keep everything else from coming. */
    private fun applySafely(part: SyncPart, change: Change) {
        try {
            part.apply(change, journal)
        } catch (e: DatabaseException) {
            throw e
        } catch (e: RuntimeException) {
            log.warn("Can't use what the hub has for {} {}: {}", change.kind, change.key.take(100), e.message)
        }
    }

    private fun tellApplied(kinds: Set<String>) {
        if (kinds.isNotEmpty()) parts.forEach { p -> p.kinds.intersect(kinds).takeIf { it.isNotEmpty() }?.let(p::applied) }
    }

    private suspend fun download(hub: HubClient, generation: String): Pair<List<Change>, Long> {
        val all = ArrayList<Change>()
        var since = 0L
        while (true) {
            val before = System.currentTimeMillis()
            val answer = hub.sync(generation, since, emptyList())
            compareClocks(before, answer.now)
            if (answer.replaced) throw HubFailure("The hub's data was replaced meanwhile. Try again.")
            all += answer.changes
            since = answer.seq
            if (!answer.more) return all to since
        }
    }

    /** An update of this server, or a setting, made it share more than before: those kinds are merged as if joining with them. */
    private suspend fun joinNewKinds(hub: HubClient) {
        val now = kinds()
        val before = journal.state(SyncJournal.KINDS)?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
        if (now == before) return
        ready()
        val new = now - before
        // Its data was replaced: the exchange that follows takes all of it.
        val generation = status(hub).generation
        if (generation != journal.state(SyncJournal.GENERATION)) return
        val all = if (new.isEmpty()) emptyList() else download(hub, generation).first.filter { it.kind in new }
        db.transaction {
            journal.forget(before - now)
            journal.forget(new)
            mergeLocked(all, new, prefer = emptySet())
            journal.setState(SyncJournal.KINDS, now.joinToString(","))
        }
        tellApplied(new)
    }

    // ---- joining and leaving -------------------------------------------------------------------------------------

    /** Not joined yet: fills an empty hub, or sees what it has, so that somebody can choose. */
    private suspend fun lookLocked(hub: HubClient) {
        ready()
        val status = status(hub)
        if (status.counts.isEmpty() && journal.state(ASK) == null) fill(hub, status)
    }

    /** Connects to a hub. An empty one gets this server's data; with any other, [join] decides. */
    suspend fun connect(url: String, key: String) {
        require(!accessStore.fixed) { "The hub is set by CLOUDSTREAM_SYNC_URL on the server" }
        val access = HubAccess.of(url, key, accessStore.load()?.serverId ?: Secrets.random(16))
        // Before letting go of the hub there may be.
        connect(access).status()
        mutex.withLock {
            accessStore.save(access)
            forgetHub()
            journal.setState(HUB, access.url)
            this.access = access
        }
        if (!exchange()) throw HubFailure(error ?: "Couldn't sync")
    }

    private fun forgetHub() {
        journal.end()
        journal.setState(ASK, null)
        hubCounts = null
        error = null
        lastSync = 0
        firstMark = 0
        failures = 0
        retryAt = 0
    }

    /** Stops sharing. What is here stays here. */
    suspend fun disconnect() = mutex.withLock {
        require(!accessStore.fixed) { "The hub is set by CLOUDSTREAM_SYNC_URL on the server" }
        forgetHub()
        accessStore.save(null)
        access = null
        journal.setState(HUB, null)
    }

    /**
     * Becomes part of a hub that has data already: with [merge] both together, otherwise the hub's in place of what is here.
     * When merging, what is here wins for the kinds in [prefer] where nobody knows which is newer.
     */
    suspend fun join(merge: Boolean, prefer: Set<String> = emptySet()) = change("joining the hub") { hub ->
        require(!journal.active) { "This server is part of the hub already" }
        val status = status(hub)
        val (all, since) = download(hub, status.generation)
        if (merge) {
            backup("merge")
            db.transaction {
                begin(status.generation, since)
                mergeLocked(all, kinds(), prefer)
            }
            tellApplied(kinds())
            exchangeLocked(hub)
        } else {
            takeOver(all, status.generation, since, "join")
        }
    }

    /** Puts this server's data in place of the hub's, and with that, of every other server's. */
    suspend fun replaceHub() = change("replacing the hub's data") { hub ->
        fill(hub, status(hub))
    }

    private suspend fun change(what: String, block: suspend (HubClient) -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val access = requireNotNull(access) { "This server isn't connected to a hub" }
            try {
                ready()
                block(connect(access))
                error = null
                lastSync = System.currentTimeMillis()
            } catch (e: Exception) {
                journal.reload()
                if (e !is IllegalArgumentException && e !is CancellationException) log.warn("Failed {}: {}", what, e.message)
                throw e
            }
        }
    }

    private fun begin(generation: String, since: Long) {
        journal.begin(generation, since)
        journal.setState(SyncJournal.KINDS, kinds().joinToString(","))
        journal.setState(ASK, null)
    }

    /** Puts [theirs] and what is here of [kinds] together, within a transaction. */
    private fun mergeLocked(theirs: List<Change>, kinds: Set<String>, prefer: Set<String>) {
        val hub = theirs.associateBy { it.kind to it.key }
        parts.forEach { p -> p.merging(theirs.filter { it.kind in p.kinds }) }
        for (item in all().filter { it.kind in kinds }) {
            val known = hub[item.kind to item.key]
            // Without a time the hub's stays, but what it once deleted doesn't delete what is here.
            val changed = item.changed ?: if (known?.value != null && item.kind !in prefer) continue else maxOf(journal.hubNow(), (known?.changed ?: 0) + 1)
            if (known == null || changed > known.changed) journal.record(Change(item.kind, item.key, item.value, changed), dirty = true)
        }
        theirs.forEach(::take)
        if (journal.pending() > 0) journal.onMarked(SyncKind.HISTORY)
    }

    private fun clear(coming: List<Change>) = parts.forEach { p -> p.clear(coming.filter { it.kind in p.kinds }) }

    private fun takeOver(all: List<Change>, generation: String, since: Long, reason: String) {
        backup(reason)
        db.transaction {
            clear(all)
            begin(generation, since)
            all.forEach(::take)
        }
        tellApplied(kinds())
        log.info("Took over {} items from the hub", all.size)
    }

    /** Another server put its data in place of the hub's. */
    private suspend fun replacedElsewhere(hub: HubClient) {
        ready()
        val status = status(hub)
        if (status.counts.isEmpty() && all().isEmpty()) return db.transaction { begin(status.generation, status.seq) }
        if (status.counts.isEmpty()) {
            // Or it was set up again. Taking over nothing would delete everything here, so somebody has to say what they want.
            journal.end()
            journal.setState(ASK, "emptied")
            log.warn("The hub is empty now. Sync is paused until somebody chooses what to do in Settings")
            return
        }
        val (all, since) = download(hub, status.generation)
        takeOver(all, status.generation, since, "replaced")
    }

    /** Makes this server's data the hub's. */
    private suspend fun fill(hub: HubClient, status: HubClient.Status) {
        val items = all()
        // Two empty ones already agree. Replacing nothing by nothing would only look to the others as if the hub had been emptied.
        if (items.isEmpty() && status.counts.isEmpty()) return db.transaction { begin(status.generation, status.seq) }
        val now = journal.hubNow()
        val changes = items.map { Change(it.kind, it.key, it.value, minOf(it.changed ?: now, now)) }.filter { it.key.length + it.value!!.length <= ITEM_CHARS }
        val batches = ArrayList<List<Change>>()
        var batch = ArrayList<Change>()
        var bytes = 0
        for (c in changes) {
            val size = size(c.key, c.value)
            if (batch.isNotEmpty() && (batch.size == BATCH_ITEMS || bytes + size > BATCH_BYTES)) {
                batches += batch
                batch = ArrayList()
                bytes = 0
            }
            batch += c
            bytes += size
        }
        batches += batch
        val upload = Secrets.random(16)
        val answers = batches.mapIndexed { i, b -> hub.replace(status.generation, upload, first = i == 0, last = i == batches.lastIndex, b) }
        db.transaction {
            begin(answers.last().generation, answers.last().seq)
            changes.forEach { journal.record(it) }
            // What was changed while it was on its way.
            val sent = items.associateBy { it.kind to it.key }
            val current = all().associateBy { it.kind to it.key }
            for ((id, item) in current) if (sent[id]?.value != item.value) journal.mark(item.kind, item.key)
            for ((id, item) in sent) if (id !in current) journal.mark(item.kind, item.key, deleted = true)
        }
        hubCounts = changes.groupingBy { it.kind }.eachCount()
        log.info("Filled the hub with {} items", changes.size)
    }

    // ---- backups -------------------------------------------------------------------------------------------------

    @Serializable
    private data class Backup(val at: Long, val reason: String, val items: List<Change>)

    /** Waits until the parts know everything there is, as while plugins still load. Not forever: one of them may hang. */
    private suspend fun ready() {
        withTimeoutOrNull(timing.ready) { parts.forEach { it.ready() } }
    }

    private fun all(): List<LocalItem> = db.transaction { parts.flatMap(SyncPart::all) }

    /** Saves everything shared as it is here, before something is put in its place. */
    private fun backup(reason: String) {
        val at = System.currentTimeMillis()
        val backup = Backup(at, reason, all().map { Change(it.kind, it.key, it.value, it.changed ?: 0) })
        if (backup.items.isEmpty()) return
        backupDir.mkdirs()
        val file = File(backupDir, "$at.json")
        file.createNewFile()
        // It can hold the logins plugins keep. Where a file system doesn't know owners, its folder is what protects it.
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.writeText(syncJson.encodeToString(backup))
        backups().drop(KEEP_BACKUPS).forEach { File(backupDir, "${it.id}.json").delete() }
    }

    private fun read(file: File): Backup? = runCatching { syncJson.decodeFromString<Backup>(file.readText()) }.getOrNull()

    /** The newest first. */
    private fun backups(): List<SyncBackupDto> = backupDir.listFiles { f -> f.name.matches(BACKUP) }.orEmpty().sortedByDescending { it.name }
        .mapNotNull { f -> read(f)?.let { b -> SyncBackupDto(f.nameWithoutExtension, b.at, b.reason, b.items.groupingBy { it.kind }.eachCount()) } }

    /** Puts what was saved in a backup back in place and leaves the hub, whose data would only replace it again. */
    suspend fun restore(id: String) = withContext(Dispatchers.IO) {
        val backup = requireNotNull("$id.json".takeIf { it.matches(BACKUP) }?.let { File(backupDir, it) }?.takeIf(File::exists)?.let(::read)) { "There is no such backup" }
        if (access != null && !accessStore.fixed) disconnect()
        mutex.withLock {
            ready()
            if (journal.active) {
                // The hub can't be left when it is set from outside, so it only pauses.
                journal.end()
                journal.setState(ASK, "restored")
            }
            backup("restore")
            db.transaction {
                clear(backup.items)
                backup.items.forEach { c -> part(c.kind)?.let { applySafely(it, c) } }
            }
            tellApplied(kinds())
        }
    }

    // ---- for the API ---------------------------------------------------------------------------------------------

    suspend fun describe(): SyncStatusDto = withContext(Dispatchers.IO) {
        SyncStatusDto(
            state = when { access == null -> "off"; journal.active -> "joined"; else -> "choose" },
            url = access?.url.orEmpty(),
            fixed = accessStore.fixed,
            lastSync = lastSync,
            error = error,
            pending = if (journal.active) journal.pending() else 0,
            hub = hubCounts,
            local = all().groupingBy { it.kind }.eachCount(),
            paused = journal.state(ASK),
            backups = backups(),
        )
    }

    private companion object {
        /** In the journal's state: the hub what it knows is about, and why joining has to wait for somebody's choice. */
        const val HUB = "hub"
        const val ASK = "ask"
        val BACKUP = Regex("""\d+\.json""")
        const val KEEP_BACKUPS = 5

        /** Below what the hub takes: 1 MB a request, 256,000 characters an item. */
        const val BATCH_ITEMS = 400
        const val BATCH_BYTES = 700_000
        const val ITEM_CHARS = 250_000
    }
}
