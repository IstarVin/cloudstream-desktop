@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/**
 * Bytes of a download kept on disk as fixed-size chunk files, so the start can be dropped as the window moves on:
 * [written] is the end of what has arrived, and the bytes held are the first [keepHead] (rounded up to whole chunks)
 * plus everything from [start] on.
 *
 * Chunks are plain [RandomAccessFile]s, not `FileChannel`s: ExoPlayer interrupts its loading thread to cancel a load
 * (on every seek), and an interrupt during channel I/O closes the channel for good.
 */
internal class ChunkStore(private val dir: File, val chunkSize: Int = CHUNK_SIZE) {
    private val files = HashMap<Long, RandomAccessFile>()

    @Volatile var written = 0L
        private set

    /** The first byte still held past the kept head; 0 until something is evicted. */
    @Volatile var start = 0L
        private set

    /**
     * How many bytes at the very start eviction never drops: the header a new extractor for the same download reads
     * (the player re-prepares the item when a subtitle is added). Raise it before eviction starts.
     */
    @Volatile var keepHead = 0L

    private val headEnd get() = (keepHead + chunkSize - 1) / chunkSize * chunkSize

    fun append(src: ByteArray, off: Int, len: Int) {
        var from = off
        var left = len
        var pos = written
        while (left > 0) {
            val inChunk = (pos % chunkSize).toInt()
            val n = minOf(left, chunkSize - inChunk)
            val file = file(pos / chunkSize, create = true)!!
            synchronized(file) {
                file.seek(inChunk.toLong())
                file.write(src, from, n)
            }
            from += n
            left -= n
            pos += n
        }
        written = pos
    }

    /** Reads what's there from [pos] on, up to [len] bytes: 0 when nothing past [pos] has arrived yet. */
    fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        if (pos < start && pos >= headEnd) throw IOException("Byte $pos is no longer buffered")
        val available = written - pos
        if (available <= 0 || len == 0) return 0
        val total = minOf(len.toLong(), available).toInt()
        var done = 0
        while (done < total) {
            val p = pos + done
            val inChunk = p % chunkSize
            val n = minOf((total - done).toLong(), chunkSize - inChunk).toInt()
            val file = file(p / chunkSize, create = false) ?: throw IOException("Byte $p is no longer buffered")
            synchronized(file) {
                file.seek(inChunk)
                file.readFully(dst, off + done, n)
            }
            done += n
        }
        return total
    }

    /** Deletes the chunks that end at or before [pos], except the kept head. */
    fun evictBefore(pos: Long) {
        val keep = minOf(pos, written) / chunkSize
        val headChunks = headEnd / chunkSize
        if (keep <= headChunks || keep * chunkSize <= start) return
        start = keep * chunkSize
        synchronized(files) {
            val gone = files.keys.filter { it in headChunks until keep }
            for (i in gone) {
                files.remove(i)?.let { f -> synchronized(f) { runCatching { f.close() } } }
                File(dir, "c$i").delete()
            }
        }
    }

    fun close() {
        synchronized(files) {
            files.values.forEach { f -> synchronized(f) { runCatching { f.close() } } }
            files.clear()
        }
        dir.deleteRecursively()
    }

    private fun file(index: Long, create: Boolean): RandomAccessFile? = synchronized(files) {
        files[index] ?: if (create) {
            dir.mkdirs()
            RandomAccessFile(File(dir, "c$index"), "rw").also { files[index] = it }
        } else null
    }

    companion object {
        const val CHUNK_SIZE = 8 shl 20
    }
}

/** The host answered with an error status. */
private class HttpFailure(val code: Int, message: String, val headers: Map<String, List<String>>) : IOException("HTTP $code $message")

/**
 * One front-to-back download of a file from a host that ignores `Range`, kept on disk for as long as it's needed, with
 * [index] following it. Reads at any position still held return at once; reads past the end of the download wait for it.
 * Seeking never re-requests the file, which on such a host would restart it from byte 0.
 *
 * The download stays at most [ahead] bytes past where the player last read and keeps [back] bytes behind that, the
 * way mpv bounds its cache: this is what a seek can reach, and what the disk holds.
 */
