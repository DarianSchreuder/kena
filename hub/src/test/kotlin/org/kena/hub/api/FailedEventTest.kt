package org.kena.hub.api

import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.kena.core.AttendanceStatus
import org.kena.core.Event
import org.kena.core.Failure
import org.kena.core.KenaJson
import org.kena.core.Learner
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.SequenceRange
import org.kena.core.SessionKey
import org.kena.core.UploadRequest
import org.kena.hub.TODAY
import org.kena.hub.TestHub
import org.kena.hub.TestPhone
import org.kena.hub.packs.buildAttendancePack
import org.kena.hub.withServer

/** Events the hub fails on although it is working, and hubs that are in trouble themselves. */
class FailedEventTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub
    private lateinit var learners: List<Learner>
    private lateinit var session: SessionKey
    private val teacher = MadeUpSchool.teachers[0].id
    private val clerk = MadeUpSchool.clerk.id

    @BeforeTest
    fun open() {
        hub = TestHub(folder)
        learners = hub.importSchool()
        session = SessionKey(hub.store.groups().first { it.name == "8A" }.id, TODAY)
    }

    @AfterTest
    fun close() = hub.close()

    private fun mark(n: Int, status: AttendanceStatus = AttendanceStatus.PRESENT) =
        Payload.Attendance(session, learners[n].id, status)

    private fun failOn(event: Event) = hub.breakWith(
        "CREATE TRIGGER broken BEFORE INSERT ON event WHEN new.id = '${event.id.value}' " +
            "BEGIN SELECT RAISE(ABORT, 'x'); END",
    )

    private fun repair() = hub.breakWith("DROP TRIGGER broken")

    private fun TestPhone.status(vararg events: Event) =
        post("/v1/events", KenaJson.encodeToString(UploadRequest.of(hub.clock.millis, events.toList()))).code

    @Test
    fun `an event the hub fails on is reported and kept, with its correction, while the others are stored`() =
        withServer(hub) { phone ->
            val p = phone().pair(teacher)
            val good = p.event(mark(0))
            val bad = p.event(mark(1))
            val correction = p.event(mark(1, AttendanceStatus.LATE), bad.id)
            val after = p.event(mark(2))
            failOn(bad)

            val reply = p.upload(good, bad, correction, after)

            assertEquals(listOf(good.id, after.id), reply.stored)
            assertEquals(listOf(Failure(1, bad.id), Failure(2, correction.id)), reply.failed)
            assertTrue(reply.refused.isEmpty())
            val kept = hub.store.failedEvents()
            assertEquals(listOf(bad, correction), kept.map { KenaJson.decodeFromString<Event>(it.json) })
            assertEquals(listOf(SequenceRange(1, 1), SequenceRange(4, 4)), p.stored().sequences)

            // Sent again, also when the correction comes alone: counted, not kept twice, and never refused for good.
            assertEquals(listOf(Failure(0, bad.id)), p.upload(bad).failed)
            assertEquals(listOf(Failure(0, correction.id)), p.upload(correction).failed)
            assertEquals(listOf(2, 2), hub.store.failedEvents().map { it.tries })
        }

    @Test
    fun `once the cause is gone it can be stored from the hub or by the phone`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val bad = p.event(mark(1))
        val correction = p.event(mark(1, AttendanceStatus.LATE), bad.id)
        failOn(bad)
        p.upload(bad, correction)
        val (first, second) = hub.store.failedEvents()

        assertEquals(0, hub.store.retryFailed(first.id))
        assertEquals(0, hub.store.retryFailed(second.id), "the original must come first")
        repair()
        assertEquals(2, hub.store.retryFailed())

        assertTrue(hub.store.failedEvents(includeResolved = true).isEmpty())
        assertEquals(listOf(SequenceRange(1, 2)), p.stored().sequences)
        assertEquals(listOf(bad.id, correction.id), p.upload(bad, correction).stored)
        assertEquals(2, hub.count("event"))
        assertEquals(2, hub.count("failed_event"), "the history stays")
    }

    @Test
    fun `the phone sending it again closes it, and marking it as done does not delete it`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val bad = p.event(mark(1))
        failOn(bad)
        p.upload(bad)
        hub.store.resolveFailed(hub.store.failedEvents().single().id, clerk)
        assertTrue(hub.store.failedEvents().isEmpty())
        assertEquals(1, hub.store.failedEvents(includeResolved = true).size)
        repair()
        assertEquals(listOf(bad.id), p.upload(bad).stored)
        assertTrue(hub.store.failedEvents(includeResolved = true).isEmpty())
    }

    @Test
    fun `a learner whose mark could not be stored is never shown as absent`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val members = hub.store.groups().single { it.name == "8A" }.members
        val lost = p.event(mark(1))
        val refused = p.event(mark(2)).copy(sequence = 90)
        val submitted = p.event(Payload.Submitted(session, members))
        failOn(lost)
        val first = p.event(mark(0)).copy(sequence = 90)
        val reply = p.upload(first, lost, refused, submitted)
        assertEquals(listOf(first.id, submitted.id), reply.stored)

        fun pack() = buildAttendancePack(
            TODAY, hub.store.groups(), hub.store.learners(), hub.store.registerEvents(TODAY, TODAY), emptySet(),
            hub.store.unsettledMarks(TODAY, TODAY),
        )
        val absent = pack().classes.single().lines.map { it.learner.id }.toSet()
        assertEquals(members.toSet() - setOf(learners[0].id, learners[1].id, learners[2].id), absent)
        val waiting = pack().notReady.filter { it.learner != null }
        assertEquals(setOf(learners[1].id, learners[2].id), waiting.map { it.learner!!.id }.toSet())
        assertTrue(waiting.all { "could not be stored" in it.why })

        // Once it is stored after all, and the clerk has dealt with the refused one, the pack is complete.
        repair()
        hub.store.retryFailed()
        hub.store.resolveRefused(hub.store.refusedUploads().single().id, clerk)
        assertEquals(members.toSet() - setOf(learners[0].id, learners[1].id), pack().classes.single().lines.map { it.learner.id }.toSet())
    }

    @Test
    fun `a hub in trouble answers 503, confirms nothing and blames no event`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val events = arrayOf(p.event(mark(0)), p.event(mark(1)))
        // Another program holds the database for longer than the hub waits for it.
        java.sql.DriverManager.getConnection("jdbc:sqlite:${folder.resolve("hub.db")}").use { other ->
            other.createStatement().use { it.execute("BEGIN IMMEDIATE") }
            assertEquals(503, p.status(*events))
            other.createStatement().use { it.execute("ROLLBACK") }
        }
        assertEquals(0, hub.count("event"))
        assertEquals(0, hub.count("failed_event"))
        assertEquals(events.map { it.id }, p.upload(*events).stored)
    }

    @Test
    fun `if the failure itself cannot be written down, nothing in the upload is confirmed`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val good = p.event(mark(0))
        val bad = p.event(mark(1))
        failOn(bad)
        hub.breakWith("CREATE TRIGGER full BEFORE INSERT ON failed_event BEGIN SELECT RAISE(ABORT, 'x'); END")
        assertEquals(500, p.status(good, bad))
        assertEquals(0, hub.count("event"))
    }

    @Test
    fun `the hub says exactly which numbers it holds`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val other = phone().pair(MadeUpSchool.teachers[1].id)
        assertTrue(p.stored().sequences.isEmpty())
        val events = List(9) { p.event(mark(it)) }
        p.upload(*events.filter { it.sequence !in setOf(1L, 4L, 5L, 7L) }.toTypedArray())
        other.upload(other.event(mark(0)))
        assertEquals(
            listOf(SequenceRange(2, 3), SequenceRange(6, 6), SequenceRange(8, 9)),
            p.stored().sequences,
        )
        assertEquals(null, p.stored().carried)
    }
}
