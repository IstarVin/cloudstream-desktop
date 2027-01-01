package desktop.sync

import desktop.db.Database
import desktop.local.LocalProvider
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A shared thing as this server has it. [changed] is null where nobody noted when that was. */
data class LocalItem(val kind: String, val key: String, val value: String, val changed: Long?)

/** Reads and writes some of the things servers share where this server keeps them. The rest of sync doesn't know what they are. */
interface SyncPart {
    /** What it takes care of now. It can change with the settings. */
    val kinds: Set<String>

    /** Returns once [all] has everything, which joining waits for. */
    suspend fun ready() = Unit

    /** Everything there is, for joining a hub and for backups. */
    fun all(): List<LocalItem>

    /** What a thing is now, null when it is gone. */
    fun value(kind: String, key: String): String?

    /** Puts what came from the hub in place, within a transaction and without noting it as a change made here. */
    fun apply(change: Change, journal: SyncJournal)

    /** Deletes everything in [all], within a transaction, as [coming] is put in its place. */
    fun clear(coming: List<Change>)

    /** What is here is about to be put together with [theirs] from the hub, within the same transaction. */
    fun merging(theirs: List<Change>) = Unit

    /** Changes to [kinds] were applied and saved. */
    fun applied(kinds: Set<String>) = Unit
}

/** Lenient, as the servers of one hub may be of different versions. */
internal val syncJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

/** What was watched of this server's own files stays here: the others don't have them. */
private const val SHARED = "provider != '${LocalProvider.ID}'"

/** The history with where each episode was left and which are watched. */
class WatchPart(private val db: Database, private val onWatched: () -> Unit) : SyncPart {
    @Serializable
    private data class History(val title: String, val at: Long, val poster: String? = null, val type: String? = null, val background: String? = null)

    @Serializable
    private data class Position(val url: String, val position: Double, val duration: Double, val label: String? = null, val image: String? = null)

    @Serializable
    private data class Mark(val url: String, val watched: Boolean)

    override val kinds = setOf(SyncKind.HISTORY, SyncKind.POSITION, SyncKind.WATCHED)

    override fun all(): List<LocalItem> = db.transaction {
        db.query("SELECT provider, url, title, last_watched, poster, type, background FROM history WHERE $NOT_NSFW AND $SHARED") {
            LocalItem(SyncKind.HISTORY, syncKey(it.getString(1), it.getString(2)), syncJson.encodeToString(history(it, 3)), it.getLong(4))
        } + db.query("SELECT provider, episode_data, url, position, duration, label, image, watched, updated FROM progress WHERE $SHARED") {
            val key = syncKey(it.getString(1), it.getString(2))
            val position = position(it, 3)
            val watched = it.getInt(8) == 1
            val played = position.position > 0 || position.duration > 0
            listOfNotNull(
                if (played) LocalItem(SyncKind.POSITION, key, syncJson.encodeToString(position), it.getLong(9)) else null,
                // An episode that was only played says nothing about a mark somebody else may have given it.
                if (watched || !played) LocalItem(SyncKind.WATCHED, key, syncJson.encodeToString(Mark(position.url, watched)), it.getLong(9)) else null,
            )
        }.flatten()
    }

    override fun value(kind: String, key: String): String? {
        val (provider, id) = syncKeyParts(key)
        return when (kind) {
            SyncKind.HISTORY -> db.query("SELECT title, last_watched, poster, type, background FROM history WHERE provider = ? AND url = ? AND $NOT_NSFW", provider, id) {
                syncJson.encodeToString(history(it, 1))
            }
            SyncKind.POSITION -> db.query("SELECT url, position, duration, label, image FROM progress WHERE provider = ? AND episode_data = ?", provider, id) {
                syncJson.encodeToString(position(it, 1))
            }
            else -> db.query("SELECT url, watched FROM progress WHERE provider = ? AND episode_data = ?", provider, id) {
                syncJson.encodeToString(Mark(it.getString(1), it.getInt(2) == 1))
            }
        }.firstOrNull()
    }

