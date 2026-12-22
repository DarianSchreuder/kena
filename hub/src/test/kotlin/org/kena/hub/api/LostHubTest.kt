package org.kena.hub.api

import java.nio.file.Path
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.kena.core.AttendanceStatus
import org.kena.core.CarriedKind
import org.kena.core.CarriedName
import org.kena.core.DeviceId
import org.kena.core.ElsewhereRecords
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.GroupId
import org.kena.core.KenaJson
import org.kena.core.LearnerId
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.PersonId
import org.kena.core.PreviousPairing
import org.kena.core.RefusalReason
import org.kena.core.SessionKey
import org.kena.hub.MINUTE
import org.kena.hub.TODAY
import org.kena.hub.TestHub
import org.kena.hub.TestPhone
import org.kena.hub.data.CarriedChoice
import org.kena.hub.data.HubDataException
import org.kena.hub.data.ProblemKind
import org.kena.hub.withServer

/**
 * The old hub is gone without a backup. The new one has the same school, but its own IDs for everyone. The old
 * hub is played by the made-up school's IDs.
 */
class LostHubTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub

    private val people = MadeUpSchool.people.map { it.copy(id = PersonId(UUID.randomUUID().toString())) }
    private val amber = people.first { it.name == "Teacher Amber" }.id
    private val basil = people.first { it.name == "Teacher Basil" }.id
    private val oldAmber = MadeUpSchool.teachers[0]
    private val oldBasil = MadeUpSchool.teachers[1]
    private val oldPhone = DeviceId(UUID.randomUUID().toString())
    private val oldClass = MadeUpSchool.registerClasses[0]
    private val session = SessionKey(oldClass.id, TODAY)
    private var sequence = 0L

    private val names = MadeUpSchool.learners.take(40).map {
        CarriedName(CarriedKind.LEARNER, it.id.value, "${it.surname}, ${it.firstNames}", it.sasamsNumber)
    } + CarriedName(CarriedKind.REGISTER_CLASS, oldClass.id.value, "8A") +
        CarriedName(CarriedKind.PERSON, oldAmber.id.value, oldAmber.name) +
        CarriedName(CarriedKind.PERSON, oldBasil.id.value, oldBasil.name)

    @BeforeTest
    fun open() {
        hub = TestHub(folder, people = people)
        hub.importSchool()
    }

    @AfterTest
    fun close() = hub.close()

    private fun old(payload: Payload, replaces: EventId? = null, by: PersonId = oldAmber.id, device: DeviceId = oldPhone) =
        Event(EventId.random(), device, by, ++sequence, hub.clock.millis, 0, payload, replaces)

    private fun mark(n: Int, status: AttendanceStatus = AttendanceStatus.PRESENT) =
        Payload.Attendance(session, MadeUpSchool.learners[n].id, status)

    private fun previous(unsent: Int = 3) = PreviousPairing(oldPhone, oldAmber.id, unsent)

    private fun TestPhone.pairToCarry(who: PersonId = amber): TestPhone {
        assertEquals(200, tryPair(hub.store.invite(who, carryOver = true).code, previous()).code)
        assertTrue(carryOver)
        return this
    }

    private fun accept(p: TestPhone, by: PersonId = oldAmber.id) = hub.store.acceptCarried(p.device, by, "admin")

    private fun here(n: Int) = hub.store.learners().single { it.sasamsNumber == MadeUpSchool.learners[n].sasamsNumber }.id

    private fun today() = hub.store.registerEvents(TODAY, TODAY).map { it.event }

    @Test
    fun `without permission from the hub nothing can be handed over`() = withServer(hub) { phone ->
        val p = phone()
        val code = hub.store.invite(amber).code
        assertEquals(409, p.tryPair(code, previous()).code)
        // Nothing unsent, so it may be paired, but the hub is told what else the phone holds.
        assertEquals(200, p.tryPair(code, previous(unsent = 0), elsewhere = ElsewhereRecords(12)).code)
        assertFalse(p.carryOver)
        assertEquals(12, hub.store.phones().single().elsewhere)
        assertEquals(403, p.post("/v1/carried", """{"sentAtMillis":0,"events":[],"names":[]}""").code)
        assertNull(p.stored().carried)
    }

    @Test
    fun `leaving a hub with unsent events needs permission too, also when going back to an earlier hub`() =
        withServer(hub) { phone ->
            val p = phone().pair(amber)
            val back = PreviousPairing(p.device, amber, 0)
            val code = hub.store.invite(amber).code
            assertEquals(409, p.tryPair(code, back, elsewhere = ElsewhereRecords(2, leaving = 2)).code)
            assertEquals(200, p.tryPair(code, back, elsewhere = ElsewhereRecords(2)).code)
        }

    @Test
    fun `permission does not help against a person or phone this hub knows`() = withServer(hub) { phone ->
        val p = phone().pair(basil)
        val code = hub.store.invite(amber, carryOver = true).code
        assertEquals(409, p.tryPair(code, PreviousPairing(p.device, basil, 1)).code)
        assertEquals(409, p.tryPair(code, PreviousPairing(oldPhone, basil, 1)).code)
    }

    @Test
    fun `records wait until they are accepted and then count with this hub's own IDs`() = withServer(hub) { phone ->
        val p = phone().pairToCarry()
        assertNotEquals(oldPhone, p.device)
        val present = old(mark(0))
        val late = old(mark(1, AttendanceStatus.LATE))
        val corrected = old(mark(1), late.id)
        val submitted = old(Payload.Submitted(session, oldClass.members))
        val incident = old(Payload.Incident(MadeUpSchool.learners[3].id, "D101", 1, 1, "made-up note"))
        val events = listOf(present, late, corrected, submitted, incident)

        assertEquals(events.map { it.id }, p.carry(events, names).stored)

        assertEquals(0, hub.count("event"))
        assertEquals(5, p.stored().carried)
        val waiting = hub.store.carriedRecords().single()
        assertEquals(amber, waiting.person)
        assertEquals("Teacher Amber", waiting.records.single().oldName)
        assertTrue(waiting.names.all { it.newId != null }, "all are recognised by number and name")

        assertEquals(5, accept(p))

        assertEquals(events.map { it.id }.toSet(), hub.store.incidentEvents(TODAY, TODAY).map { it.event.id }.toSet() + today().map { it.id })
        assertTrue(today().all { it.person == amber && it.device == oldPhone })
        val classHere = hub.store.groups().single { it.name == "8A" }
        val roster = today().map { it.payload }.filterIsInstance<Payload.Submitted>().single()
        assertEquals(classHere.id, roster.session.group)
        assertEquals(classHere.members.toSet(), roster.roster.toSet())
        assertEquals(here(0), (today().single { it.id == present.id }.payload as Payload.Attendance).learner)
        // The original stays as the phone sent it.
        assertEquals(
            present, hub.sql("SELECT json FROM carried_event WHERE id = '${present.id.value}'") { KenaJson.decodeFromString<Event>(it.getString(1)) },
        )
        assertEquals(0, accept(p), "accepting twice adds nothing")
        // A lost reply: the phone sends them again.
        assertEquals(5, p.carry(events, names).stored.size)
        assertEquals(5, hub.count("event"))
        // The old phone's ID is of no use for logging in or pairing.
        assertTrue(hub.store.phones().none { it.id == oldPhone })
        assertNotEquals(oldPhone, phone().pair(amber, PreviousPairing(oldPhone, amber, 1)).device)
    }

    @Test
    fun `a phone cannot add records under the name of someone else`() = withServer(hub) { phone ->
        val p = phone().pairToCarry(amber)
        // Claims to be a person or phone of this hub.
        val basilsPhone = phone().pair(basil).device
        val claims = listOf(old(mark(0), by = basil), old(mark(1), device = basilsPhone), old(mark(2), device = DeviceId("hub-x")))
        val reply = p.carry(claims, names)
        assertTrue(reply.stored.isEmpty())
        assertEquals(
            listOf(RefusalReason.WRONG_PERSON, RefusalReason.WRONG_DEVICE, RefusalReason.WRONG_DEVICE),
            reply.refused.map { it.reason },
        )
        assertEquals(3, hub.store.refusedUploads().size)

        // Records the phone says Basil made are shown under his name, and could still only become Amber's own.
        val basils = old(mark(4), by = oldBasil.id, device = DeviceId(UUID.randomUUID().toString()))
        p.carry(listOf(basils, old(mark(5))), names)
        assertEquals(
            setOf("Teacher Amber" to 1, "Teacher Basil" to 1),
            hub.store.carriedRecords().single().records.map { it.oldName to it.total }.toSet(),
        )
        assertEquals(1, accept(p, oldAmber.id), "only Amber's are accepted")
        assertTrue(today().none { it.id == basils.id })

        // The right way: the admin pairs the phone for Basil, and then they are his.
        val q = phone()
        assertEquals(200, q.tryPair(hub.store.invite(basil, carryOver = true).code, PreviousPairing(p.device, amber, 0)).code)
        q.carry(listOf(basils), names)
        assertEquals(1, accept(q, oldBasil.id))
        assertEquals(basil, today().single { it.id == basils.id }.person)
        // Once recorded, nobody can take them over.
        assertEquals(0, accept(p, oldBasil.id))
        assertEquals(basil, today().single { it.id == basils.id }.person)
        val notes = hub.store.carriedRecords().first { it.device == p.device }.records.single { it.oldName == "Teacher Basil" }.notes
        assertEquals(mapOf("It is already recorded for someone else" to 1), notes)
    }

    @Test
    fun `an unknown learner is asked about, and never dropped, guessed or made absent`() = withServer(hub) { phone ->
        val p = phone().pairToCarry()
        val known = old(mark(0))
        val stranger = LearnerId("gone")
        val strange = old(Payload.Attendance(session, stranger, AttendanceStatus.PRESENT))
        val correction = old(Payload.Attendance(session, stranger, AttendanceStatus.LATE), strange.id)
        // The roster does not name the stranger, so only the waiting mark holds it back.
        val submitted = old(Payload.Submitted(session, oldClass.members))
        // The same number as learner 7, but another name: that may be another child.
        val renamed = names.map { if (it.id == "learner-008") it.copy(name = "Someone, Else") else it }
        val other = old(mark(7).copy(session = session.copy(period = 2)))
        p.carry(listOf(known, strange, correction, submitted, other), renamed)

        val open = hub.store.carriedRecords().single().names.filter { it.newId == null }
        assertEquals(setOf("gone" to "", "learner-008" to "Someone, Else"), open.map { it.oldId to it.name }.toSet())
        assertEquals(1, accept(p))
        assertEquals(listOf(known.id), today().map { it.id })
        assertEquals(4, hub.store.carriedRecords().single().records.single().notes.values.sum())

        // Someone finds out who they are. One is a learner here, the other never was.
        assertFailsWith<HubDataException> {
            hub.store.matchCarried(p.device, CarriedKind.LEARNER, "learner-008", CarriedChoice.Is("nobody"))
        }
        // Learner 10 is already known to be somebody else.
        assertFailsWith<HubDataException> {
            hub.store.matchCarried(p.device, CarriedKind.LEARNER, "learner-008", CarriedChoice.Is(here(9).value))
        }
        hub.store.matchCarried(p.device, CarriedKind.LEARNER, "learner-008", CarriedChoice.Is(here(7).value))
        hub.store.matchCarried(p.device, CarriedKind.LEARNER, "gone", CarriedChoice.NotHere)
        assertEquals(4, accept(p), "the submission names learner 8 as well, now matched")
        assertEquals(
            setOf(ProblemKind.UNKNOWN_LEARNER to "gone"), hub.store.problems().map { it.kind to it.detail }.toSet(),
        )
    }

    @Test
    fun `a subject group comes with the phone that made it, and otherwise has to be chosen`() = withServer(hub) { phone ->
        val p = phone().pairToCarry()
        val chess = GroupId(UUID.randomUUID().toString())
        val made = old(Payload.GroupSaved(chess, "Chess", MadeUpSchool.learners.take(3).map { it.id }))
        val inChess = old(Payload.Attendance(SessionKey(chess, TODAY, 3), MadeUpSchool.learners[0].id, AttendanceStatus.LATE))
        val maths = GroupId(UUID.randomUUID().toString())
        val inMaths = old(Payload.Attendance(SessionKey(maths, TODAY, 4), MadeUpSchool.learners[0].id, AttendanceStatus.LATE))
        p.carry(listOf(made, inChess, inMaths), names + CarriedName(CarriedKind.SUBJECT_GROUP, maths.value, "Maths"))

        assertEquals(2, accept(p))
        assertEquals(setOf(here(0), here(1), here(2)), hub.store.groups().single { it.id == chess }.members.toSet())
        assertEquals(mapOf("It is about a group without a match" to 1), hub.store.carriedRecords().single().records.single().notes)

        hub.store.matchCarried(p.device, CarriedKind.SUBJECT_GROUP, maths.value, CarriedChoice.NotHere)
        assertEquals(1, accept(p))
        assertEquals(listOf(ProblemKind.UNKNOWN_GROUP to maths.value), hub.store.problems().map { it.kind to it.detail })
    }

    @Test
    fun `a wrong clock is still noticed, and the kept originals cannot be changed`() = withServer(hub) { phone ->
        val p = phone().pairToCarry()
        val early = old(mark(0)).copy(clockOffsetMillis = 30 * MINUTE)
        p.carry(listOf(early), names)
        accept(p)
        assertTrue(hub.store.registerEvents(TODAY, TODAY).single().timeUncertain)
        for (change in listOf("DELETE FROM carried_event", "UPDATE carried_event SET json = '{}'", "UPDATE carried_event SET old_person = 'x'")) {
            assertFailsWith<java.sql.SQLException> { hub.breakWith(change) }
        }
    }
}
