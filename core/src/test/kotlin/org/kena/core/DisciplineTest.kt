package org.kena.core

import kotlin.test.Test
import kotlin.test.assertEquals
import org.kena.core.IncidentState.CONFIRMED
import org.kena.core.IncidentState.REJECTED
import org.kena.core.IncidentState.WAITING_FOR_PRINCIPAL

class DisciplineTest {
    private val principal = MadeUpSchool.principal
    private val deputy = MadeUpSchool.deputy
    private val clerk = MadeUpSchool.clerk

    private fun incident(code: String, learner: LearnerId = ann): Payload.Incident {
        val known = MadeUpSchool.codes.single { it.code == code }
        return Payload.Incident(learner, code, known.level, known.points)
    }

    private fun review(id: String, accepted: Boolean) = Payload.IncidentReview(EventId(id), accepted)

    private fun build(vararg events: TimedEvent) = buildIncidents(
        events.toList(),
        roleOf = { person -> MadeUpSchool.people.find { it.id == person }?.role },
        schoolLevel = { code -> MadeUpSchool.codes.find { it.code == code }?.level },
    )

    private fun states(vararg events: TimedEvent) = build(*events).map { it.state }

    private val serious = timed("i", incident("D501"), at = 1)

    @Test
    fun `levels 1 to 4 and merits need no confirmation`() {
        val events = listOf("M1", "D101", "D201", "D301", "D401")
            .mapIndexed { i, code -> timed(code, incident(code), at = i + 1L) }
        assertEquals(List(5) { CONFIRMED }, states(*events.toTypedArray()))
    }

    @Test
    fun `level 5 waits for the principal`() {
        assertEquals(listOf(WAITING_FOR_PRINCIPAL), states(serious))
    }

    @Test
    fun `the principal or a designated person accepts or rejects`() {
        for (reviewer in listOf(principal, deputy)) {
            assertEquals(listOf(CONFIRMED), states(serious, timed("r", review("i", true), at = 2, by = reviewer)))
            assertEquals(listOf(REJECTED), states(serious, timed("r", review("i", false), at = 2, by = reviewer)))
        }
    }

    @Test
    fun `a level 5 incident reported by the principal still needs a review`() {
        assertEquals(listOf(WAITING_FOR_PRINCIPAL), states(timed("i", incident("D501"), at = 1, by = principal)))
    }

    @Test
    fun `the latest review wins`() {
        val first = timed("r1", review("i", true), at = 2, by = principal)
        val second = timed("r2", review("i", false), at = 3, by = deputy)
        assertEquals(listOf(REJECTED), states(second, serious, first))
        val third = timed("r3", review("i", true), at = 4, by = principal)
        assertEquals(listOf(CONFIRMED), states(third, second, serious, first))
    }

    @Test
    fun `reviews by teachers, clerks and unknown people are ignored`() {
        val stranger = Person(PersonId("stranger"), "Stranger", Role.PRINCIPAL)
        for (reviewer in listOf(teacherA, teacherB, clerk, stranger)) {
            assertEquals(listOf(WAITING_FOR_PRINCIPAL), states(serious, timed("r", review("i", true), at = 2, by = reviewer)))
        }
        val rejection = timed("r1", review("i", false), at = 2, by = principal)
        val teacher = timed("r2", review("i", true), at = 3, by = teacherA)
        assertEquals(listOf(REJECTED), states(serious, rejection, teacher))
    }

    @Test
    fun `a withdrawn review no longer counts`() {
        val accepted = timed("r", review("i", true), at = 2, by = principal)
        val withdrawn = timed("w", Payload.Withdrawn("wrong incident"), at = 3, by = principal, replaces = "r")
        assertEquals(listOf(WAITING_FOR_PRINCIPAL), states(serious, accepted, withdrawn))
    }

    @Test
    fun `a correction after acceptance waits again`() {
        val accepted = timed("r", review("i", true), at = 2, by = principal)
        val corrected = timed("i2", incident("D501").copy(note = "more detail"), at = 3, replaces = "i")
        val result = build(serious, accepted, corrected).single()
        assertEquals(EventId("i2"), result.event.event.id)
        assertEquals(WAITING_FOR_PRINCIPAL, result.state)
    }

    @Test
    fun `an outdated level on the phone cannot skip the principal`() {
        for (old in listOf(null, 1, 4)) {
            val event = timed("i", incident("D501").copy(level = old), at = 1)
            assertEquals(listOf(WAITING_FOR_PRINCIPAL), states(event), "phone level $old")
        }
    }

    @Test
    fun `level 5 on the phone waits even if the hub list has it lower or not at all`() {
        assertEquals(listOf(WAITING_FOR_PRINCIPAL), states(timed("i", incident("D101").copy(level = 5), at = 1)))
        assertEquals(listOf(WAITING_FOR_PRINCIPAL), states(timed("i", incident("D501").copy(code = "GONE"), at = 1)))
    }

    @Test
    fun `withdrawn incidents disappear`() {
        val withdrawn = timed("w", Payload.Withdrawn("mistake"), at = 2, replaces = "i")
        assertEquals(emptyList(), states(serious, withdrawn))
    }

    @Test
    fun `incidents come out in hub time order and other events are left out`() {
        val result = build(
            timed("b", incident("M1", ben), at = 20),
            timed("x", mark(ann, AttendanceStatus.PRESENT), at = 15),
            timed("a", incident("D101"), at = 10),
        )
        assertEquals(listOf("a", "b"), result.map { it.event.event.id.value })
        assertEquals(listOf(ann, ben), result.map { it.incident.learner })
    }
}
