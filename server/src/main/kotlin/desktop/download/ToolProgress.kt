package desktop.download

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.math.roundToLong

/** How far one download has got. [total] is 0 while unknown. */
data class ToolProgress(val done: Long, val total: Long, val speed: Long, val eta: Long?)

/**
 * aria2c's readout, as printed with `--summary-interval=1` to a pipe:
 * `[#c63927 288KiB/2.8MiB(9%) CN:1 DL:150KiB ETA:17s]`, or `[#c63927 0B/0B CN:1 DL:0B]` before the size is known.
 */
object Aria2Progress {
    private val LINE = Regex("""^\[#\w+ ([\d.]+[KMGT]?i?B)(?:/([\d.]+[KMGT]?i?B))?(?:\(\d+%\))?(?: CN:\d+)?(?: SD:\d+)?(?: DL:([\d.]+[KMGT]?i?B))?(?: UL:\S+)?(?: ETA:(\S+?))?]$""")

    fun parse(line: String): ToolProgress? {
        val m = LINE.find(line.trim()) ?: return null
        val (done, total, speed, eta) = m.destructured
        return ToolProgress(size(done), total.takeIf { it.isNotEmpty() }?.let(::size) ?: 0, speed.takeIf { it.isNotEmpty() }?.let(::size) ?: 0,
            eta.takeIf { it.isNotEmpty() }?.let(::duration))
    }

    /** `2.8MiB` → bytes. */
    internal fun size(text: String): Long {
        val m = Regex("""^([\d.]+)([KMGT]?)i?B$""").find(text) ?: return 0
        val unit = when (m.groupValues[2]) { "K" -> 1L shl 10; "M" -> 1L shl 20; "G" -> 1L shl 30; "T" -> 1L shl 40; else -> 1L }
        return ((m.groupValues[1].toDoubleOrNull() ?: 0.0) * unit).roundToLong()
    }

    /** `1h2m3s` → seconds. */
    internal fun duration(text: String): Long? {
        val parts = Regex("""(\d+)([hms])""").findAll(text).toList()
        if (parts.isEmpty()) return null
        return parts.sumOf { p -> p.groupValues[1].toLong() * when (p.groupValues[2]) { "h" -> 3600L; "m" -> 60L; else -> 1L } }
    }
}

/**
 * yt-dlp's progress with `--newline --progress --progress-template "download:CSDL %(progress)j"`: one JSON object a
 * line after [PREFIX]. HLS downloads report `total_bytes_estimate` rather than `total_bytes`.
 */
object YtDlpProgress {
    const val PREFIX = "CSDL "
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * One line about [file], the stream being fetched (picture and sound come one after the other when they are separate),
     * of whose [fragments] it is at number [fragment].
     */
    class Report(val finished: Boolean, val file: String?, val fragment: Int?, val fragments: Int?, val progress: ToolProgress) {
        /**
         * [progress] with the [count] fragments ([bytes] in all) that were there before this run. yt-dlp passes over them: it
         * counts them in [fragment] but not their bytes, so both what it has and the size it works out from that are too small.
         * [again] of those bytes it does fetch, once more, and they don't count twice.
         */
        fun with(count: Int, bytes: Long, again: Long = 0): ToolProgress {
            if (count == 0 || fragment == null || fragments == null) return progress
            val done = bytes + (progress.done - again).coerceAtLeast(0)
            val total = if (fragment < count) bytes * fragments / count else progress.total + (bytes - again) * fragments / (fragment + 1)
            return ToolProgress(done, maxOf(done, total), progress.speed, if (progress.speed > 0 && total > done) (total - done) / progress.speed else null)
        }
    }

    fun report(line: String): Report? {
        if (!line.startsWith(PREFIX)) return null
        val o = runCatching { json.parseToJsonElement(line.removePrefix(PREFIX)).jsonObject }.getOrNull() ?: return null
        fun num(key: String) = (o[key] as? JsonPrimitive)?.doubleOrNull
        fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        val finished = when (text("status")) { "finished" -> true; "downloading" -> false; else -> return null }
        val total = num("total_bytes") ?: num("total_bytes_estimate") ?: 0.0
        // A stream that was already complete is reported finished with only its size.
        val done = num("downloaded_bytes") ?: if (finished) total else return null
        return Report(finished, text("filename"), num("fragment_index")?.toInt(), num("fragment_count")?.toInt(),
            ToolProgress(done.roundToLong(), total.roundToLong(), (num("speed") ?: 0.0).roundToLong(), num("eta")?.roundToLong()))
    }

    fun parse(line: String): ToolProgress? = report(line)?.takeIf { !it.finished }?.progress
}
