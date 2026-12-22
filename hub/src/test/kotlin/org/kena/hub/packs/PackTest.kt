package org.kena.hub.packs

import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.kena.core.AttendanceStatus
import org.kena.core.AttendanceStatus.ABSENT
import org.kena.core.AttendanceStatus.EXCUSED
import org.kena.core.AttendanceStatus.LATE
import org.kena.core.AttendanceStatus.PRESENT
import org.kena.core.Event
import org.kena.core.GroupId
import org.kena.core.LearnerId
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.PersonId
import org.kena.core.SessionKey
import org.kena.hub.web.FakeHubData

class PackTest {
    private val hub = FakeHubData()
    private val date = LocalDate.parse("2027-01-20")
    private val teacher = PersonId("teacher-01")
    private val other = PersonId("teacher-02")
    private val clerk = MadeUpSchool.clerk.id
    private val principal = MadeUpSchool.principal.id

    private fun id(n: Int) = LearnerId("learner-%03d".format(n))
    private fun rollCall(name: String) = SessionKey(GroupId("class-$name"), date)
    private fun members(name: String) = hub.groups().first { it.id == GroupId("class-$name") }.members

    private fun mark(
        name: String, n: Int, status: AttendanceStatus, reason: String? = null, by: PersonId = teacher,
        replaces: Event? = null,
    ) = hub.upload(by, Payload.Attendance(rollCall(name), id(n), status, reason), replaces?.id).also { hub.now += 1000 }

    private fun submit(name: String) = hub.upload(teacher, Payload.Submitted(rollCall(name), members(name)))

    private fun presentExcept(name: String, vararg skipped: Int) = members(name)
        .map { it.value.takeLast(3).toInt() }
        .filter { it !in skipped }
        .forEach { mark(name, it, PRESENT) }

    private fun pack() = buildAttendancePack(
        date, hub.groups(), hub.learners(), hub.registerEvents(date, date), hub.captured().mapTo(mutableSetOf()) { it.item },
    )

    private fun check() = checkCaptured(
        hub.captured().map { it.item }, hub.learners(), hub.groups(), hub.people(), hub.codes(), hub.zone,
        { hub.registerEvents(it, it) }, { hub.incidentEvents(it, it) },
    )

    private fun lines(pack: AttendancePack) = pack.classes.flatMap { group ->
        group.lines.map {
            "${group.className}: ${it.learner.listName} ${it.learner.sasamsNumber} ${absenceWords(it.excused, it.reason)}"
        }
    }

    private fun notReady(pack: AttendancePack) =
        pack.notReady.map { "${it.className} ${it.learner?.listName ?: "class"}: ${it.why.substringBefore('.')}" }

    @Test
    fun `attendance pack matches the list worked out by hand`() {
        // 8A: submitted. 1 late, 2 unmarked, 3 absent, 4 unmarked then corrected to present, 21 excused.
        presentExcept("8A", 1, 2, 3, 4, 21)
        mark("8A", 1, LATE)
        val sick = mark("8A", 3, ABSENT, "Sick")
        mark("8A", 21, EXCUSED, "Doctor")
        submit("8A")
        mark("8A", 4, PRESENT, by = clerk)
        // 8B: started but not submitted, so even an explicit "absent" is not capturable.
        mark("8B", 26, ABSENT)
        // 8C: submitted. 51 has two teachers disagreeing, 52 has no mark.
        presentExcept("8C", 51, 52)
        mark("8C", 51, PRESENT)
        mark("8C", 51, ABSENT, by = other)
        submit("8C")

        val pack = pack()

        assertEquals(
            listOf(
                "8A: Acacia, Basil TEST00021 Excused, reason: Doctor",
                "8A: Baobab, Basil TEST00002 Absent",
                "8A: Cedar, Coral TEST00003 Absent, reason: Sick",
                "8C: Leadwood, Nova TEST00052 Absent",
            ),
            lines(pack),
        )
        val missing = listOf("8D") + (9..12).flatMap { grade -> "ABCD".map { "$grade$it" } }
        assertEquals(
            listOf(
                "8B class: Register started but not submitted",
                "8C Karee, Moss: Teachers recorded different marks",
            ) + missing.map { "$it class: Register not submitted" },
            notReady(pack),
        )
        assertEquals(listOf("8A", "8C"), pack.classes.map { it.className })
        assertTrue(sick.id.value.isNotEmpty())
    }

    @Test
    fun `nobody is absent before a register is submitted`() {
        assertEquals(emptyList(), lines(pack()))
        assertEquals(20, pack().notReady.size)
    }

    @Test
    fun `someone who joined after the register was submitted is shown as not ready`() {
        presentExcept("8A")
        submit("8A")
        val groups = hub.groupList
        val i = groups.indexOfFirst { it.id == GroupId("class-8A") }
        groups[i] = groups[i].copy(members = groups[i].members + id(26))

        assertEquals("8A Fig, Gale: Was not on the register when it was submitted", notReady(pack()).first())
        assertEquals(emptyList(), lines(pack()))
    }

    @Test
    fun `a present mark in another class is pointed out`() {
        presentExcept("8A", 2)
        submit("8A")
        mark("8B", 2, PRESENT, by = other)

        assertEquals(listOf("8B"), pack().classes.single().lines.single().presentIn)
    }

