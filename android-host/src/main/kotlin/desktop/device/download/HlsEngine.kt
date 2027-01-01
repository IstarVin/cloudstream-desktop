@file:OptIn(UnstableApi::class)

package desktop.device.download

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import desktop.download.DownloadEngine
import desktop.download.EngineRequest
import desktop.download.Outcome
import desktop.download.ToolProgress
import desktop.download.collapsed
import desktop.download.filesOf
import desktop.download.finish
import desktop.download.spaceLeft
import desktop.download.wholeVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import okio.buffer
import okio.source
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * HLS (Cloudstream's M3U8 links), through this server's proxy, which decrypts it: the best picture and its sound, segment by segment,
 * then all of it in one MP4 ([Remuxer]). An MP4 written here can't hold every kind of sound; a stream with another one stays the MPEG-TS
 * it is, if it is one without a break in its times.
 *
 * Whole segments are what a later run goes on from. Their names don't say whose they are, and a provider can answer with another
 * version of the film the next time. So the playlist's shape is noted, and one segment fetched again: unless both are the same, the
 * download starts over.
 */
class HlsEngine(
    private val client: () -> OkHttpClient,
    private val waitsMs: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 8_000),
    private val turns: Turns = Turns(),
    /** Free bytes for files in a folder, null when that can't be told. */
    private val space: (File) -> Long? = ::spaceLeft,
) : DownloadEngine {
    /**
     * The proxy says nothing until it has all of an encrypted segment, which takes minutes over a slow line. It notices by itself when
     * the host stops sending, so this only has to end a wait for a proxy that got stuck.
     */
    private val patient by lazy { client().newBuilder().readTimeout(PATIENCE_MIN, TimeUnit.MINUTES).build() }

    private class Part(val url: String, val from: Long, val length: Long, val file: File) {
        val range get() = if (length == C.LENGTH_UNSET.toLong()) null else from until from + length
    }

    private class Segment(val part: Part, val header: Part?, val startUs: Long, val durationUs: Long, val stretch: Int)
    /** [silent]: there is sound of its own for this one, which plays instead of what its segments may have. */
    private class Rendition(val segments: List<Segment>, val language: String?, val silent: Boolean) {
        fun stretch(segments: List<Segment>) = Stretch(segments.files(), language, silent)
    }

    override suspend fun download(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome {
        wholeVideo(req.dir, req.baseName)?.let { return Outcome.Success(it) }
        val fetched = AtomicInteger()
        return try {
            Attempt(req, onProgress, fetched).run()
        } catch (e: IOException) {
            val outcome = trouble(e, req.dir)
            if (outcome is Outcome.Failed && outcome.transient && fetched.get() > 0) Outcome.Partial(outcome.message) else outcome
        } finally {
            // Half a segment, or half a video, is of no use to anyone.
            filesOf(req.dir, req.baseName).filter { it.name.endsWith(TEMPORARY) }.forEach { it.delete() }
        }
    }

    private inner class Attempt(private val req: EngineRequest, private val onProgress: (ToolProgress) -> Unit, private val fetched: AtomicInteger) {
        private val meter = Meter(onProgress)
        private val done = AtomicLong()
        private val doneUs = AtomicLong()
        /** Bytes of segments an earlier run left that [done] doesn't have yet: they already take up their room. */
        private val waiting = AtomicLong()

        suspend fun run(): Outcome {
            val renditions = renditions()
            val shape = renditions.joinToString("\n") { r -> "${r.segments.size} ${r.segments.sumOf { it.durationUs }} ${r.segments.count { it.part.range != null }} ${r.segments.last().stretch}" }
            checkEarlier(renditions, shape)
            val totalUs = renditions.sumOf { r -> r.segments.sumOf { it.durationUs } }
            waiting.set(renditions.sumOf { r -> r.segments.sumOf { it.part.file.length() } })
            // The start of each first: it says whether this device can save the stream at all.
            for (r in renditions) get(r.segments.first(), totalUs)
            val formats = renditions.flatMap { Remuxer.formats(it.stretch(it.segments.take(1))) }
            val join = !accepts(formats, renditions)
            // By time, the picture with its sound: how large the whole is gets guessed from what is here, and sound is far smaller.
            fetchAll(renditions.flatMap { it.segments.drop(1) }.sortedBy { it.startUs }, totalUs)
            return turns.join { withContext(Dispatchers.IO) { put(renditions, join) } }
        }

        // ---- what there is to fetch

        private suspend fun renditions(): List<Rendition> {
            val top = playlist(req.url)
            if (top is HlsMediaPlaylist) return listOf(rendition(top, "v", null))
            top as HlsMultivariantPlaylist
            val best = top.variants.maxWithOrNull(compareBy({ minOf(it.format.width, it.format.height) }, { soundFits(it.format, top, it.audioGroupId) }, { it.format.bitrate }))
                ?: throw Stop(Outcome.Invalid("The playlist lists no streams"))
            val sounds = top.audios.filter { it.groupId == best.audioGroupId }
            // One without an address is in the picture's own segments.
            val sound = sounds.maxByOrNull { (if (it.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) 2 else 0) + (if (it.format.selectionFlags and C.SELECTION_FLAG_AUTOSELECT != 0) 1 else 0) }
                ?.takeIf { it.url != null && it.url != best.url }
            val picture = rendition(media(best.url), "v", null, silent = sound != null)
            return listOfNotNull(picture, sound?.let { rendition(media(it.url!!), "a", it.format.language) })
        }

        /** Whether the sound that goes with a variant is one the MP4 can hold, as far as the playlist says. */
        private fun soundFits(format: Format, top: HlsMultivariantPlaylist, group: String?): Boolean {
            val codecs = listOfNotNull(format.codecs, top.audios.firstOrNull { it.groupId == group }?.format?.codecs).joinToString(",")
            return codecs.split(',').mapNotNull { MimeTypes.getMediaMimeType(it.trim()) }.filter(MimeTypes::isAudio)
                .all { Remuxer.fits(Format.Builder().setSampleMimeType(it).build()) }
        }

        private suspend fun media(url: Uri): HlsMediaPlaylist = playlist(url.toString()) as? HlsMediaPlaylist ?: throw Stop(Outcome.Invalid("The playlist lists only playlists"))

        private suspend fun playlist(url: String): HlsPlaylist = persist {
            patient.fetch(request(url, null)) { res ->
                if (!res.isSuccessful) throw Stop(refusal(res.code))
                val text = res.body.bytes()
                if (!text.decodeToString().trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U")) throw Stop(Outcome.Failed("The host sent something else than a playlist"))
                try {
                    HlsPlaylistParser().parse(Uri.parse(res.request.url.toString()), text.inputStream())
                } catch (_: ParserException) {
                    throw Stop(Outcome.Invalid("The playlist can't be read"))
                }
            }
        }

        private fun rendition(list: HlsMediaPlaylist, name: String, language: String?, silent: Boolean = false): Rendition {
            if (!list.hasEndTag) throw Stop(Outcome.Invalid("Live streams can't be downloaded"))
            val there = list.segments.filter { !it.hasGapTag }
            if (there.isEmpty()) throw Stop(Outcome.Invalid("The playlist is empty"))
            // The proxy leaves only those in that it couldn't decrypt.
            if (there.any { it.fullSegmentEncryptionKeyUri != null }) throw Stop(Outcome.Invalid("The stream is encrypted in a way that can't be saved"))
            fun part(s: HlsMediaPlaylist.SegmentBase, file: String) =
                Part(UriUtil.resolve(list.baseUri, s.url), s.byteRangeOffset, s.byteRangeLength, File(req.dir, file))
            val headers = LinkedHashMap<Pair<String, Long>, Part>()
            return Rendition(there.mapIndexed { n, s ->
                val header = s.initializationSegment?.let { h ->
                    headers.getOrPut(h.url to h.byteRangeOffset) { part(h, "${req.baseName}.h$name${headers.size}") }
                }
                Segment(part(s, segmentName(req.baseName, name, n)), header, s.relativeStartTimeUs, s.durationUs, list.discontinuitySequence + s.relativeDiscontinuitySequence)
            }, language, silent)
        }

        // ---- what is here already

        /** Deletes what an earlier run left unless it is of the same stream. */
        private suspend fun checkEarlier(renditions: List<Rendition>, shape: String) {
            val note = File(req.dir, req.baseName + ".hls")
            val left = filesOf(req.dir, req.baseName).filter { it != note }
            val same = left.isNotEmpty() && note.isFile && note.readText() == shape && renditions.all { r ->
                val here = r.segments.filter { it.part.file.isFile }
                // With all of them here there is nothing to mix them up with.
                here.isEmpty() || here.size == r.segments.size || here.first().part.let { part -> load(part).let { again -> alike(again, part.file).also { again.delete() } } }
            }
            if (!same) {
                left.forEach { it.delete() }
                note.writeText(shape)
            }
            // Of the headers nothing would tell: they are small, so they are fetched again.
            renditions.flatMap { it.segments }.mapNotNull { it.header }.distinct().forEach { it.file.delete() }
        }

        // ---- fetching

        private fun request(url: String, range: LongRange?) = Request.Builder().url(url).apply {
            req.headers.forEach { (k, v) -> header(k, v) }
            header("Accept-Encoding", "identity")
            if (range != null) header("Range", "bytes=${range.first}-${range.last}")
        }.build()

        /** Fetches [part] into a file beside its own, which it returns: a segment can be too large to be held in memory with others. */
        private suspend fun load(part: Part): File = persist {
            turns.segment(req.connections) {
                patient.fetch(request(part.url, part.range)) { res ->
                    if (!res.isSuccessful) throw Stop(refusal(res.code))
                    val half = File(part.file.path + TEMPORARY)
                    val source = res.body.source()
                    // The host doesn't send parts of a file.
                    val cut = part.range != null && res.code == 200
                    if (cut) try { source.skip(part.from) } catch (_: EOFException) { throw IOException("not the part") }
                    val size = half.outputStream().use { source.copyTo(it, if (cut) part.length else Long.MAX_VALUE) }
                    if (size == 0L) throw IOException("empty")
                    if (part.range != null && size != part.length) throw IOException("not the part")
                    half
                }
            }
        }

        /** [block] again after each of [waitsMs] while it fails. A refusal is asked about twice more: some hosts mean it only for a moment. */
        private suspend fun <T> persist(block: suspend () -> T): T {
            for ((n, wait) in waitsMs.withIndex()) {
                try {
                    return block()
                } catch (e: IOException) {
                    val outcome = trouble(e, req.dir)
                    if (outcome !is Outcome.Failed || !outcome.transient && n >= 2) throw e
                }
                delay(wait)
            }
            return block()
        }

        private suspend fun store(part: Part): Int {
            if (part.file.isFile) return part.file.length().toInt()
            val half = load(part)
            if (!half.renameTo(part.file)) throw IOException("rename")
            return part.file.length().toInt()
        }

        private suspend fun get(segment: Segment, totalUs: Long) {
            segment.header?.let { store(it) }
            val had = segment.part.file.isFile
            val size = store(segment.part).toLong()
            if (!had) fetched.incrementAndGet()
            if (had) waiting.addAndGet(-size)
            val now = done.addAndGet(size)
            val us = doneUs.addAndGet(segment.durationUs)
            // How large the rest is can only be guessed, from what is here so far.
            val total = if (us > 0) (now.toDouble() / us * totalUs).toLong().coerceAtLeast(now) else 0
            meter.add(if (had) 0 else size, now, total)
            if (us >= totalUs / 10) checkRoom(now + waiting.get(), total)
        }

        /**
         * Ends a download there is no room for now, instead of when all of it is here. The segments stay until the video made of them is
         * whole, so it takes [done] once more and what is missing of [total] twice. Of that guess only three quarters count: a film that
         * may fit goes on.
         */
        private fun checkRoom(done: Long, total: Long) {
            val room = space(req.dir) ?: return
            if (done + (total - done).coerceAtLeast(0) * 3 / 2 > room)
                throw Stop(Outcome.NoSpace("Not enough disk space: %.1f GB needed until it is done, %.1f GB free".format(Locale.ROOT, (done + (total - done) * 2) / 1e9, room / 1e9)))
        }

        private suspend fun fetchAll(segments: List<Segment>, totalUs: Long) = coroutineScope {
            // Headers first and one by one, as many segments share each.
            segments.mapNotNull { it.header }.distinct().forEach { store(it) }
            val next = AtomicInteger()
            repeat(req.connections.coerceIn(1, 16)) {
                launch { while (true) get(segments.getOrNull(next.getAndIncrement()) ?: break, totalUs) }
            }
        }

        // ---- putting it together

        /** Whether it all fits in an MP4. False when it has to stay as it is, and an error when it can't. */
        private fun accepts(formats: List<Format>, renditions: List<Rendition>): Boolean {
            if (formats.isEmpty()) throw Stop(Outcome.Invalid("The stream has neither picture nor sound"))
            val pictures = formats.filter { MimeTypes.isVideo(it.sampleMimeType) }
            val sounds = formats - pictures.toSet()
            if (pictures.all(Remuxer::fits) && (sounds.isEmpty() || sounds.any(Remuxer::fits))) return true
            val only = renditions.singleOrNull()?.segments
            if (only != null && only.all { it.stretch == only[0].stretch } && Remuxer.isTs(only[0].part.file)) return false
            val kind = formats.first { !Remuxer.fits(it) }.sampleMimeType.orEmpty().substringAfter('/')
            throw Stop(Outcome.Invalid("This device can't save a stream with ${NAMES[kind] ?: kind}"))
        }

        private suspend fun put(renditions: List<Rendition>, join: Boolean): Outcome = coroutineScope {
            val parts = renditions.flatMap { it.segments }.map { it.part.file }
            val size = parts.sumOf { it.length() }
            onProgress(ToolProgress(size, size, 0, null))
            if ((space(req.dir) ?: Long.MAX_VALUE) < size) return@coroutineScope Outcome.NoSpace()
            val output = File(req.dir, req.baseName + ".video" + TEMPORARY)
            val pace = turns.pace()
            val check = { ensureActive(); pace() }
            if (join) output.outputStream().use { out -> parts.forEach { it.source().buffer().use { part -> part.copyTo(out, Long.MAX_VALUE, check) } } }
            else try {
                Remuxer.remux(runs(renditions), output, check)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                // Media3's own, for something it can't take. Without it this link would be tried again and again.
                throw Stop(Outcome.Invalid("The stream can't be put into one file (${e.message?.take(100) ?: e.javaClass.simpleName})"))
            }
            if (collapsed(output.length(), size)) return@coroutineScope Outcome.Invalid("There is hardly any video in the stream")
            finish(output, req.baseName, otherwise = if (join) "ts" else "mp4").also { filesOf(req.dir, req.baseName).filter { f -> f != it.file }.forEach { f -> f.delete() } }
        }

        private fun runs(renditions: List<Rendition>): List<Run> = renditions[0].segments.groupBy { it.stretch }.map { (stretch, segments) ->
            val beside = renditions.drop(1).mapNotNull { r -> r.segments.filter { it.stretch == stretch }.takeIf { it.isNotEmpty() }?.let(r::stretch) }
            Run(segments.first().startUs, listOf(renditions[0].stretch(segments)) + beside)
        }
    }

    private companion object {
        /** The files of these segments, each header in front of the first it belongs to. */
        private fun List<Segment>.files(): List<File> = flatMapIndexed { i, s -> listOfNotNull(s.header?.file?.takeIf { i == 0 || this[i - 1].header != s.header }, s.part.file) }

        const val PATIENCE_MIN = 10L

        /** Writes what this still has, up to [most] bytes, and returns how much that was. (Its own streams give 8 KB at a time.) */
        private fun BufferedSource.copyTo(out: OutputStream, most: Long, check: () -> Unit = {}): Long {
            val chunk = ByteArray(64 shl 10)
            var done = 0L
            while (done < most) {
                check()
                var n = 0
                val room = minOf(chunk.size.toLong(), most - done).toInt()
                while (n < room) {
                    val got = read(chunk, n, room - n)
                    if (got < 0) break
                    n += got
                }
                out.write(chunk, 0, n)
                done += n
                if (n < room) break
            }
            return done
        }

        private fun alike(a: File, b: File): Boolean = a.length() == b.length() && a.source().buffer().use { x ->
            b.source().buffer().use { y ->
                var left = a.length()
                while (left > 0) {
                    val n = minOf(left, 64L shl 10)
                    if (x.readByteString(n) != y.readByteString(n)) return@use false
                    left -= n
                }
                true
            }
        }

        const val TEMPORARY = ".tmp"
        val NAMES = mapOf("ac3" to "Dolby Digital sound (AC-3)", "eac3" to "Dolby Digital Plus sound (E-AC-3)", "eac3-joc" to "Dolby Atmos sound",
            "mpeg" to "MP3 sound", "mpeg-L2" to "MP2 sound", "ac4" to "Dolby AC-4 sound", "vnd.dts" to "DTS sound")
    }
}
