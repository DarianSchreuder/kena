package org.kena.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.serialization.encodeToString
import org.kena.core.DeviceId
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.KenaJson
import org.kena.core.Payload
import org.kena.core.PersonId
import org.kena.core.SessionKey
import org.kena.core.UploadReply

@Dao
abstract class EventDao {
    @Insert
    protected abstract suspend fun insert(row: EventRow)

    @Query("SELECT coalesce(max(sequence), 0) + 1 FROM event")
    protected abstract suspend fun nextSequence(): Long

    @Query("SELECT * FROM hub_link WHERE id = 1")
    protected abstract suspend fun link(): HubLinkRow?

    /** Saves one action. The sequence number and the row are written together, so numbers have no gaps. */
    @Transaction
    open suspend fun record(payload: Payload, nowMillis: Long, replaces: EventId? = null): Event {
        val link = checkNotNull(link()) { "Pair this phone with the hub first" }
        val event = Event(
            id = EventId.random(),
            device = DeviceId(link.deviceId),
            person = PersonId(link.personId),
            sequence = nextSequence(),
            phoneTimeMillis = nowMillis,
            clockOffsetMillis = link.clockOffsetMillis,
            payload = payload,
            replaces = replaces,
        )
        val session = payload.session()
        insert(
            EventRow(
                id = event.id.value,
                deviceId = link.deviceId,
                personId = link.personId,
                sequence = event.sequence,
                phoneTimeMillis = event.phoneTimeMillis,
                clockOffsetMillis = event.clockOffsetMillis,
                replaces = replaces?.value,
                learnerId = payload.learner(),
                groupId = session?.group?.value,
                sessionDate = session?.date?.toString(),
                period = session?.period,
                json = KenaJson.encodeToString(event),
            ),
        )
        return event
    }

    @Query("SELECT * FROM event WHERE syncState = 'WAITING' ORDER BY sequence LIMIT :limit")
    abstract suspend fun waiting(limit: Int): List<EventRow>

    @Query("SELECT count(*) FROM event WHERE syncState = 'WAITING'")
    abstract suspend fun waitingCount(): Int

    @Query("SELECT * FROM event WHERE syncState = 'REFUSED' ORDER BY sequence")
    abstract suspend fun refused(): List<EventRow>

    @Query("UPDATE event SET syncState = 'STORED', refusal = NULL WHERE id = :id")
    protected abstract suspend fun markStored(id: String)

    @Query("UPDATE event SET syncState = 'REFUSED', refusal = :reason WHERE id = :id AND syncState = 'WAITING'")
    protected abstract suspend fun markRefused(id: String, reason: String)

    /** [sent] are the IDs in upload order. An event the reply does not mention stays waiting. */
    @Transaction
    open suspend fun applyReply(sent: List<String>, reply: UploadReply) {
        reply.stored.forEach { if (it.value in sent) markStored(it.value) }
        reply.refused.forEach { refusal -> sent.getOrNull(refusal.index)?.let { markRefused(it, refusal.reason.name) } }
    }
}

private fun Payload.session(): SessionKey? = when (this) {
    is Payload.Attendance -> session
    is Payload.Submitted -> session
    else -> null
}

private fun Payload.learner(): String? = when (this) {
    is Payload.Attendance -> learner.value
    is Payload.Incident -> learner.value
    is Payload.CardLinked -> learner.value
    else -> null
}
