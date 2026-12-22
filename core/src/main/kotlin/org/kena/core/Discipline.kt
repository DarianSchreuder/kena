package org.kena.core

enum class IncidentState { CONFIRMED, WAITING_FOR_PRINCIPAL, REJECTED }

data class IncidentResult(val event: TimedEvent, val incident: Payload.Incident, val state: IncidentState)

/**
 * Incidents that still stand. A review applies to one exact version: if a level 5 incident is corrected
 * after it was accepted, it waits for the principal again.
 *
 * [schoolLevel] is the level in the hub's own list. The higher level wins, so an outdated phone cannot
 * skip the principal.
 */
fun buildIncidents(
    events: Collection<TimedEvent>,
    roleOf: (PersonId) -> Role?,
    schoolLevel: (code: String) -> Int?,
): List<IncidentResult> {
    val current = events.current()
    val reviews = current
        .filter { roleOf(it.event.person)?.mayConfirmLevel5 == true }
        .mapNotNull { it.event.payload as? Payload.IncidentReview }
        .associate { it.incident to it.accepted } // Sorted by time, so the latest review wins.

    return current.mapNotNull { timed ->
        val incident = timed.event.payload as? Payload.Incident ?: return@mapNotNull null
        val level = maxOf(incident.level ?: 0, schoolLevel(incident.code) ?: 0)
        val state = when {
            level < 5 || reviews[timed.event.id] == true -> IncidentState.CONFIRMED
            reviews[timed.event.id] == false -> IncidentState.REJECTED
            else -> IncidentState.WAITING_FOR_PRINCIPAL
        }
        IncidentResult(timed, incident, state)
    }
}
