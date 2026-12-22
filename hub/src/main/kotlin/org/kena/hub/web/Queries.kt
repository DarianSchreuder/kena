package org.kena.hub.web

import java.time.LocalDate
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.Group
import org.kena.core.GroupId
import org.kena.core.LearnerId
import org.kena.core.Payload
import org.kena.core.PersonId
import org.kena.core.Register
import org.kena.core.SessionKey
import org.kena.core.TimedEvent
import org.kena.core.buildRegister
import org.kena.core.current
import org.kena.hub.packs.CapturedCheck
import org.kena.hub.packs.IncidentLine
import org.kena.hub.packs.checkCaptured
import org.kena.hub.packs.incidentLines

/** Wide enough to mean every record the hub holds. */
internal val FIRST_DATE: LocalDate = LocalDate.of(2000, 1, 1)
internal val LAST_DATE: LocalDate = LocalDate.of(2999, 12, 31)

internal fun Context.incidents(from: LocalDate = FIRST_DATE, to: LocalDate = LAST_DATE): List<IncidentLine> =
    incidentLines(
        data.incidentEvents(from, to), data.learners(), data.groups(), data.people(), data.codes(),
        data.captured().mapTo(mutableSetOf()) { it.item }, data.zone,
    )

internal fun Context.checkAllCaptured(): CapturedCheck = checkCaptured(
    data.captured().map { it.item }, data.learners(), data.groups(), data.people(), data.codes(), data.zone,
    registerEvents = { data.registerEvents(it, it) },
    incidentEvents = { data.incidentEvents(it, it) },
    unsettled = data.unsettledMarks(FIRST_DATE, LAST_DATE),
)

/** Each session's marks, submissions and corrections, so that one register can be worked out from only its own. */
internal fun bySession(events: Collection<TimedEvent>): Map<SessionKey, List<TimedEvent>> {
    val byId = events.associateBy { it.event.id }
    fun session(event: Event): SessionKey? {
        val seen = mutableSetOf<EventId>()
        var next: Event? = event
        while (next != null && seen.add(next.id)) {
            when (val payload = next.payload) {
                is Payload.Attendance -> return payload.session
                is Payload.Submitted -> return payload.session
                else -> next = next.replaces?.let(byId::get)?.event
            }
        }
        return null
    }
    val result = mutableMapOf<SessionKey, MutableList<TimedEvent>>()
    for (timed in events) session(timed.event)?.let { result.getOrPut(it, ::mutableListOf).add(timed) }
    return result
}

internal fun register(session: SessionKey, group: Group?, events: Collection<TimedEvent>): Register =
    buildRegister(session, group?.members.orEmpty(), events)

/** The marks of one learner that still stand in one session, oldest first. */
internal fun marks(session: SessionKey, learner: LearnerId, events: Collection<TimedEvent>): List<TimedEvent> =
    events.current().filter {
        val payload = it.event.payload
        payload is Payload.Attendance && payload.session == session && payload.learner == learner
    }

internal data class Conflict(val session: SessionKey, val group: Group?, val learner: LearnerId, val marks: List<TimedEvent>)

internal fun Context.conflicts(): List<Conflict> {
    val groups: Map<GroupId, Group> = data.groups().associateBy { it.id }
    val sessions = data.datesMarkedByDifferentPeople().flatMap { bySession(data.registerEvents(it, it)).entries }
    return sessions.flatMap { (session, events) ->
        register(session, groups[session.group], events).learners.filterValues { it.conflict }.keys.map {
            Conflict(session, groups[session.group], it, marks(session, it, events))
        }
    }.sortedWith(compareBy<Conflict> { it.session.date }.thenBy { it.group?.name }.thenBy { it.learner.value })
}

/**
 * Settles a conflict by having [by] replace another person's mark with what really happened. Only that makes
 * `buildRegister` set the other marks aside. A phone with a fast clock can leave a mark that counts as later,
 * so this repeats until the register shows the chosen status without a conflict.
 */
internal fun Context.settle(by: PersonId, choice: Payload.Attendance) {
    val session = choice.session
    val group = data.groups().firstOrNull { it.id == session.group }
    var events = data.registerEvents(session.date, session.date)
    fun entry() = register(session, group, events).learners[choice.learner]
    if (entry()?.conflict != true) refuse("There is no conflict to settle here any more.")
    while (entry()?.let { it.conflict || it.status != choice.status } == true) {
        val other = marks(session, choice.learner, events).lastOrNull { it.event.person != by }
            ?: refuse("This conflict could not be settled here.")
        data.record(by, choice, other.event.id)
        events = data.registerEvents(session.date, session.date)
    }
}