    override fun apply(change: Change, journal: SyncJournal) {
        val (provider, id) = syncKeyParts(change.key)
        val value = change.value
        when (change.kind) {
            SyncKind.HISTORY -> if (value == null) {
                db.update("DELETE FROM history WHERE provider = ? AND url = ?", provider, id)
                // Episodes the server that deleted the title didn't know of go with it.
                db.update("DELETE FROM progress WHERE provider = ? AND url = ? AND updated <= ?", provider, id, change.changed)
                db.update("DELETE FROM up_next WHERE provider = ? AND url = ?", provider, id)
            } else {
                val h = syncJson.decodeFromString<History>(value)
                if (h.type == "NSFW") return
                db.update(
                    """INSERT INTO history(provider, url, title, poster, type, nsfw, last_watched, background) VALUES(?,?,?,?,?,0,?,?)
                       ON CONFLICT(provider, url) DO UPDATE SET title=excluded.title, poster=excluded.poster, type=excluded.type,
                       last_watched=MAX(history.last_watched, excluded.last_watched), background=COALESCE(excluded.background, history.background)""",
                    provider, id, h.title, h.poster, h.type, h.at, h.background,
                )
            }
            SyncKind.POSITION -> if (value == null) {
                db.update("UPDATE progress SET position = 0, duration = 0 WHERE provider = ? AND episode_data = ?", provider, id)
                dropEmpty(provider, id)
            } else {
                val p = syncJson.decodeFromString<Position>(value)
                if (deletedSince(provider, p.url, change, journal)) return
                db.update(
                    """INSERT INTO progress(provider, episode_data, url, label, position, duration, watched, updated, image) VALUES(?,?,?,?,?,?,0,?,?)
                       ON CONFLICT(provider, episode_data) DO UPDATE SET url=excluded.url, label=COALESCE(excluded.label, progress.label),
                       position=excluded.position, duration=excluded.duration, updated=MAX(progress.updated, excluded.updated),
                       image=COALESCE(excluded.image, progress.image)""",
                    provider, id, p.url, p.label, p.position, p.duration, change.changed, p.image,
                )
            }
            SyncKind.WATCHED -> if (value == null) {
                db.update("UPDATE progress SET watched = 0 WHERE provider = ? AND episode_data = ?", provider, id)
                dropEmpty(provider, id)
            } else {
                val m = syncJson.decodeFromString<Mark>(value)
                if (deletedSince(provider, m.url, change, journal)) return
                db.update(
                    """INSERT INTO progress(provider, episode_data, url, position, duration, watched, updated) VALUES(?,?,?,0,0,?,?)
                       ON CONFLICT(provider, episode_data) DO UPDATE SET watched=excluded.watched, updated=MAX(progress.updated, excluded.updated)""",
                    provider, id, m.url, if (m.watched) 1 else 0, change.changed,
                )
                // As Store.setWatched: the mark may be on the very episode that was next.
                db.update("DELETE FROM up_next WHERE provider = ? AND url = ?", provider, m.url)
            }
        }
    }

    /** The title was deleted from the history after [change] was made. */
    private fun deletedSince(provider: String, url: String, change: Change, journal: SyncJournal): Boolean =
        journal.entry(SyncKind.HISTORY, syncKey(provider, url))?.let { it.deleted && it.changed >= change.changed } == true

    /** The position and the mark share a row, which goes once both are gone. */
    private fun dropEmpty(provider: String, data: String) {
        db.update("DELETE FROM progress WHERE provider = ? AND episode_data = ? AND watched = 0 AND position = 0 AND duration = 0", provider, data)
    }

    override fun clear(coming: List<Change>) {
        for (table in listOf("history", "progress", "up_next")) db.update("DELETE FROM $table WHERE $SHARED")
    }

    override fun applied(kinds: Set<String>) {
        if (SyncKind.WATCHED in kinds) onWatched()
    }

    private fun history(row: desktop.db.Row, from: Int) =
        History(row.getString(from), row.getLong(from + 1), row.getStringOrNull(from + 2), row.getStringOrNull(from + 3), row.getStringOrNull(from + 4))

    private fun position(row: desktop.db.Row, from: Int) =
        Position(row.getString(from), row.getDouble(from + 1), row.getDouble(from + 2), row.getStringOrNull(from + 3), row.getStringOrNull(from + 4))

    private companion object {
        const val NOT_NSFW = "nsfw = 0 AND (type IS NULL OR type != 'NSFW')"
    }
}

/** The titles in the library. */
class LibraryPart(private val db: Database) : SyncPart {
    @Serializable
    private data class Bookmark(
        val title: String, val list: String, val added: Long, val poster: String? = null, val type: String? = null, val nsfw: Boolean = false,
    )

    override val kinds = setOf(SyncKind.BOOKMARK)

    override fun all(): List<LocalItem> = db.query("SELECT title, list, added, poster, type, nsfw, provider, url FROM bookmarks WHERE $SHARED") {
        LocalItem(SyncKind.BOOKMARK, syncKey(it.getString(7), it.getString(8)), syncJson.encodeToString(bookmark(it)), it.getLong(3))
    }

    override fun value(kind: String, key: String): String? {
        val (provider, url) = syncKeyParts(key)
        return db.query("SELECT title, list, added, poster, type, nsfw FROM bookmarks WHERE provider = ? AND url = ?", provider, url) {
            syncJson.encodeToString(bookmark(it))
        }.firstOrNull()
    }

    override fun apply(change: Change, journal: SyncJournal) {
        val (provider, url) = syncKeyParts(change.key)
        val b = change.value?.let { syncJson.decodeFromString<Bookmark>(it) }
        if (b == null) db.update("DELETE FROM bookmarks WHERE provider = ? AND url = ?", provider, url)
        else db.update(
            "INSERT OR REPLACE INTO bookmarks(provider, url, title, poster, type, nsfw, list, added) VALUES(?,?,?,?,?,?,?,?)",
            provider, url, b.title, b.poster, b.type, if (b.nsfw) 1 else 0, b.list, b.added,
        )
    }

    override fun clear(coming: List<Change>) {
        db.update("DELETE FROM bookmarks WHERE $SHARED")
    }

    private fun bookmark(row: desktop.db.Row) =
        Bookmark(row.getString(1), row.getString(2), row.getLong(3), row.getStringOrNull(4), row.getStringOrNull(5), row.getInt(6) == 1)
}
