package desktop.download

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels

/** A finished video or a subtitle saved with one, wherever it is. */
interface SavedFile {
    val name: String
    val length: Long

    /** Its bytes [from] there on. An [IOException] says that it can't be read, or is gone by now. */
    fun read(from: Long = 0): InputStream
}

class PlainFile(val file: File) : SavedFile {
    override val name: String get() = file.name
    override val length: Long get() = file.length()
    override fun read(from: Long): InputStream = RandomAccessFile(file, "r").let { open ->
        try {
            open.seek(from)
            Channels.newInputStream(open.channel)
        } catch (e: Throwable) {
            open.close()
            throw e
        }
    }
}

/**
 * A folder outside the downloads folder that finished downloads are moved to, for a host where that isn't reached by paths: on
 * Android, one the user picked. Files in it are named by a location that only this class can read, which is stored in place of the
 * path. One that isn't there now (a card that was taken out) looks empty, and whatever needs it throws an [IOException].
 */
interface FinishedFolder {
    /** Whether finished downloads are to be moved. Files that were stay where they are, and are still found, when this changes. */
    val chosen: Boolean

    fun owns(location: String): Boolean

    /** The name of the file at [location], without looking there. */
    fun nameOf(location: String): String

    /** Null when it's gone, or its folder isn't there now. */
    fun find(location: String): SavedFile?

    /** The subtitles beside the video at [location], by label, see [DownloadNames.subtitles]. */
    fun subtitles(location: String): List<Pair<String, SavedFile>>

    /**
     * Copies [video] and its [subtitles] into [folder] (relative, made when missing) and returns the copy's location. [base] picks the
     * name without extension, from the names that are taken there. What is there under that name is the whole video, or nothing. An
     * unfinished copy of the download [id] by an earlier process is dropped. [going] turning false ends it with an [IOException].
     */
    fun copy(id: Long, video: File, subtitles: List<File>, folder: String, base: (names: List<String>) -> String, going: () -> Boolean): String

    /** Deletes the video at [location] with its subtitles, and the folder it is in when [andFolder] and nothing else is there. */
    fun delete(location: String, andFolder: Boolean)
}

/** Nothing can be moved to the folder now, but nothing is wrong with the file: the folder is away or full. */
class FolderNotReady(message: String, cause: Throwable? = null) : IOException(message, cause)
