package desktop.local

import desktop.db.Database
import desktop.db.Row
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A folder of the library and how it shows on Home. */
data class LocalFolder(
    val id: Long,
    val location: String,
    val name: String,
    val kind: LocalKind = LocalKind.AUTO,
    val onHome: Boolean = true,
    val sort: LocalSort = LocalSort.ADDED,
    /** Landscape pictures instead of posters. */
    val wide: Boolean = false,
    val position: Int = 0,
    /** When it was last read to the end, 0 for never. */
    val scanned: Long = 0,
    /** Why it couldn't be read last time. What was found before is kept. */
    val error: String? = null,
)

enum class LocalSort(val id: String) {
    ADDED("added"), NAME("name"), YEAR("year");

    companion object {
        fun of(id: String): LocalSort = entries.firstOrNull { it.id == id } ?: throw IllegalArgumentException("Unknown order $id")
    }
}

/** A subtitle file beside a video. */
@Serializable
data class LocalSubtitle(val label: String, val name: String, val location: String) {
    companion object {
        /** [item] as a subtitle of the video called [base], null when it isn't one. One with a name of its own is when the video is [alone] in its folder. */
        fun of(item: LocalStorage.Item, base: String, alone: Boolean): LocalSubtitle? {
            val stem = item.name.substringBeforeLast('.')
            val label = when {
                stem.equals(base, ignoreCase = true) -> "Subtitles"
                stem.startsWith("$base.", ignoreCase = true) -> stem.substring(base.length + 1)
                alone -> stem
                else -> return null
            }
            return LocalSubtitle(label, item.name, item.location)
        }
    }
}

enum class TitleKind { MOVIE, SHOW, VIDEO }

/** How a title came by its entry in TMDB. */
enum class Match {
    /** Nobody has looked yet. */
    NEW,
    /** Found by its name. */
    AUTO,
    /** Picked by someone, or named by an id in the file's name. */
    PICKED,
    /** TMDB has nothing like it, or several that could be it. */
    UNSURE,
    /** Someone said that TMDB doesn't have it. */
    NONE,
}

data class LocalTitle(
    val id: Long,
    val kind: TitleKind,
    /** What its files are recognised by; null for a video that stands for itself, as long as it is there ([LocalStore.leftKey]). */
    val key: String?,
    /** From the names of its files. */
    val name: String,
    val year: Int?,
    /** Ids in the names of its files. */
    val tmdbHint: Int? = null,
    val imdbHint: String? = null,
    val match: Match = Match.NEW,
    val tmdbId: Int? = null,
    /** What TMDB says about it, as JSON. */
    val details: String? = null,
    /** When TMDB was last asked. */
    val checked: Long = 0,
    /** Another title that turned out to be the same and that this one's files go under. */
    val sameAs: Long? = null,
) {
    /** The id of the title that people see. */
    val shownAs get() = sameAs ?: id
}

data class LocalFile(
    val id: Long,
    val folder: Long,
    /** Below the folder, with `/`. */
    val path: String,
    val location: String,
    val size: Long,
    val modified: Long,
    val title: Long,
    val season: Int?,
    val episode: Int?,
    val lastEpisode: Int?,
    val episodeName: String?,
    val quality: Int?,
    val subtitles: List<LocalSubtitle>,
    val added: Long,
) {
    val name get() = path.substringAfterLast('/')
}

/** The tables of the library. */
class LocalStore(val db: Database) {
    private fun Row.textOrNull(name: String) = getStringOrNull(column(name))
    private fun Row.text(name: String) = getString(column(name))
    private fun Row.long(name: String) = getLong(column(name))
    private fun Row.intOrNull(name: String) = column(name).let { if (isNull(it)) null else getInt(it) }
    private fun Row.flag(name: String) = getInt(column(name)) == 1

