package desktop.download

import desktop.config.DownloadConfig
import desktop.api.DownloadToolsDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * What came of one attempt at one link, after Cloudstream's `DownloadStatus`: [retrySame] says try this link once more
 * (resuming), [tryNext] says move on to the next link; neither stops the download.
 */
sealed interface Outcome {
    val retrySame: Boolean get() = false
    val tryNext: Boolean get() = false
    val message: String

    data class Success(val file: File) : Outcome { override val message get() = "Done" }
    /** Cut off after real progress: worth one resumed retry. */
    data class Partial(override val message: String) : Outcome { override val retrySame get() = true; override val tryNext get() = true }
    data class Failed(override val message: String) : Outcome { override val tryNext get() = true }
    /** The link can't be downloaded at all (wrong kind, too small to be a video). */
    data class Invalid(override val message: String) : Outcome { override val tryNext get() = true }
    /** Nothing another link would fix: no space, unwritable folder, missing tool. */
    data class BadConfig(override val message: String) : Outcome
}

/** One link to fetch into [dir] as [baseName].<ext>, with the request headers the link needs. */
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
            throw e
        }
        reader.join(5_000)
        ToolRun(process.exitValue(), synchronized(tail) { tail.toList() })
    } finally {
        tracker.cancel()
        ToolLedger.remove(process)
    }
}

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

