package desktop

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `android.os.Handler` the way plugins drive a WebView with it. */
class HandlerShimTest {
    @Test
    fun postsRunOnTheMainThreadInOrder() = runBlocking {
        val main = Handler(Looper.getMainLooper())
        val ran = CopyOnWriteArrayList<String>()
        val done = CompletableDeferred<Unit>()
        val removed = Runnable { ran += "removed" }

        assertNull(Looper.myLooper(), "this thread has no loop")
        main.postDelayed({
            ran += "later"
            done.complete(Unit)
        }, 100)
        main.postDelayed(removed, 20)
        main.removeCallbacks(removed)
        main.post { error("a failing task doesn't take the thread down") }
        main.post { ran += "now on ${Thread.currentThread().name}, ${Looper.myLooper() === Looper.getMainLooper()}" }

        withTimeout(10_000) { done.await() }
        assertEquals(listOf("now on main, true", "later"), ran)
    }
}