    fun folders(): List<LocalFolder> = db.query("SELECT * FROM local_folders ORDER BY position, id") {
        LocalFolder(
            it.long("id"), it.text("location"), it.text("name"), LocalKind.of(it.text("kind")), it.flag("on_home"), LocalSort.of(it.text("sort")), it.flag("wide"),
            it.intOrNull("position") ?: 0, it.long("scanned"), it.textOrNull("error"),
        )
    }

    fun addFolder(location: String, name: String, kind: LocalKind): LocalFolder = db.transaction {
        // Other videos have no posters, only landscape pictures taken from them.
        val wide = if (kind == LocalKind.OTHER) 1 else 0
        db.update(
            "INSERT INTO local_folders(location, name, kind, wide, position) VALUES(?, ?, ?, ?, (SELECT COALESCE(MAX(position), -1) + 1 FROM local_folders))", location, name, kind.id, wide,
        )
        folders().first { it.location == location }
    }

    /** Saves what can be set about a folder, and not what the last scan found. */
    fun saveFolder(f: LocalFolder) {
        db.update(
            "UPDATE local_folders SET name = ?, kind = ?, on_home = ?, sort = ?, wide = ? WHERE id = ?", f.name, f.kind.id, if (f.onHome) 1 else 0, f.sort.id, if (f.wide) 1 else 0, f.id,
        )
    }

    fun folderRead(id: Long, at: Long) {
        db.update("UPDATE local_folders SET scanned = ?, error = NULL WHERE id = ?", at, id)
    }

    fun folderFailed(id: Long, error: String) {
        db.update("UPDATE local_folders SET error = ? WHERE id = ?", error, id)
    }

    /** Puts the folders in the order of [ids]; the rest keep theirs, after them. */
    fun orderFolders(ids: List<Long>) = db.transaction {
        val known = folders().map { it.id }
        (ids.filter { it in known } + known).distinct().forEachIndexed { i, id -> db.update("UPDATE local_folders SET position = ? WHERE id = ?", i, id) }
    }

    /** Forgets a folder and its files. The titles stay, so that what was watched is known if it comes back. */
    fun deleteFolder(id: Long) = db.transaction {
        deleteFiles(files().filter { it.folder == id })
        db.update("DELETE FROM local_folders WHERE id = ?", id)
        Unit
    }

    fun titles(): List<LocalTitle> = db.query("SELECT * FROM local_titles") { title(it) }

    fun title(id: Long): LocalTitle? = db.query("SELECT * FROM local_titles WHERE id = ?", id) { title(it) }.singleOrNull()

    private fun title(r: Row) = LocalTitle(
        r.long("id"), TitleKind.valueOf(r.text("kind")), r.textOrNull("key"), r.text("name"), r.intOrNull("year"), r.intOrNull("tmdb_hint"), r.textOrNull("imdb_hint"),
        Match.valueOf(r.text("match")), r.intOrNull("tmdb_id"), r.textOrNull("details"), r.long("checked"), r.column("same_as").let { c -> if (r.isNull(c)) null else r.getLong(c) },
    )

    /** Adds [t] and returns its id. */
    fun addTitle(t: LocalTitle): Long = db.transaction {
        db.update(
            "INSERT INTO local_titles(kind, key, name, year, tmdb_hint, imdb_hint) VALUES(?, ?, ?, ?, ?, ?)", t.kind.name, t.key, t.name, t.year, t.tmdbHint, t.imdbHint,
        )
        db.query("SELECT last_insert_rowid()") { it.getLong(1) }.single()
    }

    fun saveTitle(t: LocalTitle) {
        db.update(
            """UPDATE local_titles SET kind = ?, key = ?, name = ?, year = ?, tmdb_hint = ?, imdb_hint = ?, match = ?, tmdb_id = ?, details = ?, checked = ?, same_as = ?
               WHERE id = ?""",
            t.kind.name, t.key, t.name, t.year, t.tmdbHint, t.imdbHint, t.match.name, t.tmdbId, t.details, t.checked, t.sameAs, t.id,
        )
    }

