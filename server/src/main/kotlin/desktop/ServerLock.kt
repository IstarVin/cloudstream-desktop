package desktop

import org.slf4j.LoggerFactory
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption

/**
 * The claim one server has on its data directory: a second one would stop the first one's download tools as orphans
 * ([desktop.download.ToolLedger]) and reset its running rows. The operating system drops the lock when the process ends,
 * however it ends. Keep a reference for as long as it should hold: a collected channel is closed, which releases it.
 * [channel] is null where the file system can't lock.
 */
class ServerLock private constructor(private val channel: FileChannel?) : Closeable {
    override fun close() { channel?.close() }

    companion object {
        private val log = LoggerFactory.getLogger(ServerLock::class.java)

        /** Locks [file], waiting up to [waitMs] for a server that is still shutting down; null when it stays taken. */
        fun acquire(file: File, waitMs: Long = 12_000): ServerLock? {
            var channel: FileChannel? = null
            try {
                channel = FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
                val deadline = System.nanoTime() + waitMs * 1_000_000
                var waiting = false
                while (!tryLock(channel)) {
                    if (System.nanoTime() >= deadline) return null.also { channel.close() }
                    if (!waiting) log.info("Another server is using {}; waiting for it to stop", file.parent)
                    waiting = true
                    Thread.sleep(200)
                }
                return ServerLock(channel)
            } catch (e: IOException) {
                log.warn("Can't lock {}; make sure only one server uses this data directory: {}", file, e.toString())
                runCatching { channel?.close() }
                return ServerLock(null)
            }
        }

        private fun tryLock(channel: FileChannel): Boolean = try {
            channel.tryLock() != null
        } catch (_: OverlappingFileLockException) {
            false // held by this same process
        }
    }
}
