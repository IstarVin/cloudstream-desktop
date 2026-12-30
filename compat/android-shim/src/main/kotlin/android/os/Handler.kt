package android.os

import android.util.Log
import desktop.compat.DesktopMain
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext

/**
 * The part of Android's Handler that posts Runnables, which plugins use to drive a WebView from the main thread.
 * Messages (`sendMessage`, `handleMessage`) aren't emulated.
 */
open class Handler(private val looper: Looper) {
    /** Posted and not yet run or removed. */
    private val pending = ConcurrentHashMap.newKeySet<Post>()

    private class Post(val callback: Runnable)

    fun getLooper(): Looper = looper

    fun post(r: Runnable): Boolean {
        run(add(r))
        return true
    }

    fun postDelayed(r: Runnable, delayMillis: Long): Boolean {
        val post = add(r)
        timer.schedule({ run(post) }, delayMillis.coerceAtLeast(0), TimeUnit.MILLISECONDS)
        return true
    }

    fun removeCallbacks(r: Runnable) {
        pending.removeIf { it.callback === r }
    }

    /** Posts carry no tokens here, so only null, which removes everything, finds anything to remove. */
    fun removeCallbacksAndMessages(token: Any?) {
        if (token == null) pending.clear()
    }

    private fun add(r: Runnable) = Post(r).also { pending.add(it) }

    private fun run(post: Post) = DesktopMain.dispatch(EmptyCoroutineContext, Runnable {
        if (pending.remove(post)) {
            // Android would crash the app; here the main thread carries on.
            runCatching { post.callback.run() }.onFailure { Log.e("Handler", "A posted task failed", it) }
        }
    })

    private companion object {
        val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "main-timer").apply { isDaemon = true } }
    }
}
