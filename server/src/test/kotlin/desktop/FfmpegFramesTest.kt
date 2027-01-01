package desktop

import desktop.local.FfmpegFrames
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FfmpegFramesTest {
    private val dir = createTempDirectory().toFile()
    private val frames = FfmpegFrames("ffmpeg")

    private fun ffmpeg(vararg args: String) = runCatching {
        ProcessBuilder(listOf("ffmpeg", "-v", "error", "-y") + args).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0
    }.getOrDefault(false)

    private fun clip(name: String, size: String, seconds: String = "3", vararg more: String) = File(dir, name).also {
        assumeTrue(ffmpeg("-f", "lavfi", "-i", "testsrc=size=$size:rate=25:duration=$seconds", "-pix_fmt", "yuv420p", *more, it.path))
    }

    private fun sizeOf(video: File): Pair<Int, Int> {
        val to = File(dir, "picture.part")
        assertTrue(frames.grab(video.path, to, 960))
        return ImageIO.read(to).let { it.width to it.height }
    }

    @Test
    fun `a large video is made smaller, and a small one is not made larger`() {
        assertEquals(960 to 540, sizeOf(clip("large.mp4", "1920x1080")))
        assertEquals(320 to 240, sizeOf(clip("small.mp4", "320x240")))
    }

    @Test
    fun `the picture has the shape the video is shown in`() {
        assertEquals(960 to 540, sizeOf(clip("wide pixels.mkv", "1440x1080", "1", "-vf", "setsar=4/3")))
    }

    @Test
    fun `a video of one frame, and a name that looks like an address`() {
        assertEquals(320 to 240, sizeOf(clip("one.mp4", "320x240", "0.04")))
        assertEquals(320 to 240, sizeOf(clip("one.mp4", "320x240").let { File(dir, "http:part 1.mp4").also(it::renameTo) }))
    }

    @Test
    fun `no picture from what is no video`() {
        val text = File(dir, "notes.mp4").apply { writeText("not a video") }
        assertFalse(frames.grab(text.path, File(dir, "picture.part"), 960))
    }
}
