package org.kena.hub.backup

import java.nio.file.Path
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.kena.core.AttendanceStatus
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.SessionKey
import org.kena.hub.MINUTE
import org.kena.hub.TODAY
import org.kena.hub.TestClock
import org.kena.hub.TestHub
import org.kena.hub.ZONE
import org.kena.hub.data.HubDataException
import org.kena.hub.withServer

private const val PASSPHRASE = "made up words only"
private const val DAY = 24 * 60 * MINUTE

class BackupTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub
    private lateinit var drive: Path
    private val store get() = hub.store
    private val teacher = MadeUpSchool.teachers[0].id

    @BeforeTest
    fun open() {
        hub = TestHub(folder.resolve("hub"))
        drive = folder.resolve("drive")
    }

    @AfterTest
    fun close() = hub.close()

    private fun backups() = drive.listDirectoryEntries().map { it.name }.sorted()

    @Test
    fun `a restored hub has the data and certificate, and phones start again and re-send what was lost`() {
        val learners = hub.importSchool()
        val session = SessionKey(store.groups().first().id, TODAY)
        fun mark(n: Int) = Payload.Attendance(session, learners[n].id, AttendanceStatus.PRESENT)
        store.setUpBackup(drive, PASSPHRASE)
        lateinit var file: Path
        lateinit var token: String
        var cursor = 0L
        var events = emptyList<org.kena.core.Event>()
        var device = org.kena.core.DeviceId("")
        withServer(hub) { phone ->
            val p = phone().pair(teacher)
            events = List(3) { p.event(mark(it)) }
            p.upload(events[0])
            store.invite(teacher)
            file = store.backUpNow()
            // Recorded after the backup: lost with the old PC.
            p.upload(events[1])
            cursor = p.changes().first.cursor
            token = p.token!!
            device = p.device
        }

        val restored = folder.resolve("restored")
        restore(file, PASSPHRASE, restored, hub.clock.millis + DAY)
        val clock = TestClock(hub.clock.millis + DAY)
        TestHub(restored, clock).use { new ->
            assertEquals(hub.identity.pin, new.identity.pin)
            assertContentEquals(folder.resolve("hub/hub.key").readBytes(), restored.resolve("hub.key").readBytes())
            assertEquals(40, new.store.learners().size)
            assertEquals(1, new.count("event"))
            assertEquals(0, new.sql("SELECT count(*) FROM pairing_code WHERE used = 0") { it.getInt(1) })
            assertEquals(drive, new.store.backupStatus().folder)
            withServer(new) { phone ->
                val p = phone().also { it.token = token; it.device = device; it.person = teacher }
                // Nobody gets in after a restore until someone at the hub has confirmed the phone.
                assertEquals(423, p.send("GET", "/v1/changes?since=0").code)
                new.store.confirmPhone(device)
                // An upload before the download must not hide the event that was lost before it.
                p.upload(events[2])
                val (reset, held) = p.changes(cursor)
                assertTrue(reset.reset && reset.cursor == 0L && reset.learners.isEmpty())
                assertEquals(1, held)

                var since = 0L
                var count = 0
                var pages = 0
                do {
                    val (reply, last) = p.changes(since)
                    assertTrue(!reply.reset && ++pages < 10)
                    assertEquals(3, last)
                    count += reply.learners.size
                    since = reply.cursor
                } while (reply.more)
                assertEquals(40, count)
                assertEquals(false, p.changes(since).first.reset)
                assertEquals(listOf(events[1].id, events[2].id), p.upload(events[1], events[2]).stored)
            }
        }
    }

    @Test
    fun `a wrong passphrase, a changed or a cut file writes nothing`() {
        store.setUpBackup(drive, PASSPHRASE)
        val file = store.backUpNow()
        val good = file.readBytes()
        assertTrue("SQLite format" !in good.decodeToString())

        fun refused(bytes: ByteArray, passphrase: String = PASSPHRASE) {
            val copy = folder.resolve("copy").also { it.writeBytes(bytes) }
            val target = folder.resolve("target")
            assertFailsWith<HubDataException> { restore(copy, passphrase, target) }
            assertTrue(!target.exists())
        }
        refused(good, "some other passphrase")
        refused(good.copyOf(good.size - 1))
        refused(good.copyOf(30))
        refused(good.copyOf(good.size + 1))
        refused(good.clone().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        refused(good.clone().also { it[20] = (it[20] + 1).toByte() })
        refused("not a backup".toByteArray())

        assertFailsWith<HubDataException> { restore(file, PASSPHRASE, hub.folder) }
    }

    @Test
    fun `large files are split into pieces that cannot be dropped or swapped`() {
        val key = BackupKey(ByteArray(32) { 1 }, ByteArray(16), 1000)
        val big = folder.resolve("hub.db").also { it.writeBytes(ByteArray(3 shl 20) { i -> (i / 1000).toByte() }) }
        val out = java.io.ByteArrayOutputStream()
        BackupFile.write(out, key, listOf(big), java.security.SecureRandom())
        val bytes = out.toByteArray()
        val copy = folder.resolve("copy")
        fun read(content: ByteArray): ByteArray {
            copy.writeBytes(content)
            var found = ByteArray(0)
            BackupFile.verify(copy, key) { _, input -> found = input.readBytes() }
            return found
        }
        assertContentEquals(big.readBytes(), read(bytes))
        val header = 60
        val piece = 1 + 4 + (1 shl 20) + 16
        fun part(n: Int) = bytes.copyOfRange(header + n * piece, header + (n + 1) * piece)
        val start = bytes.copyOf(header)
        assertFailsWith<HubDataException> { read(start + part(1) + part(0) + bytes.copyOfRange(header + 2 * piece, bytes.size)) }
        assertFailsWith<HubDataException> { read(start + part(0) + part(1) + part(2)) }
    }

    @Test
    fun `short passphrases are refused and the passphrase is not kept`() {
        assertFailsWith<HubDataException> { store.setUpBackup(drive, "elevenchars") }
        assertFailsWith<HubDataException> { store.backUpNow() }
        store.setUpBackup(drive, PASSPHRASE)
        val settings = hub.sql("SELECT group_concat(value, ' ') FROM hub_setting") { it.getString(1) }
        assertTrue(PASSPHRASE !in settings)
    }

    @Test
    fun `a failed backup is reported and leaves the older ones alone`() {
        store.setUpBackup(drive, PASSPHRASE)
        val first = store.backUpNow()
        hub.clock.advance(DAY)
        // The snapshot cannot be made when the hub's certificate is unreadable.
        val key = hub.folder.resolve("hub.key")
        val content = key.readBytes()
        java.nio.file.Files.delete(key)
        key.createDirectories()
        assertFailsWith<HubDataException> { store.backUpNow() }
        assertNotNull(store.backupStatus().lastError)
        assertEquals(first, store.backupStatus().lastFile)
        assertEquals(listOf(first.name), backups())
        assertTrue(hub.folder.listDirectoryEntries("snapshot-*").isEmpty())
        java.nio.file.Files.delete(key)
        key.writeBytes(content)
        store.backUpNow()
        assertNull(store.backupStatus().lastError)

        drive.toFile().deleteRecursively()
        assertFailsWith<HubDataException> { store.backUpNow() }
        assertTrue(!drive.exists(), "a missing drive is not replaced by a new folder")
    }

    @Test
    fun `the newest 14 are kept and other files are left alone`() {
        store.setUpBackup(drive, PASSPHRASE)
        val others = listOf("notes.txt", "kena-backup-old.kenabak", "kena-backup-20200101-000000-000.kenabak.copy")
        others.forEach { drive.resolve(it).writeText("x") }
        val made = List(16) {
            hub.clock.advance(DAY)
            store.backUpNow().name
        }
        assertEquals((made.takeLast(14) + others).sorted(), backups())
    }

    @Test
    fun `it backs up at start when overdue and then every night at ten`() {
        store.setUpBackup(drive, PASSPHRASE)
        fun at(time: String) = ZonedDateTime.of(TODAY, LocalTime.parse(time), ZONE).toInstant().toEpochMilli()
        hub.clock.millis = at("08:00")
        NightlyBackup(store, hub.clock).use { nightly ->
            fun tickAt(millis: Long): Int {
                hub.clock.millis = millis
                nightly.tick()
                return backups().size
            }
            assertEquals(1, tickAt(at("08:00")))
            assertEquals(1, tickAt(at("21:59")))
            assertEquals(2, tickAt(at("22:00")))
            assertEquals(2, tickAt(at("23:00")))
            assertEquals(3, tickAt(at("22:00") + DAY))
        }
        // Restarted an hour later: the last one is recent enough.
        NightlyBackup(store, hub.clock).use { it.tick() }
        assertEquals(3, backups().size)
    }
}
