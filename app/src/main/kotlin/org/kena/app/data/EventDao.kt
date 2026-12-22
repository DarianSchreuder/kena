package org.kena.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import org.kena.core.DeviceId
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.KenaJson
import org.kena.core.Payload
import org.kena.core.PersonId
import org.kena.core.SequenceRange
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

    /** What was made for the hub this phone is paired with and is not on it, in order. */
    @Query("SELECT $UNSENT WHERE syncState IN ('WAITING', 'SET_ASIDE') AND deviceId NOT IN ($ELSEWHERE) ORDER BY sequence")
    abstract suspend fun unsent(): List<Unsent>

    /** The same for events made for other hubs. */
    @Query("SELECT $UNSENT WHERE syncState IN ('WAITING', 'SET_ASIDE') AND deviceId IN ($ELSEWHERE) ORDER BY sequence")
    abstract suspend fun unsentElsewhere(): List<Unsent>

    @Query("SELECT * FROM event WHERE id IN (:ids) ORDER BY sequence")
    abstract suspend fun byIds(ids: Collection<String>): List<EventRow>

    /** Of one device: what neither the hub nor its clerk has. */
    @Query(
        "SELECT count(*) FROM event WHERE deviceId = :device " +
            "AND (syncState = 'WAITING' OR syncState = 'SET_ASIDE' AND refusal IS NULL)",
    )
    abstract suspend fun unsentCountOf(device: String): Int

    /** As [unsentCountOf], for when that hub's copies are of no use any more. */
    @Query("SELECT count(*) FROM event WHERE deviceId = :device AND syncState IN ('WAITING', 'SET_ASIDE')")
    abstract suspend fun notStoredCountOf(device: String): Int

    @Query("SELECT count(*) FROM event WHERE syncState != 'REFUSED' AND deviceId IN ($ELSEWHERE)")
    abstract suspend fun elsewhereCount(): Int

    /** Everything not made for the hub with this certificate, which is not the one the phone is paired with. */
    @Query(
        "SELECT count(*) FROM event WHERE syncState != 'REFUSED' " +
            "AND deviceId NOT IN (SELECT deviceId FROM other_hub_device WHERE hubPin = :hubPin)",
    )
    abstract suspend fun countNotFor(hubPin: String): Int

    @Query("SELECT count(*) FROM event WHERE syncState = 'STORED' AND deviceId IN ($ELSEWHERE)")
    abstract suspend fun handedOverCount(): Int

    /** All that was made for other hubs has to be handed over (again). What another hub had a copy of does not count here. */
    @Query("UPDATE event SET syncState = 'WAITING', refusal = NULL WHERE syncState IN ('STORED', 'SET_ASIDE') AND deviceId IN ($ELSEWHERE)")
    abstract suspend fun recallElsewhere()

    @Query("SELECT count(*) FROM event WHERE syncState = 'WAITING' AND deviceId NOT IN ($ELSEWHERE)")
    abstract fun watchWaitingCount(): Flow<Int>

    @Query("SELECT count(*) FROM event WHERE syncState IN ('WAITING', 'SET_ASIDE') AND deviceId IN ($ELSEWHERE)")
    abstract fun watchWaitingElsewhere(): Flow<Int>

    @Query("SELECT * FROM event WHERE syncState = 'SET_ASIDE' AND deviceId NOT IN ($ELSEWHERE) ORDER BY sequence DESC")
    abstract fun watchSetAside(): Flow<List<EventRow>>

    /** The teacher asks for another try. */
    @Query("UPDATE event SET syncState = 'WAITING', refusal = NULL, tries = 0, triedMillis = NULL WHERE syncState = 'SET_ASIDE'")
    abstract suspend fun wakeAll()

    /** The hub failed on this event alone. Only [setAside] takes it out of the queue. */
    @Query(
        "UPDATE event SET tries = :tries, triedMillis = :hubTime, " +
            "syncState = CASE WHEN :setAside THEN 'SET_ASIDE' ELSE syncState END WHERE id = :id AND syncState IN ('WAITING', 'SET_ASIDE')",
    )
    abstract suspend fun noteFailure(id: String, tries: Int, hubTime: Long, setAside: Boolean)

    @Query("SELECT * FROM event WHERE syncState = 'REFUSED' ORDER BY sequence DESC")
    abstract fun watchRefused(): Flow<List<EventRow>>

    /**
     * One person's register events for [date], plus everything that replaces something, because a withdrawal
     * carries no date of its own. Refused events are left out: the hub does not have them.
     */
    @Query(
        "SELECT * FROM event WHERE personId = :person AND syncState != 'REFUSED' " +
            "AND (sessionDate = :date OR replaces IS NOT NULL)",
    )
    abstract suspend fun ofDate(person: String, date: String): List<EventRow>

    @Query(
        "SELECT * FROM event WHERE personId = :person AND syncState != 'REFUSED' " +
            "AND (sessionDate = :date OR replaces IS NOT NULL)",
    )
    abstract fun watchDate(person: String, date: String): Flow<List<EventRow>>

    /** As [ofDate], for one learner's history. */
    @Query(
        "SELECT * FROM event WHERE personId = :person AND syncState != 'REFUSED' " +
            "AND (learnerId = :learner OR replaces IS NOT NULL)",
    )
    abstract fun watchLearner(person: String, learner: String): Flow<List<EventRow>>

    @Query(
        "UPDATE event SET syncState = 'WAITING' WHERE syncState = 'STORED' AND deviceId = :device " +
            "AND sequence > :after AND sequence < :before",
    )
    protected abstract suspend fun sendAgain(device: String, after: Long, before: Long)

    @Query(
        "UPDATE event SET syncState = 'WAITING', refusal = NULL WHERE syncState = 'SET_ASIDE' AND deviceId = :device " +
            "AND sequence BETWEEN :first AND :last",
    )
    protected abstract suspend fun wake(device: String, first: Long, last: Long)

    /**
     * [held] is exactly what the hub has of [device]. Whatever it lost, for example by being restored, waits
     * again. An event that was set aside and is on the hub after all is sent once more, to have it confirmed.
     */
    @Transaction
    open suspend fun applyHeld(device: String, held: List<SequenceRange>) {
        var after = 0L
        for (range in held.sortedBy { it.first }) {
            if (range.first > after + 1) sendAgain(device, after, range.first)
            wake(device, range.first, range.last)
            after = maxOf(after, range.last)
        }
        sendAgain(device, after, Long.MAX_VALUE)
    }

    @Query("UPDATE event SET syncState = 'STORED', refusal = NULL WHERE id = :id")
    protected abstract suspend fun markStored(id: String)

    @Query(
        "UPDATE event SET syncState = 'REFUSED', refusal = :reason WHERE id = :id AND syncState IN ('WAITING', 'SET_ASIDE')",
    )
    protected abstract suspend fun markRefused(id: String, reason: String)

    @Query(
        "UPDATE event SET syncState = 'SET_ASIDE', refusal = '$HUB_HAS_COPY', tries = tries + 1, triedMillis = :hubTime " +
            "WHERE id = :id AND syncState IN ('WAITING', 'SET_ASIDE')",
    )
    protected abstract suspend fun markFailed(id: String, hubTime: Long)

    /** [sent] are the IDs in upload order. An event the reply does not mention stays waiting. */
    @Transaction
    open suspend fun applyReply(sent: List<String>, reply: UploadReply) {
        reply.stored.forEach { if (it.value in sent) markStored(it.value) }
        reply.refused.forEach { refusal -> sent.getOrNull(refusal.index)?.let { markRefused(it, refusal.reason.name) } }
        reply.failed.forEach { failure -> sent.getOrNull(failure.index)?.let { markFailed(it, reply.hubTimeMillis) } }
    }

    private companion object {
        const val ELSEWHERE = "SELECT deviceId FROM other_hub_device"
        const val UNSENT =
            "id, replaces, learnerId, groupId, sessionDate, period, syncState, refusal, tries, triedMillis FROM event"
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
