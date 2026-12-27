@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.text.CueDecoder
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import desktop.player.SubtitleLine
import io.github.peerless2012.ass.media.AssHandler
import java.util.concurrent.ConcurrentHashMap

/*
 * Showing subtitles earlier or later than their file says, which Media3 can't do.
 *
 * Text subtitles are then drawn from a list of the file's cues instead of by Media3's renderer. That one only knows the
 * cues from the current position on, so after a seek the lines a delay still has to show would be missing. libass has
 * every line it was given, so for ASS its clock is moved.
 */

/** What the renderers, on the playback thread, share with the rest of the player. */
internal class SubtitleSync {
    /** How much later subtitles are shown than their file says; negative for earlier. */
    @Volatile var delayUs = 0L

    /** The lines are being listed, so the ones to come are wanted too. */
    @Volatile var listing = false

    /** The cues of whole subtitle files, by the id of their track without the prefix Media3 gives it. */
    val files = ConcurrentHashMap<String, CueList>()

    /** The stream's own subtitles as far as they were read, by the id of their track. */
    private val read = ConcurrentHashMap<String, CueList>()
    private var period: Any? = null

    val ahead get() = listing || delayUs != 0L

    fun file(trackId: String?) = files[trackId.orEmpty().substringAfterLast(':')]

    fun cues(trackId: String?) = file(trackId) ?: read[trackId.orEmpty()]

    /** The list for [format]'s track in the media [periodUid] belongs to. Those of the media before it go. */
    fun reading(format: Format, periodUid: Any): CueList {
        if (period != periodUid) {
            period = periodUid
            read.clear()
        }
        return read.getOrPut(format.id.orEmpty()) { CueList(format.cueReplacementBehavior == Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE) }
    }
}

/** The cues of a subtitle by their times in the file. With [replaces] each ends when the next one starts. */
internal class CueList(private val replaces: Boolean) {
    /** What is on screen [from] a time [until] another. */
    class Shown(val cues: List<Cue>, val from: Long, val until: Long)

    private val entries = ArrayList<CuesWithTiming>()

    /** Counts the changes. */
    @Volatile var version = 0
        private set

    @Synchronized fun add(cues: CuesWithTiming) {
        if (cues.startTimeUs == C.TIME_UNSET) return
        var at = entries.size
        while (at > 0 && entries[at - 1].startTimeUs > cues.startTimeUs) at--
        // Read before, ahead of a seek.
        var same = at - 1
        while (same >= 0 && entries[same].startTimeUs == cues.startTimeUs) if (same(entries[same--], cues)) return
        entries.add(at, cues)
        // Pictures are large, and are only drawn from here: a few minutes of them do.
        if (cues.cues.any { it.bitmap != null }) while (entries.size > MAX_PICTURES) entries.removeAt(0)
        version++
    }

    private fun same(a: CuesWithTiming, b: CuesWithTiming) =
        a.durationUs == b.durationUs && a.cues.map { it.text?.toString() } == b.cues.map { it.text?.toString() }

    private fun end(at: Int): Long {
        val entry = entries[at]
        val next = if (replaces || entry.durationUs == C.TIME_UNSET) entries.getOrNull(at + 1)?.startTimeUs ?: Long.MAX_VALUE else Long.MAX_VALUE
        return if (entry.durationUs == C.TIME_UNSET) next else minOf(entry.endTimeUs, next)
    }

    @Synchronized fun at(timeUs: Long): Shown {
        val cues = mutableListOf<Cue>()
        var from = Long.MIN_VALUE
        var until = Long.MAX_VALUE
        for (i in entries.indices) {
            val start = entries[i].startTimeUs
            if (start > timeUs) {
                until = minOf(until, start)
                break
            }
            val end = end(i)
            from = maxOf(from, start)
            if (end > timeUs) {
                until = minOf(until, end)
                cues += entries[i].cues
            } else from = maxOf(from, end)
        }
        return Shown(cues, from, until)
    }

    /** The lines of text, one for each cue. */
    @Synchronized fun lines(): List<SubtitleLine> = entries.flatMapIndexed { i, entry ->
        val start = entry.startTimeUs / 1000
        val end = end(i).let { if (it == Long.MAX_VALUE) start else it / 1000 }
        entry.cues.mapNotNull { cue -> cue.text?.let { SubtitleLine(start, end, it.toString()) } }
    }

    companion object {
        private const val MAX_PICTURES = 100

        /** The cues of a subtitle file, read as the player itself reads it. */
        fun of(file: ByteArray, mimeType: String): CueList {
            val parser = DefaultSubtitleParserFactory().create(Format.Builder().setSampleMimeType(mimeType).build())
            val list = CueList(parser.cueReplacementBehavior == Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE)
            parser.parse(file, SubtitleParser.OutputOptions.allCues(), list::add)
            return list
        }
    }
}

