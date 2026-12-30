package desktop.device.download

import desktop.download.Outcome
import desktop.download.PartialFiles
import desktop.download.ToolProgress
import desktop.download.filesOf
import desktop.download.spaceLeft
import desktop.download.wholeVideo
import desktop.links.passes
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException

/** What [FileEngine] writes to until it has everything; the real extension isn't known before the content is. */
internal const val PART = ".download"

/** What [HlsEngine] calls segment [n] of a rendition (`v` the picture, `a` sound of its own), once it is whole. */
internal fun segmentName(stem: String, rendition: String, n: Int) = "$stem.$rendition%05d".format(n)

private val SEGMENT = Regex("""[va]\d+""")

/** What the engines of this package leave of an unfinished download. */
object DevicePartials : PartialFiles {
    override fun resumable(dir: File, stem: String): Long = wholeVideo(dir, stem)?.length()
        ?: filesOf(dir, stem).filter { it.name == stem + PART || SEGMENT.matches(it.name.substring(stem.length + 1)) }.sumOf { it.length() }
}

/** Ends an attempt with [outcome]. */
internal class Stop(val outcome: Outcome) : IOException(outcome.message)

/** What an answer with the status [code] means for a download. "The server" is what the app calls this program, so it's "the host". */
internal fun refusal(code: Int): Outcome = when (code) {
    401, 403 -> Outcome.Failed("The host refused the request ($code)")
    404, 410 -> Outcome.Failed("The host doesn't have the file ($code)")
    else -> Outcome.Failed("The host answered with an error ($code)", transient = passes(code))
}

/** What an exception while fetching into [dir] means. OkHttp's messages may name the address, which can be a signed one. */
internal fun trouble(e: IOException, dir: File): Outcome = when {
    e is Stop -> e.outcome
    (spaceLeft(dir) ?: Long.MAX_VALUE) < LITTLE_SPACE -> Outcome.NoSpace()
    e is java.net.UnknownHostException -> Outcome.Failed("Name lookup failed (DNS)", transient = true)
    e is java.io.InterruptedIOException -> Outcome.Failed("The host stopped answering", transient = true)
    e is java.net.ConnectException || e is javax.net.ssl.SSLException -> Outcome.Failed("The connection to the host failed", transient = true)
    else -> Outcome.Failed("The host cut off the connection", transient = true)
}

private const val LITTLE_SPACE = 20L shl 20

/** Runs [request] and [read]s the answer on a thread that may block. Cancelling closes the connection, which ends a read that waits. */
internal suspend fun <T> OkHttpClient.fetch(request: Request, read: suspend (Response) -> T): T = coroutineScope {
    val call = newCall(request)
    val watch = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
    try {
        withContext(Dispatchers.IO) { call.execute().use { read(it) } }
    } catch (e: IOException) {
        // Closed because of a cancellation, it looks as if the host had cut it off.
        ensureActive()
        throw e
    } finally {
        watch.cancel()
    }
}

/** Turns bytes as they come in into [ToolProgress], at most twice a second. Safe to use from several threads. */
internal class Meter(private val report: (ToolProgress) -> Unit, private val now: () -> Long = System::currentTimeMillis) {
    private var since = now()
    private var fresh = 0L
    private var speed = 0.0

    /** [bytes] more have arrived: now [done] of [total], 0 when that isn't known. */
    @Synchronized
    fun add(bytes: Long, done: Long, total: Long) {
        fresh += bytes
        val passed = now() - since
        if (passed < 500) return
        val current = fresh * 1000.0 / passed
        // Smoothed over a few seconds, or the time left would jump about.
        speed = if (speed == 0.0) current else speed + (current - speed) * (passed / 4000.0).coerceAtMost(1.0)
        since += passed
        fresh = 0
        val rate = speed.toLong()
        report(ToolProgress(done, total, rate, if (total > done && rate > 0) (total - done) / rate else null))
    }
}
