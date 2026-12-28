package desktop.links

import desktop.api.ConvertInfoDto
import desktop.api.ConvertTrackDto
import desktop.auth.StreamTickets
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Makes files whose sound a browser can't decode (Dolby, DTS) playable there: ffmpeg copies the picture untouched and
 * re-encodes one audio track to AAC, as a fragmented MP4 for the web player's media source. A stream starts wherever
 * the player asks, so seeking outside what's buffered starts a new one.
 *
 * ffmpeg reads the file through this server's own [StreamProxy], which adds the link's headers and also picks the
 * file's subtitles out of what passes. Nothing is converted ahead of the player: when it stops reading, ffmpeg waits.
 */
class AudioConverter(
    private val ffmpeg: String,
    private val port: Int,
    private val maxRunning: Int = 6,
    private val probeTimeoutMs: Long = 30_000,
) {
    /** ffmpeg isn't there, can't read this file, or too many streams are being converted. */
    class Unavailable(message: String) : RuntimeException(message)

    /** Installed next to ffmpeg. */
    private val ffprobe = if ('/' in ffmpeg) File(File(ffmpeg).parentFile, "ffprobe").path else "ffprobe"
    private val log = LoggerFactory.getLogger(AudioConverter::class.java)
    /** The conversion each player has running, by the id it made up for itself. */
    private val running = ConcurrentHashMap<String, Process>()

    /** Length, video range and audio tracks of the file behind the proxied path [stream]. */
    suspend fun info(stream: String): ConvertInfoDto {
        val command = listOf(ffprobe, "-v", "error") + INPUT_LIMITS + listOf(
            "-show_entries", "format=duration:stream=codec_type,codec_name,codec_tag_string,color_transfer,channels" +
                ":stream_side_data=side_data_type:stream_tags=language,title" +
                ":stream_disposition=default,comment,visual_impaired,attached_pic",
            "-of", "json", source(stream),
        )
        val process = start(command)
        val errors = tail(process)
        try {
            val text = withTimeoutOrNull(probeTimeoutMs) {
                val output = async(Dispatchers.IO) { runCatching { process.inputStream.readBytes().decodeToString() }.getOrDefault("") }
                try {
                    output.await()
                } catch (e: CancellationException) {
                    // Interrupting a thread doesn't stop it reading from a process; that ends only when the process does.
                    process.destroyForcibly()
                    throw e
                }
            } ?: throw Unavailable("Reading the file took too long")
            val probe = runCatching { json.decodeFromString<Probe>(text) }.getOrNull()
            val duration = probe?.format?.duration?.toDoubleOrNull()?.takeIf { it > 0 }
            if (probe == null || duration == null || probe.streams.none { it.isPicture }) {
                throw Unavailable("ffmpeg can't read this file" + reason(errors()))
            }
            val audio = probe.streams.filter { it.type == "audio" }.mapIndexed { i, s ->
                ConvertTrackDto(i, s.codec.orEmpty(), s.channels, s.tags["language"]?.takeIf { it != "und" }, s.tags["title"],
                    default = s.flag("default"), auxiliary = s.flag("comment") || s.flag("visual_impaired"))
            }
            return ConvertInfoDto(duration, OFFSET_SECONDS, audio, probe.streams.first { it.isPicture }.videoRange)
        } finally {
            process.destroyForcibly()
        }
    }

    /**
     * Answers with the file behind [stream] from a little before [start] on, with audio track [audio] as AAC. Times are
     * the file's own plus [OFFSET_SECONDS]. A new request from the same [session] ends the one before it.
     */
    suspend fun serve(call: ApplicationCall, stream: String, start: Double, audio: Int, session: String) {
        require(start.isFinite() && start >= 0) { "Bad start" }
        require(audio in 0..99) { "Bad audio track" }
        require(SESSION.matches(session)) { "Bad session" }
        val url = source(stream)
        running.remove(session)?.destroyForcibly()
        if (running.size >= maxRunning) throw Unavailable("Too many streams are being converted already")
        val process = start(command(url, start, audio))
        running.put(session, process)?.destroyForcibly()
        val errors = tail(process)
        fun end() {
            running.remove(session, process)
            process.destroyForcibly()
        }
        // The writer may run after respondBytesWriter returns, so it ends the conversion itself once it has begun.
        val writing = AtomicBoolean()
        var handedOff = false
        try {
            val mp4 = FragmentedMp4(process.inputStream)
            suspend fun next() = withContext(Dispatchers.IO) { mp4.next() }
            // Nothing is sent until ffmpeg has produced the header, so a file it can't convert gets a proper error.
            val header = try { next() } catch (_: IOException) { null }
                ?: throw Unavailable("ffmpeg couldn't convert this file's sound" + reason(errors()))
            call.response.header(HttpHeaders.CacheControl, "no-store")
            handedOff = true
            call.respondBytesWriter(ContentType.Video.MP4) {
                writing.set(true)
                try {
                    var piece: ByteArray? = header
                    while (piece != null) {
                        val bytes = piece
                        // A paused player reads nothing for a while; one that vanished without closing reads nothing ever.
                        withTimeoutOrNull(IDLE_MS) { writeFully(bytes); flush() } ?: throw IOException("The player stopped reading")
                        piece = next()
                    }
                    // Replaced streams are killed on purpose; anything else is worth a line in the log. The player sees
                    // for itself that the stream ended before the file did.
                    val exited = withContext(Dispatchers.IO) { process.waitFor(5, TimeUnit.SECONDS) }
                    if ((!exited || process.exitValue() != 0) && running[session] === process) {
                        log.warn("Converting audio stopped early{}", reason(errors()))
                    }
                } catch (_: IOException) {
                    // The player seeked, switched or closed, or ffmpeg was cut off in the middle of a box.
                } finally {
                    end()
                }
            }
            // A player that left before the first byte never starts the writer.
            CompletableFuture.delayedExecutor(1, TimeUnit.MINUTES).execute { if (!writing.get()) end() }
        } finally {
            if (!handedOff) end()
        }
    }

    /** Ends every conversion, when the server stops. */
    fun shutdown() = running.values.forEach { it.destroyForcibly() }

    internal fun command(url: String, start: Double, audio: Int): List<String> =
        listOf(ffmpeg, "-nostdin", "-v", "error") + INPUT_LIMITS + listOf(
            "-reconnect", "1", "-reconnect_delay_max", "4",
            // Seeking goes to the keyframe before; the real times are kept so subtitles and progress still fit. The position
            // is such a time too, not one counted from where the file starts, which may be well past 0. ffmpeg gets that
            // wrong when it cuts the sound at the position, so the sound starts at the keyframe like the picture.
            "-copyts", "-seek_timestamp", "1", "-noaccurate_seek",
            "-ss", String.format(java.util.Locale.ROOT, "%.3f", (start - LEAD_IN).coerceAtLeast(0.0)), "-i", url,
            // V, not v: a cover picture is a video stream too.
            "-map", "0:V:0", "-map", "0:a:$audio", "-sn", "-dn", "-map_metadata", "-1", "-map_chapters", "-1",
            "-c:v", "copy", "-c:a", "aac", "-ac", "2", "-b:a", "192k", "-af", "aresample=async=1",
            // The sound may start well after the picture; in 4K that's more than ffmpeg queues by default.
            "-max_muxing_queue_size", "4096",
            "-output_ts_offset", OFFSET_SECONDS.toString(),
            "-f", "mp4", "-movflags", "frag_keyframe+empty_moov+delay_moov+default_base_moof+skip_trailer",
            "-frag_duration", "1000000", "pipe:1",
        )

    /** The address ffmpeg reads [stream] from. The ticket opens only this one stream: other users can see a command line. */
    private fun source(stream: String): String {
        val (token, encoded) = STREAM.matchEntire(stream)?.destructured ?: throw IllegalArgumentException("Not a proxied stream")
        val path = "/proxy/$token/$encoded"
        return "http://127.0.0.1:$port$path?ticket=${StreamTickets.of(path)}"
    }

    private suspend fun start(command: List<String>): Process = withContext(Dispatchers.IO) {
        try {
            ProcessBuilder(command).start().also { it.outputStream.close() }
        } catch (_: IOException) {
            throw Unavailable("Converting audio needs ffmpeg on the server")
        }
    }

    /** Keeps the last lines [process] writes to stderr, without the address and its ticket. */
    private fun tail(process: Process): () -> String {
        val lines = ArrayDeque<String>()
        val reader = Thread({
            runCatching {
                process.errorStream.bufferedReader().forEachLine { line ->
                    synchronized(lines) { lines.addLast(line.replace(ADDRESS, "the stream").take(300)); if (lines.size > 5) lines.removeFirst() }
                }
            }
        }, "ffmpeg-errors").apply { isDaemon = true; start() }
        return { reader.join(500); synchronized(lines) { lines.lastOrNull().orEmpty() } }
    }

    private fun reason(error: String) = if (error.isBlank()) "" else ": $error"

    @Serializable
    private class Probe(val streams: List<Stream> = emptyList(), val format: Format = Format())
    @Serializable
    private class Format(val duration: String? = null)
    @Serializable
    private class Stream(
        @kotlinx.serialization.SerialName("codec_type") val type: String? = null,
        @kotlinx.serialization.SerialName("codec_name") val codec: String? = null,
        val channels: Int? = null,
        @kotlinx.serialization.SerialName("codec_tag_string") val codecTag: String? = null,
        @kotlinx.serialization.SerialName("color_transfer") val transfer: String? = null,
        @kotlinx.serialization.SerialName("side_data_list") val sideData: List<SideData> = emptyList(),
        val tags: Map<String, String> = emptyMap(),
        val disposition: Map<String, Int> = emptyMap(),
    ) {
        fun flag(name: String) = disposition[name] == 1
        val isPicture get() = type == "video" && !flag("attached_pic")

        /** DOLBY_VISION, HDR10 or HLG; null for SDR and for a file that doesn't say. */
        val videoRange get() = when {
            // Matroska says Dolby Vision in the side data, an MP4 possibly only in the sample entry's name.
            sideData.any { it.type == "DOVI configuration record" } || codecTag in DOLBY_VISION_TAGS -> "DOLBY_VISION"
            transfer == "smpte2084" -> "HDR10"
            transfer == "arib-std-b67" -> "HLG"
            else -> null
        }
    }

    @Serializable
    private class SideData(@kotlinx.serialization.SerialName("side_data_type") val type: String? = null)

    companion object {
        /** Added to every time, so nothing before zero (audio priming, reordered frames) has to be written; the player takes it off. */
        const val OFFSET_SECONDS = 10
        /**
         * Seconds to start ahead of the asked time: ffmpeg guesses the times of the first few reordered frames after a seek
         * and gets them wrong, so those must come before anything that's shown.
         */
        private const val LEAD_IN = 1.0
        private val DOLBY_VISION_TAGS = setOf("dvh1", "dvhe", "dva1", "dvav", "dav1")
        private const val IDLE_MS = 30 * 60_000L
        private val json = Json { ignoreUnknownKeys = true }
        private val STREAM = Regex("/proxy/([A-Za-z0-9_-]+)/(~?[A-Za-z0-9_-]+)(?:/[^/?#]*)?")
        private val SESSION = Regex("[A-Za-z0-9-]{8,64}")
        private val ADDRESS = Regex("""https?://\S+""")
        /** The file is untrusted: ffmpeg must not take it for a playlist and open other addresses or local files. */
        private val INPUT_LIMITS = listOf(
            "-protocol_whitelist", "http,tcp", "-rw_timeout", "60000000",
            "-format_whitelist", "matroska,webm,mov,mp4,m4a,3gp,3g2,mj2,avi,mpegts,flv",
        )
    }
}
