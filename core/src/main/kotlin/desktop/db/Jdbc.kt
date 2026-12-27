package desktop.db

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException

/** The database in [file], through sqlite-jdbc. */
fun Database(file: File): Database = Database(JdbcConnection(file))

private class JdbcConnection(file: File) : SqlConnection {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")

    private inline fun <T> checked(block: () -> T): T = try { block() } catch (e: SQLException) { throw DatabaseException(e) }

    override fun execute(sql: String) = checked {
        conn.createStatement().use { it.execute(sql) }
        Unit
    }

    override fun update(sql: String, args: Array<out Any?>): Int = checked {
        conn.prepareStatement(sql).use { ps ->
            ps.bind(args)
            ps.executeUpdate()
        }
    }

    override fun <T> query(sql: String, args: Array<out Any?>, row: (Row) -> T): List<T> = checked {
        conn.prepareStatement(sql).use { ps ->
            ps.bind(args)
            ps.executeQuery().use { rs ->
                val current = JdbcRow(rs)
                buildList { while (rs.next()) add(row(current)) }
            }
        }
    }

    private fun PreparedStatement.bind(args: Array<out Any?>) = args.forEachIndexed { i, a -> setObject(i + 1, a) }

    override fun begin() = checked {
        conn.autoCommit = false
    }

    override fun commit() = checked {
        conn.commit()
        conn.autoCommit = true
    }

    override fun rollback() = checked {
        try {
            conn.rollback()
        } finally {
            conn.autoCommit = true
        }
    }
}

private class JdbcRow(private val rs: ResultSet) : Row {
    override fun getStringOrNull(column: Int): String? = rs.getString(column)
    override fun getInt(column: Int) = rs.getInt(column)
    override fun getLong(column: Int) = rs.getLong(column)
    override fun getDouble(column: Int) = rs.getDouble(column)
    override fun isNull(column: Int) = rs.getObject(column) == null
    override fun column(name: String) = rs.findColumn(name)
}
