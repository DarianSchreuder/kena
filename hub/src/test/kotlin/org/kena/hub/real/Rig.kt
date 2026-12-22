package org.kena.hub.real

import java.nio.file.Path
import java.time.LocalDate
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random
import kotlin.test.assertEquals
import org.kena.core.AttendanceStatus
import org.kena.core.Clock
import org.kena.core.Group
import org.kena.core.GroupKind
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.Person
import org.kena.core.SessionKey
import org.kena.hub.TODAY
import org.kena.hub.schoolRows

/** A real hub with a made-up school, set up through its pages, and phones for its teachers. */
class Rig(private val dir: Path, val learnerCount: Int, teacherCount: Int) : AutoCloseable {
    val hub = HubProcess(dir.resolve("data"), dir.resolve("hub.log"))
    val admin = HubAdmin(hub)
    val rows = schoolRows(learnerCount)
    val teachers: List<Person>
    val timings = ConcurrentLinkedQueue<Timing>()

    init {
        hub.start()
        admin.setUp()
        teachers = admin.addPeople(MadeUpSchool.teachers.take(teacherCount))
        admin.addCodes(MadeUpSchool.codes)
        admin.importLearners(rows)
        admin.issueCards()
    }

    fun phone(port: Int = hub.port) = SimPhone(hub.pin, port, timings)

    /** A phone paired with the teacher's code, read off the page. */
    fun paired(teacher: Int, port: Int = hub.port): SimPhone = phone(port).pair(admin.invite(teachers[teacher].id))

    /** The classes as a phone downloads them. */
    fun classes(phone: SimPhone): List<Group> {
        phone.changes()
        return phone.groups.values.filter { it.kind == GroupKind.REGISTER_CLASS }.sortedBy { it.name }
    }

    override fun close() = hub.close()
}

/**
 * One teacher's day on [phone]: a roll call and seven periods of a class each, submitted, with some corrections,
 * withdrawals and incidents. About 220 events for classes of 25.
 */
fun recordDay(phone: SimPhone, classes: List<Group>, teacher: Int, date: LocalDate = TODAY) {
    val random = Random(teacher * 1000 + date.dayOfYear)
    fun status() = when (random.nextInt(20)) {
        0 -> AttendanceStatus.LATE
        1, 2 -> AttendanceStatus.ABSENT
        3 -> AttendanceStatus.EXCUSED
        else -> AttendanceStatus.PRESENT
    }
    val marks = mutableListOf<org.kena.core.Event>()
    for (period in listOf<Int?>(null, 1, 2, 3, 4, 5, 6, 7)) {
        val group = classes[(teacher + (period ?: 0)) % classes.size]
        val session = SessionKey(group.id, date, period)
        group.members.forEach {
            val status = status()
            val reason = if (status == AttendanceStatus.EXCUSED) "Made-up appointment" else null
            marks += phone.record(Payload.Attendance(session, it, status, reason))
        }
        phone.record(Payload.Submitted(session, group.members))
    }
    val chosen = marks.shuffled(random).take(7)
    chosen.take(5).forEach {
        val mark = it.payload as Payload.Attendance
        phone.record(mark.copy(status = AttendanceStatus.LATE, reason = null), replaces = it.id)
    }
    chosen.drop(5).forEach { phone.record(Payload.Withdrawn("Wrong learner"), replaces = it.id) }
    repeat(3) {
        val code = MadeUpSchool.codes.filter { code -> code.level != 5 }.random(random)
        val learner = classes[teacher % classes.size].members.random(random)
        phone.record(Payload.Incident(learner, code.code, code.level, code.points, "Made-up note $it", "Hall"))
    }
}

/**
 * The hub's event log holds exactly what these phones recorded: the same IDs, the same content, device, person,
 * number and time, and nothing was refused or failed. Events the hub's own pages made are left out.
 */
fun assertHubHolds(hub: HubProcess, phones: List<SimPhone>) {
    val expected = phones.flatMap { it.recorded.values }.associateBy { it.id.value }
    val stored = hub.events().filterValues { !it.device.startsWith("hub-") }
    assertEquals(emptySet(), expected.keys - stored.keys, "Events missing from the hub")
    assertEquals(emptySet(), stored.keys - expected.keys, "Events nobody recorded")
    for ((id, event) in expected) {
        val row = stored.getValue(id)
        assertEquals(event, row.event)
        assertEquals(event.device.value, row.device)
        assertEquals(event.person.value, row.person)
        assertEquals(event.sequence, row.sequence)
        assertEquals(Clock.toHubTime(event, event.clockOffsetMillis).hubTimeMillis, row.hubTimeMillis)
    }
    assertEquals(0, hub.count("refused_event"), "Refused events")
    assertEquals(0, hub.count("failed_event"), "Failed events")
    phones.forEach {
        assertEquals(emptyList(), it.refused)
        assertEquals(emptyList(), it.failed)
        assertEquals(0, it.unsent, "A phone still has events waiting")
    }
}
