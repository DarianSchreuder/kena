package org.kena.app.data

import androidx.room.withTransaction
import org.kena.core.AttendanceStatus
import org.kena.core.Event
import org.kena.core.LearnerId
import org.kena.core.Payload
import org.kena.core.SessionKey
import org.kena.core.current

sealed interface Marked {
    data class Saved(val status: AttendanceStatus) : Marked

    /** Nothing new was recorded. */
    data class Already(val status: AttendanceStatus) : Marked
}

/**
 * Marking a register. Each call reads what this person has recorded and writes in one transaction, so two
 * quick scans cannot record the same thing twice.
 */
class Registers(private val db: KenaDatabase, private val recorder: Recorder) {
    /** A scan says the learner is here, so it never changes someone already marked present or late. */
    suspend fun scan(session: SessionKey, learner: LearnerId, late: Boolean): Marked = change {
        val status = marksOf(session, learner).lastOrNull()?.second?.status
        if (status == AttendanceStatus.PRESENT || status == AttendanceStatus.LATE) {
            Marked.Already(status)
        } else {
            write(session, learner, if (late) AttendanceStatus.LATE else AttendanceStatus.PRESENT, null)
        }
    }

    /** What the teacher chose by hand. */
    suspend fun mark(session: SessionKey, learner: LearnerId, status: AttendanceStatus, reason: String?): Marked = change {
        write(session, learner, status, reason?.trim()?.takeIf { it.isNotEmpty() })
    }

    /** Takes back every mark this person still has for the learner in this register. */
    suspend fun withdraw(session: SessionKey, learner: LearnerId) = change {
        marksOf(session, learner).forEach { (event, _) ->
            recorder.write(Payload.Withdrawn("Marked by mistake"), event.id)
        }
    }

    /** Everyone on [members] and everyone marked is on the roster; those without a mark become absent. */
    suspend fun submit(session: SessionKey, members: Collection<LearnerId>) = change {
        val events = ownEvents(session)
        if (events.none { (it.payload as? Payload.Submitted)?.session == session }) {
            val marked = events.mapNotNull { (it.payload as? Payload.Attendance)?.takeIf { p -> p.session == session } }
            val roster = (members + marked.map { it.learner }).distinct()
            require(roster.isNotEmpty()) { "Nobody is on this register" }
            recorder.write(Payload.Submitted(session, roster))
        }
    }

    private suspend fun <T> change(block: suspend () -> T): T =
        db.withTransaction { block() }.also { recorder.sendSoon() }

    private suspend fun write(session: SessionKey, learner: LearnerId, status: AttendanceStatus, reason: String?): Marked {
        val current = marksOf(session, learner).lastOrNull()
        if (current != null && current.second.status == status && current.second.reason == reason) {
            return Marked.Already(status)
        }
        recorder.write(Payload.Attendance(session, learner, status, reason), current?.first?.id)
        return Marked.Saved(status)
    }

    private suspend fun ownEvents(session: SessionKey): List<Event> {
        val person = checkNotNull(db.hubLink().get()) { "Pair this phone with the hub first" }.personId
        return db.events().ofDate(person, session.date.toString()).map { it.timed() }.current().map { it.event }
    }

    private suspend fun marksOf(session: SessionKey, learner: LearnerId): List<Pair<Event, Payload.Attendance>> =
        ownEvents(session).mapNotNull { event ->
            (event.payload as? Payload.Attendance)
                ?.takeIf { it.session == session && it.learner == learner }
                ?.let { event to it }
        }
}
