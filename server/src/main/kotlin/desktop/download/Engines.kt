package desktop.download

import desktop.config.DownloadConfig
import desktop.api.DownloadToolsDto
import desktop.links.passes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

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

/** The end of one run of an external tool. */
class ToolRun(val exit: Int, val lines: List<String>)

/** The tool couldn't be started at all: not installed, not executable, or its folder is gone. */
class ToolNotRunnable(val tool: String, cause: IOException) : IOException("$tool couldn't be started: ${cause.message}", cause)

/**
 * Runs [command] in [cwd] (default: the server's), handing each output line (stdout and stderr together) to [onLine].
 * Cancelling the coroutine stops the process and its children (yt-dlp runs ffmpeg) with SIGTERM, so aria2c saves its
 * control file, then kills what is left after a few seconds. Throws [ToolNotRunnable] when the process can't start.
 */
suspend fun runTool(command: List<String>, cwd: File? = null, onLine: (String) -> Unit = {}): ToolRun = withContext(Dispatchers.IO) {
    val process = try {
        ProcessBuilder(command).redirectErrorStream(true).apply { if (cwd != null) directory(cwd) }.start()
    } catch (e: IOException) {
        throw ToolNotRunnable(command.first(), e)
    }
    ToolLedger.add(process)
    // Cheap (a /proc walk every few seconds): ffmpeg appears after the start, and must be findable if the server crashes.
    val tracker = launch {
        delay(1_000)
        while (isActive) { ToolLedger.track(process); delay(5_000) }
    }
    try {
        process.outputStream.close()
        val tail = ArrayDeque<String>()
        val reader = Thread({
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(tail) { tail.addLast(line); if (tail.size > 60) tail.removeFirst() }
                    runCatching { onLine(line) }
                }
            }
        }, "tool-output").apply { isDaemon = true; start() }
        try {
            process.onExit().await()
        } catch (e: CancellationException) {
            stopTree(process)
            // It may be busy with a line that says what can be kept, and the caller is about to clean up by that.
            reader.join(LAST_LINE_MS)
            throw e
        }
        reader.join(LAST_LINE_MS)
        ToolRun(process.exitValue(), synchronized(tail) { tail.toList() })
    } finally {
        tracker.cancel()
        ToolLedger.remove(process)
    }
}

/** How long the last lines of a tool that has ended may take. Only a child of its that lives on keeps the output open any longer. */
private const val LAST_LINE_MS = 10_000L

/** SIGTERM to [process] and its descendants, then SIGKILL to whatever hasn't exited after five seconds. */
internal fun stopTree(process: Process) {
    val children = runCatching { process.toHandle().descendants().toList() }.getOrDefault(emptyList())
    process.destroy()
    children.forEach { it.destroy() }
    if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
    children.filter { it.isAlive }.forEach { it.destroyForcibly() }
}

private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "flv", "ts", "wmv")

/** The container [file] really is, by its first bytes: `mkv`, `mp4`, `ts`, `flv`, `avi`, `webm`… or null when unknown. */
internal fun sniffContainer(file: File): String? {
    val head = ByteArray(200)
    val n = runCatching { file.inputStream().use { it.readNBytes(head, 0, head.size) } }.getOrDefault(0)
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

/** What the engines add to the name of a video they are done with, which nothing else does: only that one is sure to be whole. */
private const val WHOLE = ".whole"

/**
 * The video of the download called [stem] in [dir] when all that is left to do is to take it: an earlier run was done with it
 * but couldn't tell the database, or yt-dlp finished it without the server ([remuxedAlone]).
 */
internal fun finished(dir: File, stem: String): File? =
    filesOf(dir, stem).firstOrNull { it.nameWithoutExtension == stem + WHOLE } ?: remuxedAlone(dir, stem)

/**
 * Names [file] as the finished video of the download called [stem], with the extension its content has (hosts often serve
 * Matroska from a URL without one), or [otherwise].
 */
internal fun finish(file: File, stem: String, otherwise: String = file.extension): Outcome.Success {
    val video = File(file.parentFile, "$stem$WHOLE.${sniffContainer(file) ?: otherwise}")
    return Outcome.Success(runCatching { Files.move(file.toPath(), video.toPath(), StandardCopyOption.REPLACE_EXISTING).toFile() }.getOrDefault(file))
}

private val HEADER_NAME = Regex("""[A-Za-z0-9!#$%&'*+.^_`|~-]+""")

/** A header value that can't smuggle a second line or option into a config file. */
internal fun cleanHeaderValue(value: String): String = value.filter { it != '\r' && it != '\n' && it != '\u0000' }.trim()

/** Headers with a legal name and a non-empty value, cleaned for a config file. */
private fun safeHeaders(headers: Map<String, String>): List<Pair<String, String>> =
    headers.mapNotNull { (k, v) -> k.trim().takeIf { HEADER_NAME.matches(it) }?.let { name -> cleanHeaderValue(v).takeIf(String::isNotEmpty)?.let { name to it } } }

/**
 * aria2c's config for the request headers (`name=value` per line, `header` repeatable), so cookies and the internal
 * token never appear in the process list. CR/LF are stripped from values so none can start another option.
 */
internal fun aria2HeaderConfig(headers: Map<String, String>): String = buildString {
    for ((name, value) in safeHeaders(headers)) when {
        name.equals("User-Agent", true) -> append("user-agent=").append(value).append('\n')
        name.equals("Referer", true) -> append("referer=").append(value).append('\n')
        else -> append("header=").append(name).append(": ").append(value).append('\n')
    }
}

/** yt-dlp's config for the request headers: one `--add-header "Name:value"` per line (shlex rules: `\` and `"` escaped). */
internal fun ytDlpHeaderConfig(headers: Map<String, String>): String = buildString {
    for ((name, value) in safeHeaders(headers)) {
        val quoted = "$name:$value".replace("\\", "\\\\").replace("\"", "\\\"")
        append("--add-header \"").append(quoted).append("\"\n")
    }
}

/** Writes [content] to a new file only this user can read, runs [block], and deletes the file whatever happens. */
internal suspend fun <T> withPrivateFile(prefix: String, content: String, block: suspend (File) -> T): T {
    val file = try {
        Files.createTempFile(prefix, ".conf", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))).toFile()
    } catch (_: UnsupportedOperationException) {
        // Not a POSIX file system: createTempFile's own default, narrowed as far as the platform allows.
        Files.createTempFile(prefix, ".conf").toFile().also { it.setReadable(false, false); it.setReadable(true, true); it.setWritable(true, true) }
    }
    try {
        file.writeText(content)
        return block(file)
    } finally {
        file.delete()
    }
}

