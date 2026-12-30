package desktop.device.download

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * How the downloads share a device that may be a slow TV box. Each would otherwise take as much as if it were alone, and [playing] says
 * that a video is on the screen, which comes first: they then fetch one thing at a time between them.
 */
class Turns(private val playing: () -> Boolean = { false }) {
    private val one = Mutex()
    private val joining = Mutex()
    private val segments = ConcurrentHashMap<Int, Semaphore>()

    /** Runs [block], which fetches a few megabytes at most, so that nobody waits long for the next turn. */
    suspend fun <T> transfer(block: suspend () -> T): T = if (playing()) one.withLock { block() } else block()

    /**
     * A [transfer] of a segment, of which all downloads together have as many under way as one may have [connections]: one that is
     * encrypted is whole in memory while the proxy decrypts it.
     */
    suspend fun <T> segment(connections: Int, block: suspend () -> T): T =
        segments.computeIfAbsent(connections.coerceIn(LEAST, MOST)) { Semaphore(it) }.withPermit { transfer(block) }

    /** Runs [block], which reads and writes a whole video, when no other one does. */
    suspend fun <T> join(block: suspend () -> T): T = joining.withLock { block() }

    internal companion object {
        /** One each for the downloads that run together by default, and one more. */
        const val LEAST = 4
        const val MOST = 16
    }
}
