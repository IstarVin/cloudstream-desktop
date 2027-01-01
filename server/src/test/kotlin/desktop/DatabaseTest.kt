package desktop

import desktop.config.Settings
import desktop.db.Database
import desktop.db.DatabaseException
import desktop.db.Store
import desktop.download.DownloadRow
import desktop.download.DownloadStore
import desktop.player.SourceProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.sql.DriverManager
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DatabaseTest {
    private fun tempFile() = File(createTempDirectory().toFile(), "test.db")
    private fun Database.version() = query("PRAGMA user_version") { it.getInt(1) }.single()
    private fun Database.tables() = query("SELECT name FROM sqlite_master WHERE type = 'table'") { it.getString(1) }.toSet()

    /** The settings, history and progress tables as first released, which every database since has. */
    private fun java.sql.Statement.createWatchTables() {
        execute("CREATE TABLE settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        execute(
            """CREATE TABLE history(
                provider TEXT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, poster TEXT, type TEXT,
                nsfw INTEGER NOT NULL DEFAULT 0, last_watched INTEGER NOT NULL, PRIMARY KEY(provider, url))"""
        )
        execute(
            """CREATE TABLE progress(
                provider TEXT NOT NULL, episode_data TEXT NOT NULL, url TEXT NOT NULL, label TEXT,
                position REAL NOT NULL, duration REAL NOT NULL, watched INTEGER NOT NULL DEFAULT 0,
                updated INTEGER NOT NULL, PRIMARY KEY(provider, episode_data))"""
        )
    }

    @Test
    fun freshDatabaseEndsAtTheLatestVersion() {
        val db = Database(tempFile())
        assertEquals(Database.LATEST_VERSION, db.version())
        assertTrue(db.tables().containsAll(setOf("history", "progress", "bookmarks", "link_stats", "settings", "skip_times", "intro_times")))
    }

    @Test
    fun existingUnversionedDatabaseKeepsItsData() {
        val file = tempFile()
        // A database from before versioning: the tables exist, user_version is 0.
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { c ->
            c.createStatement().use { st ->
                st.execute("CREATE TABLE settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                st.execute("INSERT INTO settings VALUES('proxy_all', 'true')")
                st.execute(
                    """CREATE TABLE history(
                        provider TEXT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, poster TEXT, type TEXT,
                        nsfw INTEGER NOT NULL DEFAULT 0, last_watched INTEGER NOT NULL, PRIMARY KEY(provider, url))"""
                )
                st.execute("INSERT INTO history VALUES('P', 'u', 'Title', NULL, NULL, 0, 5)")
            }
        }
        val db = Database(file)
        assertEquals(Database.LATEST_VERSION, db.version())
        assertEquals(listOf("Title"), db.query("SELECT title FROM history") { it.getString(1) })
        assertEquals(listOf("true"), db.query("SELECT value FROM settings WHERE key = 'proxy_all'") { it.getString(1) })
        assertTrue("progress" in db.tables(), "missing tables are still created")
        // Reopening is a no-op.
        assertEquals(Database.LATEST_VERSION, Database(file).version())
    }

    @Test
    fun downloadsRowsSurviveTheTargetColumnsMigration() {
        val file = tempFile()
        // A database at version 2: the downloads table as released, with a row in it.
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { c ->
            c.createStatement().use { st ->
                st.execute(
                    """CREATE TABLE downloads(
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        provider TEXT NOT NULL, url TEXT NOT NULL, episode_data TEXT NOT NULL,
                        title TEXT NOT NULL, poster TEXT, type TEXT, nsfw INTEGER NOT NULL DEFAULT 0,
                        season INTEGER, episode INTEGER, episode_name TEXT,
                        mode TEXT NOT NULL, pinned_source TEXT, pinned_name TEXT, pinned_quality INTEGER,
                        status TEXT NOT NULL, link_index INTEGER, link_source TEXT, link_quality INTEGER, link_signature TEXT,
                        file_path TEXT, bytes_done INTEGER NOT NULL DEFAULT 0, bytes_total INTEGER NOT NULL DEFAULT 0,
                        error TEXT, position INTEGER NOT NULL, created INTEGER NOT NULL, updated INTEGER NOT NULL,
                        UNIQUE(provider, episode_data))"""
                )
                st.execute("INSERT INTO downloads(provider, url, episode_data, title, mode, status, position, created, updated) VALUES('P', 'u', 'd', 'Show', 'auto', 'paused', 0, 1, 1)")
                st.createWatchTables()
                st.execute("PRAGMA user_version = 2")
            }
        }
        val db = Database(file)
        assertEquals(Database.LATEST_VERSION, db.version())
        val row = DownloadStore(db).all().single()
        assertEquals("Show", row.title)
        assertEquals(DownloadRow.PAUSED, row.status)
        assertNull(row.folder)
        assertNull(row.fileBase)
        // The new columns are written and read back.
        DownloadStore(db).save(row.copy(folder = "TV Series/Show", fileBase = "Season 1 Episode 1"))
        assertEquals("Season 1 Episode 1", DownloadStore(Database(file)).get(row.id)!!.fileBase)
    }

    @Test
    fun downloadsRowsSurviveTheDubColumnMigration() {
        val file = tempFile()
        // A database at version 3: the downloads table with the target columns, and a row in it.
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { c ->
            c.createStatement().use { st ->
                st.execute(
                    """CREATE TABLE downloads(
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        provider TEXT NOT NULL, url TEXT NOT NULL, episode_data TEXT NOT NULL,
                        title TEXT NOT NULL, poster TEXT, type TEXT, nsfw INTEGER NOT NULL DEFAULT 0,
                        season INTEGER, episode INTEGER, episode_name TEXT,
                        mode TEXT NOT NULL, pinned_source TEXT, pinned_name TEXT, pinned_quality INTEGER,
                        status TEXT NOT NULL, link_index INTEGER, link_source TEXT, link_quality INTEGER, link_signature TEXT,
                        file_path TEXT, bytes_done INTEGER NOT NULL DEFAULT 0, bytes_total INTEGER NOT NULL DEFAULT 0,
                        error TEXT, position INTEGER NOT NULL, created INTEGER NOT NULL, updated INTEGER NOT NULL,
                        folder TEXT, file_base TEXT,
                        UNIQUE(provider, episode_data))"""
                )
                st.execute("INSERT INTO downloads(provider, url, episode_data, title, mode, status, position, created, updated, folder, file_base) VALUES('P', 'u', 'd', 'Show', 'auto', 'done', 0, 1, 1, 'TV/Show', 'E1')")
                st.createWatchTables()
                st.execute("PRAGMA user_version = 3")
            }
        }
        val db = Database(file)
        assertEquals(Database.LATEST_VERSION, db.version())
        val row = DownloadStore(db).all().single()
        assertEquals("Show", row.title)
        assertEquals("E1", row.fileBase)
        assertNull(row.dub)
        DownloadStore(db).save(row.copy(dub = "Dubbed"))
        assertEquals("Dubbed", DownloadStore(Database(file)).get(row.id)!!.dub)
    }

    @Test
    fun watchedTitlesSurviveTheWidePicturesMigration() {
        val file = tempFile()
        // A database at version 4, with a half-watched episode in it.
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { c ->
            c.createStatement().use { st ->
                st.createWatchTables()
                st.execute("INSERT INTO history VALUES('P', 'u', 'Show', 'poster', 'TvSeries', 0, 5)")
                st.execute("INSERT INTO progress VALUES('P', 'e1', 'u', 'S1E1', 300, 1400, 0, 5)")
                st.execute("CREATE TABLE downloads(id INTEGER PRIMARY KEY)")
                st.execute("PRAGMA user_version = 4")
            }
        }
        val db = Database(file)
        assertEquals(Database.LATEST_VERSION, db.version())
        val entry = Store(db).continueWatching().single()
        assertEquals(300.0, entry.position)
        assertNull(entry.background)
        assertNull(entry.episodeImage)
        assertEquals("poster", entry.wideImages.single(), "the poster stands in until the title is played again")
        assertTrue(Store(db).wantingUpNext(0).isEmpty(), "nothing is finished yet")
    }

    /** The settings of a database from when there were seven source profiles, once it is migrated. */
    private fun migratedProfiles(vararg stored: Pair<String, String>): Settings {
        val file = tempFile()
        Database(file).run {
            for ((key, value) in stored) update("INSERT INTO settings(key, value) VALUES(?, ?)", key, value)
            // Back to before what came later, which is made again.
            for (table in listOf("sync_items", "sync_state", "local_folders", "local_titles", "local_files")) update("DROP TABLE $table")
            update("PRAGMA user_version = 7")
        }
        return Settings(Database(file), emptyMap())
    }

    @Test
    fun sourceProfilesNobodyUsedGoWithTheMigration() {
        val seven = (1..7).map { SourceProfile(it) }
        val used = seven.map {
            when (it.id) {
                2 -> it.copy(sourcePriorities = mapOf("A" to 4))
                5 -> it.copy(name = "Anime")
                6 -> it.copy(keywordPriorities = mapOf("x265" to 5))
                else -> it
            }
        }
        val spelledOut = Json { encodeDefaults = true }
        for (json in listOf(Json, spelledOut)) {
            assertEquals(used.filter { it.id !in setOf(4, 7) }, migratedProfiles("source_profiles" to json.encodeToString(used)).sourceProfiles())
            assertEquals(seven.take(3), migratedProfiles("source_profiles" to json.encodeToString(seven)).sourceProfiles())
        }
        val chosen = migratedProfiles("source_profiles" to Json.encodeToString(seven), "source_profile" to "7", "download_source_profile" to "4")
        assertEquals(listOf(1, 2, 3, 4, 7), chosen.sourceProfiles().map { it.id })
        assertEquals(7, chosen.activeSourceProfile().id)
        assertEquals(4, chosen.downloadSourceProfile().id)
        // Chosen but never edited, so never stored: it was the same as the first.
        assertEquals(1, migratedProfiles("source_profile" to "7").activeSourceProfile().id)
    }

    @Test
    fun transactionRollsBackOnErrorAndCommitsOtherwise() {
        val db = Database(tempFile())
        assertFailsWith<IllegalStateException> {
            db.transaction {
                db.update("INSERT INTO settings(key, value) VALUES('a', '1')")
                error("boom")
            }
        }
        assertEquals(0, db.query("SELECT 1 FROM settings") { it.getInt(1) }.size)
        db.transaction { db.update("INSERT INTO settings(key, value) VALUES('a', '1')") }
        assertEquals(1, db.query("SELECT 1 FROM settings") { it.getInt(1) }.size)
        // Autocommit is back: a plain write outside a transaction persists.
        db.update("INSERT INTO settings(key, value) VALUES('b', '2')")
        assertEquals(2, db.query("SELECT 1 FROM settings") { it.getInt(1) }.size)
    }

    @Test
    fun settingsAreCachedPersistedAndNotifiedAfterTheWrite() {
        val file = tempFile()
        val db = Database(file)
        val settings = Settings(db, mapOf("proxy_all" to false, "autoplay_best" to true))
        val seen = mutableListOf<Pair<String, Boolean>>()
        settings.onChange { key -> seen += key to settings.bool(key) }
        settings.update(JsonObject(mapOf("proxy_all" to JsonPrimitive(true), "autoplay_best" to JsonPrimitive(false))))
        assertEquals(setOf("proxy_all" to true, "autoplay_best" to false), seen.toSet())
        assertEquals(true, settings.bool("proxy_all"))
        // A new instance reads what was stored.
        assertEquals(true, Settings(Database(file), mapOf("proxy_all" to false, "autoplay_best" to true)).bool("proxy_all"))
        // An invalid key writes nothing.
        assertFailsWith<IllegalArgumentException> {
            settings.update(JsonObject(mapOf("proxy_all" to JsonPrimitive(false), "nope" to JsonPrimitive(1))))
        }
        assertEquals(true, settings.bool("proxy_all"))
    }

    @Test
    fun saysThatTheDatabaseFailedWhateverTheDriverCallsIt() {
        val db = Database(File(createTempDirectory().toFile(), "e.db"))
        db.update("CREATE TABLE one (id INTEGER PRIMARY KEY)")
        db.update("INSERT INTO one VALUES (1)")
        assertFailsWith<DatabaseException> { db.update("INSERT INTO one VALUES (1)") }
        assertFailsWith<DatabaseException> { db.query("SELECT * FROM missing") { it.getInt(1) } }
        assertFailsWith<DatabaseException> { db.transaction { db.update("INSERT INTO one VALUES (1)") } }
        // What a caller's own code throws in between is left as it is.
        assertFailsWith<IllegalStateException> { db.query("SELECT id FROM one") { error("mine") } }
        assertEquals(1, db.query("SELECT id FROM one") { it.getInt(1) }.single())
    }
}
