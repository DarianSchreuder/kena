package org.kena.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Cases where a correction, a second submission or a role could quietly change the outcome. */
class CorrectionRulesTest {
    private val clerk = MadeUpSchool.clerk
    private val principal = MadeUpSchool.principal

    private val fromA = timed("a", mark(ann, AttendanceStatus.PRESENT), 1, teacherA)
    private val fromB = timed("b", mark(ann, AttendanceStatus.ABSENT), 2, teacherB)
    private val done = timed("s", submitted(ann), 3, teacherA)

    private fun result(vararg events: TimedEvent) =
        buildRegister(rollCall, listOf(ann), events.toList().shuffled()).dailyResult(ann)

    @Test
    fun `the clerk settles a conflict by correcting either mark`() {
        val unsettled = DailyResult.NotReady(DailyResult.Why.CONFLICTING_MARKS)
        assertEquals(unsettled, result(fromA, fromB, done))
        for (wrong in listOf("a", "b")) {
            val fix = timed("c", mark(ann, AttendanceStatus.EXCUSED), 4, clerk, replaces = wrong)
            assertEquals(DailyResult.Absent(null, excused = true), result(fromA, fromB, done, fix))
        }
    }

    @Test
    fun `a teacher correcting their own mark does not settle a conflict`() {
        val fix = timed("c", mark(ann, AttendanceStatus.LATE), 4, teacherA, replaces = "a")
        assertIs<DailyResult.NotReady>(result(fromA, fromB, done, fix))
    }

    @Test
    fun `a different mark made after the clerk's decision is a new conflict`() {
        val fix = timed("c", mark(ann, AttendanceStatus.PRESENT), 4, clerk, replaces = "b")
        val later = timed("d", mark(ann, AttendanceStatus.ABSENT), 5, teacherB)
        assertIs<DailyResult.NotReady>(result(fromA, fromB, done, fix, later))
    }

    @Test
    fun `a second submission cannot drop a learner from the register`() {
        val second = timed("s2", submitted(ben), 4, teacherB)
        val register = buildRegister(rollCall, listOf(ann, ben), listOf(done, second))
        assertEquals(AttendanceStatus.ABSENT, register.learners.getValue(ann).status)
        assertEquals(AttendanceStatus.ABSENT, register.learners.getValue(ben).status)
    }

    private fun allowed(old: Payload, new: Payload, by: Person, author: Person = by, school: (String) -> Int? = { null }) =
        timed("new", new, 2, by, replaces = "old").event.let { mayReplace(timed("old", old, 1, author).event, it, by, school) }

    private fun incident(code: String, level: Int) = Payload.Incident(ann, code, level, points = 1)

    @Test
    fun `only those who confirm level 5 incidents can change a review`() {
        val review = Payload.IncidentReview(EventId("i"), accepted = false)
        val undo = Payload.Withdrawn("mistake")
        assertFalse(allowed(review, undo, clerk, author = principal))
        assertFalse(allowed(review, review.copy(accepted = true), clerk, author = principal))
        assertTrue(allowed(review, undo, MadeUpSchool.deputy, author = principal))
    }

    @Test
    fun `a level 5 incident cannot be withdrawn or lowered by its teacher or the clerk`() {
        val serious = incident("D501", 5)
        for (person in listOf(teacherA, clerk)) {
            assertFalse(allowed(serious, Payload.Withdrawn("mistake"), person, author = teacherA))
            assertFalse(allowed(serious, incident("D101", 1), person, author = teacherA))
            assertTrue(allowed(serious, serious.copy(note = "More detail"), person, author = teacherA))
        }
        assertTrue(allowed(serious, incident("D101", 1), principal, author = teacherA))
        assertTrue(allowed(incident("D101", 1), Payload.Withdrawn("mistake"), teacherA))
    }

    @Test
    fun `an outdated level on the phone does not get around that`() {
        val outdated = incident("D501", 4)
        assertFalse(allowed(outdated, Payload.Withdrawn("mistake"), teacherA) { if (it == "D501") 5 else null })
    }

    @Test
    fun `the made-up look-alike chips are caught when linking`() {
        val chips = MadeUpSchool.cards.filter { it.card is LfCard }
        val check = CardDirectory(chips.take(1)).checkLink(chips[1].card, chips[1].learner)
        assertEquals(LinkCheck.LooksLike(setOf(MadeUpSchool.learners[0].id)), check)
    }
}