/**
 * Runs the tool that [command] makes for its config file: [headers] in the tool's own format, or null when there are
 * none. The file goes as soon as the tool prints a line that [started] knows, by which time it has read it, so a server
 * that is killed during a download leaves no cookies behind.
 */
private suspend fun runWithHeaders(
    name: String, headers: String, dir: File?, started: (String) -> Boolean, onLine: (String) -> Unit, command: (File?) -> List<String>,
): ToolRun =
    if (headers.isEmpty()) runTool(command(null), dir, onLine)
    else withPrivateFile("cs-$name-", headers) { file ->
        var read = false
        runTool(command(file), dir) { line ->
            if (!read && started(line)) { read = true; file.delete() }
            onLine(line)
        }
    }

/** Whether a file with these [bytes], or that starts with them, is a web page, an error message for programs, or the playlist of a stream. */
internal fun isPage(bytes: ByteArray): Boolean {
    val text = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8).trimStart { it.isWhitespace() || it == '\uFEFF' }.lowercase()
    return listOf("<!", "<html", "<head", "<body", "<script", "{\"", "#extm3u").any(text::startsWith)
}

/** Free bytes for new files in [dir], or null when its file system doesn't say (some network and FUSE mounts report nothing at all). */
internal fun spaceLeft(dir: File): Long? =
    generateSequence(dir.absoluteFile) { it.parentFile }.firstOrNull { it.exists() }?.takeIf { it.totalSpace > 0 }?.usableSpace

/** Whether a tool that failed in [dir] most likely ran out of room, whatever it said. */
private fun diskFull(dir: File): Boolean = spaceLeft(dir)?.let { it < 20L shl 20 } ?: false

/** The server's own proxy, which a tool must reach directly even when `http_proxy` is set for the server's environment. */
private fun isLoopback(url: String): Boolean = runCatching { URI(url).host }.getOrNull() in setOf("127.0.0.1", "localhost")

private val URL_IN_TEXT = Regex("""\b[a-z][a-z0-9+.-]*://\S+""", RegexOption.IGNORE_CASE)

/** [text] fit for a row's error: the tools' messages can carry proxy URLs with credentials or signed upstream URLs. */
private fun withoutUrls(text: String): String = URL_IN_TEXT.replace(text, "[url]").trim().take(200)

/**
 * What aria2c writes to until the download is complete; its control file (`.aria2`) is beside it. Not a video's
 * extension: the real one isn't known before the content is, and another URL for the same link may suggest another.
 */
internal const val ARIA2_FILE = ".download"

/** Where [Aria2cEngine] notes how long the whole file is. */
private const val SIZE_FILE = ".size"

internal fun aria2Command(path: String, req: EngineRequest, config: File?, tries: Int = 8): List<String> {
    val n = req.connections.coerceIn(1, 16)
    return buildList {
        add(path)
        // Headers (cookies, the internal token) go in the config file; its path is all the process list shows. Without
        // one, the user's own aria2.conf must stay out of it too.
        add(if (config != null) "--conf-path=${config.absolutePath}" else "--no-conf=true")
        // Never overwrite: a page without a length, sent instead of the rest, would take the place of all there is.
        addAll(listOf("--continue=true", "--allow-overwrite=false", "--auto-file-renaming=false", "--file-allocation=none"))
        addAll(listOf("-x", "$n", "-s", "$n", "-k", "1M", "--max-tries=$tries", "--retry-wait=5", "--connect-timeout=15", "--timeout=60"))
        addAll(listOf("--summary-interval=1", "--console-log-level=warn", "--enable-color=false", "--download-result=hide"))
        if (isLoopback(req.url)) add("--no-proxy=127.0.0.1,localhost")
        addAll(listOf("-d", req.dir.absolutePath, "-o", req.baseName + ARIA2_FILE, req.url))
    }
}

