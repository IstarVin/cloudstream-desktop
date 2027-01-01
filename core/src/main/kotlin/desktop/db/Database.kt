package desktop.db

/** The SQLite database in the data dir. One connection, serialized: the load is a handful of writes every few seconds. */
class Database(private val sql: SqlConnection) {
    private var transactionDepth = 0

    init {
        sql.execute("PRAGMA journal_mode=WAL")
        migrate()
    }

    /** Applies the migrations past the file's `PRAGMA user_version`, each in its own transaction that also bumps the version. */
    private fun migrate() {
        val current = query("PRAGMA user_version") { it.getInt(1) }.single()
        check(current <= MIGRATIONS.size) { "Database is version $current, newer than this server understands (${MIGRATIONS.size})" }
        for (version in current + 1..MIGRATIONS.size) {
            transaction {
                MIGRATIONS[version - 1].forEach(sql::execute)
                // PRAGMA can't take a bound parameter; version is our own integer.
                sql.execute("PRAGMA user_version = $version")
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
        sql.begin()
        transactionDepth++
        try {
            val result = block()
            sql.commit()
            return result
        } catch (e: Throwable) {
            runCatching { sql.rollback() }.onFailure(e::addSuppressed)
            throw e
        } finally {
            transactionDepth--
        }
    }

    @Synchronized
    fun update(sql: String, vararg args: Any?): Int = this.sql.update(sql, args)

    @Synchronized
    fun <T> query(sql: String, vararg args: Any?, row: (Row) -> T): List<T> = this.sql.query(sql, args, row)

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
            // The finished file that still has to be moved to the folder picked for downloads (desktop.download.FinishedFolder), or
            // that was copied there and has yet to be deleted. Only the server in the Android app moves any.
            listOf("ALTER TABLE downloads ADD COLUMN leaving TEXT"),
            // There used to be exactly seven source profiles; now there are three, and people add their own. Of the last four, the
            // ones nobody has named, changed or chosen go. Values at their default may have been left out, id 1 too.
            listOf(
                """UPDATE settings SET value = (
                        SELECT json_group_array(json(p.value)) FROM json_each(settings.value) p
                        WHERE NOT (
                            coalesce(json_extract(p.value, '$.id'), 1) > 3
                            AND coalesce(json_extract(p.value, '$.name'), '') IN ('', 'Profile ' || coalesce(json_extract(p.value, '$.id'), 1))
                            AND coalesce(json_extract(p.value, '$.sourcePriorities'), '{}') = '{}'
                            AND coalesce(json_extract(p.value, '$.qualityPriorities'), '{}') = '{}'
                            AND coalesce(json_extract(p.value, '$.keywordPriorities'), '{}') = '{}'
                            AND NOT coalesce(json_extract(p.value, '$.hideFailedSources'), 0)
                            AND NOT coalesce(json_extract(p.value, '$.hideNegativeSources'), 0)
                            AND coalesce(json_extract(p.value, '$.id'), 1) NOT IN (
                                SELECT CAST(c.value AS INTEGER) FROM settings c WHERE c.key IN ('source_profile', 'download_source_profile'))
                        ))
                    WHERE key = 'source_profiles' AND CASE WHEN json_valid(value) THEN json_type(value) = 'array' ELSE 0 END""",
            ),
            // What is shared with other servers through a hub (desktop.sync.SyncJournal): when each thing was changed, and whether
            // the hub still has to be told; and what this server knows of the hub.
            listOf(
                """CREATE TABLE sync_items(
                        kind TEXT NOT NULL, key TEXT NOT NULL, changed INTEGER NOT NULL,
                        deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(kind, key))""",
                "CREATE INDEX sync_items_dirty ON sync_items(changed) WHERE dirty = 1",
                "CREATE TABLE sync_state(name TEXT PRIMARY KEY, value TEXT NOT NULL)",
            ),
            // The library of files on this server (desktop.local): its folders, what was found in them, and what the files are. The ids
            // of titles are in the history, so none may be given out twice.
            listOf(
                """CREATE TABLE local_folders(
                        id INTEGER PRIMARY KEY AUTOINCREMENT, location TEXT NOT NULL UNIQUE, name TEXT NOT NULL, kind TEXT NOT NULL,
                        on_home INTEGER NOT NULL DEFAULT 1, sort TEXT NOT NULL DEFAULT 'added', wide INTEGER NOT NULL DEFAULT 0,
                        position INTEGER NOT NULL, scanned INTEGER NOT NULL DEFAULT 0, error TEXT)""",
                """CREATE TABLE local_titles(
                        id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, key TEXT UNIQUE, name TEXT NOT NULL, year INTEGER,
                        tmdb_hint INTEGER, imdb_hint TEXT, match TEXT NOT NULL DEFAULT 'NEW', tmdb_id INTEGER, details TEXT,
                        checked INTEGER NOT NULL DEFAULT 0, same_as INTEGER)""",
                """CREATE TABLE local_files(
                        id INTEGER PRIMARY KEY AUTOINCREMENT, folder_id INTEGER NOT NULL, path TEXT NOT NULL, location TEXT NOT NULL,
                        size INTEGER NOT NULL, modified INTEGER NOT NULL, title_id INTEGER NOT NULL, season INTEGER, episode INTEGER,
                        last_episode INTEGER, episode_name TEXT, quality INTEGER, subtitles TEXT NOT NULL, added INTEGER NOT NULL)""",
                "CREATE INDEX local_files_by_folder ON local_files(folder_id, path)",
            ),
        )

        /** The schema version of a fully migrated database. */
        val LATEST_VERSION get() = MIGRATIONS.size
    }
}
