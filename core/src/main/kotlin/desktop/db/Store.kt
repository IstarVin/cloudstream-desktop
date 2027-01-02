package desktop.db

import desktop.api.Bookmark
import desktop.api.ContinueEntry
import desktop.api.HistoryEntry
import desktop.api.Progress
import desktop.local.LocalProvider
import desktop.sync.SyncJournal
import desktop.sync.SyncKind
import desktop.sync.syncKey

/** History, progress, bookmarks and link stats on top of [Database]. What other servers share is noted in the [journal]. */
class Store(private val db: Database, private val journal: SyncJournal? = null) {
    private fun now() = System.currentTimeMillis()

    /** Notes a change for the other servers, unless it is about files that only this one has. */
    private fun note(kind: String, provider: String, id: String, deleted: Boolean = false) {
        if (provider != LocalProvider.ID) journal?.mark(kind, syncKey(provider, id), deleted)
    }

    /** Called after an episode was saved as watched or its mark changed, so that what follows it can be looked up. */
    @Volatile var onWatched: () -> Unit = {}

    fun touchHistory(provider: String, url: String, title: String, poster: String?, type: String?, nsfw: Boolean, background: String? = null) {
        if (nsfw || type == "NSFW") {
            db.update("DELETE FROM history WHERE provider = ? AND url = ?", provider, url)
            return
        }

        db.transaction {
            db.update(
                """INSERT INTO history(provider, url, title, poster, type, nsfw, last_watched, background) VALUES(?,?,?,?,?,?,?,?)
                   ON CONFLICT(provider, url) DO UPDATE SET title=excluded.title, poster=excluded.poster,
                   type=excluded.type, nsfw=excluded.nsfw, last_watched=excluded.last_watched,
                   background=COALESCE(excluded.background, history.background)""",
                provider, url, title, poster, type, if (nsfw) 1 else 0, now(), background,
            )
            note(SyncKind.HISTORY, provider, url)
        }
    }

    fun history(limit: Int = 200): List<HistoryEntry> =
        db.query(
            """SELECT h.provider, h.url, h.title, h.poster, h.type, h.last_watched,
                      p.label, COALESCE(p.position, 0), COALESCE(p.duration, 0), h.background, p.image, p.episode_data
               FROM history h LEFT JOIN progress p ON p.rowid = (
                   SELECT q.rowid FROM progress q WHERE q.provider = h.provider AND q.url = h.url
                   ORDER BY q.updated DESC, q.rowid DESC LIMIT 1
               )
               WHERE h.nsfw = 0 AND (h.type IS NULL OR h.type != 'NSFW')
               ORDER BY h.last_watched DESC LIMIT ?""",
            limit,
        ) {
            HistoryEntry(it.getString(1), it.getString(2), it.getString(3), it.getStringOrNull(4), it.getStringOrNull(5),
                it.getLong(6), it.getStringOrNull(7), it.getDouble(8), it.getDouble(9), it.getStringOrNull(10), it.getStringOrNull(11), it.getStringOrNull(12))
        }

    fun deleteHistory(provider: String, url: String) = db.transaction {
        noteDeleted(provider, url)
        db.update("DELETE FROM history WHERE provider = ? AND url = ?", provider, url)
        db.update("DELETE FROM progress WHERE provider = ? AND url = ?", provider, url)
        db.update("DELETE FROM up_next WHERE provider = ? AND url = ?", provider, url)
        Unit
    }

    /** Notes that a title and its episodes are about to be deleted from the history. */
    private fun noteDeleted(provider: String, url: String) {
        if (journal?.active != true) return
        for (data in db.query("SELECT episode_data FROM progress WHERE provider = ? AND url = ?", provider, url) { it.getString(1) }) {
            note(SyncKind.POSITION, provider, data, deleted = true)
            note(SyncKind.WATCHED, provider, data, deleted = true)
        }
        note(SyncKind.HISTORY, provider, url, deleted = true)
    }

