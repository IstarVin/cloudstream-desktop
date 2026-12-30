package desktop.plugins

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore

/**
 * Lets [atOnce] pieces of work go at a time, for a device that would choke on all of them. One that takes longer than [mostMs] goes on,
 * but no longer keeps the next from starting: it most likely waits for a site that doesn't answer, and a few of those must not hold up
 * everything behind them.
 */
class Slots(atOnce: Int, private val mostMs: Long) {
    private val free = Semaphore(atOnce)

    suspend fun <T> use(block: suspend () -> T): T = coroutineScope {
        free.acquire()
        // Its end gives the slot back, once, whichever comes first: the time, the work's end or a cancellation.
        val slot = launch { delay(mostMs) }
        slot.invokeOnCompletion { free.release() }
        try { block() } finally { slot.cancel() }
    }
}
