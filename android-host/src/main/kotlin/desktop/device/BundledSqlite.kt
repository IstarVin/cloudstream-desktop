package desktop.device

import android.database.SQLException
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import desktop.db.DatabaseException
import desktop.db.Row
import desktop.db.SqlConnection
import java.io.File

/** The SQLite that comes with the app: Android 8 to 10 have one too old for the store's upserts. */
internal class BundledSqlite(file: File) : SqlConnection {
    private val db: SQLiteConnection = BundledSQLiteDriver().open(file.path)

    private inline fun <T> checked(block: () -> T): T = try { block() } catch (e: SQLException) { throw DatabaseException(e) }

    override fun execute(sql: String) = checked { db.execSQL(sql) }

    override fun update(sql: String, args: Array<out Any?>): Int = checked {
        db.prepare(sql).use {
            it.bind(args)
            while (it.step()) Unit
        }
        db.prepare("SELECT changes()").use { it.step(); it.getLong(0).toInt() }
    }

    override fun <T> query(sql: String, args: Array<out Any?>, row: (Row) -> T): List<T> = checked {
        db.prepare(sql).use {
            it.bind(args)
            val current = StatementRow(it)
            buildList { while (it.step()) add(row(current)) }
        }
    }

    override fun begin() = checked { db.execSQL("BEGIN") }
    override fun commit() = checked { db.execSQL("COMMIT") }
    override fun rollback() = checked { db.execSQL("ROLLBACK") }

    private fun SQLiteStatement.bind(args: Array<out Any?>) = args.forEachIndexed { i, value ->
        when (value) {
            null -> bindNull(i + 1)
            is String -> bindText(i + 1, value)
            is Boolean -> bindLong(i + 1, if (value) 1 else 0)
            is Double, is Float -> bindDouble(i + 1, value.toDouble())
            is Number -> bindLong(i + 1, value.toLong())
            else -> throw IllegalArgumentException("Can't store a ${value.javaClass.simpleName}")
        }
    }

    /** Columns count from 1 in a [Row] and from 0 in a statement, which also refuses to read a NULL. */
    private class StatementRow(private val s: SQLiteStatement) : Row {
        override fun getStringOrNull(column: Int): String? = if (isNull(column)) null else s.getText(column - 1)
        override fun getInt(column: Int): Int = getLong(column).toInt()
        override fun getLong(column: Int): Long = if (isNull(column)) 0 else s.getLong(column - 1)
        override fun getDouble(column: Int): Double = if (isNull(column)) 0.0 else s.getDouble(column - 1)
        override fun isNull(column: Int): Boolean = s.isNull(column - 1)
        override fun column(name: String): Int = s.getColumnNames().indexOfFirst { it.equals(name, ignoreCase = true) }.also { require(it >= 0) { "No column $name" } } + 1
    }
}