    fun clearHistory() = db.transaction {
        db.query("SELECT provider, url FROM history") { it.getString(1) to it.getString(2) }.forEach { (provider, url) -> noteDeleted(provider, url) }
        db.update("DELETE FROM progress WHERE EXISTS (SELECT 1 FROM history WHERE history.provider = progress.provider AND history.url = progress.url)")
        db.update("DELETE FROM history")
        db.update("DELETE FROM up_next")
        Unit
    }

    /** [image] is the episode's own picture; without one, what was saved before stays. */
    fun saveProgress(
        provider: String, url: String, episodeData: String, label: String?, position: Double, duration: Double, watched: Boolean, image: String? = null,
    ) {
        db.transaction {
            // Playing never takes a mark back, so only setting one is news. Said with every save, this server would win over an
            // unmarking elsewhere that it hasn't heard of.
            val marks = watched && journal?.active == true && progress(provider, episodeData)?.watched != true
            db.update(
                """INSERT INTO progress(provider, episode_data, url, label, position, duration, watched, updated, image) VALUES(?,?,?,?,?,?,?,?,?)
                   ON CONFLICT(provider, episode_data) DO UPDATE SET url=excluded.url, label=excluded.label, position=excluded.position,
                   duration=excluded.duration, watched=MAX(progress.watched, excluded.watched), updated=excluded.updated,
                   image=COALESCE(excluded.image, progress.image)""",
                provider, episodeData, url, label, position, duration, if (watched) 1 else 0, now(), image,
            )
            note(SyncKind.POSITION, provider, episodeData)
            if (marks) note(SyncKind.WATCHED, provider, episodeData)
        }
        if (watched) onWatched()
    }

    /** Whether both wide pictures are kept, the title's and that of [episodeData]: what was played before they were has neither. */
    fun hasWideImages(provider: String, url: String, episodeData: String): Boolean =
        db.query(
            """SELECT EXISTS(SELECT 1 FROM progress WHERE provider = ? AND episode_data = ? AND image IS NOT NULL)
               AND EXISTS(SELECT 1 FROM history WHERE provider = ? AND url = ? AND background IS NOT NULL)""",
            provider, episodeData, provider, url,
        ) { it.getInt(1) == 1 }.single()

    /**
     * Adds the title's wide picture to its history entry, without counting as watching it. The same one again is no change:
     * a player's saves bring it every few seconds, and each would be sent to the hub.
     */
    fun setBackground(provider: String, url: String, background: String) {
        db.transaction {
            val found = db.update("UPDATE history SET background = ? WHERE provider = ? AND url = ? AND background IS NOT ?", background, provider, url, background)
            if (found > 0) note(SyncKind.HISTORY, provider, url)
        }
    }

    fun setWatched(provider: String, url: String, episodeData: String, watched: Boolean) =
        setWatched(provider, url, listOf(episodeData), watched)

    /**
     * Marks [episodes] of a title, given in play order: the last of them counts as the one watched last. Unless the viewer
     * is further on, in one of [later] (the episodes after these), which then stays where Continue watching is.
     */
    fun setWatched(provider: String, url: String, episodes: List<String>, watched: Boolean, later: List<String> = emptyList()) {
        if (episodes.isEmpty()) return
        db.transaction {
            val reached = latestPlayed(provider, url, later.toSet())
            val now = now()
            episodes.forEachIndexed { i, data ->
                db.update(
                    """INSERT INTO progress(provider, episode_data, url, position, duration, watched, updated) VALUES(?,?,?,0,0,?,?)
                       ON CONFLICT(provider, episode_data) DO UPDATE SET watched=excluded.watched, updated=excluded.updated""",
                    provider, data, url, if (watched) 1 else 0, now - (episodes.lastIndex - i),
                )
                note(SyncKind.WATCHED, provider, data)
            }
            if (reached != null) {
                db.update("UPDATE progress SET updated = ? WHERE provider = ? AND episode_data = ?", now + 1, provider, reached.data)
                // Noted after the marks, so that it is the latest on the other servers too.
                note(if (reached.watched) SyncKind.WATCHED else SyncKind.POSITION, provider, reached.data)
            }
            // A mark may be on the very episode that was next, or on one skipped for being watched.
            db.update("DELETE FROM up_next WHERE provider = ? AND url = ?", provider, url)
        }
        onWatched()
    }

