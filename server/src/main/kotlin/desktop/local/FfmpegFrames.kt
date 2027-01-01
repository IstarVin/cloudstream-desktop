package desktop.local

import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Pictures from videos with the ffmpeg at [ffmpeg]. Without it there are none. */
class FfmpegFrames(private val ffmpeg: String) : FrameGrabber {
    private val log = LoggerFactory.getLogger(FfmpegFrames::class.java)
    @Volatile private var missing = false

    override fun grab(location: String, to: File, width: Int): Boolean = try {
        // Without an output it only says what the file is, the length included.
        val length = DURATION.find(run(listOf("-i", input(location))))?.destructured?.let { (h, m, s) -> h.toInt() * 3600 + m.toInt() * 60 + s.toDouble() }
        // Past what a video begins with: black, logos, titles. `thumbnail` takes the most telling of the frames from there.
        val at = (length ?: 0.0) * 0.2
        // Nothing may be left after that moment: a very short video, or one that can't be searched in. Then from the start.
        take(location, to, width, at) || at > 0 && take(location, to, width, 0.0)
    } catch (e: IOException) {
        if (!missing) log.warn("No pictures can be taken from videos: {}", e.message)
        missing = true
        false
    }

    private fun take(location: String, to: File, width: Int, at: Double): Boolean {
        run(
            listOf(
                "-ss", "%.3f".format(Locale.ROOT, at), "-i", input(location), "-map", "0:V:0", "-frames:v", "1",
                // Some videos have pixels that aren't square.
                "-vf", "thumbnail=30,scale=w='trunc(min($width,iw*sar)/2)*2':h='trunc(ow/dar/2)*2',setsar=1,format=yuvj420p", "-q:v", "4", "-f", "mjpeg", "-y", to.path,
            ),
        )
        return to.length() > 0
    }

    /** As a file whatever its name looks like, and nothing that it names is fetched from elsewhere. */
    private fun input(location: String) = "file:$location"

    private fun run(args: List<String>): String {
        val said = File.createTempFile("ffmpeg", ".log")
        try {
            val process = ProcessBuilder(listOf(ffmpeg, "-hide_banner", "-nostdin", "-protocol_whitelist", "file") + args)
                .redirectErrorStream(true).redirectOutput(said).start()
            try {
                if (!process.waitFor(TIMEOUT_S, TimeUnit.SECONDS)) log.debug("ffmpeg took too long over {}", args)
            } finally {
                process.destroyForcibly()
            }
            return said.readText()
        } finally {
            said.delete()
        }
    }

    private companion object {
        val DURATION = Regex("""Duration: (\d+):(\d\d):(\d\d(?:\.\d+)?)""")
        const val TIMEOUT_S = 30L
    }
}