    /** Deletes the title [id]; what went under it goes under [by]. */
    fun replaceTitle(id: Long, by: Long) {
        db.update("UPDATE local_titles SET same_as = ? WHERE same_as = ? AND id != ?", by, id, by)
        db.update("UPDATE local_titles SET same_as = NULL WHERE id = ? AND same_as = ?", by, id)
        db.update("DELETE FROM local_titles WHERE id = ?", id)
    }

    fun files(): List<LocalFile> = db.query("SELECT * FROM local_files") {
        LocalFile(
            it.long("id"), it.long("folder_id"), it.text("path"), it.text("location"), it.long("size"), it.long("modified"), it.long("title_id"),
            it.intOrNull("season"), it.intOrNull("episode"), it.intOrNull("last_episode"), it.textOrNull("episode_name"), it.intOrNull("quality"),
            Json.decodeFromString(it.text("subtitles")), it.long("added"),
        )
    }

    fun addFile(f: LocalFile) {
        db.update(
            """INSERT INTO local_files(folder_id, path, location, size, modified, title_id, season, episode, last_episode, episode_name, quality, subtitles, added)
               VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            f.folder, f.path, f.location, f.size, f.modified, f.title, f.season, f.episode, f.lastEpisode, f.episodeName, f.quality, Json.encodeToString(f.subtitles), f.added,
        )
    }

    fun saveFile(f: LocalFile) {
        db.update(
            """UPDATE local_files SET folder_id = ?, path = ?, location = ?, size = ?, modified = ?, title_id = ?, season = ?, episode = ?, last_episode = ?, episode_name = ?,
               quality = ?, subtitles = ? WHERE id = ?""",
            f.folder, f.path, f.location, f.size, f.modified, f.title, f.season, f.episode, f.lastEpisode, f.episodeName, f.quality, Json.encodeToString(f.subtitles), f.id,
        )
    }

    /** Forgets [files]. Their titles stay, and one that stands for itself is told by [leftKey] from now on. */
    fun deleteFiles(files: List<LocalFile>) = db.transaction {
        for (f in files) {
            val key = leftKey(f.size, f.path)
            // The one that went last is the one to come back.
            db.update("UPDATE local_titles SET key = NULL WHERE key = ?", key)
            db.update("UPDATE local_titles SET key = ? WHERE id = ? AND kind = ?", key, f.title, TitleKind.VIDEO.name)
            db.update("DELETE FROM local_files WHERE id = ?", f.id)
        }
    }

    /** What was watched and bookmarked of the title [from] goes to [to], as far as that has nothing of its own there. */
    fun moveHistory(from: Long, to: Long) = db.transaction {
        val (old, new) = LocalProvider.url(from) to LocalProvider.url(to)
        for (table in listOf("history", "bookmarks")) {
            db.update("UPDATE OR IGNORE $table SET url = ? WHERE provider = ? AND url = ?", new, LocalProvider.ID, old)
            db.update("DELETE FROM $table WHERE provider = ? AND url = ?", LocalProvider.ID, old)
        }
        // The data of an episode begins with the address of its title.
        db.update("UPDATE OR IGNORE progress SET episode_data = ? || substr(episode_data, ?), url = ? WHERE provider = ? AND url = ?", new, old.length + 1, new, LocalProvider.ID, old)
        db.update("DELETE FROM progress WHERE provider = ? AND url = ?", LocalProvider.ID, old)
        db.update("DELETE FROM up_next WHERE provider = ? AND url IN (?, ?)", LocalProvider.ID, old, new)
        Unit
    }

    companion object {
        /** What a video that stands for itself is known by once it is gone, for when it comes back. */
        fun leftKey(size: Long, path: String) = "video:$size:$path"

        /** The [leftKey] as if the video had been in no folder below the library's. */
        fun withoutFolders(key: String) = key.split(':', limit = 3).let { (_, size, path) -> leftKey(size.toLong(), path.substringAfterLast('/')) }
    }
}
