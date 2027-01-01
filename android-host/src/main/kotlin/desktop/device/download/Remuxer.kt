@file:OptIn(UnstableApi::class)

package desktop.device.download

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.inspector.MediaExtractorCompat
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import androidx.media3.muxer.SeekableMuxerOutput
import desktop.download.Outcome
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** The segment files of one rendition between two discontinuities, with the header fMP4 needs in front. The sound of a [silent] one is left out. */
internal class Stretch(val files: List<File>, val language: String? = null, private val silent: Boolean = false) {
    fun wants(format: Format) = MimeTypes.isVideo(format.sampleMimeType) || !silent && MimeTypes.isAudio(format.sampleMimeType)
}

/** What plays together from [startUs] on: the picture and, when it comes separately, the sound. */
internal class Run(val startUs: Long, val stretches: List<Stretch>)

/** Puts the segments of a stream into one MP4 as they are, without decoding anything. */
internal object Remuxer {
    /** The kinds of picture and sound in [stretch]. */
    fun formats(stretch: Stretch): List<Format> = open(stretch, TimestampAdjuster(BASE_US)).run {
        try { (0 until trackCount).map { kind(it) }.filter(stretch::wants) } finally { release() }
    }

    fun fits(format: Format): Boolean =
        format.sampleMimeType.let { it in Mp4Muxer.SUPPORTED_VIDEO_SAMPLE_MIME_TYPES || it in Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES }

    fun isTs(file: File): Boolean = RandomAccessFile(file, "r").use { it.length() > 188 && it.read() == 0x47 && run { it.seek(188); it.read() } == 0x47 }

    /** Writes [runs] to [output], one after the other. [check] is called often, and throws to stop it. */
    fun remux(runs: List<Run>, output: File, check: () -> Unit) {
        FileOutputStream(output).use { stream ->
            Mp4Muxer.Builder(SeekableMuxerOutput.of(stream)).build().use { muxer ->
                /** The muxer's tracks: the picture, then each sound in the order they are found. */
                val tracks = LinkedHashMap<String, Pair<Int, Format>>()
                var written = -1L
                for (run in runs) written = add(run, written, muxer, tracks, check)
            }
        }
    }

    /** Adds [run], no earlier than after [written], and returns the time of the last sample. */
    private fun add(run: Run, written: Long, muxer: Mp4Muxer, tracks: MutableMap<String, Pair<Int, Format>>, check: () -> Unit): Long {
        // One clock for all of them: it takes the first time it sees for zero, and the others count from there.
        val clock = TimestampAdjuster(BASE_US)
        val sources = ArrayList<Pair<MediaExtractorCompat, Map<Int, Int>>>()
        try {
            var sounds = 0
            for (stretch in run.stretches) {
                val source = open(stretch, clock)
                val into = HashMap<Int, Int>()
                sources += source to into
                for (t in 0 until source.trackCount) {
                    val format = source.kind(t).buildUpon().setLanguage(stretch.language ?: source.kind(t).language).build()
                    if (!stretch.wants(format) || !fits(format)) continue
                    val key = if (MimeTypes.isVideo(format.sampleMimeType)) "picture" else "sound ${sounds++}"
                    if (key == "picture" && key in tracks && into.values.any { it == tracks.getValue(key).first }) continue
                    val known = tracks[key]
                    // A track the film didn't start with has nothing to be the start of.
                    if (known == null && written >= 0) continue
                    if (known != null && !alike(known.second, format)) throw Stop(Outcome.Invalid("The stream changes its format on the way"))
                    into[t] = (known ?: (muxer.addTrack(format) to format).also { tracks[key] = it }).first
                    source.selectTrack(t)
                }
            }
            // Those that share a clock keep what is between them. A TS and an fMP4 don't, and bare AAC has none: they start together.
            val firsts = HashMap<String, Long>()
            for ((i, source) in sources.withIndex()) if (source.first.sampleTrackIndex >= 0) firsts.merge(clockOf(run.stretches[i], i), source.first.sampleTime, ::minOf)
            if (firsts.isEmpty()) return written
            val start = maxOf(run.startUs, written + 1)
            val shifts = sources.indices.associate { sources[it].first to start - (firsts[clockOf(run.stretches[it], it)] ?: 0) }
            var last = written
            var buffer = ByteBuffer.allocateDirect(1 shl 20)
            while (true) {
                check()
                val (source, into) = sources.filter { it.first.sampleTrackIndex >= 0 }.minByOrNull { it.first.sampleTime + shifts.getValue(it.first) } ?: break
                val size = source.sampleSize.toInt()
                if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect(size + size / 2)
                buffer.clear()
                source.readSampleData(buffer, 0)
                buffer.position(0).limit(size)
                val time = (source.sampleTime + shifts.getValue(source)).coerceAtLeast(0)
                val flags = if (source.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC != 0) C.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(into.getValue(source.sampleTrackIndex), buffer, BufferInfo(time, size, flags))
                last = maxOf(last, time)
                source.advance()
            }
            return last
        } finally {
            sources.forEach { it.first.release() }
        }
    }

