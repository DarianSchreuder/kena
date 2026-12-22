package org.kena.hub.data

import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager

/** Opens the hub's SQLite file and brings it up to the newest version. */
object HubDatabase {
    private val migrations = listOf("001_initial.sql", "002_pages_and_photos.sql", "003_recovery.sql")

    fun open(file: Path): Connection {
        val connection = DriverManager.getConnection("jdbc:sqlite:$file")
        try {
            connection.createStatement().use {
                it.execute("PRAGMA journal_mode = WAL")
                // FULL: once the hub has confirmed an event, a power cut must not lose it.
                it.execute("PRAGMA synchronous = FULL")
                it.execute("PRAGMA foreign_keys = ON")
                // Without this, INSERT OR REPLACE would get past the trigger that protects events.
                it.execute("PRAGMA recursive_triggers = ON")
                it.execute("PRAGMA busy_timeout = 5000")
            }
            migrate(connection)
            return connection
        } catch (e: Exception) {
            connection.close()
            throw e
        }
    }

    private fun migrate(connection: Connection) {
        val version = connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA user_version").use { it.next(); it.getInt(1) }
        }
        check(version <= migrations.size) { "This database was made by a newer version of the hub" }
        connection.autoCommit = false
        try {
            for (next in version until migrations.size) {
                connection.createStatement().use { statement ->
                    // executeUpdate runs every statement in the script, including triggers.
                    statement.executeUpdate(script(migrations[next]))
                    statement.execute("PRAGMA user_version = ${next + 1}")
                }
                connection.commit()
            }
        } catch (e: Exception) {
            connection.rollback()
            throw e
        } finally {
            connection.autoCommit = true
        }
    }

    private fun script(name: String): String =
        checkNotNull(HubDatabase::class.java.getResource("/db/$name")) { "Missing $name" }.readText()
}
