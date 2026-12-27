package desktop.download

import java.io.File
import java.io.InputStream

/** How far one download has got. [total] is 0 while unknown. */
data class ToolProgress(val done: Long, val total: Long, val speed: Long, val eta: Long?)

/**
 * What came of one attempt at one link, after Cloudstream's `DownloadStatus`: [retrySame] says try this link once more
 * (resuming), [tryNext] says move on to the next link; neither stops the download.
 */
sealed interface Outcome {
    val retrySame: Boolean get() = false
    val tryNext: Boolean get() = false
    /** The network, the host or the disk was the trouble, not the link: the same download can work later. */
    val transient: Boolean get() = false
    val message: String

    data class Success(val file: File) : Outcome { override val message get() = "Done" }
    /** Cut off after real progress: worth one resumed retry. */
    data class Partial(override val message: String) : Outcome {
        override val retrySame get() = true
        override val tryNext get() = true
        override val transient get() = true
    }
    data class Failed(override val message: String, override val transient: Boolean = false) : Outcome { override val tryNext get() = true }
    /** The link can't be downloaded at all (wrong kind, too small to be a video). */
    data class Invalid(override val message: String) : Outcome { override val tryNext get() = true }
    /** Nothing another link would fix: unwritable folder, missing tool. */
    data class BadConfig(override val message: String) : Outcome
    /** The disk is full, or would be: another link doesn't help, but the download can go on once there is room. */
    data class NoSpace(override val message: String = "Not enough disk space") : Outcome { override val transient get() = true }
}

/**
 * One link to fetch into [dir] as [baseName].<ext>, with the request headers the link needs. Everything the tools write
 * is called [baseName] plus an extension, and what an unfinished download leaves is continued by the next one with that
 * name. It is a name of the server's own (letters, digits, `-`): yt-dlp would expand `%`, `$` or a leading `~`.
 */
data class EngineRequest(
    val url: String,
    val headers: Map<String, String>,
    val dir: File,
    val baseName: String,
    val connections: Int,
)

fun interface DownloadEngine {
    suspend fun download(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome
}

/** What an engine's unfinished files, all called `<stem>.<rest>`, are worth to the next run. */
interface PartialFiles {
    /** How many bytes of the unfinished download called [stem] in [dir] the next run goes on from. */
    fun resumable(dir: File, stem: String): Long

    /** Moves what can be continued of [old], the files of a server that didn't use folders of their own yet, to [work] as [stem]'s. */
    fun adopt(old: List<File>, work: File, stem: String) {}
}

/** Fills [buffer] as far as there is something to read; how much that was. (Android 12 and older lack `readNBytes`.) */
private fun InputStream.readUpTo(buffer: ByteArray): Int {
    var n = 0
    while (n < buffer.size) {
        val got = read(buffer, n, buffer.size - n)
        if (got < 0) break
        n += got
    }
    return n
}

/** The container [file] really is, by its first bytes: `mkv`, `mp4`, `ts`, `flv`, `avi`, `webm`… or null when unknown. */
fun sniffContainer(file: File): String? {
    val head = ByteArray(200)
    val n = runCatching { file.inputStream().use { it.readUpTo(head) } }.getOrDefault(0)
    fun at(i: Int, vararg b: Int) = n >= i + b.size && b.indices.all { head[i + it] == b[it].toByte() }
    return when {
        at(0, 0x1A, 0x45, 0xDF, 0xA3) -> if (String(head, 0, n, Charsets.ISO_8859_1).contains("webm")) "webm" else "mkv"
        at(4, 'f'.code, 't'.code, 'y'.code, 'p'.code) -> "mp4"
        at(0, 'F'.code, 'L'.code, 'V'.code) -> "flv"
        at(0, 'R'.code, 'I'.code, 'F'.code, 'F'.code) && at(8, 'A'.code, 'V'.code, 'I'.code) -> "avi"
        n > 188 && head[0] == 0x47.toByte() && head[188] == 0x47.toByte() -> "ts"
        else -> null
    }
}

/** Whether a file with these [bytes], or that starts with them, is a web page, an error message for programs, or the playlist of a stream. */
fun isPage(bytes: ByteArray): Boolean {
    val text = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8).trimStart { it.isWhitespace() || it == '\uFEFF' }.lowercase()
    return listOf("<!", "<html", "<head", "<body", "<script", "{\"", "#extm3u").any(text::startsWith)
}

/** Free bytes for new files in [dir], or null when its file system doesn't say (some network and FUSE mounts report nothing at all). */
fun spaceLeft(dir: File): Long? =
    generateSequence(dir.absoluteFile) { it.parentFile }.firstOrNull { it.exists() }?.takeIf { it.totalSpace > 0 }?.usableSpace
