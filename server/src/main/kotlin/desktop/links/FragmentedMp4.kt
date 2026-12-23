package desktop.links

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Reads a fragmented MP4 from ffmpeg and puts the real time on its fragments. ffmpeg starts every track at zero and
 * notes where each really began in the track's edit list, which browsers apply differently (or not at all) in media
 * source buffers; a stream that starts in the middle would also land at the start of the timeline. So the edit lists
 * are blanked out and their offsets added to each fragment's decode time instead.
 */
class FragmentedMp4(input: InputStream) {
    private class Box(val type: String, val start: Int, val body: Int, val end: Int)

    private val input = DataInputStream(input.buffered(CHUNK))
    /** What to add to each track's decode times, in the track's own timescale, by track id. */
    private val offsets = HashMap<Int, Long>()
    private var header: ByteArray? = null
    /** Bytes of the current media box still to pass on. */
    private var remaining = 0L

    /** The next piece of the stream, or null at its end. The first one is the whole initialization segment. */
    fun next(): ByteArray? {
        if (remaining > 0) return media()
        while (true) {
            val head = ByteArray(8)
            val first = input.read()
            if (first < 0) return null
            head[0] = first.toByte()
            input.readFully(head, 1, 7)
            var size = ByteBuffer.wrap(head).int.toLong() and 0xFFFFFFFFL
            val type = String(head, 4, 4, Charsets.ISO_8859_1)
            val large = if (size == 1L) ByteArray(8).also(input::readFully) else ByteArray(0)
            if (large.isNotEmpty()) size = ByteBuffer.wrap(large).long
            val prefix = head + large
            val body = size - prefix.size
            if (body < 0) throw IOException("Malformed MP4 box $type")
            if (type == "mdat") {
                remaining = body
                return prefix
            }
            if (body > MAX_BOX) throw IOException("MP4 box $type is too large")
            val box = prefix + ByteArray(body.toInt()).also(input::readFully)
            when (type) {
                "ftyp" -> header = box
                "moov" -> {
                    readOffsets(box, prefix.size)
                    return (header ?: ByteArray(0)) + box
                }
                "moof" -> {
                    shift(box, prefix.size)
                    return box
                }
                // The index at the end describes the file as ffmpeg wrote it; a stream has no use for it.
            }
        }
    }

    private fun media(): ByteArray {
        val chunk = ByteArray(minOf(remaining, CHUNK.toLong()).toInt())
        val n = input.read(chunk)
        if (n < 0) throw EOFException()
        remaining -= n
        return if (n == chunk.size) chunk else chunk.copyOf(n)
    }

    private fun readOffsets(b: ByteArray, from: Int) {
        val buf = ByteBuffer.wrap(b)
        val top = boxes(b, from, b.size)
        val movieScale = top.first { it.type == "mvhd" }.let { buf.getInt(it.body + if (b[it.body].toInt() == 1) 20 else 12) }.toLong()
        for (trak in top.filter { it.type == "trak" }) {
            val parts = boxes(b, trak.body, trak.end)
            val id = parts.first { it.type == "tkhd" }.let { buf.getInt(it.body + if (b[it.body].toInt() == 1) 20 else 12) }
            val scale = boxes(b, parts.first { it.type == "mdia" }.let { it.body }, parts.first { it.type == "mdia" }.end)
                .first { it.type == "mdhd" }.let { buf.getInt(it.body + if (b[it.body].toInt() == 1) 20 else 12) }.toLong()
            val edts = parts.firstOrNull { it.type == "edts" } ?: continue
            boxes(b, edts.body, edts.end).firstOrNull { it.type == "elst" }?.let { offsets[id] = offset(buf, it, movieScale, scale) }
            "free".toByteArray().copyInto(b, edts.start + 4)
        }
    }

    /** An empty edit (media time -1) delays the track; the first real one names the media time shown at that point. */
    private fun offset(buf: ByteBuffer, elst: Box, movieScale: Long, scale: Long): Long {
        val wide = buf.get(elst.body).toInt() == 1
        var delay = 0L
        var p = elst.body + 8
        repeat(buf.getInt(elst.body + 4)) {
            val duration = if (wide) buf.getLong(p) else buf.getInt(p).toLong() and 0xFFFFFFFFL
            val media = if (wide) buf.getLong(p + 8) else buf.getInt(p + 4).toLong()
            if (media >= 0) return Math.round(delay.toDouble() * scale / movieScale) - media
            delay += duration
            p += if (wide) 20 else 12
        }
        return Math.round(delay.toDouble() * scale / movieScale)
    }

    private fun shift(b: ByteArray, from: Int) {
        val buf = ByteBuffer.wrap(b)
        for (traf in boxes(b, from, b.size).filter { it.type == "traf" }) {
            val parts = boxes(b, traf.body, traf.end)
            val offset = offsets[buf.getInt(parts.first { it.type == "tfhd" }.body + 4)] ?: continue
            val tfdt = parts.firstOrNull { it.type == "tfdt" } ?: continue
            val at = tfdt.body + 4
            if (b[tfdt.body].toInt() == 1) buf.putLong(at, (buf.getLong(at) + offset).coerceAtLeast(0))
            else buf.putInt(at, ((buf.getInt(at).toLong() and 0xFFFFFFFFL) + offset).coerceIn(0, 0xFFFFFFFFL).toInt())
        }
    }

    private fun boxes(b: ByteArray, from: Int, to: Int): List<Box> {
        val buf = ByteBuffer.wrap(b)
        val out = ArrayList<Box>()
        var p = from
        while (p + 8 <= to) {
            val small = buf.getInt(p).toLong() and 0xFFFFFFFFL
            val wide = small == 1L && p + 16 <= to
            val size = if (wide) buf.getLong(p + 8) else small
            if (size < 8 || size > to - p) throw IOException("Malformed MP4 header")
            out += Box(String(b, p + 4, 4, Charsets.ISO_8859_1), p, p + if (wide) 16 else 8, p + size.toInt())
            p += size.toInt()
        }
        return out
    }

    private companion object {
        const val CHUNK = 256 * 1024
        const val MAX_BOX = 32L * 1024 * 1024
    }
}
