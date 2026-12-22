package org.kena.core

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.kena.core.AttendanceStatus.ABSENT
import org.kena.core.AttendanceStatus.EXCUSED
import org.kena.core.AttendanceStatus.LATE
import org.kena.core.AttendanceStatus.PRESENT

class AttendanceTest {
    private val members = listOf(ann, ben)

    private fun register(vararg events: TimedEvent, group: List<LearnerId> = members) =
        buildRegister(rollCall, group, events.toList())

    private fun Register.status(learner: LearnerId) = learners.getValue(learner).status

    @Test
    fun `a register with no events is not submitted and nobody is absent`() {
        val register = register()
        assertFalse(register.submitted)
        assertEquals(members.associateWith { LearnerAttendance(null) }, register.learners)
    }

    @Test
    fun `an unsubmitted register never makes an unscanned learner absent`() {
        val register = register(timed("1", mark(ann, PRESENT), at = 1))
        assertFalse(register.submitted)
        assertEquals(PRESENT, register.status(ann))
        assertNull(register.status(ben))
    }

    @Test
    fun `submitting makes the unscanned learners absent`() {
        val register = register(
            timed("1", mark(ann, LATE), at = 1),
            timed("2", submitted(ann, ben), at = 2),
        )
        assertTrue(register.submitted)
        assertEquals(LATE, register.status(ann))
        assertEquals(ABSENT, register.status(ben))
    }

    @Test
    fun `a learner who joins after submission is not absent`() {
        val register = register(timed("1", submitted(ann, ben), at = 1), group = listOf(ann, ben, cat))
        assertEquals(setOf(ann, ben), register.learners.keys)
    }

    @Test
    fun `a learner who leaves after submission stays on the register`() {
        val register = register(timed("1", submitted(ann, ben), at = 1), group = listOf(ann))
        assertEquals(ABSENT, register.status(ben))
    }

    @Test
    fun `a mark for a learner outside the roster is kept`() {
        val register = register(timed("1", submitted(ann), at = 1), timed("2", mark(cat, PRESENT), at = 2))
        assertEquals(PRESENT, register.status(cat))
    }

    @Test
    fun `a mark made after submission replaces the absence`() {
        val register = register(timed("1", submitted(ann, ben), at = 1), timed("2", mark(ben, LATE), at = 2))
        assertEquals(LearnerAttendance(LATE), register.learners[ben])
    }

    @Test
    fun `a correction replaces the old mark without a conflict`() {
        val register = register(
            timed("1", mark(ann, ABSENT), at = 1),
            timed("2", mark(ann, EXCUSED, reason = "clinic"), at = 2, replaces = "1"),
        )
        assertEquals(LearnerAttendance(EXCUSED, "clinic"), register.learners[ann])
    }

    @Test
    fun `a correction by another person is not a conflict`() {
        val register = register(
            timed("1", mark(ann, ABSENT), at = 1),
            timed("2", mark(ann, PRESENT), at = 2, by = MadeUpSchool.clerk, replaces = "1"),
        )
        assertEquals(LearnerAttendance(PRESENT), register.learners[ann])
    }

    @Test
    fun `a chain of corrections keeps only the last`() {
        val register = register(
            timed("1", mark(ann, ABSENT), at = 1),
            timed("2", mark(ann, LATE), at = 2, replaces = "1"),
            timed("3", mark(ann, PRESENT), at = 3, replaces = "2"),
        )
        assertEquals(LearnerAttendance(PRESENT), register.learners[ann])
    }

    @Test
    fun `withdrawing a mark leaves the learner not recorded`() {
        val register = register(
            timed("1", mark(ann, PRESENT), at = 1),
            timed("2", Payload.Withdrawn("wrong learner"), at = 2, replaces = "1"),
        )
        assertEquals(LearnerAttendance(null), register.learners[ann])
    }

    @Test
    fun `withdrawing a mark on a submitted register leaves the learner absent`() {
        val register = register(
            timed("1", mark(ann, PRESENT), at = 1),
            timed("2", submitted(ann, ben), at = 2),
            timed("3", Payload.Withdrawn("wrong learner"), at = 3, replaces = "1"),
        )
        assertEquals(ABSENT, register.status(ann))
    }

    @Test
    fun `withdrawing the submission removes every implied absence`() {
        val register = register(
            timed("1", mark(ann, PRESENT), at = 1),
            timed("2", submitted(ann, ben), at = 2),
            timed("3", Payload.Withdrawn("submitted too early"), at = 3, replaces = "2"),
        )
        assertFalse(register.submitted)
        assertEquals(PRESENT, register.status(ann))
        assertNull(register.status(ben))
    }

    @Test
    fun `a corrected submission uses the new roster`() {
        val register = register(
            timed("1", submitted(ann, ben, cat), at = 1),
            timed("2", submitted(ann, ben), at = 2, replaces = "1"),
        )
        assertEquals(setOf(ann, ben), register.learners.keys)
    }

    @Test
    fun `two teachers who disagree are a conflict and the later mark applies`() {
        val register = register(
            timed("2", mark(ann, ABSENT), at = 20, by = teacherB),
            timed("1", mark(ann, PRESENT), at = 10),
        )
        assertEquals(LearnerAttendance(ABSENT, conflict = true), register.learners[ann])
    }

    @Test
    fun `two teachers who agree are not a conflict`() {
        val register = register(
            timed("1", mark(ann, PRESENT), at = 10),
            timed("2", mark(ann, PRESENT), at = 20, by = teacherB),
        )
        assertEquals(LearnerAttendance(PRESENT), register.learners[ann])
    }

