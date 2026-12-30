package desktop.sync

import desktop.db.Database
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** The kinds of things servers share, see docs/SYNC.md. The hub keeps them under these names: never change one. */
object SyncKind {
    const val HISTORY = "history"
    const val POSITION = "position"
    const val WATCHED = "watched"
    const val BOOKMARK = "bookmark"
    const val REPO = "repo"
    const val PLUGIN = "plugin"
    const val PLUGIN_SETTING = "plugin-setting"
    const val PROFILES = "profiles"
    const val SETTING = "setting"
}

/** One shared thing as it goes to the hub and comes from it. */
@Serializable
data class Change(
    val kind: String,
    val key: String,
    /** What it is now, as its [SyncPart] writes it; null when it was deleted. */
    val value: String?,
    /** When it was changed, by the hub's clock. */
    val changed: Long,
)

/** A key made of several parts. */
internal fun syncKey(vararg parts: String): String = JsonArray(parts.map(::JsonPrimitive)).toString()
internal fun syncKeyParts(key: String): List<String> = (Json.parseToJsonElement(key) as JsonArray).map { it.jsonPrimitive.content }

/**
 * Which shared things were changed here and still have to go to the hub, and when each was changed last. What they are now is
 * read from where they are kept, when they are sent. Written in the same transaction as the change itself, so that neither is
 * ever saved without the other. Does nothing while this server isn't part of a hub.
 */
class SyncJournal(private val db: Database) {
    class Entry(val kind: String, val key: String, val changed: Long, val deleted: Boolean, val dirty: Boolean)

    /** Whether changes are noted: from joining a hub until leaving it. */
    @Volatile var active: Boolean = state(GENERATION) != null
        private set

    /** How far the hub's clock is ahead of this one, in milliseconds. */
    @Volatile var offset: Long = state(OFFSET)?.toLongOrNull() ?: 0
        set(value) {
            if (value == field) return
            field = value
            setState(OFFSET, value.toString())
        }

    /** Called with the kind after a change was noted, with the database locked: it has to return at once. */
    @Volatile var onMarked: (kind: String) -> Unit = {}

    fun hubNow() = System.currentTimeMillis() + offset

    /** Notes a change. Always later than the last one known of the same thing, or the hub would refuse it. */
    fun mark(kind: String, key: String, deleted: Boolean = false) {
        if (!active) return
        db.update(
            """INSERT INTO sync_items(kind, key, changed, deleted, dirty) VALUES(?,?,?,?,1)
               ON CONFLICT(kind, key) DO UPDATE SET changed=MAX(excluded.changed, sync_items.changed + 1), deleted=excluded.deleted, dirty=1""",
            kind, key, hubNow(), if (deleted) 1 else 0,
        )
        onMarked(kind)
    }

    /** What is known of a thing after it came from the hub or was sent there; with [dirty], what is to be sent. */
    fun record(change: Change, dirty: Boolean = false) {
        db.update(
            "INSERT OR REPLACE INTO sync_items(kind, key, changed, deleted, dirty) VALUES(?,?,?,?,?)",
            change.kind, change.key, change.changed, if (change.value == null) 1 else 0, if (dirty) 1 else 0,
        )
    }

    fun entry(kind: String, key: String): Entry? =
        db.query("SELECT kind, key, changed, deleted, dirty FROM sync_items WHERE kind = ? AND key = ?", kind, key, row = ::entry).firstOrNull()

    /** The oldest [limit] changes to send. */
    fun dirty(limit: Int): List<Entry> =
        db.query("SELECT kind, key, changed, deleted, dirty FROM sync_items WHERE dirty = 1 ORDER BY changed LIMIT ?", limit, row = ::entry)

    /** The keys of everything of [kind] that is shared and wasn't deleted. */
    fun keys(kind: String): List<String> = db.query("SELECT key FROM sync_items WHERE kind = ? AND deleted = 0", kind) { it.getString(1) }

    fun pending(): Int = db.query("SELECT count(*) FROM sync_items WHERE dirty = 1") { it.getInt(1) }.single()

    /** The hub has [change], unless it was changed again since. */
    fun sent(kind: String, key: String, changed: Long) {
        db.update("UPDATE sync_items SET dirty = 0 WHERE kind = ? AND key = ? AND changed = ?", kind, key, changed)
    }

    fun forget(kinds: Collection<String>) = kinds.forEach { db.update("DELETE FROM sync_items WHERE kind = ?", it) }

    /** Begins with nothing known, as part of the hub's data called [generation], read up to [since]. */
    fun begin(generation: String, since: Long) = db.transaction {
        db.update("DELETE FROM sync_items")
        setState(GENERATION, generation)
        setState(SINCE, since.toString())
        active = true
    }

    /** Notes nothing from here on, and forgets what it knew. */
    fun end() = db.transaction {
        active = false
        db.update("DELETE FROM sync_items")
        db.update("DELETE FROM sync_state WHERE name IN (?, ?, ?)", GENERATION, SINCE, KINDS)
        Unit
    }

    /** After a transaction that began or ended something was rolled back. */
    fun reload() {
        active = state(GENERATION) != null
    }

    fun state(name: String): String? = db.query("SELECT value FROM sync_state WHERE name = ?", name) { it.getString(1) }.firstOrNull()

    fun setState(name: String, value: String?) {
        if (value == null) db.update("DELETE FROM sync_state WHERE name = ?", name)
        else db.update("INSERT OR REPLACE INTO sync_state(name, value) VALUES(?, ?)", name, value)
    }

    private fun entry(row: desktop.db.Row) = Entry(row.getString(1), row.getString(2), row.getLong(3), row.getInt(4) == 1, row.getInt(5) == 1)

    companion object {
        /** The hub's data this server is part of, and how far it has read it. */
        const val GENERATION = "generation"
        const val SINCE = "since"
        /** The kinds that were shared last, to notice when there are more. */
        const val KINDS = "kinds"
        private const val OFFSET = "offset"
    }
}
