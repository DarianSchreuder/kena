package org.kena.app.data

import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.IncidentCode
import org.kena.core.Payload
import org.kena.core.Person
import org.kena.core.mayReplace

/**
 * Whether [author] may replace [original] with [payload], by core's rule, so the hub will not refuse it.
 */
fun allowedToReplace(original: Event, payload: Payload, author: Person, codes: Collection<IncidentCode>): Boolean {
    val replacement = original.copy(id = EventId.random(), payload = payload, replaces = original.id)
    return mayReplace(original, replacement, author) { code -> codes.find { it.code == code }?.level }
}
