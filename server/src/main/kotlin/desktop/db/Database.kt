package desktop.db

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

/** SQLite in the data dir. One connection, serialized: the load is a handful of writes every few seconds. */
class Database(file: File) {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")

    private var transactionDepth = 0

    init {
        conn.createStatement().use { it.execute("PRAGMA journal_mode=WAL") }
        migrate()
    }

    /** Applies the migrations past the file's `PRAGMA user_version`, each in its own transaction that also bumps the version. */
    private fun migrate() {
        val current = conn.createStatement().use { st -> st.executeQuery("PRAGMA user_version").use { it.next(); it.getInt(1) } }
        check(current <= MIGRATIONS.size) { "Database is version $current, newer than this server understands (${MIGRATIONS.size})" }
        for (version in current + 1..MIGRATIONS.size) {
            transaction {
                conn.createStatement().use { st ->
                    MIGRATIONS[version - 1].forEach(st::execute)
                    // PRAGMA can't take a bound parameter; version is our own integer.
                    st.execute("PRAGMA user_version = $version")
                }
            }
        }
    }

    /**
     * Runs [block] atomically: commits when it returns, rolls back when it throws. Calls from inside [block] to
     * [update] and [query] join the transaction; a nested [transaction] simply runs as part of the outer one.
     */
    @Synchronized
    fun <T> transaction(block: () -> T): T {
        if (transactionDepth > 0) return block()
        conn.autoCommit = false
        transactionDepth++
        try {
            val result = block()
            conn.commit()
            return result
        } catch (e: Throwable) {
            runCatching { conn.rollback() }.onFailure(e::addSuppressed)
            throw e
        } finally {
            transactionDepth--
            conn.autoCommit = true
        }
    }

    @Synchronized
    fun update(sql: String, vararg args: Any?): Int = conn.prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeUpdate()
    }

    @Synchronized
    fun <T> query(sql: String, vararg args: Any?, row: (ResultSet) -> T): List<T> = conn.prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) add(row(rs)) }
        }
    }

    companion object {
        /**
         * Schema migrations in order: the file's `PRAGMA user_version` is the number already applied. Never edit a
         * released migration; append a new one. Migration 1 is the original schema and is idempotent, because databases
         * created before versioning (user_version 0) already have these tables.
         */
        private val MIGRATIONS: List<List<String>> = listOf(
            listOf(
                """CREATE TABLE IF NOT EXISTS history(
                        provider TEXT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, poster TEXT, type TEXT,
                        nsfw INTEGER NOT NULL DEFAULT 0, last_watched INTEGER NOT NULL,
                        PRIMARY KEY(provider, url))""",
                """CREATE TABLE IF NOT EXISTS progress(
                        provider TEXT NOT NULL, episode_data TEXT NOT NULL, url TEXT NOT NULL, label TEXT,
                        position REAL NOT NULL, duration REAL NOT NULL, watched INTEGER NOT NULL DEFAULT 0,
                        updated INTEGER NOT NULL,
                        PRIMARY KEY(provider, episode_data))""",
                """CREATE TABLE IF NOT EXISTS bookmarks(
                        provider TEXT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, poster TEXT, type TEXT,
                        nsfw INTEGER NOT NULL DEFAULT 0, list TEXT NOT NULL, added INTEGER NOT NULL,
                        PRIMARY KEY(provider, url))""",
                """CREATE TABLE IF NOT EXISTS link_stats(
                        provider TEXT NOT NULL, source_name TEXT NOT NULL,
                        successes INTEGER NOT NULL DEFAULT 0, failures INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(provider, source_name))""",
                """CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)""",
                // AniSkip's answer per MyAnimeList id and episode (desktop.player.SkipTimes).
                """CREATE TABLE IF NOT EXISTS skip_times(
                        mal_id INTEGER NOT NULL, episode INTEGER NOT NULL, json TEXT NOT NULL, fetched INTEGER NOT NULL,
                        PRIMARY KEY(mal_id, episode))""",
                // IntroDB's answer per IMDb id, season and episode (desktop.player.SkipTimes).
                """CREATE TABLE IF NOT EXISTS intro_times(
                        imdb_id TEXT NOT NULL, season INTEGER NOT NULL, episode INTEGER NOT NULL, json TEXT NOT NULL, fetched INTEGER NOT NULL,
                        PRIMARY KEY(imdb_id, season, episode))""",
            ),
            // Server-side downloads (desktop.download): one row per queued episode or movie, Cloudstream's queue item,
            // resume package and download info in one. link_signature names the link the partial files came from.
            listOf(
                """CREATE TABLE downloads(
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        provider TEXT NOT NULL, url TEXT NOT NULL, episode_data TEXT NOT NULL,
                        title TEXT NOT NULL, poster TEXT, type TEXT, nsfw INTEGER NOT NULL DEFAULT 0,
                        season INTEGER, episode INTEGER, episode_name TEXT,
                        mode TEXT NOT NULL, pinned_source TEXT, pinned_name TEXT, pinned_quality INTEGER,
                        status TEXT NOT NULL, link_index INTEGER, link_source TEXT, link_quality INTEGER, link_signature TEXT,
                        file_path TEXT, bytes_done INTEGER NOT NULL DEFAULT 0, bytes_total INTEGER NOT NULL DEFAULT 0,
                        error TEXT, position INTEGER NOT NULL, created INTEGER NOT NULL, updated INTEGER NOT NULL,
                        UNIQUE(provider, episode_data))""",
            ),
            // Where a download's files go, fixed when it first starts: renaming the title or deleting an earlier row with the
            // same name must not move or rename the partial files a resume depends on. Null until then (and for older rows).
            listOf(
                "ALTER TABLE downloads ADD COLUMN folder TEXT",
                "ALTER TABLE downloads ADD COLUMN file_base TEXT",
            ),
            // The episode's dub/sub label, so a title shown from downloads alone (plugin gone) can still be filtered by it.
            listOf("ALTER TABLE downloads ADD COLUMN dub TEXT"),
            // Wide pictures for Continue watching, which a poster doesn't fill: the title's and the episode's.
            listOf(
                "ALTER TABLE history ADD COLUMN background TEXT",
                "ALTER TABLE progress ADD COLUMN image TEXT",
            ),
            // What follows the episode finished last, per title, for Continue watching (desktop.player.UpNext). Only the title's
            // source knows, so its answer is kept; episode_data is null when nothing followed after_data at `checked`.
            listOf(
                """CREATE TABLE up_next(
                        provider TEXT NOT NULL, url TEXT NOT NULL, after_data TEXT NOT NULL,
                        episode_data TEXT, label TEXT, image TEXT, checked INTEGER NOT NULL,
                        PRIMARY KEY(provider, url))""",
                "CREATE INDEX progress_by_title ON progress(provider, url)",
            ),
        )

        /** The schema version of a fully migrated database. */
        val LATEST_VERSION get() = MIGRATIONS.size
    }
}