    /** The clock starts here instead of at 0, so that sound from before the first picture isn't at a negative time. */
    private const val BASE_US = 10_000_000L

    /** An MP4 has one description for a track. A picture brings changes along in the stream itself, sound doesn't. */
    private fun alike(a: Format, b: Format) =
        a.sampleMimeType == b.sampleMimeType && (MimeTypes.isVideo(a.sampleMimeType) || a.sampleRate == b.sampleRate && a.channelCount == b.channelCount)

    private fun MediaExtractorCompat.kind(track: Int): Format = MediaFormatUtil.createFormatFromMediaFormat(getTrackFormat(track))

    private enum class Kind { TS, MP4, AAC }

    private fun kindOf(file: File): Kind {
        val magic = RandomAccessFile(file, "r").use { f -> ByteArray(8).also { f.read(it) } }
        return when {
            isTs(file) -> Kind.TS
            String(magic, 4, 4, Charsets.ISO_8859_1) in BOXES -> Kind.MP4
            // Mostly behind an ID3 tag.
            String(magic, 0, 3, Charsets.ISO_8859_1) == "ID3" || magic[0] == 0xFF.toByte() && magic[1].toInt() and 0xF6 == 0xF0 -> Kind.AAC
            else -> throw Stop(Outcome.Invalid("The stream is of a kind this device can't save"))
        }
    }

    /** What stands for the clock that [stretch], the [index]th of its run, takes its times from. */
    private fun clockOf(stretch: Stretch, index: Int): String = kindOf(stretch.files.first()).let { if (it == Kind.AAC) "$it $index" else "$it" }

    private fun open(stretch: Stretch, clock: TimestampAdjuster): MediaExtractorCompat {
        val first = stretch.files.first()
        val extractor = when (kindOf(first)) {
            Kind.TS -> TsExtractor(TsExtractor.MODE_HLS, 0, SubtitleParser.Factory.UNSUPPORTED, clock, DefaultTsPayloadReaderFactory(), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES)
            Kind.MP4 -> FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED)
            Kind.AAC -> AdtsExtractor()
        }
        val source = MediaExtractorCompat(ExtractorsFactory { arrayOf(extractor) }, DataSource.Factory { Joined(stretch.files) })
        try {
            source.setDataSource(Uri.fromFile(first), 0L)
        } catch (e: Exception) {
            source.release()
            throw if (e is IOException) Stop(Outcome.Invalid("The stream can't be read (${e.javaClass.simpleName})")) else e
        }
        return source
    }

    private val BOXES = setOf("ftyp", "styp", "moov", "moof", "sidx", "emsg", "prft", "free")
}

/** [files] read as one. */
@OptIn(UnstableApi::class)
private class Joined(private val files: List<File>) : BaseDataSource(false) {
    private var uri: Uri? = null
    private var next = 0
    private var open: RandomAccessFile? = null

    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        uri = spec.uri
        var skip = spec.position
        next = 0
        while (next < files.size && skip >= files[next].length()) skip -= files[next++].length()
        open = files.getOrNull(next++)?.let { RandomAccessFile(it, "r").apply { seek(skip) } }
        transferStarted(spec)
        return files.sumOf { it.length() } - spec.position
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            val file = open ?: return C.RESULT_END_OF_INPUT
            val n = file.read(buffer, offset, length)
            if (n > 0) return n.also(::bytesTransferred)
            file.close()
            open = files.getOrNull(next++)?.let { RandomAccessFile(it, "r") }
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (open != null) transferEnded()
        open?.close()
        open = null
    }
}
