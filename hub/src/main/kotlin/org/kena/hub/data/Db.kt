package org.kena.hub.data

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The hub's one database connection. SQLite has a single writer anyway, so one lock keeps things simple. */
internal class Db(private val connection: Connection) : AutoCloseable {
    private val lock = ReentrantLock()

    fun <T> read(block: () -> T): T = lock.withLock(block)

    /** Kept here and not read from the connection, which may be left in either state when the disk fails. */
    private var writing = false

    /**
     * One transaction, rolled back on any error. A write inside a write joins it. SQLite ends the transaction by
     * itself on some errors, such as a full disk. Cleaning up then fails too, which must not hide the first error.
     */
    fun <T> write(block: () -> T): T = lock.withLock {
        if (writing) return block()
        writing = true
        try {
            connection.autoCommit = false
            block().also { connection.commit() }
        } catch (e: Throwable) {
            runCatching { connection.rollback() }
            throw e
        } finally {
            writing = false
            runCatching { connection.autoCommit = true }
        }
    }

    /** Undoes only [block] if it fails, and leaves the surrounding transaction usable if there still is one. */
    fun <T> savepoint(block: () -> T): T = write {
        val point = connection.setSavepoint()
        try {
            block().also { connection.releaseSavepoint(point) }
        } catch (e: Throwable) {
            try {
                connection.rollback(point)
                connection.releaseSavepoint(point)
            } catch (undo: SQLException) {
                // The transaction is gone, so nobody may go on in it: always throw a database error.
                throw if (e is SQLException) e else undo.apply { addSuppressed(e) }
            }
            throw e
        }
    }

    fun update(sql: String, vararg args: Any?): Int = lock.withLock { prepare(sql, args).use { it.executeUpdate() } }

    fun <T> query(sql: String, vararg args: Any?, row: (ResultSet) -> T): List<T> = lock.withLock {
        prepare(sql, args).use { statement ->
            statement.executeQuery().use { results -> buildList { while (results.next()) add(row(results)) } }
        }
    }

    fun <T> first(sql: String, vararg args: Any?, row: (ResultSet) -> T): T? = query(sql, *args, row = row).firstOrNull()

    fun exists(sql: String, vararg args: Any?): Boolean = first(sql, *args) { true } == true

    /** A new value for `changed_at`. Every changed row gets its own, so paging never splits or skips rows. */
    fun nextChange(): Long =
        checkNotNull(first("UPDATE change_counter SET value = value + 1 RETURNING value") { it.getLong(1) })

    fun setting(name: String): String? = first("SELECT value FROM hub_setting WHERE name = ?", name) { it.getString(1) }

    fun setSetting(name: String, value: String?) {
        if (value == null) {
            update("DELETE FROM hub_setting WHERE name = ?", name)
        } else {
            update(
                "INSERT INTO hub_setting VALUES (?, ?) ON CONFLICT (name) DO UPDATE SET value = excluded.value",
                name, value,
            )
        }
    }

    override fun close() = lock.withLock { connection.close() }

    private fun prepare(sql: String, args: Array<out Any?>): PreparedStatement {
        val statement = connection.prepareStatement(sql)
        args.forEachIndexed { i, value -> statement.setObject(i + 1, value) }
        return statement
    }
}
