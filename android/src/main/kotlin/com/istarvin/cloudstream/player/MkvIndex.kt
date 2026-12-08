@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import java.io.IOException

/**
 * A seek table for a Matroska file that is still downloading, built from the bytes themselves: for each cluster that
 * opens with a keyframe, its time and the offset of its header. The extractor can't supply this for a file whose cues
 * come last (it only knows what it has parsed, which stops at the player's read-ahead), and the cues aren't available
 * yet anyway. Hosts that ignore `Range` can only be read front to back, so the index grows with [store].
 *
 * Call [scan] after every append; it parses whatever new bytes allow and picks up where it stopped.
 */
internal class MkvIndex(private val store: ChunkStore) {
    data class Point(val timeUs: Long, val offset: Long)

    private val points = ArrayList<Point>()

    @Volatile var durationUs: Long = C.TIME_UNSET
        private set

    private var timecodeScale = 1_000_000L
    private var videoTrack = ANY_TRACK
    private var pos = 0L

    /** Offset of the first Cluster's header, or -1 until it's seen: everything before it is the file's header. */
    @Volatile var firstCluster = -1L
        private set

    /** Set when the file's structure can't be walked (an element of unknown size other than the Segment). */
    @Volatile var broken = false
        private set

    fun snapshot(): List<Point> = synchronized(points) { points.toList() }

    fun scan() {
        try {
            while (!broken && step()) Unit
        } catch (_: IOException) {
            // The bytes it needed were already evicted; whatever was indexed stays.
            broken = true
        }
    }

    /** Parses the element at [pos]; false when it isn't fully readable yet (or the walk can't continue). */
    private fun step(): Boolean {
        val h = header(pos) ?: return false
        when (h.id) {
            SEGMENT -> pos = h.contentStart // its children follow; its size (often unknown while muxing) doesn't matter
            CLUSTER -> {
                if (firstCluster < 0) firstCluster = pos
                if (h.size < 0) return fail()
                if (!cluster(pos, h)) return false
                pos = h.contentStart + h.size
            }
            INFO, TRACKS -> {
                if (h.size < 0 || h.size > MAX_METADATA) return fail()
                val end = h.contentStart + h.size
                if (store.written < end) return false
                val bytes = ByteArray(h.size.toInt())
                if (!readFully(h.contentStart, bytes)) return false
                if (h.id == INFO) info(bytes) else tracks(bytes)
                pos = end
            }
            else -> {
                if (h.size < 0) return fail()
                pos = h.contentStart + h.size
            }
        }
        return true
    }

    private fun fail(): Boolean {
        broken = true
        return false
    }

    private fun info(b: ByteArray) {
        var duration = Double.NaN
        children(b) { id, at, size ->
            when (id) {
                TIMECODE_SCALE -> timecodeScale = uint(b, at, size)
                DURATION -> duration = when (size) {
                    4 -> java.lang.Float.intBitsToFloat(uint(b, at, 4).toInt()).toDouble()
                    8 -> java.lang.Double.longBitsToDouble(uint(b, at, 8))
                    else -> Double.NaN
                }
            }
        }
        if (!duration.isNaN()) durationUs = (duration * timecodeScale / 1000.0).toLong()
    }

    private fun tracks(b: ByteArray) {
        children(b) { id, at, size ->
            if (id == TRACK_ENTRY && videoTrack == ANY_TRACK) {
                var number = -1L
                var type = -1L
                children(b, at, at + size) { cid, cat, csize ->
                    when (cid) {
                        TRACK_NUMBER -> number = uint(b, cat, csize)
                        TRACK_TYPE -> type = uint(b, cat, csize)
                    }
                }
                if (type == TYPE_VIDEO && number >= 0) videoTrack = number
            }
        }
    }

    /**
     * Records the cluster at [start] as a seek point if its first video block (any block, in a file without video) is
     * a keyframe. False when more of the cluster has to arrive before that can be told.
     */
    private fun cluster(start: Long, h: Header): Boolean {
        val end = h.contentStart + h.size
        var p = h.contentStart
        var clusterTime = -1L
        while (p < end) {
            val c = header(p) ?: return false
            if (c.size < 0) return fail()
            when (c.id) {
                CLUSTER_TIMECODE -> {
                    if (c.size > 8) return fail()
                    val b = ByteArray(c.size.toInt())
                    if (!readFully(c.contentStart, b)) return false
                    clusterTime = uint(b, 0, b.size)
                }
                SIMPLE_BLOCK -> {
                    val block = block(c.contentStart) ?: return false
                    if (wanted(block.track)) {
                        if (block.flags and KEYFRAME != 0 && clusterTime >= 0) add(clusterTime + block.relative, start)
                        return true
                    }
                }
                BLOCK_GROUP -> {
                    val group = group(c) ?: return false
                    if (group.block != null && wanted(group.block.track)) {
                        if (!group.referenced && clusterTime >= 0) add(clusterTime + group.block.relative, start)
                        return true
                    }
                }
            }
            p = c.contentStart + c.size
        }
        return true
    }

    private class Block(val track: Long, val relative: Long, val flags: Int)
    private class Group(val block: Block?, val referenced: Boolean)

    private fun wanted(track: Long) = videoTrack == ANY_TRACK || track == videoTrack

    private fun block(at: Long): Block? {
        val b = ByteArray(11)
        val n = store.read(at, b, 0, b.size)
        if (n == 0) return null
        val length = vintLength(b[0])
        if (length == 0) return null.also { fail() }
        if (n < length + 3) return null
        return Block(vint(b, 0, length), ((b[length].toInt() shl 8) or (b[length + 1].toInt() and 0xff)).toShort().toLong(), b[length + 2].toInt() and 0xff)
    }

