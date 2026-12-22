package org.kena.hub.packs

import java.time.LocalDate
import java.time.ZoneId
import org.kena.core.DailyResult
import org.kena.core.EventId
import org.kena.core.Group
import org.kena.core.IncidentCode
import org.kena.core.IncidentState
import org.kena.core.Learner
import org.kena.core.MarkKey
import org.kena.core.Person
import org.kena.core.Register
import org.kena.core.SessionKey
import org.kena.core.TimedEvent
import org.kena.core.buildRegister
import org.kena.core.dailyResult

/** A ticked-off line that no longer matches the hub. [item] is what to remove once SA-SAMS has been fixed. */
data class FixLine(
    val item: String,
    val key: CapturedKey,
    val learner: Learner?,
    val className: String,
    val wasCaptured: String,
    val now: String,
)

/** A ticked-off line that cannot be checked at the moment, and why. */
data class UncheckedLine(val key: CapturedKey, val learner: Learner?, val className: String, val why: String)

data class CapturedCheck(val fixes: List<FixLine>, val unchecked: List<UncheckedLine>)

/**
 * Compares everything ever ticked off with the hub as it is now, however old, so that the clerk
 * never has to guess which dates to look at.
 */
fun checkCaptured(
    items: Collection<String>,
    learners: Collection<Learner>,
    groups: Collection<Group>,
    people: Collection<Person>,
    codes: Collection<IncidentCode>,
    zone: ZoneId,
    registerEvents: (LocalDate) -> Collection<TimedEvent>,
    incidentEvents: (LocalDate) -> Collection<TimedEvent>,
    unsettled: Set<MarkKey> = emptySet(),
): CapturedCheck {
    val byLearner = learners.associateBy { it.id }
    val byGroup = groups.associateBy { it.id }
    val classes = classNames(groups)
    val registerCache = mutableMapOf<LocalDate, Collection<TimedEvent>>()
    val registers = mutableMapOf<SessionKey, Register>() // Many lines share a register.
    val incidentCache = mutableMapOf<LocalDate, IncidentHistory>()
    val fixes = mutableListOf<FixLine>()
    val unchecked = mutableListOf<UncheckedLine>()

    for (item in items) {
        val key = CapturedKey.parse(item) ?: continue
        val learner = byLearner[key.learner]
        when (key) {
            is CapturedKey.Absence -> {
                val group = byGroup[key.group]
                val className = group?.name ?: classes[key.learner].orEmpty()
                val register = registers.getOrPut(SessionKey(key.group, key.date)) {
                    val events = registerCache.getOrPut(key.date) { registerEvents(key.date) }
                    buildRegister(SessionKey(key.group, key.date), group?.members.orEmpty(), events)
                }
                val was = absenceWords(key.excused, key.reason)
                fun fix(now: String) = fixes.add(FixLine(item, key, learner, className, was, now))
                when (val result = register.dailyResult(key.learner, unsettled)) {
                    DailyResult.Present -> fix("Present. Remove the absence")
                    is DailyResult.Absent ->
                        if (result.excused != key.excused || result.reason.orNull() != key.reason) {
                            fix(absenceWords(result.excused, result.reason))
                        }
                    is DailyResult.NotReady -> unchecked += UncheckedLine(key, learner, className, result.why.words())
                }
            }
            is CapturedKey.Incident -> {
                val history = incidentCache.getOrPut(key.date) {
                    val events = incidentEvents(key.date)
                    IncidentHistory(events, incidentLines(events, learners, groups, people, codes, emptySet(), zone))
                }
                val now = history.changeSince(key.event) ?: continue
                val was = incidentWords(key.code, key.points, key.note)
                fixes += FixLine(item, key, learner, classes[key.learner].orEmpty(), was, now)
            }
        }
    }
    val order = compareBy<FixLine> { it.key.date }.thenBy { it.className }.thenBy(nullsLast(bySurname)) { it.learner }
    return CapturedCheck(fixes.sortedWith(order), unchecked.sortedBy { it.key.date })
}

private class IncidentHistory(private val events: Collection<TimedEvent>, private val standing: List<IncidentLine>) {
    /** Null if the captured incident still stands as it was. */
    fun changeSince(captured: EventId): String? {
        standing.firstOrNull { it.eventId == captured }?.let { line ->
            return when (line.state) {
                IncidentState.CONFIRMED -> null
                IncidentState.WAITING_FOR_PRINCIPAL -> "Waiting for the principal. Take it out until it is accepted"
                IncidentState.REJECTED -> "Rejected by the principal. Remove it"
            }
        }
        if (events.none { it.event.id == captured }) return "No longer on the hub. Check with the teacher"
        val later = mutableSetOf(captured)
        for (timed in events.sorted()) if (timed.event.replaces in later) later += timed.event.id
        // A correction can be stored with an earlier time than its original, so look once more.
        for (timed in events) if (timed.event.replaces in later) later += timed.event.id
        val replacements = standing.filter { it.eventId in later }
        if (replacements.isEmpty()) return "Withdrawn. Remove it"
        return replacements.joinToString("; ") {
            val state = when (it.state) {
                IncidentState.CONFIRMED -> ""
                IncidentState.WAITING_FOR_PRINCIPAL -> " (waiting for the principal)"
                IncidentState.REJECTED -> " (rejected by the principal)"
            }
            "Corrected to ${incidentWords(it.code, it.points, it.note)}$state"
        }
    }
}

private fun String?.orNull() = this?.ifEmpty { null }

fun absenceWords(excused: Boolean, reason: String?): String =
    (if (excused) "Excused" else "Absent") + reason.orNull()?.let { ", reason: $it" }.orEmpty()

private fun incidentWords(code: String, points: Int, note: String?) =
    "$code, $points points" + note?.let { ", note: $it" }.orEmpty()
