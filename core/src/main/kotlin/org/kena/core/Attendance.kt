package org.kena.core

data class LearnerAttendance(
    /** Null means not recorded. It never means absent. */
    val status: AttendanceStatus?,
    val reason: String? = null,
    /** Different people recorded different statuses. The latest is used and the hub lists it for checking. */
    val conflict: Boolean = false,
)

data class Register(
    val session: SessionKey,
    val submitted: Boolean,
    val learners: Map<LearnerId, LearnerAttendance>,
)

/**
 * Works out one register from its events. [members] is the group today; once submitted, the roster
 * the teacher saw is used instead, so a learner who joins later is not marked absent for the past.
 * If a register was submitted twice, everyone on either roster counts, so nobody drops off unnoticed.
 *
 * Marks conflict when the latest marks of different people disagree. Correcting someone else's mark, which
 * only the clerk, principal and designated person may do, settles the conflict.
 */
fun buildRegister(session: SessionKey, members: Collection<LearnerId>, events: Collection<TimedEvent>): Register {
    val current = events.current()
    val roster = current.mapNotNull { it.event.payload as? Payload.Submitted }
        .filter { it.session == session }
        .takeIf { it.isNotEmpty() }
        ?.flatMapTo(mutableSetOf()) { it.roster }
    val authors = events.associate { it.event.id to it.event.person }
    val marks = current
        .mapNotNull { timed -> (timed.event.payload as? Payload.Attendance)?.let { Mark(timed.event, it) } }
        .filter { it.attendance.session == session }
        .groupBy { it.attendance.learner }

    val expected = (roster ?: members).toSet()
    val learners = (expected + marks.keys).associateWith { learner ->
        val given = marks[learner].orEmpty()
        val settledAt = given.indexOfLast { mark ->
            mark.event.replaces?.let(authors::get)?.let { it != mark.event.person } == true
        }
        val counting = given.drop(maxOf(settledAt, 0))
        val latest = counting.lastOrNull()?.attendance
        when {
            latest != null -> {
                val perPerson = counting.associate { it.event.person to it.attendance.status } // Latest per person.
                LearnerAttendance(latest.status, latest.reason, conflict = perPerson.values.toSet().size > 1)
            }
            roster != null -> LearnerAttendance(AttendanceStatus.ABSENT)
            else -> LearnerAttendance(null)
        }
    }
    return Register(session, submitted = roster != null, learners)
}

private data class Mark(val event: Event, val attendance: Payload.Attendance)

/** What the clerk should do for one learner on one day in SA-SAMS. */
sealed interface DailyResult {
    data object Present : DailyResult
    data class Absent(val reason: String?, val excused: Boolean) : DailyResult

    /** Nothing may be captured yet. */
    data class NotReady(val why: Why) : DailyResult

    enum class Why {
        REGISTER_NOT_SUBMITTED, CONFLICTING_MARKS, NOT_ON_REGISTER,

        /** The hub received a mark for this learner that it could not store, so the register may be wrong. */
        MARK_NOT_STORED,
    }
}

/** One learner's mark in one register. */
data class MarkKey(val session: SessionKey, val learner: LearnerId)

/**
 * Only the submitted morning roll call counts. A late arrival counts as present until the school confirms its rule.
 * [unsettled] are marks the hub received but could not store: without this, a learner whose "present" could not be
 * stored would come out as absent.
 */
fun Register.dailyResult(learner: LearnerId, unsettled: Set<MarkKey> = emptySet()): DailyResult {
    require(session.isRollCall) { "The daily status comes only from the morning roll call" }
    if (MarkKey(session, learner) in unsettled) return DailyResult.NotReady(DailyResult.Why.MARK_NOT_STORED)
    if (!submitted) return DailyResult.NotReady(DailyResult.Why.REGISTER_NOT_SUBMITTED)
    val attendance = learners[learner] ?: return DailyResult.NotReady(DailyResult.Why.NOT_ON_REGISTER)
    if (attendance.conflict) return DailyResult.NotReady(DailyResult.Why.CONFLICTING_MARKS)
    return when (attendance.status) {
        AttendanceStatus.PRESENT, AttendanceStatus.LATE -> DailyResult.Present
        AttendanceStatus.ABSENT -> DailyResult.Absent(attendance.reason, excused = false)
        AttendanceStatus.EXCUSED -> DailyResult.Absent(attendance.reason, excused = true)
        null -> DailyResult.NotReady(DailyResult.Why.NOT_ON_REGISTER)
    }
}
