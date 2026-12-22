package org.kena.hub.data

import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.io.TempDir

class HubDatabaseTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var db: Connection

    @BeforeTest
    fun open() {
        db = HubDatabase.open(folder.resolve("hub.db"))
        run("INSERT INTO person VALUES ('p1', 'Teacher Example', 'TEACHER', 1, 1)")
        run("INSERT INTO device (id, person_id, name, token_hash, paired_at_millis, last_seen_millis, revoked) " +
            "VALUES ('d1', 'p1', 'Phone', 'hash', 0, NULL, 0)")
        run("INSERT INTO learner VALUES ('l1', '00123', 'Acacia', 'Amber', 8, NULL, 1, 1)")
        run("INSERT INTO learner VALUES ('l2', '00124', 'Baobab', 'Basil', 8, NULL, 1, 1)")
    }

    @AfterTest
    fun close() = db.close()

    private fun run(sql: String) = db.createStatement().use { it.executeUpdate(sql) }

    private fun <T> one(sql: String, read: (java.sql.ResultSet) -> T): T =
        db.createStatement().use { s -> s.executeQuery(sql).use { it.next(); read(it) } }

    private fun addEvent(id: String, sequence: Int) = run(
        "INSERT INTO event (id, device_id, sequence, person_id, type, hub_time_millis, time_uncertain, received_millis, json) " +
            "VALUES ('$id', 'd1', $sequence, 'p1', 'attendance', 1, 0, 1, '{}')",
    )

    @Test
    fun `events can be added but never changed or deleted`() {
        addEvent("e1", 1)
        assertFailsWith<SQLException> { run("UPDATE event SET json = 'x'") }
        assertFailsWith<SQLException> { run("DELETE FROM event") }
        assertFailsWith<SQLException> { run("INSERT OR REPLACE INTO event SELECT * FROM event") }
        assertEquals("{}", one("SELECT json FROM event") { it.getString(1) })
    }

    @Test
    fun `an event id or a device sequence number cannot be used twice`() {
        addEvent("e1", 1)
        assertFailsWith<SQLException> { addEvent("e1", 2) }
        assertFailsWith<SQLException> { addEvent("e2", 1) }
    }

    @Test
    fun `an active card has one owner and can be reissued once blocked`() {
        run("INSERT INTO card VALUES ('QR:A', 'l1', 1, 1)")
        assertFailsWith<SQLException> { run("INSERT INTO card VALUES ('QR:A', 'l2', 1, 1)") }
        run("UPDATE card SET active = 0 WHERE learner_id = 'l1'")
        run("INSERT INTO card VALUES ('QR:A', 'l2', 1, 1)")
        assertFailsWith<SQLException> { run("UPDATE card SET active = 1 WHERE learner_id = 'l1'") }
    }

    @Test
    fun `learner numbers keep their leading zeros`() {
        assertEquals("00123", one("SELECT sasams_number FROM learner WHERE id = 'l1'") { it.getString(1) })
    }

    @Test
    fun `reopening keeps the data and settings`() {
        addEvent("e1", 1)
        db.close()
        db = HubDatabase.open(folder.resolve("hub.db"))
        assertEquals(1, one("SELECT count(*) FROM event") { it.getInt(1) })
        assertEquals(1, one("PRAGMA foreign_keys") { it.getInt(1) })
        assertEquals(3, one("PRAGMA user_version") { it.getInt(1) })
        assertFailsWith<SQLException> { run("INSERT INTO card VALUES ('QR:B', 'nobody', 1, 1)") }
    }

    @Test
    fun `a database from a newer hub is refused`() {
        run("PRAGMA user_version = 99")
        db.close()
        assertFailsWith<IllegalStateException> { HubDatabase.open(folder.resolve("hub.db")) }
        db = HubDatabase.open(folder.resolve("other.db"))
    }
}