private val ARIA2_STATUS = Regex("""\bstatus=(\d{3})\b""")

/** What aria2c says when the file is another size now than the one it has a part of: the size now, then the earlier one. */
private val ARIA2_MISMATCH = Regex("""total length mismatch\. expected: (\d+), actual: (\d+)""")

private const val NOT_THE_REST = "The host sent something else than the rest of the video"
private const val HOST_SILENT = "The host stopped answering"
private const val CONNECTION_CUT = "The host cut off the connection"
private const val BAD_RESPONSE = "The host sent a bad HTTP response"

/** The HTTP status aria2c gave up on, when it says so. */
private fun aria2Status(lines: List<String>): Int? = lines.asReversed().firstNotNullOfOrNull { ARIA2_STATUS.find(it) }?.groupValues?.get(1)?.toInt()

/**
 * What a failed aria2c run is called to the user: a fixed text for the common exit codes, its own (without URLs) for any
 * other. "The server" is what the clients call this program, so the other side is "the host".
 */
internal fun aria2Failure(exit: Int, lines: List<String>): String = when (exit) {
    2 -> HOST_SILENT
    3 -> "The host doesn't have the file"
    6 -> "The connection to the host failed"
    8 -> "The host didn't go on with the unfinished download"
    9 -> "Not enough disk space"
    13 -> NOT_THE_REST
    19 -> "Name lookup failed (DNS)"
    22 -> BAD_RESPONSE + aria2Status(lines)?.let { " ($it)" }.orEmpty()
    24 -> "The host refused the request (authorization failed)"
    29 -> "The host is overloaded or down"
    else -> lines.lastOrNull { "errorCode=" in it || "ERROR" in it }?.substringAfter("errorCode=")?.trimStart { it.isDigit() }?.let(::withoutUrls)
        ?.let { if (it.startsWith("Got EOF")) CONNECTION_CUT else it }?.takeIf { it.isNotEmpty() } ?: "aria2c exited with $exit"
}

/** Words in a tool's message that mean the way to the host was the trouble. aria2c has no exit code for a connection refused or cut off. */
private val CONNECTION_TROUBLE =
    Regex("""timed? ?out|stopped answering|connection|IncompleteRead|closed|ended prematurely|unreachable|resolve|name resolution|\bEOF\b""", RegexOption.IGNORE_CASE)

/**
 * What aria2c's control file says: it has [done] of [total] bytes (with several connections the file itself is as long as
 * the furthest one got), and whether they are [scattered] over the file, which takes a host that sends parts of one.
 */
internal class Aria2Control(val done: Long, val total: Long, val scattered: Boolean) {
    companion object {
        /**
         * Layout: version (2 bytes), extension (4), info hash (length + bytes), piece length (4), total (8), uploaded (8),
         * bitfield (length + bytes), all big-endian. Null when there is no such file, or not all of it.
         */
        fun read(control: File): Aria2Control? = runCatching {
            DataInputStream(control.inputStream().buffered()).use { s ->
                s.skipNBytes(6)
                s.skipNBytes(s.readInt().toLong())
                val piece = s.readInt().toLong()
                val total = s.readLong()
                s.skipNBytes(8)
                val have = java.util.BitSet()
                s.readNBytes(s.readInt()).forEachIndexed { i, byte -> for (bit in 0..7) if (byte.toInt() shr (7 - bit) and 1 == 1) have.set(i * 8 + bit) }
                Aria2Control((have.cardinality() * piece).coerceAtMost(total), total, scattered = have.length() > have.cardinality())
            }
        }.getOrNull()
    }
}

/** The bytes that aria2c's [control] file says it has. */
internal fun aria2Done(control: File): Long = Aria2Control.read(control)?.done ?: 0L

/**
 * Whether aria2c finished the download called [stem] in [dir] by itself after the server that ran it was killed: it deletes
 * its control file only then. (One from a host that gives no length never has one, but there is no note of the size either.)
 */
private fun finishedAlone(dir: File, stem: String): Boolean {
    val file = File(dir, stem + ARIA2_FILE)
    val size = File(dir, stem + SIZE_FILE).takeIf { it.isFile }?.readText()?.toLongOrNull()
    return size != null && file.length() == size && !File(dir, "${file.name}.aria2").exists()
}

/**
 * Plain files (Cloudstream's VIDEO links): aria2c, resumable through its `.aria2` control file. A result that isn't a
 * known video container and is under [minimumBytes] (or is a web page) is rejected as an error page; a real, small
 * video is kept. aria2c asks a host that fails up to [tries] times, five seconds apart.
 *
 * What is there already is given up only when it can't be of use any more. One wrong answer doesn't show that: a host that
 * is busy or whose link has expired may send a page, or the file from its beginning, and go on properly later.
 */
