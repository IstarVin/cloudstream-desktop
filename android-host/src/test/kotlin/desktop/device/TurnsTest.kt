package desktop.device

import desktop.device.download.Turns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

class TurnsTest {
    @Volatile private var playing = false
    private val turns = Turns { playing }

    /** How many of [count] ran at the same time at most. */
    private fun together(count: Int, run: suspend (suspend () -> Unit) -> Unit): Int {
        val now = AtomicInteger()
        val most = AtomicInteger()
        runBlocking(Dispatchers.Default) {
            repeat(count) {
                launch {
                    run {
                        most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
                        delay(100)
                        now.decrementAndGet()
                    }
                }
            }
        }
        return most.get()
    }

    @Test fun downloadsShareTheConnectionsOneMayHave() {
        assertEquals(6, together(12) { turns.segment(6, it) })
        assertEquals(4, together(12) { turns.segment(1, it) }, "one each for those that run together")
        assertEquals(12, together(12) { turns.transfer(it) }, "a file takes no memory to speak of")
    }

    @Test fun whileAVideoPlaysTheyTakeTurns() {
        playing = true
        assertEquals(1, together(5) { turns.transfer(it) })
        assertEquals(1, together(5) { turns.segment(4, it) })
    }

    @Test fun whileAVideoPlaysTheLongWorkRests() {
        var rests = 0
        fun work() = turns.pace { rests++ }.let { pace -> repeat(3) { pace(); pace(); Thread.sleep(Turns.WORK_MS + 10) }; pace() }
        work()
        assertEquals(0, rests)
        playing = true
        work()
        assertEquals(3, rests, "once after each bit of work")
    }

    @Test fun oneVideoIsPutTogetherAtATime() {
        assertEquals(1, together(4) { turns.join(it) })
    }
}
