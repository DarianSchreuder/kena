package org.kena.hub.api

import java.nio.file.Path
import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.io.TempDir
import org.kena.core.AttendanceStatus
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.GroupId
import org.kena.core.KenaJson
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.RefusalReason
import org.kena.core.SessionKey
import org.kena.core.UploadRequest
import org.kena.core.buildRegister
import org.kena.hub.MINUTE
import org.kena.hub.TODAY
import org.kena.hub.TestHub
import org.kena.hub.TestPhone
import org.kena.hub.data.ProblemKind
import org.kena.hub.withServer

class UploadTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub
    private lateinit var learners: List<Learner>
    private lateinit var session: SessionKey

    private val teacher = MadeUpSchool.teachers[0].id
    private val other = MadeUpSchool.teachers[1].id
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

    private fun incident(n: Int, code: String = "D101", level: Int? = 1) =
        Payload.Incident(learners[n].id, code, level, 1)

    private fun json(event: Event) = KenaJson.encodeToJsonElement(event).jsonObject

    private fun TestPhone.reasons(vararg events: Event) = upload(*events).refused.map { it.reason }

    @Test
    fun `a repeated upload is stored once, also after a lost reply and with more events added`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val first = p.event(mark(0))
        val second = p.event(mark(1))
        assertEquals(listOf(first.id, second.id), p.upload(first, second).stored)
        // The reply was lost: the phone sends the same again, with one new event.
        val third = p.event(mark(2))
        val reply = p.upload(first, second, third)
        assertEquals(listOf(first.id, second.id, third.id), reply.stored)
        assertTrue(reply.refused.isEmpty())
        assertEquals(3, hub.count("event"))
        assertEquals(3L, p.changes().second)
    }

    @Test
    fun `the same content written differently is still the same event`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val event = p.event(mark(0))
        p.upload(event)
        val reordered = JsonObject(json(event).entries.reversed().associate { it.toPair() } + ("extra" to JsonPrimitive("new")))
        assertEquals(listOf(event.id), p.uploadRaw(reordered).stored)
        assertEquals(1, hub.count("event"))
    }

    @Test
    fun `one bad event does not block the others`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val good = p.event(mark(0))
        val unreadable = JsonObject(json(p.event(mark(1))) + ("payload" to JsonPrimitive("rubbish")))
        val alsoGood = p.event(mark(2))
        val reply = p.uploadRaw(json(good), unreadable, json(alsoGood))
        assertEquals(listOf(good.id, alsoGood.id), reply.stored)
        assertEquals(listOf(1 to RefusalReason.UNREADABLE), reply.refused.map { it.index to it.reason })
        // Refused events are kept for the clerk, once, however often they arrive.
        p.uploadRaw(unreadable)
        assertEquals(unreadable.toString(), hub.store.refusedUploads().single().json)
        hub.store.resolveRefused(hub.store.refusedUploads().single().id, clerk)
        assertTrue(hub.store.refusedUploads().isEmpty())
        assertEquals(1, hub.store.refusedUploads(includeResolved = true).size)
    }

    @Test
    fun `an id or a sequence number cannot be used for something else`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val event = p.event(mark(0))
        p.upload(event)
        assertEquals(listOf(RefusalReason.ID_REUSED), p.reasons(event.copy(payload = mark(0, AttendanceStatus.LATE))))
        assertEquals(listOf(RefusalReason.SEQUENCE_REUSED), p.reasons(event.copy(id = EventId.random())))
        assertEquals(1, hub.count("event"))
    }

    @Test
    fun `the device and person come from the token`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val q = phone().pair(other)
        assertEquals(listOf(RefusalReason.WRONG_DEVICE), p.reasons(q.event(mark(0))))
        assertEquals(listOf(RefusalReason.WRONG_PERSON), p.reasons(p.event(mark(0)).copy(person = other)))
        assertEquals(0, hub.count("event"))
    }

    @Test
    fun `a teacher corrects only their own events and the clerk anyone's`() = withServer(hub) { phone ->
        val mine = phone().pair(teacher)
        val theirs = phone().pair(other)
        val office = phone().pair(clerk)
        val original = mine.event(mark(0, AttendanceStatus.ABSENT))
        mine.upload(original)
        assertEquals(listOf(RefusalReason.NOT_ALLOWED), theirs.reasons(theirs.event(mark(0), original.id)))
        val correction = office.event(mark(0), original.id)
        assertEquals(listOf(correction.id), office.upload(correction).stored)
    }

    @Test
    fun `a teacher cannot lower a level 5 incident that only the hub knows is level 5`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        // An old list on the phone still had this code at level 1.
        val original = p.event(incident(0, "D501", level = 1))
        p.upload(original)
        assertEquals(listOf(RefusalReason.NOT_ALLOWED), p.reasons(p.event(incident(0), original.id)))
        assertEquals(listOf(RefusalReason.NOT_ALLOWED), p.reasons(p.event(Payload.Withdrawn("oops"), original.id)))
    }

    @Test
    fun `originals and corrections can travel together, but not without the original`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val original = p.event(incident(0))
        val correction = p.event(incident(0, "D102"), original.id)
        assertEquals(listOf(original.id, correction.id), p.upload(original, correction).stored)

        assertEquals(listOf(RefusalReason.INVALID), p.reasons(p.event(incident(0), EventId.random())))
        val refused = p.event(mark(1)).copy(sequence = 0)
        val dependent = p.event(mark(1, AttendanceStatus.LATE), refused.id)
        assertEquals(listOf(RefusalReason.INVALID, RefusalReason.INVALID), p.reasons(refused, dependent))
    }

    @Test
    fun `unknown learners, groups and codes are stored and listed`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val strange = Payload.Attendance(
            SessionKey(GroupId("gone"), TODAY), LearnerId("someone"), AttendanceStatus.PRESENT,
        )
        val code = p.event(incident(0, "ZZ9"))
        assertEquals(2, p.upload(p.event(strange), code).stored.size)
        val found = hub.store.problems().map { it.kind to it.detail }.toSet()
        assertEquals(
            setOf(
                ProblemKind.UNKNOWN_GROUP to "gone",
                ProblemKind.UNKNOWN_LEARNER to "someone",
                ProblemKind.UNKNOWN_CODE to "ZZ9",
            ),
            found,
        )
        hub.store.problems().forEach { hub.store.resolveProblem(it.id, clerk) }
        assertTrue(hub.store.problems().isEmpty())
    }

    @Test
    fun `a clock changed between recording and upload is marked uncertain`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val steady = p.event(mark(0))
        val changed = p.event(mark(1))
        p.upload(steady)
        // The phone's clock now runs ten minutes behind.
        p.upload(UploadRequest.of(hub.clock.millis - 10 * MINUTE, listOf(changed)))
        val byId = hub.store.registerEvents(TODAY, TODAY).associateBy { it.event.id }
        assertEquals(false, byId.getValue(steady.id).timeUncertain)
        assertEquals(true, byId.getValue(changed.id).timeUncertain)
        assertEquals(listOf(ProblemKind.TIME_UNCERTAIN), hub.store.problems().map { it.kind })
    }

    @Test
    fun `an event that cannot be saved is neither confirmed nor refused, and holds back its correction`() =
        withServer(hub) { phone ->
            val p = phone().pair(teacher)
            val good = p.event(mark(0))
            val broken = p.event(mark(1))
            val correction = p.event(mark(1, AttendanceStatus.LATE), broken.id)
            val after = p.event(mark(2))
            hub.sql("SELECT 1") { }
            breakInserts("WHEN new.id = '${broken.id.value}' BEGIN SELECT RAISE(ABORT, 'x'); END")
            val reply = p.upload(good, broken, correction, after)
            assertEquals(listOf(good.id, after.id), reply.stored)
            assertTrue(reply.refused.isEmpty())
            assertEquals(2, hub.count("event"))
        }

    @Test
    fun `a database failure answers 500 and stores nothing`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val events = listOf(p.event(mark(0)), p.event(mark(1)))
        // Not a constraint failure: stands for a disk that stops working half way through a batch.
        breakInserts("WHEN new.id = '${events[1].id.value}' BEGIN SELECT * FROM missing_table; END", temporary = false)
        val answer = p.post("/v1/events", KenaJson.encodeToString(UploadRequest.serializer(), UploadRequest.of(0, events)))
        assertEquals(500, answer.code)
        assertEquals("", answer.text)
        assertEquals(0, hub.count("event"))
    }

    private fun breakInserts(body: String, temporary: Boolean = false) {
        java.sql.DriverManager.getConnection("jdbc:sqlite:${folder.resolve("hub.db")}").use { db ->
            db.createStatement().use { it.executeUpdate("CREATE TRIGGER broken BEFORE INSERT ON event $body") }
        }
    }

    @Test
    fun `two phones can upload at the same moment`() = withServer(hub) { phone ->
        val phones = listOf(phone().pair(teacher), phone().pair(other))
        val batches = phones.map { p -> List(200) { p.event(mark(it % 40)) } }
        val barrier = CyclicBarrier(2)
        val stored = IntArray(2)
        phones.indices.map { i ->
            thread {
                barrier.await()
                stored[i] = phones[i].upload(*batches[i].toTypedArray()).stored.size
            }
        }.forEach { it.join() }
        assertEquals(listOf(200, 200), stored.toList())
        assertEquals(400, hub.count("event"))
    }

    @Test
    fun `everything is still there after the hub restarts`() {
        lateinit var event: Event
        lateinit var token: String
        withServer(hub) { phone ->
            val p = phone().pair(teacher)
            event = p.event(mark(0))
            p.upload(event)
            token = p.token!!
        }
        hub.restart()
        withServer(hub) { phone ->
            val p = phone().also { it.token = token; it.device = event.device; it.person = teacher }
            assertEquals(listOf(event.id), p.upload(event).stored)
        }
        assertEquals(1, hub.count("event"))
        assertEquals(40, hub.store.learners().size)
    }

    @Test
    fun `register events include every correction and withdrawal`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val submitted = p.event(Payload.Submitted(session, learners.take(3).map { it.id }))
        val mark = p.event(mark(0, AttendanceStatus.LATE))
        val correction = p.event(mark(0), mark.id)
        val withdrawn = p.event(Payload.Withdrawn("wrong learner"), correction.id)
        val otherDay = p.event(Payload.Attendance(session.copy(date = TODAY.plusDays(1)), learners[0].id, AttendanceStatus.LATE))
        p.upload(submitted, mark, correction, withdrawn, otherDay)

        val events = hub.store.registerEvents(TODAY, TODAY)
        assertEquals(setOf(submitted.id, mark.id, correction.id, withdrawn.id), events.map { it.event.id }.toSet())
        val register = buildRegister(session, learners.take(3).map { it.id }, events)
        assertEquals(AttendanceStatus.ABSENT, register.learners.getValue(learners[0].id).status)
        // The withdrawal took its session and learner from the event it refers to.
        assertEquals(
            learners[0].id.value,
            hub.sql("SELECT learner_id FROM event WHERE id = '${withdrawn.id.value}'") { it.getString(1) },
        )
    }

    @Test
    fun `incident events follow corrections and reviews made later`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val original = p.event(incident(0, "D501", level = 5))
        p.upload(original)
        hub.clock.advance(3 * 24 * 60 * MINUTE)
        val principal = MadeUpSchool.principal.id
        val corrected = hub.store.record(principal, incident(0, "D501", level = 5).copy(note = "seen"), original.id)
        val review = hub.store.record(principal, Payload.IncidentReview(corrected.id, accepted = true))
        val withdrawnReview = hub.store.record(principal, Payload.Withdrawn("again"), review.id)

        val all = setOf(original.id, corrected.id, review.id, withdrawnReview.id)
        assertEquals(all, hub.store.incidentEvents(TODAY, TODAY).map { it.event.id }.toSet())
        // Corrected in that range, but first recorded before it.
        assertTrue(hub.store.incidentEvents(TODAY.plusDays(1), TODAY.plusDays(9)).isEmpty())
    }
}