    private class Played(val data: String, val watched: Boolean)

    /** Which of [among] was watched, or left part-way, last. */
    private fun latestPlayed(provider: String, url: String, among: Set<String>): Played? {
        if (among.isEmpty()) return null
        return db.query(
            """SELECT episode_data, watched FROM progress WHERE provider = ? AND url = ?
               AND (watched = 1 OR position > $STARTED_AFTER) ORDER BY updated DESC, rowid DESC""",
            provider, url,
        ) { Played(it.getString(1), it.getInt(2) == 1) }.firstOrNull { it.data in among }
    }

    fun progress(provider: String, episodeData: String): Progress? =
        db.query("SELECT position, duration, watched, updated FROM progress WHERE provider = ? AND episode_data = ?", provider, episodeData) {
            Progress(it.getDouble(1), it.getDouble(2), it.getInt(3) == 1, it.getLong(4))
        }.firstOrNull()

    /** Where to resume [episodeData]: past the first 30 s and before 90%, unless it's marked watched. */
    fun resumePosition(provider: String, episodeData: String): Double? =
        progress(provider, episodeData)
            ?.takeIf { !it.watched && it.position > 30 && (it.duration <= 0 || it.position < it.duration * 0.9) }?.position

    fun progressFor(provider: String): Map<String, Progress> =
        db.query("SELECT episode_data, position, duration, watched, updated FROM progress WHERE provider = ?", provider) {
            it.getString(1) to Progress(it.getDouble(2), it.getDouble(3), it.getInt(4) == 1, it.getLong(5))
        }.toMap()

    /**
     * What to go on with, one entry per title, last watched first: the episode watched last if it isn't finished, else the
     * one after it, once [setUpNext] has said which that is. A few seconds of an episode opened by mistake don't count.
     */
    fun continueWatching(limit: Int = 30): List<ContinueEntry> =
        db.query(
            """SELECT h.provider, h.url, h.title, h.poster, p.updated, h.background, p.watched,
                      p.episode_data, p.label, p.position, p.duration, p.image,
                      n.episode_data, n.label, COALESCE(np.position, 0), COALESCE(np.duration, 0), n.image
               FROM $LAST_WATCHED
               LEFT JOIN up_next n ON p.watched = 1 AND n.provider = h.provider AND n.url = h.url AND n.after_data = p.episode_data
               LEFT JOIN progress np ON np.provider = n.provider AND np.episode_data = n.episode_data
               WHERE $NOT_NSFW AND (p.watched = 0 OR (n.episode_data IS NOT NULL AND COALESCE(np.watched, 0) = 0))
               ORDER BY p.updated DESC LIMIT ?""",
            limit,
        ) {
            val next = it.getInt(7) == 1
            val from = if (next) 13 else 8
            val position = it.getDouble(from + 2)
            // The next episode may have been begun before: then it is resumed like any other.
            val unseen = next && position <= STARTED_AFTER
            ContinueEntry(
                it.getString(1), it.getString(2), it.getString(3), it.getStringOrNull(4), it.getString(from), it.getStringOrNull(from + 1),
                if (unseen) 0.0 else position, if (unseen) 0.0 else it.getDouble(from + 3), it.getLong(5), it.getStringOrNull(6), it.getStringOrNull(from + 4),
                upNext = unseen,
            )
        }

    /**
     * Titles whose last watched episode is finished and whose next one isn't known, last watched first: never looked up, or
     * nothing followed when it was. The latter are due again after [recheckMs], and less often the longer ago they were watched.
     */
    fun wantingUpNext(recheckMs: Long, now: Long = now()): List<Finished> =
        db.query(
            """SELECT h.provider, h.url, p.episode_data
               FROM $LAST_WATCHED
               LEFT JOIN up_next n ON n.provider = h.provider AND n.url = h.url AND n.after_data = p.episode_data
               WHERE $NOT_NSFW AND p.watched = 1
               AND (n.provider IS NULL OR (n.episode_data IS NULL AND ? - n.checked > MAX(?, (? - p.updated) / 10)))
               ORDER BY p.updated DESC""",
            now, recheckMs, now,
        ) { Finished(it.getString(1), it.getString(2), it.getString(3)) }

