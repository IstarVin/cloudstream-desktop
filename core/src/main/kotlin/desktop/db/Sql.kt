package desktop.db

/** One result row. Columns count from 1. */
interface Row {
    /** The text in [column], which can't be NULL. */
    fun getString(column: Int): String = getStringOrNull(column) ?: error("Column $column is NULL")
    fun getStringOrNull(column: Int): String?
    /** 0 for NULL, as are the other numbers. */
    fun getInt(column: Int): Int
    fun getLong(column: Int): Long
    fun getDouble(column: Int): Double
    fun isNull(column: Int): Boolean
    /** The number of the column called [name]. */
    fun column(name: String): Int
}

/** The database couldn't do what it was asked, most likely because its disk is full. Every [SqlConnection] throws this instead of its driver's own. */
class DatabaseException(cause: Exception) : RuntimeException(cause.message, cause)

/** The SQLite driver under a [Database], which makes sure that only one call runs at a time. */
interface SqlConnection {
    /** Runs a statement that takes no arguments; a result it may have is dropped. */
    fun execute(sql: String)
    /** Returns the number of rows changed. [args] are strings, numbers, booleans (0 or 1) and nulls. */
    fun update(sql: String, args: Array<out Any?>): Int
    fun <T> query(sql: String, args: Array<out Any?>, row: (Row) -> T): List<T>
    fun begin()
    fun commit()
    fun rollback()
}