internal class SequentialSession(
    val url: String,
    private val http: OkHttpClient,
    private val headers: Map<String, String>,
    dir: File,
    private val ahead: Long = AHEAD,
    private val back: Long = BACK,
    private val retries: Int = RETRIES,
    private val retryDelayMs: Long = 1_000,
) {
    val store = ChunkStore(dir)
    val index = MkvIndex(store)

    // Java's Object for its wait and notifyAll, which Any doesn't have.
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()
    private var started = false
    private var closed = false
    private var headersReady = false
    private var complete = false
    private var error: IOException? = null
    private var lastRead = 0L
    private var call: okhttp3.Call? = null
    private var thread: Thread? = null

    @Volatile var contentLength = -1L
        private set

    @Volatile var responseHeaders: Map<String, List<String>> = emptyMap()
        private set

    fun start() {
        synchronized(lock) {
            if (started || closed) return
            started = true
            thread = Thread(::download, "sequential-download").apply { isDaemon = true; start() }
        }
    }

    /** Waits for the host's answer; throws if it was an error. */
    fun awaitHeaders() {
        synchronized(lock) {
            while (!headersReady && error == null && !closed) waitForChange()
            error?.let { throw it }
            if (!headersReady) throw IOException("Download closed")
        }
    }

    /** Where the player is reading, for the download to stay near it. */
    fun noteRead(end: Long) {
        synchronized(lock) {
            lastRead = end
            lock.notifyAll()
        }
    }

    /** Reads at [pos], waiting for the download if it hasn't got that far; -1 at the end of the file. */
    fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        while (true) {
            if (pos < store.written) {
                val n = store.read(pos, dst, off, len)
                if (n > 0) {
                    noteRead(pos + n)
                    return n
                }
            }
            synchronized(lock) {
                if (pos < store.written) return@synchronized
                error?.let { throw it }
                if (complete) return -1
                if (closed) throw IOException("Download closed")
                lastRead = pos
                lock.notifyAll()
                waitForChange()
            }
        }
    }

    private fun waitForChange() {
        try {
            lock.wait()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        }
    }

    /**
     * Runs the download, reconnecting when the connection drops (hosts often close one that stalls while the player is
     * paused). A reconnect asks for the rest with `Range` and, when the host ignores it, reads past what's already
     * stored. It gives up after [retries] attempts in a row that bring nothing new.
     */
    private fun download() {
        var failures = 0
        try {
            while (true) {
                val before = store.written
                try {
                    if (!transfer()) return
                    break
                } catch (e: IOException) {
                    if (isClosed()) return
                    // The host's first answer was an error: report it as such, as a plain HTTP request would.
                    if (e is HttpFailure && !headersReady) throw e
                    if (store.written > before) failures = 0
                    if (++failures > retries) throw e
                    pause(retryDelayMs shl (failures - 1).coerceAtMost(4))
                }
            }
            synchronized(lock) {
                complete = true
                lock.notifyAll()
            }
        } catch (e: Exception) {
            synchronized(lock) {
                if (!closed) error = e as? IOException ?: IOException(e)
                lock.notifyAll()
            }
        }
    }

    /** One request, from where the download stands; false if the session was closed meanwhile. */
    private fun transfer(): Boolean {
        val offset = store.written
        val request = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            if (offset > 0) header("Range", "bytes=$offset-")
        }.build()
        val c = http.newCall(request)
        synchronized(lock) {
            if (closed) return false
            call = c
        }
        c.execute().use { res ->
            if (!res.isSuccessful) throw HttpFailure(res.code, res.message, res.headers.toMultimap())
            var skip = offset
            if (res.code == 206) {
                val from = res.header("Content-Range")?.let { CONTENT_RANGE.find(it) }?.groupValues?.get(1)?.toLongOrNull()
                    ?: throw IOException("Range answer without a usable Content-Range")
                if (from > offset) throw IOException("Range answer starts at $from, not $offset")
                skip = offset - from
            } else if (offset > 0) {
                val length = res.body.contentLength()
                if (length >= 0 && contentLength >= 0 && length != contentLength) throw IOException("File changed size on reconnect")
            }
            if (!headersReady) {
                synchronized(lock) {
                    contentLength = res.body.contentLength()
                    responseHeaders = res.headers.toMultimap()
                    headersReady = true
                    lock.notifyAll()
                }
            }
            val input = res.body.byteStream()
            val buf = ByteArray(64 * 1024)
            while (skip > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), skip).toInt())
                if (n < 0) throw IOException("Connection ended while catching up to byte $offset")
                skip -= n
                if (isClosed()) return false
            }
            while (true) {
                synchronized(lock) {
                    while (!closed && store.written - lastRead > ahead) lock.wait()
                    if (closed) return false
                }
                val n = input.read(buf)
                if (n < 0) break
                store.append(buf, 0, n)
                index.scan()
                synchronized(lock) {
                    // Keep the header and the start of the first cluster, for an extractor made afresh for this download.
                    val head = index.firstCluster
                    store.keepHead = if (head >= 0) head + store.chunkSize else store.chunkSize.toLong()
                    store.evictBefore(minOf(lastRead, store.written) - back)
                    lock.notifyAll()
                }
            }
            if (contentLength >= 0 && store.written < contentLength) throw IOException("Connection ended after ${store.written} of $contentLength bytes")
        }
        return true
    }

    private fun isClosed() = synchronized(lock) { closed }

    /** Waits [ms] before a retry, or less if the session is closed. */
    private fun pause(ms: Long) {
        synchronized(lock) {
            val until = System.currentTimeMillis() + ms
            while (!closed) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) break
                lock.wait(left)
            }
        }
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            lock.notifyAll()
        }
        call?.cancel()
        thread?.interrupt()
        store.close()
    }

    companion object {
        /** How far the download may run past the player's reading position. */
        const val AHEAD = 128L shl 20

        /** How much of the file behind the reading position stays seekable. */
        const val BACK = 384L shl 20

        /** Reconnects in a row that bring no new bytes before the download gives up. */
        const val RETRIES = 5

        private val CONTENT_RANGE = Regex("""bytes (\d+)-""")
    }
}

