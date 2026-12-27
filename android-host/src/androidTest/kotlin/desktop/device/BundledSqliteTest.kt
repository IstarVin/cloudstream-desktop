package desktop.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import desktop.config.Settings
import desktop.db.Database
import desktop.db.DatabaseException
import desktop.db.Store
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `:core`'s database on the driver the app brings, as `DatabaseTest` and `StoreTest` have it on the desktop's. */
@RunWith(AndroidJUnit4::class)
class BundledSqliteTest {
    private val file = File.createTempFile("test", ".db", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
    private fun open() = Database(BundledSqlite(file))
    private fun Database.version() = query("PRAGMA user_version") { it.getInt(1) }.single()

    @Test
    fun migratesAnUnversionedDatabaseAndKeepsItsData() {
        val latest = open().version()
        file.delete()
        BundledSqlite(file).run {
            execute("CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            update("INSERT INTO settings VALUES (?, ?)", arrayOf("autoplay_best", "false"))
        }
        val db = open()
        assertTrue(latest > 0)
        assertEquals(latest, db.version())
        assertEquals(false, Settings(db, mapOf(Settings.AUTOPLAY_BEST to true)).bool(Settings.AUTOPLAY_BEST))
    }

    @Test
    fun readsBackEveryTypeAndCountsChangedRows() {
        val db = open()
        db.update("CREATE TABLE t (s TEXT, i INTEGER, d REAL, b INTEGER, n TEXT)")
        assertEquals(1, db.update("INSERT INTO t VALUES (?, ?, ?, ?, ?)", "naïve 日本", 1L shl 40, 1.5, true, null))
        assertEquals(1, db.update("INSERT INTO t VALUES (?, ?, ?, ?, ?)", "", 2, 0.25f, false, "x"))
        assertEquals(2, db.update("UPDATE t SET i = i"))
        assertEquals(0, db.update("UPDATE t SET i = 1 WHERE s = 'none'"))
        val rows = db.query("SELECT s, i, d, b, n FROM t WHERE i >= ? ORDER BY i DESC", 0) { r ->
            assertEquals(5, r.column("n"))
            listOf(r.getString(1), r.getLong(2), r.getDouble(3), r.getInt(4), r.getStringOrNull(5), r.isNull(5), r.getLong(5))
        }
        assertEquals(listOf<Any?>("naïve 日本", 1L shl 40, 1.5, 1, null, true, 0L), rows[0])
        assertEquals(listOf<Any?>("", 2L, 0.25, 0, "x", false), rows[1].dropLast(1))
    }

    @Test
    fun aFailedTransactionLeavesNothing() {
        val db = open()
        assertFailsWith<IllegalStateException> {
            db.transaction {
                db.update("INSERT INTO settings (key, value) VALUES ('a', '1')")
                error("stop")
            }
        }
        assertEquals(emptyList(), db.query("SELECT key FROM settings") { it.getString(1) })
        db.transaction { db.update("INSERT INTO settings (key, value) VALUES ('a', '1')") }
        assertEquals(listOf("a"), db.query("SELECT key FROM settings") { it.getString(1) })
    }

    @Test
    fun theStoreKeepsHistoryAndProgress() {
        val store = Store(open())
        store.touchHistory("P", "u", "Title", null, "Movie", false, null)
        store.touchHistory("P", "u", "Title again", null, "Movie", false, null)
        store.saveProgress("P", "u", "d", "Episode 1", 60.0, 600.0, false, null)
        store.saveProgress("P", "u", "d", "Episode 1", 90.0, 600.0, false, null)
        store.setBookmark("P", "u", "Title", null, "Movie", false, "watching")

        val again = Store(open())
        assertEquals("Title again", again.history().single().title)
        assertEquals(90.0, again.resumePosition("P", "d"))
        assertEquals("u", again.continueWatching().single().url)
        assertEquals("u", again.bookmarks(true).single().url)
        assertNull(again.progress("P", "other"))
        Settings(open(), mapOf("x" to false)).update(JsonObject(mapOf("x" to JsonPrimitive(true))))
        assertTrue(Settings(open(), mapOf("x" to false)).bool("x"))
    }

    @Test
    fun saysThatTheDatabaseFailedWhateverTheDriverCallsIt() {
        val db = open()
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
