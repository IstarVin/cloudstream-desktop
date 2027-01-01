package desktop.device.local

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import desktop.local.FrameGrabber
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException

/** Pictures from videos with Android's own decoders. */
class VideoFrames(context: Context) : FrameGrabber {
    private val resolver = context.contentResolver
    private val log = LoggerFactory.getLogger(VideoFrames::class.java)

    override fun grab(location: String, to: File, width: Int): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            resolver.openFileDescriptor(Uri.parse(location), "r")?.use { file ->
                retriever.setDataSource(file.fileDescriptor)
                val length = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                // Past what a video begins with: black, logos, titles. In microseconds, a fifth of the way.
                val frame = frame(retriever, length * 200, width) ?: return false
                to.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
            } ?: false
        } catch (e: IOException) {
            log.info("No picture from {}: {}", location, e.message)
            false
        } catch (e: RuntimeException) {
            // What the retriever says about a file it can't read, and whatever the app that keeps it throws.
            log.info("No picture from {}: {}", location, e.message)
            false
        } finally {
            retriever.release()
        }
    }

    private fun frame(retriever: MediaMetadataRetriever, at: Long, width: Int): Bitmap? {
        // Within a square of that size, in its own shape.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) return retriever.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, width)
        val full = retriever.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
        return if (full.width <= width) full else Bitmap.createScaledBitmap(full, width, full.height * width / full.width, true)
    }

    private companion object {
        const val QUALITY = 85
    }
}
