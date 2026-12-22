package org.kena.hub.packs

import java.time.LocalDate
import org.kena.core.AttendanceStatus
import org.kena.core.DailyResult
import org.kena.core.Group
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.MarkKey
import org.kena.core.Register
import org.kena.core.SessionKey
import org.kena.core.TimedEvent
import org.kena.core.buildRegister
import org.kena.core.dailyResult

/** [presentIn] names other classes whose roll call has this learner as present, which the clerk should check. */
data class AbsenceLine(
    val key: String,
    val learner: Learner,
    val excused: Boolean,
    val reason: String?,
    val captured: Boolean,
    val presentIn: List<String>,
)

data class ClassAbsences(val className: String, val lines: List<AbsenceLine>)

/** Something that may not be captured yet. A null [learner] means the whole class. */
data class NotReadyLine(val className: String, val learner: Learner?, val why: String)

/** [classes] holds only submitted registers, including those with nobody absent. */
data class AttendancePack(val date: LocalDate, val classes: List<ClassAbsences>, val notReady: List<NotReadyLine>)

/**
 * What to type into SA-SAMS for one day. [events] must hold that date's events, as `registerEvents` gives them, and
 * [unsettled] the marks from `unsettledMarks`.
 */
fun buildAttendancePack(
    date: LocalDate,
    groups: Collection<Group>,
    learners: Collection<Learner>,
    events: Collection<TimedEvent>,
    captured: Set<String>,
    unsettled: Set<MarkKey> = emptySet(),
): AttendancePack {
    val byId = learners.associateBy { it.id }
    val registers: List<Pair<Group, Register>> = registerClasses(groups, learners).mapNotNull { group ->
        val members = group.members.filter { byId[it]?.active == true }
        val register = buildRegister(SessionKey(group.id, date), members, events)
        val used = register.submitted || register.learners.values.any { it.status != null }
        if (used || group.active && members.isNotEmpty()) group to register else null
    }

    val classes = mutableListOf<ClassAbsences>()
    val notReady = mutableListOf<NotReadyLine>()
    for ((group, register) in registers) {
        if (!register.submitted) {
            val started = register.learners.values.any { it.status != null }
            val why = if (started) "Register started but not submitted" else "Register not submitted"
            notReady += NotReadyLine(group.name, null, why)
            register.learners.filterValues { it.conflict }.keys.mapNotNull(byId::get).sortedWith(bySurname)
                .forEach { notReady += NotReadyLine(group.name, it, CONFLICT) }
            continue
        }
        // Today's members too, so that someone who was not on the submitted register is not silently left out.
        val everyone = register.learners.keys + group.members.filter { byId[it]?.active == true }
        val unknown = everyone.count { it !in byId }
        if (unknown > 0) notReady += NotReadyLine(group.name, null, "$unknown on this register are not in the learner list")
        val lines = mutableListOf<AbsenceLine>()
        for (learner in everyone.mapNotNull(byId::get).sortedWith(bySurname)) {
            when (val result = register.dailyResult(learner.id, unsettled)) {
                DailyResult.Present -> Unit
                is DailyResult.Absent -> {
                    val key = CapturedKey.Absence(date, learner.id, group.id, result.excused, result.reason).encode()
                    lines += AbsenceLine(
                        key, learner, result.excused, result.reason, key in captured,
                        presentIn(registers, learner.id, group),
                    )
                }
                is DailyResult.NotReady -> notReady += NotReadyLine(group.name, learner, result.why.words())
            }
        }
        classes += ClassAbsences(group.name, lines)
    }
    return AttendancePack(date, classes, notReady)
}

private fun presentIn(registers: List<Pair<Group, Register>>, learner: LearnerId, except: Group) = registers
    .filter { (group, register) ->
        val status = register.learners[learner]?.status
        group != except && (status == AttendanceStatus.PRESENT || status == AttendanceStatus.LATE)
    }
    .map { it.first.name }

private const val CONFLICT = "Teachers recorded different marks. Settle this under Conflicts first"

internal fun DailyResult.Why.words(): String = when (this) {
    DailyResult.Why.REGISTER_NOT_SUBMITTED -> "Register not submitted"
    DailyResult.Why.CONFLICTING_MARKS -> CONFLICT
    DailyResult.Why.MARK_NOT_STORED -> "A mark for this learner could not be stored. Look under Problems first"
    DailyResult.Why.NOT_ON_REGISTER -> "Was not on the register when it was submitted"
}