/** Makes [base]'s renderers with the ones for subtitles following [sync]. [base] is to come with libass's own. */
internal class SyncRenderersFactory(private val base: RenderersFactory, private val ass: AssHandler, private val sync: SubtitleSync) : RenderersFactory {
    override fun createRenderers(
        eventHandler: Handler,
        videoRendererEventListener: VideoRendererEventListener,
        audioRendererEventListener: AudioRendererEventListener,
        textRendererOutput: TextOutput,
        metadataRendererOutput: MetadataOutput,
    ): Array<Renderer> {
        val output = CueSwitch(textRendererOutput)
        return base.createRenderers(eventHandler, videoRendererEventListener, audioRendererEventListener, output, metadataRendererOutput).map {
            when {
                it.trackType == C.TRACK_TYPE_TEXT -> SyncTextRenderer(it, sync, output, eventHandler)
                it.name == "AssRenderer" -> SyncAssRenderer(it, sync, ass)
                else -> it
            }
        }.toTypedArray()
    }
}

/** Passes on what Media3's renderer shows, unless delayed cues are shown in its place. On the player's thread. */
private class CueSwitch(private val output: TextOutput) : TextOutput {
    private var replaced = false
    private var usual = CueGroup.EMPTY_TIME_ZERO

    @Deprecated("Deprecated in Java")
    override fun onCues(cues: List<Cue>) {
        @Suppress("DEPRECATION")
        if (!replaced) output.onCues(cues)
    }

    override fun onCues(cueGroup: CueGroup) {
        usual = cueGroup
        if (!replaced) output.onCues(cueGroup)
    }

    /** Shows [cues], or with null what Media3's renderer has. */
    fun show(cues: CueGroup?) {
        replaced = cues != null
        val shown = cues ?: usual
        @Suppress("DEPRECATION")
        output.onCues(shown.cues)
        output.onCues(shown)
    }
}

private class SyncAssRenderer(renderer: Renderer, private val sync: SubtitleSync, private val ass: AssHandler) : ForwardingRenderer(renderer) {
    private var drawnWith = 0L

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        val delay = sync.delayUs
        super.render(positionUs - delay, elapsedRealtimeUs)
        // It draws every third time only, and a paused video has no next one.
        if (delay != drawnWith) {
            drawnWith = delay
            ass.videoTimeCallback?.invoke(ass.videoTime)
        }
    }
}

private class SyncTextRenderer(
    renderer: Renderer,
    private val sync: SubtitleSync,
    private val output: CueSwitch,
    private val outputHandler: Handler,
) : ForwardingRenderer(renderer) {
    /** Media3's own stream, which it knows this renderer by. */
    private var source: SampleStream? = null
    private var ahead: ReadAheadStream? = null
    private var format: Format? = null
    private var streamOffsetUs = 0L

    /** The delayed cues on screen, with the list and its version they are from; null while Media3's renderer draws. */
    private var shown: CueList.Shown? = null
    private var shownFrom: CueList? = null
    private var shownVersion = 0

    override fun enable(
        configuration: RendererConfiguration, formats: Array<Format>, stream: SampleStream, positionUs: Long, joining: Boolean,
        mayRenderStartOfStream: Boolean, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId,
    ) = super.enable(configuration, formats, follow(formats, stream, offsetUs, mediaPeriodId), positionUs, joining, mayRenderStartOfStream, startPositionUs, offsetUs, mediaPeriodId)

    override fun replaceStream(formats: Array<Format>, stream: SampleStream, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) =
        super.replaceStream(formats, follow(formats, stream, offsetUs, mediaPeriodId), startPositionUs, offsetUs, mediaPeriodId)

    private fun follow(formats: Array<Format>, stream: SampleStream, offsetUs: Long, period: MediaSource.MediaPeriodId): SampleStream {
        source = stream
        streamOffsetUs = offsetUs
        format = formats.firstOrNull()?.takeIf { it.shiftable }
        // Closed captions inside the video are decoded as they are shown, and libass has the lines of ASS.
        ahead = format?.takeIf { !it.ass }?.let { ReadAheadStream(stream, sync, sync.reading(it, period.periodUid), it.pictures) }
        return ahead ?: stream
    }

    override fun getStream(): SampleStream? = source?.takeIf { super.getStream() != null }

    override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) {
        ahead?.clear()
        super.resetPosition(positionUs, sampleStreamIsResetToKeyFrame)
    }

    override fun disable() {
        super.disable()
        source = null
        ahead = null
        format = null
        usual()
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        super.render(positionUs, elapsedRealtimeUs)
        ahead?.fill()
        val delay = sync.delayUs
        val cues = if (delay == 0L || ahead == null) null else sync.cues(format?.id)
        if (cues == null) return usual()
        val time = positionUs - streamOffsetUs - delay
        shown?.let { if (cues === shownFrom && cues.version == shownVersion && time >= it.from && time < it.until) return }
        shownFrom = cues
        shownVersion = cues.version
        val now = cues.at(time)
        shown = now
        outputHandler.post { output.show(CueGroup(now.cues, positionUs - streamOffsetUs)) }
    }

    /** Has Media3's renderer draw again. */
    private fun usual() {
        if (shown == null) return
        shown = null
        shownFrom = null
        outputHandler.post { output.show(null) }
    }
}

