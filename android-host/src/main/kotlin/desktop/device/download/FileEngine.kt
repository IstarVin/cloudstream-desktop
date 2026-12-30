package desktop.device.download

import desktop.download.DownloadEngine
import desktop.download.EngineRequest
import desktop.download.Outcome
import desktop.download.ToolProgress
import desktop.download.VIDEO_EXTENSIONS
import desktop.download.finish
import desktop.download.isPage
import desktop.download.sniffContainer
import desktop.download.wholeVideo
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI

/**
 * Plain files (Cloudstream's VIDEO links) over one connection. A host that fails is asked again after each of [waitsMs], which
 * start over whenever it sent something.
 *
 * To go on with a file, a little of what is there already is fetched once more: only when it comes back the same does the rest go
 * behind it. A link loaded again may lead to another host or another version of the film.
 */
class FileEngine(
    private val client: () -> OkHttpClient,
    private val waitsMs: List<Long> = listOf(2_000, 4_000, 8_000, 15_000, 15_000),
    private val minimumBytes: Long = 64L shl 10,
    private val turns: Turns = Turns(),
) : DownloadEngine {
    /** There is another file at the address than the one some of is here. */
    private class Replaced : IOException()

    override suspend fun download(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome {
        wholeVideo(req.dir, req.baseName)?.let { return Outcome.Success(it) }
        val file = File(req.dir, req.baseName + PART)
        /** How long the whole file is, once a host has said so. */
        val size = File(req.dir, req.baseName + ".size")
        val meter = Meter(onProgress)
        val had = file.length()
        var tries = 0
        while (true) {
            val before = file.length()
            val outcome = try {
                if (size.total() != before || before == 0L) attempt(req, file, size, meter)
                return accept(req, file, size)
            } catch (_: Replaced) {
                file.delete()
                size.delete()
                Outcome.Failed("The host sends another file every time", transient = true)
            } catch (e: IOException) {
                trouble(e, req.dir)
            }
            if (file.length() > before) tries = 0
            val again = outcome is Outcome.Failed && outcome.transient
            if (!again || tries == waitsMs.size) return if (again && file.length() > had) Outcome.Partial(outcome.message) else outcome
            delay(waitsMs[tries++])
        }
    }

    private fun File.total(): Long? = takeIf { it.isFile }?.readText()?.toLongOrNull()

    private suspend fun attempt(req: EngineRequest, file: File, size: File, meter: Meter) {
        val had = file.length()
        val from = (had - OVERLAP).coerceAtLeast(0)
        val request = Request.Builder().url(req.url).apply {
            req.headers.forEach { (k, v) -> header(k, v) }
            // Packed on the way it would have another length than the file.
            header("Accept-Encoding", "identity")
            if (had > 0) header("Range", "bytes=$from-")
        }.build()
        client().fetch(request) { res ->
            // Nothing after what is there: it has all of it, or is about another file.
            if (res.code == 416) throw Replaced()
            if (!res.isSuccessful) throw Stop(refusal(res.code))
            if (res.peekBody(512).bytes().let(::isPage)) {
                // A host that is busy, or whose link has expired, says so in a page. What is here already can still be of use.
                throw Stop(if (had > 0) Outcome.Failed(NOT_THE_REST) else Outcome.Invalid("The host sent a page instead of a video"))
            }
            if (res.code == 206) goOn(res, file, size, from, had, meter)
            // It doesn't send parts of a file, so there is only the beginning to start from.
            else save(res, file, size, 0, res.body.contentLength().coerceAtLeast(0), meter)
        }
    }

    private suspend fun goOn(res: Response, file: File, size: File, from: Long, had: Long, meter: Meter) {
        val (start, total) = res.header("Content-Range")?.let(CONTENT_RANGE::find)?.destructured ?: throw Stop(Outcome.Failed(NOT_THE_REST))
        if (start.toLong() != from) throw Stop(Outcome.Failed(NOT_THE_REST))
        val whole = total.toLongOrNull() ?: 0
        if (whole > 0 && size.total().let { it != null && it != whole }) throw Replaced()
        val again = ByteArray((had - from).toInt())
        val here = ByteArray(again.size)
        if (!res.body.source().request(again.size.toLong())) throw IOException("cut off")
        res.body.source().readFully(again)
        RandomAccessFile(file, "r").use { it.seek(from); it.readFully(here) }
        if (!again.contentEquals(here)) throw Replaced()
        save(res, file, size, had, whole, meter)
    }

    /** Writes what [res] still has to [file] from [at] on. */
    private suspend fun save(res: Response, file: File, size: File, at: Long, total: Long, meter: Meter) {
        if (total > 0) size.writeText("$total") else size.delete()
        RandomAccessFile(file, "rw").use { out ->
            out.setLength(at)
            out.seek(at)
            var done = at
            val input = res.body.byteStream()
            val chunk = ByteArray(128 shl 10)
            var more = true
            while (more) turns.transfer {
                val end = done + SLICE
                while (more && done < end) {
                    val n = input.read(chunk)
                    if (n < 0) { more = false; break }
                    out.write(chunk, 0, n)
                    done += n
                    meter.add(n.toLong(), done, total)
                }
            }
            if (total > 0 && done != total) throw IOException("cut off")
        }
    }

    /** The finished [file] under a name that says so, or why it isn't a video. */
    private fun accept(req: EngineRequest, file: File, size: File): Outcome {
        size.delete()
        if (sniffContainer(file) == null && file.length() < minimumBytes) {
            val bytes = file.length()
            file.delete()
            return Outcome.Invalid("The file is too small or not a video ($bytes bytes)")
        }
        val named = runCatching { URI(req.url).path }.getOrNull().orEmpty().substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return finish(file, req.baseName, otherwise = named.takeIf { it in VIDEO_EXTENSIONS } ?: "mp4")
    }

    private companion object {
        const val OVERLAP = 64L shl 10
        /** How much is fetched before another download may have its turn. */
        const val SLICE = 4L shl 20
        const val NOT_THE_REST = "The host sent something else than the rest of the video"
        val CONTENT_RANGE = Regex("""bytes (\d+)-\d+/(\d+|\*)""")
    }
}
