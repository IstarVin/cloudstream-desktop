package desktop.download

import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/**
 * The aria2c/yt-dlp processes this server has running, kept in a small file (`pid startMillis` per line) so that after a
 * crash or SIGKILL, which leaves the tools running, the next start can stop them before a second tool writes to the same
 * partial file. A pid alone is never trusted: the process is killed only when its start time still matches the record,
 * so a reused pid or the user's own aria2c is left alone. Unset [file] (tests, CLI modes) records nothing.
 */
object ToolLedger {
    private val log = LoggerFactory.getLogger(ToolLedger::class.java)

    private val lock = Any()
    private val running = HashMap<Long, Long>()

    /** Outside the downloads folder: it is server state, not something to show or sync. */
    @Volatile var file: File? = null
        set(value) = synchronized(lock) { field = value; inherited = null }

    /**
     * What an earlier server left in the file, until [reapOrphans] has dealt with it. The first tool can be recorded
     * before that (looking up the tools' versions runs them), and must not write these records away. Null until read.
     */
    private var inherited: Map<Long, Long>? = null

    /** What [track] last saw below each recorded tool (child pid to start time); those are in [running] too. */
    private val children = HashMap<Long, Map<Long, Long>>()

    private fun startOf(handle: ProcessHandle): Long? = handle.info().startInstant().map { it.toEpochMilli() }.orElse(null)

    /** Records [process] (when its start time can be read, since without it a record could never be verified). */
    fun add(process: Process) {
        val start = startOf(process.toHandle()) ?: return
        synchronized(lock) {
            running[process.pid()] = start
            write()
        }
    }

    /**
     * Records [process]'s current descendants too (yt-dlp's ffmpeg): if the tool itself dies in a crash its child is
     * re-parented and keeps running, and only its own record could find it. Writes only when the set changed; does nothing
     * once [process] is [remove]d, so a late tick can't bring records back.
     */
    fun track(process: Process) {
        val kids = runCatching { process.toHandle().descendants().toList() }.getOrDefault(emptyList())
            .mapNotNull { h -> startOf(h)?.let { h.pid() to it } }.toMap()
        synchronized(lock) {
            if (process.pid() !in running) return
            val before = children[process.pid()].orEmpty()
            if (before == kids) return
            before.keys.forEach { running.remove(it) }
            running.putAll(kids)
            children[process.pid()] = kids
            write()
        }
    }

    /** Forgets [process] and the descendants [track] recorded for it. */
    fun remove(process: Process) {
        synchronized(lock) {
            val kids = children.remove(process.pid()).orEmpty()
            kids.keys.forEach { running.remove(it) }
            if (running.remove(process.pid()) != null || kids.isNotEmpty()) write()
        }
    }

    /** The pid and start time of each process [f] lists; a corrupt file or line is ignored. */
    private fun read(f: File): Map<Long, Long> = runCatching {
        f.takeIf { it.isFile }?.readLines().orEmpty().mapNotNull { line ->
            val parts = line.trim().split(' ')
            val pid = parts.getOrNull(0)?.toLongOrNull()
            val start = parts.getOrNull(1)?.toLongOrNull()
            if (parts.size == 2 && pid != null && start != null) pid to start else null
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun write() {
        val f = file ?: return
        runCatching {
            val all = (inherited ?: read(f).also { inherited = it }) + running
            if (all.isEmpty()) { f.delete(); return }
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(all.entries.joinToString("") { "${it.key} ${it.value}\n" })
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.onFailure { log.warn("Couldn't record the running download tools: {}", it.toString()) }
    }

    /**
     * Stops what the file lists, each with its descendants (yt-dlp runs ffmpeg), when the pid is alive and started at the
     * recorded time; then forgets them. Returns how many processes were stopped.
     */
    fun reapOrphans(): Int {
        val f = file ?: return 0
        val records = read(f)
        val mine = ProcessHandle.current().pid()
        val victims = records.filter { (pid, start) ->
            pid != mine && synchronized(lock) { pid !in running } &&
                ProcessHandle.of(pid).map { it.isAlive && startOf(it) == start }.orElse(false)
        }.mapNotNull { (pid, _) -> ProcessHandle.of(pid).orElse(null) }
        for (h in victims) {
            log.warn("Stopping download tool {} left running by an earlier server", h.pid())
            val all = runCatching { h.descendants().toList() }.getOrDefault(emptyList()) + h
            all.forEach { it.destroy() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (all.any { it.isAlive } && System.nanoTime() < deadline) Thread.sleep(50)
            all.filter { it.isAlive }.forEach { it.destroyForcibly() }
        }
        // Rewrites the file with what this process runs, so stale records never survive.
        synchronized(lock) { inherited = emptyMap(); write() }
        return victims.size
    }
}
