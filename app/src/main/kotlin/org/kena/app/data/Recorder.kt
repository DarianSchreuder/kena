package org.kena.app.data

import androidx.room.withTransaction
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.LinkedCard
import org.kena.core.Payload

/**
 * The only way the app records something. Card and group changes also show on this phone at once, in the
 * same transaction as the event; the hub has the last word at the next download.
 */
class Recorder(
    private val db: KenaDatabase,
    private val now: () -> Long,
    /** Called after something was saved, to send it soon. */
    private val onRecorded: () -> Unit,
) {
    suspend fun record(payload: Payload, replaces: EventId? = null): Event =
        write(payload, replaces).also { sendSoon() }

    /** For callers that decide and write inside their own transaction; they call [sendSoon] afterwards. */
    suspend fun write(payload: Payload, replaces: EventId? = null): Event = db.withTransaction {
        val event = db.events().record(payload, now(), replaces)
        when (payload) {
            is Payload.CardLinked -> payload.cards.forEach { db.saveCard(LinkedCard(it, payload.learner)) }
            is Payload.CardBlocked -> db.school().blockCard(payload.card.text)
            is Payload.GroupSaved -> db.replaceGroup(subjectGroup(payload))
            else -> Unit
        }
        event
    }

    fun sendSoon() = onRecorded()
}