/** Subtitles whose lines have their times beside them, so that they can be shown at others: all but closed captions. */
internal val Format.shiftable get() = sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES
internal val Format.ass get() = codecs == MimeTypes.TEXT_SSA || sampleMimeType == MimeTypes.TEXT_SSA
private val Format.pictures get() = codecs == MimeTypes.APPLICATION_PGS || codecs == MimeTypes.APPLICATION_DVBSUBS || codecs == MimeTypes.APPLICATION_VOBSUB

/**
 * Notes in [cues] what is read from [source]. Media3's renderer reads a second ahead; while [SubtitleSync.ahead] says so
 * everything that has loaded is read, and kept here until the renderer asks for it. On the playback thread.
 */
private class ReadAheadStream(
    private val source: SampleStream,
    private val sync: SubtitleSync,
    private val cues: CueList,
    /** Costly to decode, so only when they are needed. */
    private val pictures: Boolean,
) : SampleStream {
    /** A [format], a sample, or with neither the end. */
    private class Item(val format: Format? = null, val timeUs: Long = 0, val data: ByteArray? = null)

    private val waiting = ArrayDeque<Item>()
    private var format: Format? = null
    private val decoder = CueDecoder()
    private val holder = FormatHolder()
    private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

    fun clear() = waiting.clear()

    fun fill() {
        if (!sync.ahead) return
        while (waiting.lastOrNull().let { it == null || it.format != null || it.data != null }) {
            buffer.clear()
            when (source.readData(holder, buffer, 0)) {
                C.RESULT_FORMAT_READ -> waiting += Item(format = holder.format.also { format = it })
                C.RESULT_BUFFER_READ -> {
                    if (!buffer.isEndOfStream) note(buffer)
                    waiting += if (buffer.isEndOfStream) Item() else Item(timeUs = buffer.timeUs, data = buffer.written())
                }
                else -> return
            }
        }
    }

    private fun DecoderInputBuffer.written(): ByteArray {
        val from = data ?: return ByteArray(0)
        return from.array().copyOfRange(from.arrayOffset(), from.arrayOffset() + from.position())
    }

    private fun note(read: DecoderInputBuffer) {
        val bytes = read.data ?: return
        cues.add(decoder.decode(read.timeUs, bytes.array(), bytes.arrayOffset(), bytes.position()))
    }

    override fun isReady() = waiting.isNotEmpty() || source.isReady

    override fun maybeThrowError() {
        if (waiting.isEmpty()) source.maybeThrowError()
    }

    override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
        val peek = readFlags and SampleStream.FLAG_PEEK != 0
        val data = readFlags and SampleStream.FLAG_OMIT_SAMPLE_DATA == 0
        val next = waiting.firstOrNull()
        if (next == null) {
            val result = source.readData(formatHolder, buffer, readFlags)
            if (result == C.RESULT_FORMAT_READ) format = formatHolder.format
            if (result == C.RESULT_BUFFER_READ && !peek && data && !pictures && !buffer.isEndOfStream) note(buffer)
            return result
        }
        if (next.format != null || readFlags and SampleStream.FLAG_REQUIRE_FORMAT != 0) {
            formatHolder.format = next.format ?: format
            if (next.format != null && !peek) waiting.removeFirst()
            return C.RESULT_FORMAT_READ
        }
        if (next.data == null) {
            // Stays, to be read again.
            buffer.setFlags(C.BUFFER_FLAG_END_OF_STREAM)
            return C.RESULT_BUFFER_READ
        }
        buffer.setFlags(C.BUFFER_FLAG_KEY_FRAME)
        buffer.timeUs = next.timeUs
        if (data) {
            buffer.ensureSpaceForWrite(next.data.size)
            buffer.data!!.put(next.data)
        }
        if (!peek) waiting.removeFirst()
        return C.RESULT_BUFFER_READ
    }

    override fun skipData(positionUs: Long): Int {
        var skipped = 0
        while (waiting.size > 1 && waiting[0].data != null && waiting[1].data != null && waiting[1].timeUs <= positionUs) {
            waiting.removeFirst()
            skipped++
        }
        return if (waiting.isEmpty()) source.skipData(positionUs) else skipped
    }
}
