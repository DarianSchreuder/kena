package org.kena.hub.packs

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.Group
import org.kena.core.IncidentCode
import org.kena.core.IncidentState
import org.kena.core.Learner
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.TimedEvent
import org.kena.core.buildIncidents

/** [teacher] is who first reported it; [date] is when. A later correction changes neither. */
data class IncidentLine(
    val key: String,
    val eventId: EventId,
    val date: LocalDate,
    val learner: Learner?,
    val className: String,
    val code: String,
    val description: String,
    val level: Int?,
    val points: Int,
    val teacher: String,
    val note: String?,
    val state: IncidentState,
    val captured: Boolean,
)

/**
 * [lines] is for the clerk. [byPrincipal] holds confirmed level 5 incidents, which only the principal may
 * capture. Level 5 incidents that are waiting or rejected are only counted in [waiting] and [rejected].
 */
data class IncidentPack(
    val from: LocalDate,
    val to: LocalDate,
    val lines: List<IncidentLine>,
    val byPrincipal: List<IncidentLine>,
    val waiting: Int,
    val rejected: Int,
)

/** The event that each correction goes back to. */
internal fun originals(events: Collection<TimedEvent>): (EventId) -> TimedEvent? {
    val byId = events.associateBy { it.event.id }
    return { id ->
        var found = byId[id]
        val seen = mutableSetOf<EventId>()
        while (found != null && seen.add(found.event.id)) {
            found = found.event.replaces?.let(byId::get) ?: break
        }
        found
    }
}

/**
 * Every incident that stands, with what the pages and packs show about it, whatever its state.
 * [events] must include each incident's history, as `incidentEvents` gives it.
 */
fun incidentLines(
    events: Collection<TimedEvent>,
    learners: Collection<Learner>,
    groups: Collection<Group>,
    people: Collection<Person>,
    codes: Collection<IncidentCode>,
    captured: Set<String>,
    zone: ZoneId,
): List<IncidentLine> {
    val byPerson = people.associateBy(Person::id)
    val byCode = codes.associateBy { it.code }
    val byLearner = learners.associateBy { it.id }
    val classes = classNames(groups)
    val original = originals(events)
    return buildIncidents(events, { id: PersonId -> byPerson[id]?.role }, { byCode[it]?.level }).map { result ->
        val first: TimedEvent = original(result.event.event.id) ?: result.event
        val start: Event = first.event
        val incident = result.incident
        val date = Instant.ofEpochMilli(first.hubTimeMillis).atZone(zone).toLocalDate()
        val key = CapturedKey.Incident(
            result.event.event.id, date, incident.learner, incident.code, incident.points, incident.note,
        ).encode()
        IncidentLine(
            key = key,
            eventId = result.event.event.id,
            date = date,
            learner = byLearner[incident.learner],
            className = classes[incident.learner].orEmpty(),
            code = incident.code,
            description = byCode[incident.code]?.description ?: "Unknown code",
            level = maxOf(incident.level ?: 0, byCode[incident.code]?.level ?: 0).takeIf { it > 0 },
            points = incident.points,
            teacher = byPerson[start.person]?.name ?: "Unknown person",
            note = incident.note,
            state = result.state,
            captured = key in captured,
        )
    }
}

fun buildIncidentPack(
    from: LocalDate,
    to: LocalDate,
    events: Collection<TimedEvent>,
    learners: Collection<Learner>,
    groups: Collection<Group>,
    people: Collection<Person>,
    codes: Collection<IncidentCode>,
    captured: Set<String>,
    zone: ZoneId,
): IncidentPack {
    val classOrder = registerClasses(groups, learners).map { it.name }.withIndex().associate { it.value to it.index }
    val all = incidentLines(events, learners, groups, people, codes, captured, zone)
        .filter { it.date in from..to }
        .sortedWith(
            compareBy<IncidentLine> { classOrder[it.className] ?: Int.MAX_VALUE }
                .thenBy(nullsLast(bySurname)) { it.learner }
                .thenBy { it.date },
        )
    val (confirmed, others) = all.partition { it.state == IncidentState.CONFIRMED }
    val (principals, clerks) = confirmed.partition { it.level == 5 }
    return IncidentPack(
        from, to, clerks, principals,
        waiting = others.count { it.state == IncidentState.WAITING_FOR_PRINCIPAL },
        rejected = others.count { it.state == IncidentState.REJECTED },
    )
}
