package desktop.local

import desktop.download.PlainFile
import desktop.download.SavedFile
import java.io.File
import java.io.IOException

/** Where the folders of the library are. Everything in it goes by a location, which only the storage itself can read. */
interface LocalStorage {
    /** [modified] is in milliseconds, 0 when nobody knows. */
    class Item(val name: String, val location: String, val isFolder: Boolean, val size: Long = 0, val modified: Long = 0)

    /** Where somebody can start looking for a folder; null when folders are picked some other way. */
    val places: List<Item>? get() = null

    /** The folder around the one at [location], null for one of the [places]. */
    fun parent(location: String): String? = null

    /** The location under which the folder [location] is kept. An [IllegalArgumentException] says why it can't be one. */
    fun check(location: String): String

    /** The folder [location] isn't in the library any more, so it needn't be read again. */
    fun release(location: String) {}

    /** What the folder at [location] is called. */
    fun name(location: String): String

    /** Where the folder at [location] is, for people to read; empty when nobody can say. */
    fun where(location: String): String = location

    /** What is in the folder at [location]. An [IOException] says that it can't be read now, which is not the same as empty. */
    fun children(location: String): List<Item>

    /** Equal for two locations of one folder. */
    fun identity(location: String): String = location

    /** Null when the file is gone, or its folder isn't there now. */
    fun file(location: String): SavedFile?
}

/** Folders that are reached by their paths. Only those in one of the [roots] can be used. */
class PlainStorage(roots: List<File>) : LocalStorage {
    val roots: List<File> = roots.map { it.canonicalFile }.distinct()

    override val places get() = roots.filter { it.isDirectory }.map { LocalStorage.Item(it.path, it.path, isFolder = true) }

    override fun parent(location: String): String? = File(location).takeIf { it !in roots }?.parent

    override fun check(location: String): String {
        val folder = File(location)
        require(folder.isAbsolute) { "The folder needs its whole path" }
        val path = folder.canonicalFile
        require(roots.any { path.toPath().startsWith(it.toPath()) }) { "The server may not use that folder. Add it to local.roots in its config.toml." }
        require(path.isDirectory) { "There is no folder $location" }
        require(path.canRead()) { "The server isn't allowed to read $location" }
        return path.path
    }

    override fun name(location: String): String = File(location).name.ifEmpty { location }

    override fun children(location: String): List<LocalStorage.Item> {
        val files = File(location).listFiles() ?: throw IOException("$location can't be read")
        return files.map { f ->
            if (f.isDirectory) LocalStorage.Item(f.name, f.canonicalPath, isFolder = true)
            else LocalStorage.Item(f.name, f.path, isFolder = false, f.length(), f.lastModified())
        }
    }

    override fun file(location: String): SavedFile? = File(location).takeIf { it.isFile && it.canRead() }?.let(::PlainFile)
}

/** A video found in a folder of the library. */
class FoundVideo(
    /** The folders it is in, from the library's down. */
    val folders: List<String>,
    val name: String,
    val location: String,
    val size: Long,
    val modified: Long,
    val subtitles: List<LocalSubtitle>,
) {
    val path get() = (folders + name).joinToString("/")
}

/** What a walk through one folder found. */
class Walk(
    val videos: List<FoundVideo>,
    /** Paths of folders further down that couldn't be read: what was in them may still be there. */
    val unread: List<String>,
    /** Nothing at all is in the folder, which is also what the place of a drive looks like without the drive. */
    val bare: Boolean,
)

/** Looks for videos in the folder at [location] and below it, but not in folders that are [others] of the library. */
fun LocalStorage.walk(location: String, others: Set<String>): Walk {
    val videos = mutableListOf<FoundVideo>()
    val unread = mutableListOf<String>()
    val seen = hashSetOf(identity(location))

    fun visit(at: String, folders: List<String>, items: List<LocalStorage.Item>) {
        val files = items.filter { !it.isFolder && !it.name.startsWith('.') }
        val names = files.mapTo(HashSet()) { it.name }
        val subtitles = files.filter { it.name.substringAfterLast('.', "").lowercase() in SUBTITLES }
        val found = files.filter { it.name.substringAfterLast('.', "").lowercase() in LocalNames.VIDEO_EXTENSIONS }
        for (f in found) {
            // Still being written by aria2c.
            if (f.size <= 0 || "${f.name}.aria2" in names) continue
            val base = f.name.substringBeforeLast('.')
            videos += FoundVideo(folders, f.name, f.location, f.size, f.modified, subtitles.mapNotNull { s -> LocalSubtitle.of(s, base, alone = found.size == 1) })
        }
        for (d in items) {
            if (!d.isFolder || d.name.startsWith('.') || folders.size >= MAX_DEPTH) continue
            val id = identity(d.location)
            if (id in others || !seen.add(id)) continue
            val below = folders + d.name
            val inside = try {
                children(d.location)
            } catch (_: IOException) {
                unread += below.joinToString("/")
                continue
            }
            visit(d.location, below, inside)
        }
    }

    val top = children(location)
    visit(location, emptyList(), top)
    return Walk(videos, unread, top.isEmpty())
}

/** The formats the players take as text. Pictures of subtitles (`.sub` with `.idx`, `.sup`) aren't. */
private val SUBTITLES = setOf("srt", "vtt", "ass", "ssa")
private const val MAX_DEPTH = 12