class Aria2cEngine(private val path: String, private val minimumBytes: Long = 64L shl 10, private val tries: Int = 8) : DownloadEngine {
    override suspend fun download(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome {
        finished(req.dir, req.baseName)?.let { return Outcome.Success(it) }
        val file = File(req.dir, req.baseName + ARIA2_FILE)
        val control = File(req.dir, file.name + ".aria2")
        val size = File(req.dir, req.baseName + SIZE_FILE)
        if (finishedAlone(req.dir, req.baseName)) return accept(req, file, size)
        fun startOver() { file.delete(); control.delete(); size.delete() }
        // A full disk leaves an empty control file, which aria2c refuses for ever. And no control file at all means the
        // host gave no length: nothing says how much of the file is right, or where to go on.
        if (control.length() == 0L) startOver()
        val resuming = file.exists()
        var last: ToolProgress? = null
        /** What the run started with, which aria2c counts in what it has. */
        var had = 0L
        suspend fun aria2c(): ToolRun {
            last = null
            had = aria2Done(control)
            val onLine: (String) -> Unit = { line ->
                // It has "0B/0B" until the host answers, also of a file it goes on with.
                Aria2Progress.parse(line)?.takeIf { it.done > 0 || it.total > 0 }?.let {
                    last = it
                    onProgress(it)
                    if (!size.exists()) Aria2Control.read(control)?.let { c -> size.writeText("${c.total}") }
                }
            }
            return runWithHeaders("aria2", aria2HeaderConfig(req.headers), null, { Aria2Progress.parse(it) != null }, onLine) { aria2Command(path, req, it, tries) }
        }
        /** What the last run itself fetched. By the control file: what aria2c prints is rounded, to 0.1 GiB for a large file. */
        fun fetched(): Long = (if (control.exists()) aria2Done(control) else last?.done ?: 0) - had
        /** The host sends no parts of a file, or only the whole one for now. It did before if what is there is scattered over it. */
        fun refused(run: ToolRun) = run.exit == 8 && fetched() <= 0 && Aria2Control.read(control)?.scattered != true
        /** The host has another file there now. One far smaller is no other version of the video, but a page. */
        fun replaced(run: ToolRun) = run.lines.firstNotNullOfOrNull(ARIA2_MISMATCH::find)?.destructured?.let { (now, before) -> now.toLong() * 10 >= before.toLong() } ?: false
        val run = try {
            var run = aria2c()
            if (resuming && refused(run)) run = aria2c()
            if (resuming && (refused(run) || replaced(run))) { startOver(); run = aria2c() }
            run
        } catch (e: ToolNotRunnable) {
            return Outcome.BadConfig("aria2c not found or not executable: $path")
        } catch (e: IOException) {
            return Outcome.BadConfig("Couldn't write aria2c's temporary header file: ${e.message}")
        }
        if (run.exit == 0) return accept(req, file, size)
        val page = run.exit == 13 || run.lines.any(ARIA2_MISMATCH::containsMatchIn)
        val message = if (page) NOT_THE_REST else aria2Failure(run.exit, run.lines)
        return when {
            run.exit == 9 || diskFull(req.dir) -> Outcome.NoSpace()
            run.exit in 15..18 -> Outcome.BadConfig(message)
            run.exit in setOf(3, 22, 24) -> Outcome.Failed(message, transient = aria2Status(run.lines)?.let(::passes) ?: false)
            run.exit == 19 || page -> Outcome.Failed(message, transient = true)
            fetched() > 1L shl 20 -> Outcome.Partial(message)
            else -> Outcome.Failed(message, transient = run.exit in setOf(2, 6, 8, 29) || CONNECTION_TROUBLE.containsMatchIn(message))
        }
    }

    /** The [file] aria2c has finished, called after its content, or why it isn't a video. */
    private fun accept(req: EngineRequest, file: File, size: File): Outcome {
        size.delete()
        val container = sniffContainer(file)
        if (container == null && (file.length() < minimumBytes || file.inputStream().use { isPage(it.readNBytes(512)) })) {
            val bytes = file.length()
            file.delete()
            return Outcome.Invalid("The file is too small or not a video ($bytes bytes)")
        }
        val named = runCatching { URI(req.url).path }.getOrNull().orEmpty().substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return finish(file, req.baseName, otherwise = named.takeIf { it in VIDEO_EXTENSIONS } ?: "mp4")
    }
}

/**
 * Whether a finished file of [size] bytes is far too small for the [fetched] bytes that went into it: a remux of
 * data that isn't really video (a stream disguised as pictures) keeps almost none of it. Below a few MiB fetched,
 * a small result proves nothing, and a remux never legitimately drops below a tenth of its input.
 */
internal fun collapsed(size: Long, fetched: Long): Boolean = fetched >= 4L shl 20 && size * 10 < fetched

/** Starts the lines yt-dlp prints about what it is going to download (see [YtDlpEngine]). */
private const val YTDLP_NOTE = "CSID "

internal fun ytDlpCommand(path: String, ffmpegPath: String?, req: EngineRequest, config: File?, tries: Int = 6): List<String> {
    val n = req.connections.coerceIn(1, 16)
    return buildList {
        add(path)
        add("--ignore-config")
        // Headers (cookies, the internal token) go in the config file; its path is all the process list shows.
        if (config != null) addAll(listOf("--config-locations", config.absolutePath))
        addAll(listOf("--no-cache-dir", "--no-playlist", "--no-mtime", "--socket-timeout", "30"))
        if (isLoopback(req.url)) addAll(listOf("--proxy", ""))
        // Without ffmpeg separate picture and sound can't be joined, so only a format that has both will do.
        addAll(listOf("-f", if (ffmpegPath != null) "bv*+ba/b" else "b", "-N", "$n", "--hls-prefer-native", "--match-filter", "!is_live"))
        // Every fragment, or none of it: by default yt-dlp leaves out the ones it can't get and calls the rest a success.
        // The waits get it past a short outage (30 to 45 s in all).
        addAll(listOf("--no-skip-unavailable-fragments", "--retries", "$tries", "--fragment-retries", "$tries",
            "--retry-sleep", "http:exp=1:15", "--retry-sleep", "fragment:exp=1:8"))
        // Whole fragments are what a later run continues from; see [YtDlpEngine].
        addAll(listOf("--continue", "--keep-fragments"))
        // yt-dlp keeps the ffmpeg it hands a stream to quiet, and so would it be about what it leaves out.
        addAll(listOf("--downloader-args", "ffmpeg:-loglevel warning"))
        addAll(listOf("--newline", "--progress", "--progress-template", "download:${YtDlpProgress.PREFIX}%(progress)j"))
        addAll(listOf("--print", "pre_process:${YTDLP_NOTE}live=%(is_live)s", "--print", "before_dl:${YTDLP_NOTE}$FORMAT=%(format_id)s %(height)s %(tbr)s"))
        addAll(listOf("--print", "after_move:filepath", "--no-simulate"))
        if (ffmpegPath != null) {
            // A bare name is looked up on PATH; yt-dlp would read it as a relative path.
            if ('/' in ffmpegPath) addAll(listOf("--ffmpeg-location", ffmpegPath))
            // Picture and sound go straight into it as well: joined into an MP4 first, as yt-dlp would, the film is written twice,
            // and a stop in between would leave nothing that is known to be whole.
            addAll(listOf("--merge-output-format", "mkv", "--remux-video", "mkv"))
        }
        addAll(listOf("-o", "${req.baseName}.%(ext)s", "--", req.url))
    }
}

/** What yt-dlp says around the cause: `[generic] index: Unable to download webpage: `, where the "webpage" is the playlist. */
private val YTDLP_PREFIX = Regex("""^\s*(?:\[[^\]]+] (?:\S+: )?)?(?:unable to download (?:webpage|video data): )?""", RegexOption.IGNORE_CASE)

/** `8696 bytes read, 892 more expected`: how yt-dlp says that the rest of an answer didn't come. */
private val CUT_OFF = Regex("""\d+ bytes read\b""")

/** What a failed yt-dlp run is called to the user: why it gave up on a fragment, else its last error; without URLs. */
internal fun ytDlpFailure(exit: Int, lines: List<String>): String {
    val gaveUp = lines.lastOrNull { "Got error:" in it }?.substringAfter("Got error:")?.substringBefore(". Giving up")
    val error = gaveUp ?: lines.lastOrNull { it.startsWith("ERROR:") && it.length > 8 }?.removePrefix("ERROR:")
    val cause = error?.substringBefore(" (caused by")?.substringBefore("; please report this issue")
        ?.replace(YTDLP_PREFIX, "")?.let(::withoutUrls)?.takeIf { it.isNotEmpty() }
    return when {
        cause == null -> "yt-dlp exited with $exit"
        CUT_OFF.containsMatchIn(cause) -> CONNECTION_CUT
        "timed out" in cause -> HOST_SILENT
        // Mostly from this server's own proxy, for a host that is down or sends something else.
        else -> httpStatus(cause)?.takeIf(::passes)?.let { "$BAD_RESPONSE ($it)" } ?: cause
    }
}

private val HTTP_ERROR = Regex("""HTTP (?:error |response \()(\d{3})""", RegexOption.IGNORE_CASE)

/** The HTTP status that a [message] of yt-dlp, of ffmpeg or from [ytDlpFailure] speaks of. */
private fun httpStatus(message: String): Int? = HTTP_ERROR.find(message)?.groupValues?.get(1)?.toInt()

/** What ffmpeg says when it goes on without a part of the stream, or with half of one. */
private val LEFT_OUT = Regex("""Failed to open segment|Stream ends prematurely""")

/** A fragment yt-dlp has completely (`X.mp4.part-Frag12`); one still being written ends in `.part`. */
private val WHOLE_FRAGMENT = Regex(""".*\.part-Frag\d+""")

/** Where [YtDlpEngine] keeps what the fragments of a download were cut from. */
private const val CUT_FILE = ".cut"

/** What [YtDlpEngine] adds to the name of a fragment while it fetches the same one again. */
private const val SAMPLE = ".sample"

/** Every file in [dir] that a download called [stem] wrote. */
internal fun filesOf(dir: File, stem: String): List<File> = dir.listFiles().orEmpty().filter { it.name.startsWith("$stem.") }

/** Before the name of a stream's file in the notes: yt-dlp itself has joined it, from all of its fragments. The value is its size. */
private const val JOINED = "joined "

/** What the notes call the format: one id or, for a video in several streams, one of each with a `+` between, then other things. */
private const val FORMAT = "format"

/** The notes in [stem]'s [CUT_FILE]: the [FORMAT], by the name of each stream's file how many fragments it has, and which are [JOINED]. */
private fun cutNotes(dir: File, stem: String): Map<String, String> =
    File(dir, stem + CUT_FILE).takeIf { it.isFile }?.readLines().orEmpty().associate { it.substringBefore('\t') to it.substringAfter('\t') }

/** A line of them. Neither part has a tab in it: yt-dlp takes white space out of its ids. */
private fun cutNote(key: String, value: String) = "$key\t$value\n"

/** How many streams the video is made of that the [notes] are about. */
private fun streams(notes: Map<String, String>): Int = notes[FORMAT]?.substringBefore(' ')?.split('+')?.size ?: 1

/**
 * The video yt-dlp finished on its own: the server that ran it was killed, or stopped it a moment too late. ffmpeg writes a
 * video straight to its name, but yt-dlp deletes what it is made from only when ffmpeg has succeeded, so one with nothing
 * beside it is complete. That nothing is missing in it is sure only of streams that yt-dlp has joined itself; see [YtDlpEngine].
 */
private fun remuxedAlone(dir: File, stem: String): File? {
    val video = filesOf(dir, stem).filter { it.name != stem + CUT_FILE }.singleOrNull()?.takeIf { it.name == "$stem.mkv" } ?: return null
    val notes = cutNotes(dir, stem)
    val joined = notes.filterKeys { it.startsWith(JOINED) }.values.map { it.toLongOrNull() ?: 0 }
    return video.takeIf { joined.size == streams(notes) && !collapsed(it.length(), joined.sum()) }
}

/**
 * The files of [stem] that no yt-dlp run but the one writing them can use; see [YtDlpEngine]. Of those with a video's name
 * only the streams that yt-dlp joined itself are whole. ffmpeg writes the others straight to their name, or has left a part
 * out that nobody has noticed yet, and the next run would take one for a finished download. A stream whose fragments are
 * still there goes too: it is joined from them again, once they are known to belong to what the host has now.
 */
private fun ytDlpScraps(dir: File, stem: String): List<File> {
    val files = filesOf(dir, stem)
    val notes = cutNotes(dir, stem)
    val video = finished(dir, stem)
    val fragments = files.filter { WHOLE_FRAGMENT.matches(it.name) }.groupingBy { it.name.substringBeforeLast(".part-Frag") }.eachCount()
    fun joined(f: File) = JOINED + f.name in notes && (fragments[f.name] ?: 0) < (notes[f.name]?.toIntOrNull() ?: 1)
    return files.filter { f ->
        !WHOLE_FRAGMENT.matches(f.name) && !f.name.endsWith(SAMPLE) && f.name != stem + CUT_FILE && f != video && !joined(f)
    }
}

/** How many bytes of an unfinished download called [stem] in [dir] the next run goes on from. */
internal fun resumable(dir: File, stem: String): Long {
    finished(dir, stem)?.let { return it.length() }
    val control = File(dir, "$stem$ARIA2_FILE.aria2")
    if (control.isFile) return aria2Done(control)
    if (finishedAlone(dir, stem)) return File(dir, stem + ARIA2_FILE).length()
    val scraps = ytDlpScraps(dir, stem).toSet()
    return filesOf(dir, stem).filter { it !in scraps && it.name != stem + CUT_FILE }.sumOf { it.length() }
}

/**
 * HLS (Cloudstream's M3U8 links): yt-dlp's own HLS downloader, remuxed into Matroska when ffmpeg is there. yt-dlp runs
 * inside [EngineRequest.dir] with a relative `-o` template, so nothing in the directory path is ever read as a template
 * or expanded; the final path comes back from `--print after_move:filepath` because yt-dlp picks the extension.
 *
 * Stopping and going on: yt-dlp's own place mark (`.ytdl`) can't be trusted. With several connections other threads
 * move its counter on, so after a stop it may skip fragments or repeat them, and still report success. So only what is
 * certain is kept, the whole fragments (yt-dlp moves one to its name once it is complete) and, once all the streams are
 * joined from them, those: every run starts without the mark, half-joined files, half-written fragments and whatever ffmpeg
 * wrote, and yt-dlp joins the fragments it finds again. A fragment that can't be had is asked for [tries] more times, with
 * growing waits.
 *
 * Whose fragments they are, their names don't say: a provider can answer with another host or another version of the film
 * the next time, cut into just as many. So of every stream one is fetched again, and unless it comes back the same, the
 * download starts over. For that the picture's stay until the sound is there too.
 */
class YtDlpEngine(private val path: String, private val ffmpegPath: String?, private val tries: Int = 6) : DownloadEngine {
    override suspend fun download(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome {
        val r = req.copy(dir = req.dir.absoluteFile.normalize())
        finished(r.dir, r.baseName)?.let { return finish(it, r.baseName) }
        try {
            return attempt(r, onProgress) ?: run {
                filesOf(r.dir, r.baseName).forEach { it.delete() }
                attempt(r, onProgress) ?: Outcome.Failed("The stream changes with every request")
            }
        } catch (e: CancellationException) {
            // Not only at the next run: a paused download would take up twice its size until then.
            ytDlpScraps(r.dir, r.baseName).forEach { it.delete() }
            throw e
        }
    }

    /** One run of yt-dlp; null when what's on disk comes from another version of the stream than the one offered now. */
    private suspend fun attempt(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome? {
        val (dir, stem) = req.dir to req.baseName
        ytDlpScraps(dir, stem).forEach { it.delete() }
        fun sampleOf(fragment: File) = File(dir, fragment.name + SAMPLE)
        /** Whether [fragment], fetched again, is what it was; its earlier copy then goes. */
        fun same(fragment: File) = (Files.mismatch(fragment.toPath(), sampleOf(fragment).toPath()) == -1L).also { if (it) sampleOf(fragment).delete() }
        // Of a run that ended before it had compared them.
        for (sample in filesOf(dir, stem).filter { it.name.endsWith(SAMPLE) }) {
            val fragment = File(dir, sample.name.removeSuffix(SAMPLE))
            if (!fragment.exists()) sample.renameTo(fragment) else if (!same(fragment)) return null
        }
        /** The fragments to go on from, by the file they belong to. */
        val there = filesOf(dir, stem).filter { WHOLE_FRAGMENT.matches(it.name) }.groupBy { it.name.substringBeforeLast(".part-Frag") }
        val kept = there.mapValues { (_, fragments) -> fragments.map { it.length() } }
        // Fetched again to compare: the largest, which has the most to go by. The first of an MP4 stream is only its header.
        val samples = there.values.map { fragments -> fragments.maxBy { it.length() } }.filterTo(mutableListOf()) { it.renameTo(sampleOf(it)) }

        // What the fragments were cut from is noted too, which shows a change sooner: the format chosen and how many there are.
        val cut = File(dir, stem + CUT_FILE)
        // A stream that isn't there any more is to be joined anew, and it may be ffmpeg that fetches it now.
        val notes = cutNotes(dir, stem).filterTo(HashMap()) { (key, _) -> !key.startsWith(JOINED) || File(dir, key.removePrefix(JOINED)).exists() }
        if (cut.exists()) cut.writeText(notes.entries.joinToString("") { cutNote(it.key, it.value) })
        /** The streams that yt-dlp fetches itself, fragment by fragment, and those that are complete, whoever fetched them. */
        val (own, over) = HashSet<String?>() to HashSet<String?>()
        var stopTool = {}
        var changed = false
        fun note(key: String, value: String) {
            val before = notes.put(key, value)
            if (before == null) cut.appendText(cutNote(key, value)) else if (before != value) { changed = true; stopTool() }
        }
        // By the thread that reads what yt-dlp says, and once more when it is done.
        fun compare() = synchronized(samples) {
            val again = samples.filter { it.isFile }
            samples -= again.toSet()
            if (!again.all(::same)) { changed = true; stopTool() }
        }

        var live = false
        /** ffmpeg, which yt-dlp hands a stream to whose encryption it can't undo, has left a part out. It calls that a success. */
        var hole = false
        /** What yt-dlp has given up on. That doesn't always stop it: it may put another fragment there, finish the video, and only then fail. */
        val errors = ArrayList<String>()
        var status: Int? = null
        var last: ToolProgress? = null
        var finalPath: File? = null
        /** How much there is of each stream: what was kept of it, until this run says how far it is. */
        val have = HashMap<String?, Long>().apply { kept.forEach { (stream, sizes) -> put(stream, sizes.sum()) } }
        /** What this run itself fetched of each. */
        val fetched = HashMap<String?, Long>()
        val printedPath = Regex(Regex.escape(stem) + """\.\w+""")
        val onLine: (String) -> Unit = { line ->
            val report = YtDlpProgress.report(line)
            when {
                report != null -> {
                    if (samples.isNotEmpty()) compare()
                    val stream = report.file?.let { File(it).name }
                    if (stream != null && report.fragments != null) { own += stream; note(stream, "${report.fragments}") }
                    val had = stream?.takeIf { !report.finished }?.let { kept[it] }.orEmpty()
                    val p = report.with(had.size, had.sum(), again = had.maxOrNull() ?: 0)
                    have[stream] = p.done
                    val done = have.values.sum()
                    val now = ToolProgress(done, if (p.total > 0) done - p.done + p.total else 0, p.speed, p.eta).also { last = it }
                    if (!report.finished) {
                        fetched[stream] = report.progress.done
                        onProgress(now)
                    } else if (errors.isEmpty()) {
                        over += stream
                        if (stream in own && JOINED + stream !in notes) note(JOINED + stream, "${p.done}")
                        // With all the streams there, their fragments are only taking up space.
                        if (over.size == streams(notes)) filesOf(dir, stem).forEach { if (WHOLE_FRAGMENT.matches(it.name) || it.name.endsWith(SAMPLE)) it.delete() }
                    }
                }
                line.startsWith(YTDLP_NOTE) -> {
                    val (key, value) = line.removePrefix(YTDLP_NOTE).split('=', limit = 2).takeIf { it.size == 2 } ?: listOf("", "")
                    if (key == "live") live = value == "True" else if (key.isNotEmpty()) note(key, value)
                }
                LEFT_OUT.containsMatchIn(line) -> { hole = true; stopTool() }
                else -> {
                    if (line.startsWith("ERROR:") || "Giving up after" in line) errors += line
                    httpStatus(line)?.let { status = it }
                    // By name alone: the rest of the path can come out garbled in a server started without a UTF-8 locale.
                    line.trim().substringAfterLast('/').takeIf(printedPath::matches)?.let { finalPath = File(dir, it) }
                }
            }
        }
        val run = try {
            coroutineScope {
                val tool = async(start = CoroutineStart.LAZY) {
                    runWithHeaders("ytdlp", ytDlpHeaderConfig(req.headers), dir, { it.startsWith(YTDLP_NOTE) }, onLine) { ytDlpCommand(path, ffmpegPath, req, it, tries) }
                }
                stopTool = { tool.cancel() }
                try {
                    tool.await()
                } catch (e: CancellationException) {
                    if (!changed && !hole) throw e
                    ensureActive()
                    null
                }
            }
        } catch (e: ToolNotRunnable) {
            return Outcome.BadConfig("yt-dlp not found or not executable: $path")
        } catch (e: IOException) {
            return Outcome.BadConfig("Couldn't write yt-dlp's temporary header file: ${e.message}")
        }
        compare()
        if (changed) return null
        if (hole || run == null) {
            // yt-dlp may have been done with it before it could be stopped.
            ytDlpScraps(dir, stem).forEach { it.delete() }
            return Outcome.Failed("The host didn't send all of the stream" + status?.let { " (HTTP $it)" }.orEmpty(), transient = status?.let(::passes) ?: true)
        }
        if (live) return Outcome.Invalid("This is a live stream, which can't be downloaded")
        if (run.exit == 0) {
            val written = finalPath?.takeIf { it.isFile } ?: return Outcome.Failed("yt-dlp finished without a file")
            val joined = last?.done ?: 0L
            if (collapsed(written.length(), joined)) {
                val size = written.length()
                written.delete()
                return Outcome.Invalid("The result is only $size bytes after downloading ${joined / (1L shl 20)} MiB, so the stream isn't a video")
            }
            return finish(written, stem)
        }
        // Asked before the clean-up makes room. When ffmpeg can't write the video for lack of it, yt-dlp only says that it failed.
        val full = diskFull(dir)
        // A file yt-dlp put in place and still called a failure isn't whole, and the next run would take it for the video.
        finalPath?.delete()
        // As big again as the fragments it was joined from.
        ytDlpScraps(dir, stem).forEach { it.delete() }
        val error = ytDlpFailure(run.exit, errors.ifEmpty { run.lines })
        status = httpStatus(error)
        return when {
            "No space left" in error || "quota exceeded" in error || full -> Outcome.NoSpace()
            "Permission denied" in error || "Read-only file system" in error -> Outcome.BadConfig(error)
            "format is not available" in error && ffmpegPath == null ->
                Outcome.Invalid("The stream has its sound apart from the picture, which needs ffmpeg on the server to join")
            "Unsupported URL" in error || "No video formats" in error || "DRM" in error -> Outcome.Invalid(error)
            status?.let(::passes) == false -> Outcome.Failed(error)
            fetched.values.sum() - kept.values.sumOf { it.max() } > 1L shl 20 -> Outcome.Partial(error)
            else -> Outcome.Failed(error, transient = status != null || CONNECTION_TROUBLE.containsMatchIn(error))
        }
    }
}

/** Finds the download tools and their versions. */
object DownloadTools {
    private val log = LoggerFactory.getLogger(DownloadTools::class.java)

    suspend fun detect(config: DownloadConfig): DownloadToolsDto {
        if (!config.enabled) return DownloadToolsDto(enabled = false)
        suspend fun version(path: String, flag: String, pick: (String) -> String?): String? = runCatching {
            withTimeoutOrNull(15_000) {
                val run = runTool(listOf(path, flag))
                if (run.exit == 0) run.lines.firstNotNullOfOrNull(pick) else null
            }
        }.getOrNull()
        val tools = DownloadToolsDto(
            enabled = true,
            ytDlp = version(config.ytDlpPath, "--version") { it.trim().takeIf(String::isNotEmpty) },
            aria2c = version(config.aria2cPath, "--version") { Regex("""aria2 version (\S+)""").find(it)?.groupValues?.get(1) },
            ffmpeg = version(config.ffmpegPath, "-version") { Regex("""ffmpeg version (\S+)""").find(it)?.groupValues?.get(1) },
        )
        log.info("Downloads: yt-dlp {}, aria2c {}, ffmpeg {}; saving to {}", tools.ytDlp ?: "missing", tools.aria2c ?: "missing",
            tools.ffmpeg ?: "missing", config.dir)
        return tools
    }
}