/** [file] renamed to the extension its content has (hosts often serve Matroska from a URL without an extension). */
internal fun withRealExtension(file: File): File {
    val real = sniffContainer(file) ?: return file
    if (real == file.extension.lowercase()) return file
    val target = File(file.parentFile, "${file.nameWithoutExtension}.$real")
    return if (!target.exists() && file.renameTo(target)) target else file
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

private fun looksLikeHtml(file: File): Boolean {
    val head = runCatching { file.inputStream().use { it.readNBytes(512) } }.getOrDefault(ByteArray(0))
    val text = String(head, Charsets.ISO_8859_1).trimStart().lowercase()
    return text.startsWith("<!doctype html") || text.startsWith("<html") || text.startsWith("<head") || text.startsWith("<body")
}

internal fun aria2Command(path: String, req: EngineRequest, name: String, config: File?): List<String> {
    val n = req.connections.coerceIn(1, 16)
    return buildList {
        add(path)
        // Headers (cookies, the internal token) go in the config file; its path is all the process list shows.
        if (config != null) add("--conf-path=${config.absolutePath}")
        addAll(listOf("--continue=true", "--allow-overwrite=true", "--auto-file-renaming=false", "--file-allocation=none"))
        addAll(listOf("-x", "$n", "-s", "$n", "-k", "1M", "--max-tries=5", "--retry-wait=3", "--connect-timeout=30", "--timeout=60"))
        addAll(listOf("--summary-interval=1", "--console-log-level=warn", "--enable-color=false", "--download-result=hide"))
        addAll(listOf("-d", req.dir.absolutePath, "-o", name, req.url))
    }
}

private val URL_IN_TEXT = Regex("""\b[a-z][a-z0-9+.-]*://\S+""", RegexOption.IGNORE_CASE)

/**
 * What a failed aria2c run is called to the user. Its log lines can carry proxy URLs with credentials or signed upstream
 * URLs, and the message ends up in the row's error, so common exit codes get a fixed text and any other has its URLs removed.
 */
internal fun aria2Failure(exit: Int, lines: List<String>): String = when (exit) {
    3 -> "The file wasn't found on the server"
    9 -> "Not enough disk space"
    19 -> "Name lookup failed (DNS)"
    22 -> "The server sent a bad HTTP response"
    24 -> "The server refused the request (authorization failed)"
    else -> lines.lastOrNull { "errorCode=" in it || "ERROR" in it }?.substringAfter("errorCode=")?.let { URL_IN_TEXT.replace(it, "[url]").trim().take(200) }
        ?.takeIf { it.isNotEmpty() } ?: "aria2c exited with $exit"
}

/**
 * Plain files (Cloudstream's VIDEO links): aria2c, resumable through its `.aria2` control file. A result that isn't a
 * known video container and is under [minimumBytes] (or is an HTML page) is rejected as an error page; a real, small
 * video is kept.
 */
class Aria2cEngine(private val path: String, private val minimumBytes: Long = 64L shl 10) : DownloadEngine {
    override suspend fun download(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome {
        val ext = runCatching { URI(req.url).path }.getOrNull().orEmpty().substringAfterLast('/').substringAfterLast('.', "").lowercase()
            .takeIf { it in VIDEO_EXTENSIONS } ?: "mp4"
        val name = "${req.baseName}.$ext"
        var last: ToolProgress? = null
        val run = try {
            val onLine: (String) -> Unit = { line -> Aria2Progress.parse(line)?.let { last = it; onProgress(it) }; Unit }
            val config = aria2HeaderConfig(req.headers)
            if (config.isEmpty()) runTool(aria2Command(path, req, name, null), onLine = onLine)
            else withPrivateFile("cs-aria2-", config) { runTool(aria2Command(path, req, name, it), onLine = onLine) }
        } catch (e: ToolNotRunnable) {
            return Outcome.BadConfig("aria2c not found or not executable: $path")
        } catch (e: IOException) {
            return Outcome.BadConfig("Couldn't write aria2c's temporary header file: ${e.message}")
        }
        val file = File(req.dir, name)
        if (run.exit == 0) {
            if (sniffContainer(file) == null && (file.length() < minimumBytes || looksLikeHtml(file))) {
                val size = file.length()
                file.delete()
                return Outcome.Invalid("The file is too small or not a video ($size bytes)")
            }
            return Outcome.Success(withRealExtension(file))
        }
        val message = aria2Failure(run.exit, run.lines)
        return when (run.exit) {
            9, 15, 16, 17, 18 -> Outcome.BadConfig(message)
            3, 22, 24, 19 -> Outcome.Failed(message)
            else -> if ((last?.done ?: 0) > 1L shl 20) Outcome.Partial(message) else Outcome.Failed(message)
        }
    }
}

/**
 * Whether a finished file of [size] bytes is far too small for the [fetched] bytes that went into it: a remux of
 * data that isn't really video (a stream disguised as pictures) keeps almost none of it. Below a few MiB fetched,
 * a small result proves nothing, and a remux never legitimately drops below a tenth of its input.
 */
internal fun collapsed(size: Long, fetched: Long): Boolean = fetched >= 4L shl 20 && size * 10 < fetched

/**
 * The stem yt-dlp is told to write: [baseName] itself unless it holds something yt-dlp's own `expandvars`/`expanduser`
 * pass over the template would rewrite (`$VAR`, a leading `~`, neither of which can be escaped on POSIX), in which
 * case a stable hash of it, so a retry still resumes the same `.part` file. The caller renames the result.
 */
internal fun ytDlpStem(baseName: String): String =
    if ('$' in baseName || baseName.startsWith("~")) "cs-" + MessageDigest.getInstance("SHA-1").digest(baseName.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
    else baseName

/** The `-o` template for [stem], relative to the directory yt-dlp runs in: `%` doubled, so it prints literally. */
internal fun ytDlpOutputTemplate(stem: String): String = stem.replace("%", "%%") + ".%(ext)s"

internal fun ytDlpCommand(path: String, ffmpegPath: String?, req: EngineRequest, stem: String, config: File?): List<String> {
    val n = req.connections.coerceIn(1, 16)
    return buildList {
        add(path)
        add("--ignore-config")
        // Headers (cookies, the internal token) go in the config file; its path is all the process list shows.
        if (config != null) addAll(listOf("--config-locations", config.absolutePath))
        addAll(listOf("--no-cache-dir", "--no-playlist", "--no-mtime", "--continue", "--socket-timeout", "30"))
        addAll(listOf("-f", "bv*+ba/b", "-N", "$n", "--hls-prefer-native", "--retries", "5", "--fragment-retries", "10"))
        addAll(listOf("--newline", "--progress", "--progress-template", "download:${YtDlpProgress.PREFIX}%(progress)j"))
        addAll(listOf("--print", "after_move:filepath", "--no-simulate"))
        if (ffmpegPath != null) {
            // A bare name is looked up on PATH; yt-dlp would read it as a relative path.
            if ('/' in ffmpegPath) addAll(listOf("--ffmpeg-location", ffmpegPath))
            addAll(listOf("--remux-video", "mkv"))
        }
        addAll(listOf("-o", ytDlpOutputTemplate(stem), "--", req.url))
    }
}

/**
 * HLS (Cloudstream's M3U8 links): yt-dlp's own HLS downloader, which decrypts AES-128 itself, remuxed into Matroska
 * when ffmpeg is there. yt-dlp runs inside [EngineRequest.dir] with a relative `-o` template, so nothing in the
 * directory path is ever read as a template or expanded (`%` and `$` in a title or folder are safe); the final path
 * comes back from `--print after_move:filepath` because yt-dlp picks the extension.
 */
class YtDlpEngine(private val path: String, private val ffmpegPath: String?) : DownloadEngine {
    override suspend fun download(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome {
        val stem = ytDlpStem(req.baseName)
        val startedAt = System.currentTimeMillis()
        val dir = req.dir.absoluteFile.normalize()
        var last: ToolProgress? = null
        var finalPath: File? = null
        val run = try {
            val onLine: (String) -> Unit = { line ->
                val p = YtDlpProgress.parse(line)
                if (p != null) { last = p; onProgress(p) }
                else {
                    // Printed relative to the working directory, or absolute if yt-dlp ever resolves it.
                    val f = File(line.trim()).let { if (it.isAbsolute) it else File(dir, it.path) }.normalize()
                    if (f.parentFile == dir && f.name.startsWith("$stem.")) finalPath = f
                }
                Unit
            }
            val config = ytDlpHeaderConfig(req.headers)
            if (config.isEmpty()) runTool(ytDlpCommand(path, ffmpegPath, req, stem, null), dir, onLine)
            else withPrivateFile("cs-ytdlp-", config) { runTool(ytDlpCommand(path, ffmpegPath, req, stem, it), dir, onLine) }
        } catch (e: ToolNotRunnable) {
            return Outcome.BadConfig("yt-dlp not found or not executable: $path")
        } catch (e: IOException) {
            return Outcome.BadConfig("Couldn't write yt-dlp's temporary header file: ${e.message}")
        }
        if (run.exit == 0) {
            // The fallback only trusts video files this attempt wrote, never an older download that shares the name.
            val written = finalPath?.takeIf { it.isFile }
                ?: dir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("$stem.") && it.extension.lowercase() in VIDEO_EXTENSIONS && it.lastModified() >= startedAt - 2_000 }
                    .maxByOrNull { it.lastModified() }
                ?: return Outcome.Failed("yt-dlp finished without a file")
            val fetched = last?.done ?: 0L
            if (collapsed(written.length(), fetched)) {
                val size = written.length()
                written.delete()
                return Outcome.Invalid("The result is only ${size} bytes after downloading ${fetched / (1L shl 20)} MiB, so the stream isn't a video")
            }
            if (stem == req.baseName) return Outcome.Success(written)
            val target = File(dir, req.baseName + "." + written.extension)
            return Outcome.Success(runCatching { Files.move(written.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING).toFile() }.getOrDefault(written))
        }
        val error = run.lines.lastOrNull { it.startsWith("ERROR:") }?.removePrefix("ERROR:")?.trim() ?: "yt-dlp exited with ${run.exit}"
        return when {
            "No space left" in error || "Permission denied" in error || "Read-only file system" in error -> Outcome.BadConfig(error)
            "Unsupported URL" in error || "No video formats" in error || "DRM" in error -> Outcome.Invalid(error)
            (last?.done ?: 0) > 1L shl 20 && "HTTP Error 4" !in error -> Outcome.Partial(error)
            else -> Outcome.Failed(error)
        }
    }
}

/** Finds the download tools and their versions, once. */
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