    private fun group(g: Header): Group? {
        val end = g.contentStart + g.size
        var p = g.contentStart
        var block: Block? = null
        var referenced = false
        while (p < end) {
            val c = header(p) ?: return null
            if (c.size < 0) return null.also { fail() }
            when (c.id) {
                BLOCK -> block = block(c.contentStart) ?: return null
                REFERENCE_BLOCK -> referenced = true
            }
            p = c.contentStart + c.size
        }
        return Group(block, referenced)
    }

    private fun add(timecode: Long, offset: Long) {
        val timeUs = timecode * timecodeScale / 1000
        synchronized(points) {
            if (points.isEmpty() || timeUs >= points.last().timeUs) points.add(Point(timeUs, offset))
        }
    }

    private class Header(val id: Long, val contentStart: Long, val size: Long)

    /** The element header at [at], or null while its bytes aren't all there. [size] is -1 for an unknown size. */
    private fun header(at: Long): Header? {
        val b = ByteArray(12)
        val n = store.read(at, b, 0, b.size)
        if (n == 0) return null
        val idLength = vintLength(b[0])
        if (idLength == 0 || idLength > 4) return null.also { fail() }
        if (n <= idLength) return null
        val sizeLength = vintLength(b[idLength])
        if (sizeLength == 0) return null.also { fail() }
        if (n < idLength + sizeLength) return null
        var id = 0L
        for (i in 0 until idLength) id = (id shl 8) or (b[i].toLong() and 0xff)
        val raw = vint(b, idLength, sizeLength)
        val unknown = raw == (1L shl (7 * sizeLength)) - 1
        return Header(id, at + idLength + sizeLength, if (unknown) -1 else raw)
    }

    private fun readFully(at: Long, dst: ByteArray): Boolean {
        var done = 0
        while (done < dst.size) {
            val n = store.read(at + done, dst, done, dst.size - done)
            if (n == 0) return false
            done += n
        }
        return true
    }

    private inline fun children(b: ByteArray, from: Int = 0, to: Int = b.size, each: (id: Long, at: Int, size: Int) -> Unit) {
        var i = from
        while (i < to) {
            val idLength = vintLength(b[i])
            if (idLength == 0 || idLength > 4 || i + idLength >= to) return
            val sizeLength = vintLength(b[i + idLength])
            if (sizeLength == 0 || i + idLength + sizeLength > to) return
            var id = 0L
            for (k in 0 until idLength) id = (id shl 8) or (b[i + k].toLong() and 0xff)
            val size = vint(b, i + idLength, sizeLength)
            val at = i + idLength + sizeLength
            if (size < 0 || at + size > to) return
            each(id, at, size.toInt())
            i = at + size.toInt()
        }
    }

    private fun uint(b: ByteArray, at: Int, size: Int): Long {
        var v = 0L
        for (i in 0 until size) v = (v shl 8) or (b[at + i].toLong() and 0xff)
        return v
    }

    /** Length of the variable-size integer starting with [first]: 1 to 8, or 0 for an invalid byte. */
    private fun vintLength(first: Byte): Int {
        val v = first.toInt() and 0xff
        return if (v == 0) 0 else Integer.numberOfLeadingZeros(v) - 24 + 1
    }

    /** The value of the [length]-byte variable-size integer at [at], without its length marker. */
    private fun vint(b: ByteArray, at: Int, length: Int): Long {
        var v = (b[at].toLong() and 0xff) and ((1L shl (8 - length)) - 1)
        for (i in 1 until length) v = (v shl 8) or (b[at + i].toLong() and 0xff)
        return v
    }

    companion object {
        private const val ANY_TRACK = -1L
        private const val MAX_METADATA = 1L shl 20
        private const val KEYFRAME = 0x80
        private const val TYPE_VIDEO = 1L

        private const val SEGMENT = 0x18538067L
        private const val INFO = 0x1549A966L
        private const val TRACKS = 0x1654AE6BL
        private const val CLUSTER = 0x1F43B675L
        private const val TIMECODE_SCALE = 0x2AD7B1L
        private const val DURATION = 0x4489L
        private const val TRACK_ENTRY = 0xAEL
        private const val TRACK_NUMBER = 0xD7L
        private const val TRACK_TYPE = 0x83L
        private const val CLUSTER_TIMECODE = 0xE7L
        private const val SIMPLE_BLOCK = 0xA3L
        private const val BLOCK_GROUP = 0xA0L
        private const val BLOCK = 0xA1L
        private const val REFERENCE_BLOCK = 0xFBL
    }
}

/**
 * The seek map for a file read front to back as it downloads: seekable from the start, with a position for any time up
 * to the newest indexed cluster. A time past that lands on the newest cluster, and playback buffers until the download
 * reaches it. Points whose bytes have been evicted from [store] are left out.
 */
internal class GrowingSeekMap(
    private val index: MkvIndex,
    private val store: ChunkStore,
    private val durationUs: Long,
) : SeekMap {
    override fun isSeekable() = true

    override fun getDurationUs() = if (durationUs != C.TIME_UNSET) durationUs else index.durationUs

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val floor = store.start.let { if (it == 0L) 0 else it + store.chunkSize }
        val points = index.snapshot().filter { it.offset >= floor }
        if (points.isEmpty()) return SeekMap.SeekPoints(SeekPoint.START)
        var lo = 0
        var hi = points.size - 1
        var found = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (points[mid].timeUs <= timeUs) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        val before = points[found]
        val after = points.getOrElse(found + 1) { before }
        return SeekMap.SeekPoints(SeekPoint(before.timeUs, before.offset), SeekPoint(after.timeUs, after.offset))
    }
}