    @Test
    fun `one teacher changing their own mark is not a conflict`() {
        val register = register(
            timed("1", mark(ann, PRESENT), at = 10),
            timed("2", mark(ann, LATE), at = 20),
        )
        assertEquals(LearnerAttendance(LATE), register.learners[ann])
    }

    @Test
    fun `hub time orders marks, not phone time or list order`() {
        val events = listOf(
            // This phone's clock runs far ahead, but the mark was made first.
            timed("1", mark(ann, ABSENT, reason = "first"), at = 10, phoneTime = 9_000_000),
            timed("2", mark(ann, ABSENT, reason = "second"), at = 20, by = teacherB, phoneTime = 5),
            timed("3", mark(ann, ABSENT, reason = "third"), at = 30, phoneTime = 1),
            timed("4", submitted(ann, ben), at = 40),
        )
        val random = Random(4)
        repeat(30) {
            val register = buildRegister(rollCall, members, events.shuffled(random))
            assertEquals("third", register.learners.getValue(ann).reason)
        }
    }

    @Test
    fun `marks at the same hub time are ordered the same way everywhere`() {
        val events = listOf(
            timed("1", mark(ann, PRESENT), at = 10, device = "a", sequence = 1),
            timed("2", mark(ann, LATE), at = 10, by = teacherB, device = "b", sequence = 1),
        )
        assertEquals(
            buildRegister(rollCall, members, events),
            buildRegister(rollCall, members, events.reversed()),
        )
    }

    @Test
    fun `events of other sessions are ignored`() {
        val tomorrow = rollCall.copy(date = day.plusDays(1))
        val period = rollCall.copy(period = 1)
        val otherClass = rollCall.copy(group = GroupId("class-8B"))
        var at = 0L
        val events = listOf(tomorrow, period, otherClass).flatMap { session ->
            listOf(
                timed("m${++at}", mark(ann, PRESENT, session), at = at),
                timed("s${++at}", submitted(ann, ben, cat, session = session), at = at),
            )
        }
        val register = buildRegister(rollCall, members, events)
        assertFalse(register.submitted)
        assertEquals(members.associateWith { LearnerAttendance(null) }, register.learners)
    }

    @Test
    fun `the daily result waits for the submitted roll call`() {
        val register = register(timed("1", mark(ann, PRESENT), at = 1))
        val notReady = DailyResult.NotReady(DailyResult.Why.REGISTER_NOT_SUBMITTED)
        assertEquals(notReady, register.dailyResult(ann))
        assertEquals(notReady, register.dailyResult(ben))
        assertEquals(notReady, register.dailyResult(cat))
    }

    @Test
    fun `the daily result follows each status`() {
        fun result(status: AttendanceStatus, reason: String? = null) = register(
            timed("1", mark(ann, status, reason = reason), at = 1),
            timed("2", submitted(ann), at = 2),
        ).dailyResult(ann)

        assertEquals(DailyResult.Present, result(PRESENT))
        assertEquals(DailyResult.Present, result(LATE))
        assertEquals(DailyResult.Absent("ill", excused = false), result(ABSENT, "ill"))
        assertEquals(DailyResult.Absent("sport", excused = true), result(EXCUSED, "sport"))
    }

    @Test
    fun `an unscanned learner on a submitted roll call is absent without excuse`() {
        val register = register(timed("1", submitted(ann), at = 1))
        assertEquals(DailyResult.Absent(null, excused = false), register.dailyResult(ann))
    }

    @Test
    fun `a learner who was not on the register has no daily result`() {
        val register = register(timed("1", submitted(ann), at = 1))
        assertEquals(DailyResult.NotReady(DailyResult.Why.NOT_ON_REGISTER), register.dailyResult(cat))
    }

    @Test
    fun `a conflict holds back the daily result`() {
        val register = register(
            timed("1", mark(ann, PRESENT), at = 1),
            timed("2", mark(ann, ABSENT), at = 2, by = teacherB),
            timed("3", submitted(ann), at = 3),
        )
        assertEquals(DailyResult.NotReady(DailyResult.Why.CONFLICTING_MARKS), register.dailyResult(ann))
    }

    @Test
    fun `a mark the hub could not store holds back only that learner in that register`() {
        val register = register(timed("1", submitted(ann, ben), at = 1))
        val lost = setOf(MarkKey(rollCall, ann), MarkKey(periodTwo, ben))
        assertEquals(DailyResult.NotReady(DailyResult.Why.MARK_NOT_STORED), register.dailyResult(ann, lost))
        assertEquals(DailyResult.Absent(null, excused = false), register.dailyResult(ben, lost))
    }

    @Test
    fun `a period register gives no daily result`() {
        val register = buildRegister(periodTwo, members, listOf(timed("1", submitted(ann, session = periodTwo), at = 1)))
        assertFailsWith<IllegalArgumentException> { register.dailyResult(ann) }
    }

    @Test
    fun `a period must be 1 to 12`() {
        assertFailsWith<IllegalArgumentException> { rollCall.copy(period = 0) }
        assertFailsWith<IllegalArgumentException> { rollCall.copy(period = 13) }
        assertTrue(rollCall.isRollCall)
        assertFalse(rollCall.copy(period = 1).isRollCall)
        assertFalse(rollCall.copy(period = 12).isRollCall)
    }
}