    @Test
    fun `captured, corrected, fixed and captured again`() {
        presentExcept("8A", 2, 3)
        val sick = mark("8A", 3, ABSENT, "Sick")
        submit("8A")
        pack().classes.single().lines.forEach { hub.addCaptured(it.key, clerk) }
        assertEquals(emptyList(), check().fixes)
        assertTrue(pack().classes.single().lines.all { it.captured })

        // The reason changes: the old entry needs fixing and the new one is a line still to capture.
        val family = mark("8A", 3, EXCUSED, "Family", by = clerk, replaces = sick)
        val fix = check().fixes.single()
        assertEquals("Absent, reason: Sick" to "Excused, reason: Family", fix.wasCaptured to fix.now)
        assertEquals(date, fix.key.date)
        assertEquals(false, pack().classes.single().lines.first { it.learner.id == id(3) }.captured)

        hub.removeCaptured(fix.item)
        hub.addCaptured(pack().classes.single().lines.first { it.learner.id == id(3) }.key, clerk)
        assertEquals(emptyList(), check().fixes)

        // Present after all.
        mark("8A", 3, PRESENT, by = clerk, replaces = family)
        assertEquals("Present. Remove the absence", check().fixes.single().now)
        hub.removeCaptured(check().fixes.single().item)
        assertEquals(emptyList(), check().fixes)
        assertEquals(listOf("8A: Baobab, Basil TEST00002 Absent"), lines(pack()))
    }

    @Test
    fun `a register that is no longer ready makes no fix line`() {
        presentExcept("8A", 2)
        val submitted = submit("8A")
        hub.addCaptured(pack().classes.single().lines.single().key, clerk)

        mark("8A", 2, PRESENT, by = other)
        mark("8A", 2, ABSENT, by = teacher)
        assertEquals(emptyList(), check().fixes)
        assertTrue("different marks" in check().unchecked.single().why)

        hub.upload(teacher, Payload.Withdrawn("Wrong class"), submitted.id)
        assertEquals(emptyList(), check().fixes)
        assertEquals("Register not submitted", check().unchecked.single().why)
    }

    @Test
    fun `a separator in a reason survives the stored key`() {
        val key = CapturedKey.Absence(date, id(1), GroupId("class-8A"), true, "Sick | at home %7C")
        assertEquals(key, CapturedKey.parse(key.encode()))
        assertNull(CapturedKey.parse("absence|not-a-date|x|ABSENT||g"))
        assertNull(CapturedKey.parse("anything else"))
    }

    private fun incident(
        n: Int, code: String, note: String? = null, by: PersonId = teacher, replaces: Event? = null,
    ): Event {
        val found = hub.codes().first { it.code == code }
        hub.now += 1000
        return hub.upload(by, Payload.Incident(id(n), code, found.level, found.points, note), replaces?.id)
    }

    private fun incidents(from: LocalDate = date, to: LocalDate = date) = buildIncidentPack(
        from, to, hub.incidentEvents(from, to), hub.learners(), hub.groups(), hub.people(), hub.codes(),
        hub.captured().mapTo(mutableSetOf()) { it.item }, hub.zone,
    )

    @Test
    fun `incident pack separates level 5 and leaves out what may not be captured`() {
        incident(26, "M1")
        incident(2, "D101", "No maths book")
        incident(1, "D401")
        val accepted = incident(3, "D501")
        incident(4, "D501")
        val rejected = incident(5, "D501")
        hub.upload(principal, Payload.IncidentReview(accepted.id, true))
        hub.upload(principal, Payload.IncidentReview(rejected.id, false))

        val pack = incidents()

        assertEquals(
            listOf(
                "8A Acacia, Amber D401 level 4 20 Teacher Amber",
                "8A Baobab, Basil D101 level 1 1 Teacher Amber",
                "8B Fig, Gale M1 level null 5 Teacher Amber",
            ),
            pack.lines.map { "${it.className} ${it.learner?.listName} ${it.code} level ${it.level} ${it.points} ${it.teacher}" },
        )
        assertEquals(listOf(accepted.id), pack.byPrincipal.map { it.eventId })
        assertEquals(1 to 1, pack.waiting to pack.rejected)
        assertEquals(emptyList(), incidents(date.plusDays(1), date.plusDays(7)).lines)
    }

    @Test
    fun `a corrected or withdrawn incident shows as a fix, however long after`() {
        val homework = incident(2, "D101")
        val fight = incident(1, "D401")
        val serious = incident(3, "D501")
        hub.upload(principal, Payload.IncidentReview(serious.id, true))
        incidents().let { pack -> (pack.lines + pack.byPrincipal).forEach { hub.addCaptured(it.key, clerk) } }
        assertEquals(emptyList(), check().fixes)

        hub.now = hub.at("2027-03-01T10:00")
        incident(2, "D201", "It was class", by = clerk, replaces = homework)
        hub.upload(teacher, Payload.Withdrawn("Mistake"), fight.id)
        incident(3, "D501", "More detail", by = principal, replaces = serious)

        assertEquals(
            listOf(
                "Acacia Withdrawn. Remove it",
                "Baobab Corrected to D201, 5 points, note: It was class",
                "Cedar Corrected to D501, 50 points, note: More detail (waiting for the principal)",
            ),
            check().fixes.map { "${it.learner?.surname} ${it.now}" },
        )
        // The correction keeps the first date and the teacher who reported it.
        val corrected = incidents().lines.single()
        assertEquals(date, corrected.date)
        assertEquals("Teacher Amber", corrected.teacher)
        assertEquals(false, corrected.captured)

        check().fixes.forEach { hub.removeCaptured(it.item) }
        assertEquals(emptyList(), check().fixes)
    }
}
