package desktop.download

import desktop.db.Database
import desktop.db.Row

/** One row of the `downloads` table. */
data class DownloadRow(
    val id: Long = 0,
    val provider: String,
    val url: String,
    val data: String,
    val title: String,
    val poster: String? = null,
    val type: String? = null,
    val nsfw: Boolean = false,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeName: String? = null,
    val mode: String = MODE_AUTO,
    val pinnedSource: String? = null,
    val pinnedName: String? = null,
    val pinnedQuality: Int? = null,
    val status: String = PENDING,
    val linkIndex: Int? = null,
    val linkSource: String? = null,
    val linkQuality: Int? = null,
    val linkSignature: String? = null,
    val filePath: String? = null,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val error: String? = null,
    /** The folder (relative to the downloads root), fixed when the download first started: its unfinished files are there. */
    val folder: String? = null,
    /** The finished file's name (no extension). On an unfinished row, what an earlier server called its files; see [DownloadNames.partialFiles]. */
    val fileBase: String? = null,
    /** "Dubbed"/"Subbed" for anime, as the episode's list showed it; kept so the offline list can still filter by it. */
    val dub: String? = null,
    val position: Int = 0,
    val created: Long = 0,
    val updated: Long = 0,
) {
    companion object {
        const val MODE_AUTO = "auto"
        const val MODE_MIRROR = "mirror"
        const val PENDING = "pending"
        const val RESOLVING = "resolving"
        const val DOWNLOADING = "downloading"
        const val PAUSED = "paused"
        const val DONE = "done"
        const val FAILED = "failed"
        const val STOPPED = "stopped"
        val ACTIVE = setOf(RESOLVING, DOWNLOADING)
    }
}

class DownloadStore(private val db: Database) {
    private fun now() = System.currentTimeMillis()

    private fun Row.text(name: String): String = getString(column(name))
    private fun Row.textOrNull(name: String): String? = getStringOrNull(column(name))
    private fun Row.int(name: String): Int = getInt(column(name))
    private fun Row.intOrNull(name: String): Int? = column(name).let { if (isNull(it)) null else getInt(it) }
    private fun Row.long(name: String): Long = getLong(column(name))

    private fun row(rs: Row) = DownloadRow(
        id = rs.long("id"),
        provider = rs.text("provider"),
        url = rs.text("url"),
        data = rs.text("episode_data"),
        title = rs.text("title"),
        poster = rs.textOrNull("poster"),
        type = rs.textOrNull("type"),
        nsfw = rs.int("nsfw") != 0,
        season = rs.intOrNull("season"),
        episode = rs.intOrNull("episode"),
        episodeName = rs.textOrNull("episode_name"),
        mode = rs.text("mode"),
        pinnedSource = rs.textOrNull("pinned_source"),
        pinnedName = rs.textOrNull("pinned_name"),
        pinnedQuality = rs.intOrNull("pinned_quality"),
        status = rs.text("status"),
        linkIndex = rs.intOrNull("link_index"),
        linkSource = rs.textOrNull("link_source"),
        linkQuality = rs.intOrNull("link_quality"),
        linkSignature = rs.textOrNull("link_signature"),
        filePath = rs.textOrNull("file_path"),
        bytesDone = rs.long("bytes_done"),
        bytesTotal = rs.long("bytes_total"),
        error = rs.textOrNull("error"),
        folder = rs.textOrNull("folder"),
        fileBase = rs.textOrNull("file_base"),
        dub = rs.textOrNull("dub"),
        position = rs.int("position"),
        created = rs.long("created"),
        updated = rs.long("updated"),
    )

    fun all(): List<DownloadRow> = db.query("SELECT * FROM downloads ORDER BY position, id", row = ::row)

    fun get(id: Long): DownloadRow? = db.query("SELECT * FROM downloads WHERE id = ?", id, row = ::row).firstOrNull()

    fun find(provider: String, data: String): DownloadRow? =
        db.query("SELECT * FROM downloads WHERE provider = ? AND episode_data = ?", provider, data, row = ::row).firstOrNull()

    fun forTitle(provider: String, url: String): List<DownloadRow> =
        db.query("SELECT * FROM downloads WHERE provider = ? AND url = ?", provider, url, row = ::row)

    /** Adds [r] at the end of the queue and returns it with its id. */
    fun insert(r: DownloadRow): DownloadRow = db.transaction {
        val position = db.query("SELECT COALESCE(MAX(position), -1) + 1 FROM downloads") { it.getInt(1) }.single()
        val t = now()
        db.update(
            """INSERT INTO downloads(provider, url, episode_data, title, poster, type, nsfw, season, episode, episode_name, mode,
                pinned_source, pinned_name, pinned_quality, status, dub, position, created, updated)
               VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            r.provider, r.url, r.data, r.title, r.poster, r.type, if (r.nsfw) 1 else 0, r.season, r.episode, r.episodeName, r.mode,
            r.pinnedSource, r.pinnedName, r.pinnedQuality, r.status, r.dub, position, t, t,
        )
        find(r.provider, r.data)!!
    }

    /** Writes every mutable column of [r]. */
    fun save(r: DownloadRow): DownloadRow {
        val saved = r.copy(updated = now())
        db.update(
            """UPDATE downloads SET url = ?, title = ?, poster = ?, type = ?, nsfw = ?, season = ?, episode = ?, episode_name = ?,
                mode = ?, pinned_source = ?, pinned_name = ?, pinned_quality = ?, status = ?, link_index = ?, link_source = ?,
                link_quality = ?, link_signature = ?, file_path = ?, bytes_done = ?, bytes_total = ?, error = ?, folder = ?, file_base = ?, dub = ?, position = ?, updated = ?
               WHERE id = ?""",
            saved.url, saved.title, saved.poster, saved.type, if (saved.nsfw) 1 else 0, saved.season, saved.episode, saved.episodeName,
            saved.mode, saved.pinnedSource, saved.pinnedName, saved.pinnedQuality, saved.status, saved.linkIndex, saved.linkSource,
            saved.linkQuality, saved.linkSignature, saved.filePath, saved.bytesDone, saved.bytesTotal, saved.error, saved.folder, saved.fileBase, saved.dub,
            saved.position, saved.updated, saved.id,
        )
        return saved
    }

    /**
     * Reads the row afresh, applies [change] and writes it, in one transaction: columns the caller doesn't change
     * (position after a reorder, a status set meanwhile) keep their current values. Null when the row is gone.
     */
    fun modify(id: Long, change: (DownloadRow) -> DownloadRow): DownloadRow? = db.transaction {
        get(id)?.let { save(change(it).copy(id = id)) }
    }

    /** Records progress only while the row is downloading, so a late report can't undo a pause, stop or failure. */
    fun updateProgress(id: Long, done: Long, total: Long): Boolean =
        db.update("UPDATE downloads SET bytes_done = ?, bytes_total = ?, updated = ? WHERE id = ? AND status = ?",
            done, total, now(), id, DownloadRow.DOWNLOADING) > 0

    fun delete(id: Long) {
        db.update("DELETE FROM downloads WHERE id = ?", id)
    }

    /** Puts [ids] first, in that order; the rest keep their relative order after them. */
    fun reorder(ids: List<Long>) = db.transaction {
        val known = all().mapTo(LinkedHashSet()) { it.id }
        (ids.filter { it in known } + known).distinct().forEachIndexed { i, id -> db.update("UPDATE downloads SET position = ? WHERE id = ?", i, id) }
    }
}
