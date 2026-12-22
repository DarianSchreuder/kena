package org.kena.hub.backup

import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.kena.core.AttendanceStatus
import org.kena.core.Event
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.PreviousPairing
import org.kena.core.SequenceRange
import org.kena.core.SessionKey
import org.kena.hub.TODAY
import org.kena.hub.TestHub
import org.kena.hub.TestPhone
import org.kena.hub.withServer

/** What a restored hub does with phones it may no longer trust, and with events it lost. */
class RestoreHoldTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub
    private val teacher = MadeUpSchool.teachers[0].id
    private val other = MadeUpSchool.teachers[1].id

    @BeforeTest
    fun open() {
        hub = TestHub(folder.resolve("hub"))
        hub.importSchool()
        hub.store.setUpBackup(folder.resolve("drive"), PASSPHRASE)
    }

    @AfterTest
    fun close() = hub.close()

    private fun restored(file: Path): TestHub {
        restore(file, PASSPHRASE, folder.resolve("restored"), hub.clock.millis)
        return TestHub(folder.resolve("restored"), hub.clock)
    }

    private fun TestPhone.same(old: TestPhone) = also { it.token = old.token; it.device = old.device; it.person = old.person }

    private fun TestPhone.answers() = listOf(
        send("GET", "/v1/changes?since=0").code, send("GET", "/v1/stored").code, send("GET", "/v1/photos/x").code,
        post("/v1/events", """{"sentAtMillis":0,"events":[]}""").code,
        post("/v1/carried", """{"sentAtMillis":0,"events":[],"names":[]}""").code,
    )

    @Test
    fun `a phone revoked after the backup does not get in, and the others only once confirmed`() {
        lateinit var file: Path
        lateinit var stolen: TestPhone
        lateinit var good: TestPhone
        lateinit var revokedBefore: TestPhone
        withServer(hub) { phone ->
            stolen = phone().pair(teacher)
            good = phone().pair(other)
            revokedBefore = phone().pair(MadeUpSchool.clerk.id)
            hub.store.revokePhone(revokedBefore.device)
            file = hub.store.backUpNow()
            hub.store.revokePhone(stolen.device)
            assertEquals(401, stolen.send("GET", "/v1/changes").code)
        }
        restored(file).use { new ->
            withServer(new) { phone ->
                val thief = phone().same(stolen)
                val owner = phone().same(good)
                assertTrue(thief.answers().all { it == 423 }, "${thief.answers()}")
                assertTrue(owner.answers().all { it == 423 })
                assertEquals(401, phone().same(revokedBefore).send("GET", "/v1/changes").code)
                assertEquals(401, phone().send("GET", "/v1/changes", bearer = "made-up").code)
                assertEquals(setOf(stolen.device, good.device), new.store.phones().filter { it.held }.map { it.id }.toSet())

                new.store.confirmPhone(good.device)
                assertEquals(200, owner.send("GET", "/v1/changes").code)
                assertEquals(423, thief.send("GET", "/v1/changes").code)
                new.store.revokePhone(stolen.device)
                assertEquals(401, thief.send("GET", "/v1/changes").code)
                new.store.confirmPhone(stolen.device)
                assertEquals(401, thief.send("GET", "/v1/changes").code, "confirming does not undo revoking")
            }
            new.restart()
            assertFalse(new.store.phones().single { it.id == good.device }.held)
        }
    }

    @Test
    fun `pairing again with a new code also confirms a phone`() {
        lateinit var old: TestPhone
        withServer(hub) { phone -> old = phone().pair(teacher) }
        restored(hub.store.backUpNow()).use { new ->
            withServer(new) { phone ->
                val p = phone().same(old).pair(teacher, PreviousPairing(old.device, teacher, 4))
                assertEquals(old.device, p.device)
                assertEquals(200, p.send("GET", "/v1/changes").code)
            }
        }
    }

    /** The highest number alone would hide this: number 2 was stored late, after the backup. */
    @Test
    fun `a gap below the highest number is visible after a restore`() {
        val session = SessionKey(hub.store.groups().first().id, TODAY)
        val member = hub.store.learners().first().id
        lateinit var file: Path
        lateinit var old: TestPhone
        var events = emptyList<Event>()
        withServer(hub) { phone ->
            old = phone().pair(teacher)
            events = List(3) { old.event(Payload.Attendance(session, member, AttendanceStatus.PRESENT)) }
            old.upload(events[0], events[2])
            file = hub.store.backUpNow()
            old.upload(events[1])
        }
        restored(file).use { new ->
            new.store.confirmPhone(old.device)
            withServer(new) { phone ->
                val p = phone().same(old)
                assertEquals(3, p.changes().second)
                assertEquals(listOf(SequenceRange(1, 1), SequenceRange(3, 3)), p.stored().sequences)
                p.upload(events[1])
                assertEquals(listOf(SequenceRange(1, 3)), p.stored().sequences)
            }
        }
    }

    private companion object {
        const val PASSPHRASE = "made up words only"
    }
}