/** Serves reads from a [SequentialSession], for the one URL it downloads. */
internal class SequentialDataSource(private val session: SequentialSession) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        session.start()
        try {
            session.awaitHeaders()
        } catch (e: HttpFailure) {
            throw HttpDataSource.InvalidResponseCodeException(e.code, null, null, e.headers, dataSpec, ByteArray(0))
        }
        position = dataSpec.position
        session.noteRead(position)
        val total = session.contentLength
        remaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            total >= 0 -> maxOf(0, total - position)
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val wanted = if (remaining == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), remaining).toInt()
        val n = session.read(position, buffer, offset, wanted)
        if (n < 0) return C.RESULT_END_OF_INPUT
        position += n
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun getResponseHeaders(): Map<String, List<String>> = session.responseHeaders

    override fun close() {
        uri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

/** Sends the session's URL to a [SequentialDataSource] and everything else to [base]. */
internal class SequentialRouter(private val base: DataSource, private val session: () -> SequentialSession?) : DataSource {
    private val listeners = ArrayList<TransferListener>()
    private var active: DataSource = base

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        base.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val s = session()
        active = if (s != null && dataSpec.uri.toString() == s.url) {
            SequentialDataSource(s).also { d -> listeners.forEach(d::addTransferListener) }
        } else base
        return active.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) = active.read(buffer, offset, length)

    override fun getUri(): Uri? = active.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders

    override fun close() {
        try {
            active.close()
        } finally {
            active = base
        }
    }

    class Factory(private val base: DataSource.Factory, private val session: () -> SequentialSession?) : DataSource.Factory {
        override fun createDataSource(): DataSource = SequentialRouter(base.createDataSource(), session)
    }
}

/**
 * Wraps an extractor so the seek map it reports is replaced by [GrowingSeekMap], whatever it would have said: a map of
 * byte positions from cues is no use when the file can only be read as it downloads.
 */
internal class SequentialSeekExtractor(private val delegate: Extractor, private val session: SequentialSession) : Extractor by delegate {
    override fun init(output: ExtractorOutput) = delegate.init(GrowingOutput(output, session))

    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation

    private class GrowingOutput(private val out: ExtractorOutput, private val session: SequentialSession) : ExtractorOutput by out {
        private var sent = false

        override fun seekMap(seekMap: SeekMap) {
            if (sent) return
            sent = true
            out.seekMap(GrowingSeekMap(session.index, session.store, seekMap.durationUs))
        }
    }
}