    /** Keeps what follows [after]: the episode [data], or nothing (null), which is asked again later unless it is [final]. */
    fun setUpNext(after: Finished, data: String?, label: String? = null, image: String? = null, final: Boolean = false, now: Long = now()) {
        db.update(
            """INSERT INTO up_next(provider, url, after_data, episode_data, label, image, checked) VALUES(?,?,?,?,?,?,?)
               ON CONFLICT(provider, url) DO UPDATE SET after_data=excluded.after_data, episode_data=excluded.episode_data,
               label=excluded.label, image=excluded.image, checked=excluded.checked""",
            after.provider, after.url, after.data, data, label, image, if (final) Long.MAX_VALUE else now,
        )
    }

    fun bookmarks(showNsfw: Boolean): List<Bookmark> =
        db.query("SELECT provider, url, title, poster, type, list, added FROM bookmarks WHERE (? OR nsfw = 0) ORDER BY added DESC", showNsfw) {
            Bookmark(it.getString(1), it.getString(2), it.getString(3), it.getStringOrNull(4), it.getStringOrNull(5), it.getString(6), it.getLong(7))
        }

    fun bookmarkList(provider: String, url: String): String? =
        db.query("SELECT list FROM bookmarks WHERE provider = ? AND url = ?", provider, url) { it.getString(1) }.firstOrNull()

    fun setBookmark(provider: String, url: String, title: String, poster: String?, type: String?, nsfw: Boolean, list: String?) = db.transaction {
        note(SyncKind.BOOKMARK, provider, url, deleted = list == null)
        if (list == null) {
            db.update("DELETE FROM bookmarks WHERE provider = ? AND url = ?", provider, url)
            return@transaction
        }
        db.update(
            """INSERT INTO bookmarks(provider, url, title, poster, type, nsfw, list, added) VALUES(?,?,?,?,?,?,?,?)
               ON CONFLICT(provider, url) DO UPDATE SET list=excluded.list, title=excluded.title, poster=excluded.poster""",
            provider, url, title, poster, type, if (nsfw) 1 else 0, list, now(),
        )
        Unit
    }

    fun recordLink(provider: String, source: String, success: Boolean) {
        val col = if (success) "successes" else "failures"
        db.update(
            "INSERT INTO link_stats(provider, source_name, $col) VALUES(?,?,1) ON CONFLICT(provider, source_name) DO UPDATE SET $col = $col + 1",
            provider, source,
        )
    }

    /** How each of [provider]'s sources has done before. */
    fun linkStats(provider: String): Map<String, LinkStat> =
        db.query("SELECT source_name, successes, failures FROM link_stats WHERE provider = ?", provider) {
            it.getString(1) to LinkStat(it.getInt(2), it.getInt(3))
        }.toMap()

    /** Success ratio per source for [provider], smoothed so a new source starts at 0.5. */
    fun linkScores(provider: String): Map<String, Double> = linkStats(provider).mapValues { it.value.score }

    private companion object {
        /** Seconds into an episode from which it counts as started. */
        const val STARTED_AFTER = 30

        /** Each title in the history (h) with the episode watched last (p), be it finished or not. */
        const val LAST_WATCHED = """history h JOIN progress p ON p.rowid = (
                   SELECT q.rowid FROM progress q WHERE q.provider = h.provider AND q.url = h.url
                   AND (q.watched = 1 OR q.position > $STARTED_AFTER)
                   ORDER BY q.updated DESC, q.rowid DESC LIMIT 1
               )"""
        const val NOT_NSFW = "h.nsfw = 0 AND (h.type IS NULL OR h.type != 'NSFW')"
    }
}

/** An episode ([data]) that was watched to its end, the last one of its title. */
data class Finished(val provider: String, val url: String, val data: String)

data class LinkStat(val successes: Int, val failures: Int) {
    val score get() = (successes + 1.0) / (successes + failures + 2.0)
}
