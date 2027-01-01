package desktop.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Takes a picture out of a video, for one that has no other. A host supplies it: the formats it can read are its own. */
fun interface FrameGrabber {
    /** Writes a JPEG no wider than [width], from a little way into the video at [location], to [to]. False when it can't. */
    fun grab(location: String, to: File, width: Int): Boolean
}

/** The pictures taken from the videos of the library, made when first asked for and kept in [dir]. */
class Thumbnails(private val dir: File, private val grabber: FrameGrabber) {
    /** A frame of a large video takes a processor core and plenty of memory for a while. */
    private val slots = Semaphore(AT_ONCE)
    /** Not tried again until the next start. */
    private val failed = ConcurrentHashMap.newKeySet<String>()

    /** Null when no picture can be taken from [file]; [there] says whether it can be read now. */
    suspend fun of(file: LocalFile, there: () -> Boolean): File? = withContext(Dispatchers.IO) {
        val name = name(file)
        val picture = File(dir, name)
        if (picture.isFile) return@withContext picture
        slots.withPermit {
            // Somebody else may have made it, or failed to, while this one waited.
            if (picture.isFile) return@withPermit picture
            // A drive that isn't there is no fault of the video's.
            if (name in failed || !there()) return@withPermit null
            dir.mkdirs()
            val part = File.createTempFile("frame", PART, dir)
            try {
                if (grabber.grab(file.location, part, WIDTH) && part.length() > 0 && (part.renameTo(picture) || picture.isFile)) picture
                else null.also { failed += name }
            } finally {
                part.delete()
            }
        }
    }

    /** Throws out the pictures of videos that aren't among [files] any more. */
    fun keepOnly(files: Collection<LocalFile>) {
        val wanted = files.mapTo(HashSet(), ::name)
        dir.listFiles()?.forEach { if (it.name !in wanted && !it.name.endsWith(PART)) it.delete() }
    }

    companion object {
        /** Changes with the video, so that a picture can be kept for good. */
        fun version(file: LocalFile) = "${file.size}-${file.modified}"

        private fun name(file: LocalFile) = "${file.id}-${version(file)}.jpg"
        private const val PART = ".part"
        private const val WIDTH = 960
        private const val AT_ONCE = 2
    }
}
