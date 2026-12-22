package org.kena.hub.data

import java.sql.SQLException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.kena.core.Clock
import org.kena.core.DeviceId
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.KenaJson
import org.kena.core.Failure
import org.kena.core.LearnerId
import org.kena.core.MAX_EVENTS_PER_UPLOAD
import org.kena.core.MarkKey
import org.kena.core.Payload
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.Received
import org.kena.core.Refusal
import org.kena.core.RefusalReason
import org.kena.core.SequenceRange
import org.kena.core.SessionKey
import org.kena.core.TimedEvent
import org.kena.core.UploadReply
import org.kena.core.UploadRequest
import org.kena.core.mayReplace
import org.kena.core.receive
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException

/** Stores events, from phones and from the hub's own pages, and answers questions about them. */
internal class EventLog(
    private val db: Db,
    private val accounts: Accounts,
    private val records: Records,
    private val effects: Effects,
    private val zone: ZoneId,
    private val now: () -> Long,
) {
    private sealed interface Outcome {
        data class Stored(val id: EventId) : Outcome
        data class Refused(val refusal: Refusal) : Outcome
    }

    /** Returns only after the transaction is committed. A database failure throws, so nothing is confirmed. */
    fun upload(device: DeviceId, person: Person, request: UploadRequest): UploadReply {
        require(request.events.size <= MAX_EVENTS_PER_UPLOAD) { "Too many events" }
        val stored = mutableListOf<EventId>()
        val refused = mutableListOf<Refusal>()
        val failed = mutableListOf<Failure>()
        db.write {
            val offset = Clock.offset(now(), request.sentAtMillis)
            val open = openFailures(device)
            request.events.forEachIndexed { index, raw ->
                val id = raw.text("id")
                fun fail(error: String) {
                    // If even this cannot be written, the hub is in trouble and not the event: nothing is confirmed.
                    db.savepoint { keepFailed(device, id, error, offset, raw) }
                    id?.let(open::add)
                    failed += Failure(index, id?.let(::EventId))
                }
                // A correction of an event that failed must wait with it, or it would be refused for good.
                if (raw.text("replaces") in open) return@forEachIndexed fail(WAITS)
                try {
                    when (val outcome = db.savepoint { take(index, raw, device, person, offset) }) {
                        is Outcome.Stored -> stored += outcome.id
                        is Outcome.Refused -> {
                            db.savepoint { keepRefused(device, outcome.refusal.reason, raw) }
                            refused += outcome.refusal
                        }
                    }
                    if (id != null && open.remove(id)) closeFailure(device, id)
                } catch (e: Throwable) {
                    if (!concernsOneEvent(e)) throw e
                    // Only the type is logged: no learner data.
                    System.err.println("An uploaded event could not be stored: ${e.javaClass.simpleName}")
                    fail(e.javaClass.simpleName)
                }
            }
        }
        return UploadReply(stored, refused, now(), failed)
    }

    /** IDs of this phone's events that the hub holds a copy of but could not store. */
    private fun openFailures(device: DeviceId): MutableSet<String> = db.query(
        "SELECT event_id FROM failed_event WHERE device_id = ? AND closed_millis IS NULL AND event_id IS NOT NULL",
        device.value,
    ) { it.getString(1) }.toMutableSet()

    private fun keepFailed(device: DeviceId, id: String?, error: String, offset: Long, raw: JsonObject) {
        db.update(
            "INSERT INTO failed_event (device_id, event_id, error, offset_millis, first_millis, last_millis, json) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (device_id, json) DO UPDATE SET " +
                "error = excluded.error, last_millis = excluded.last_millis, tries = tries + 1, closed_millis = NULL",
            device.value, id, error, offset, now(), now(), raw.toString(),
        )
    }

    private fun closeFailure(device: DeviceId, id: String) {
        db.update(
            "UPDATE failed_event SET closed_millis = ? WHERE device_id = ? AND event_id = ? AND closed_millis IS NULL",
            now(), device.value, id,
        )
    }

    fun failedEvents(includeResolved: Boolean): List<FailedEvent> = db.query(
        "SELECT id, device_id, error, first_millis, last_millis, tries, json, resolved_millis IS NOT NULL " +
            "FROM failed_event WHERE closed_millis IS NULL AND (? OR resolved_millis IS NULL) ORDER BY id",
        includeResolved,
    ) {
        FailedEvent(
            it.getLong(1), DeviceId(it.getString(2)), it.getString(3), it.getLong(4), it.getLong(5), it.getInt(6),
            it.getString(7), it.getBoolean(8),
        )
    }

    fun resolveFailed(id: Long, by: PersonId) = resolve("failed_event", id, by)

    /** The phone learns that its event is stored from [sequences] and by sending it once more. */
    fun retryFailed(id: Long?): Int = db.write {
        data class Row(val id: Long, val device: DeviceId, val offset: Long, val raw: JsonObject)
        val rows = db.query(
            "SELECT id, device_id, offset_millis, json FROM failed_event WHERE closed_millis IS NULL " +
                "AND (id = ?1 OR ?1 IS NULL AND resolved_millis IS NULL) " +
                "ORDER BY id",
            id,
        ) { Row(it.getLong(1), DeviceId(it.getString(2)), it.getLong(3), KenaJson.decodeFromString(it.getString(4))) }
        rows.count { row ->
            val event = row.raw.text("id")
            fun failAgain(error: String) = db.savepoint { keepFailed(row.device, event, error, row.offset, row.raw) }
            if (row.raw.text("replaces") in openFailures(row.device)) {
                failAgain(WAITS)
                return@count false
            }
            try {
                val person = accounts.requirePerson(checkNotNull(personOf(row.device)))
                val outcome = db.savepoint { take(0, row.raw, row.device, person, row.offset) }
                if (outcome is Outcome.Refused) {
                    db.savepoint { keepRefused(row.device, outcome.refusal.reason, row.raw) }
                }
                db.update("UPDATE failed_event SET closed_millis = ? WHERE id = ?", now(), row.id)
                outcome is Outcome.Stored
            } catch (e: Throwable) {
                if (!concernsOneEvent(e)) throw e
                failAgain(e.javaClass.simpleName)
                false
            }
        }
    }

    private fun personOf(device: DeviceId): PersonId? =
        db.first("SELECT person_id FROM device WHERE id = ?", device.value) { PersonId(it.getString(1)) }

    fun unsettledMarks(from: LocalDate, to: LocalDate): Set<MarkKey> = db.query(
        "SELECT json FROM refused_event WHERE resolved_millis IS NULL UNION ALL " +
            "SELECT json FROM failed_event WHERE closed_millis IS NULL AND resolved_millis IS NULL",
    ) { markIn(it.getString(1)) }.filterNotNullTo(mutableSetOf()).filterTo(mutableSetOf()) { it.session.date in from..to }

    /** Reads only what is needed, because the rest of the event may be what is wrong with it. */
    private fun markIn(json: String): MarkKey? = runCatching {
        val payload = KenaJson.decodeFromString<JsonObject>(json).getValue("payload").jsonObject
        val learner = payload.text("learner")?.takeIf { payload.text("type") == "attendance" } ?: return null
        MarkKey(KenaJson.decodeFromJsonElement<SessionKey>(payload.getValue("session")), LearnerId(learner))
    }.getOrNull()

    /** Stores one event handed over from a lost hub. Null if it is stored, or else why not. */
    fun takeCarried(event: Event, device: DeviceId, person: Person, offset: Long): String? {
        val raw = KenaJson.encodeToJsonElement(event).jsonObject
        return try {
            when (val outcome = db.savepoint { take(0, raw, device, person, offset) }) {
                is Outcome.Stored -> null
                is Outcome.Refused -> "The hub's rules do not allow it (${outcome.refusal.reason.name})"
            }
        } catch (e: Throwable) {
            if (!concernsOneEvent(e)) throw e
            "The hub could not store it (${e.javaClass.simpleName})"
        }
    }

    /** Consecutive numbers are given as one range, so the answer is short however many events there are. */
    fun sequences(device: DeviceId): List<SequenceRange> = db.query(
        "SELECT min(sequence), max(sequence) FROM (SELECT sequence, " +
            "sequence - row_number() OVER (ORDER BY sequence) AS block FROM event WHERE device_id = ?) " +
            "GROUP BY block ORDER BY 1",
        device.value,
    ) { SequenceRange(it.getLong(1), it.getLong(2)) }

    private fun concernsOneEvent(e: Throwable): Boolean = when (e) {
        is SQLiteException -> e.resultCode.code and 0xFF == SQLiteErrorCode.SQLITE_CONSTRAINT.code
        is SQLException -> false
        else -> e is Exception || e is StackOverflowError
    }

    fun keepRefused(device: DeviceId, reason: RefusalReason, raw: JsonObject) {
        db.update(
            "INSERT INTO refused_event (device_id, reason, received_millis, json) VALUES (?, ?, ?, ?) " +
                "ON CONFLICT (device_id, json) DO NOTHING",
            device.value, reason.name, now(), raw.toString(),
        )
    }

    private fun take(index: Int, raw: JsonObject, device: DeviceId, person: Person, offset: Long): Outcome {
        val event = when (val received = receive(index, raw, device, person)) {
            is Received.Readable -> received.event
            is Received.Refused -> {
                // A repeat of something already stored stays stored, even if the person's role changed since.
                val repeat = runCatching { KenaJson.decodeFromJsonElement<Event>(raw) }.getOrNull()
                if (repeat != null && repeat.device == device && find(repeat.id) == repeat) return Outcome.Stored(repeat.id)
                return Outcome.Refused(received.refusal)
            }
        }
        fun refuse(reason: RefusalReason) = Outcome.Refused(Refusal(index, event.id, reason))

        find(event.id)?.let { return if (it == event) Outcome.Stored(event.id) else refuse(RefusalReason.ID_REUSED) }
        if (db.exists("SELECT 1 FROM event WHERE device_id = ? AND sequence = ?", device.value, event.sequence)) {
            return refuse(RefusalReason.SEQUENCE_REUSED)
        }
        event.replaces?.let { replaced ->
            val original = find(replaced) ?: return refuse(RefusalReason.INVALID)
            if (!mayReplace(original, event, person, records::levelOf)) return refuse(RefusalReason.NOT_ALLOWED)
        }
        val timed = Clock.toHubTime(event, offset)
        insert(timed, raw)
        effects.apply(timed)
        return Outcome.Stored(event.id)
    }

    fun find(id: EventId): Event? =
        db.first("SELECT json FROM event WHERE id = ?", id.value) { KenaJson.decodeFromString<Event>(it.getString(1)) }

    /** The search columns. Withdrawals and reviews take them from the event they are about. */
    private data class About(val learner: String?, val group: String?, val date: String?, val period: Int?)

    private fun about(event: Event): About {
        fun session(s: SessionKey, learner: String?) = About(learner, s.group.value, s.date.toString(), s.period)
        fun copied(from: EventId?): About = from?.let {
            db.first("SELECT learner_id, group_id, session_date, period FROM event WHERE id = ?", it.value) { row ->
                val period = row.getInt(4).takeUnless { _ -> row.wasNull() }
                About(row.getString(1), row.getString(2), row.getString(3), period)
            }
        } ?: About(null, null, null, null)
        return when (val p = event.payload) {
            is Payload.Attendance -> session(p.session, p.learner.value)
            is Payload.Submitted -> session(p.session, null)
            is Payload.Incident -> About(p.learner.value, null, null, null)
            is Payload.CardLinked -> About(p.learner.value, null, null, null)
            is Payload.GroupSaved -> About(null, p.group.value, null, null)
            is Payload.CardBlocked -> About(null, null, null, null)
            is Payload.IncidentReview -> copied(p.incident)
            is Payload.Withdrawn -> copied(event.replaces)
        }
    }

    private fun insert(timed: TimedEvent, raw: JsonObject) {
        val event = timed.event
        val about = about(event)
        db.update(
            "INSERT INTO event (id, device_id, sequence, person_id, type, hub_time_millis, time_uncertain, " +
                "received_millis, replaces, learner_id, group_id, session_date, period, json) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            event.id.value, event.device.value, event.sequence, event.person.value, typeOf(event.payload),
            timed.hubTimeMillis, timed.timeUncertain, now(), event.replaces?.value, about.learner, about.group,
            about.date, about.period, raw.toString(),
        )
    }

    private fun typeOf(payload: Payload): String = when (payload) {
        is Payload.Attendance -> "attendance"
        is Payload.Submitted -> "submitted"
        is Payload.Incident -> "incident"
        is Payload.IncidentReview -> "incidentReview"
        is Payload.CardLinked -> "cardLinked"
        is Payload.CardBlocked -> "cardBlocked"
        is Payload.GroupSaved -> "groupSaved"
        is Payload.Withdrawn -> "withdrawn"
    }

    /** The hub's own pages record through the same checks, from a device that no phone can use. */
    fun record(by: PersonId, payload: Payload, replaces: EventId?): Event = db.write {
        val person = accounts.requireActivePerson(by)
        val device = DeviceId("hub-${by.value}")
        db.update(
            "INSERT INTO device (id, person_id, name, token_hash, paired_at_millis, revoked) VALUES (?, ?, 'Hub', ?, ?, 1) " +
                "ON CONFLICT (id) DO NOTHING",
            device.value, by.value, "none:${device.value}", now(),
        )
        val sequence = lastSequence(device) + 1
        val event = Event(EventId.random(), device, by, sequence, now(), 0, payload, replaces)
        val raw = KenaJson.encodeToJsonElement(event).jsonObject
        when (val outcome = take(0, raw, device, person, offset = 0)) {
            is Outcome.Stored -> event
            is Outcome.Refused -> throw HubDataException(
                if (outcome.refusal.reason == RefusalReason.NOT_ALLOWED) {
                    "You are not allowed to make this change."
                } else {
                    "This could not be recorded. Some of the information is missing or no longer matches."
                },
            )
        }
    }

    fun lastSequence(device: DeviceId): Long =
        db.first("SELECT coalesce(max(sequence), 0) FROM event WHERE device_id = ?", device.value) { it.getLong(1) } ?: 0

    private val columns = "json, hub_time_millis, time_uncertain"

    private fun timed(row: java.sql.ResultSet) =
        TimedEvent(KenaJson.decodeFromString<Event>(row.getString(1)), row.getLong(2), row.getBoolean(3))

    fun registerEvents(from: LocalDate, to: LocalDate, learner: LearnerId?): List<TimedEvent> = db.read {
        db.query(
            "WITH RECURSIVE chain(id) AS (" +
                "SELECT id FROM event WHERE session_date BETWEEN ?1 AND ?2 AND type IN ('attendance', 'submitted') " +
                "AND (?3 IS NULL OR learner_id IS NULL OR learner_id = ?3) " +
                "UNION SELECT event.id FROM event JOIN chain ON event.replaces = chain.id) " +
                "SELECT $columns FROM event WHERE id IN (SELECT id FROM chain)",
            from.toString(), to.toString(), learner?.value, row = ::timed,
        ).sorted()
    }

    fun datesMarkedByDifferentPeople(): List<LocalDate> = db.query(
        "SELECT DISTINCT session_date FROM (SELECT session_date FROM event WHERE type = 'attendance' " +
            "GROUP BY session_date, group_id, period, learner_id HAVING min(person_id) <> max(person_id)) ORDER BY 1",
    ) { LocalDate.parse(it.getString(1)) }

    fun incidentEvents(from: LocalDate, to: LocalDate): List<TimedEvent> = db.read {
        fun startOf(date: LocalDate): Long = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val waiting = ArrayDeque(
            db.query(
                "SELECT id FROM event WHERE type = 'incident' AND replaces IS NULL " +
                    "AND hub_time_millis >= ? AND hub_time_millis < ?",
                startOf(from), startOf(to.plusDays(1)),
            ) { it.getString(1) },
        )
        // A review names its incident only inside the event. There are few: only level 5 incidents have them.
        val reviews = db.query("SELECT json FROM event WHERE type = 'incidentReview'") {
            KenaJson.decodeFromString<Event>(it.getString(1))
        }.groupBy({ (it.payload as Payload.IncidentReview).incident.value }, { it.id.value })
        val found = mutableSetOf<String>()
        while (waiting.isNotEmpty()) {
            val id = waiting.removeFirst()
            if (!found.add(id)) continue
            waiting += db.query("SELECT id FROM event WHERE replaces = ?", id) { it.getString(1) }
            waiting += reviews[id].orEmpty()
        }
        found.mapNotNull { db.first("SELECT $columns FROM event WHERE id = ?", it, row = ::timed) }.sorted()
    }

    fun problems(includeResolved: Boolean): List<Problem> = db.query(
        "SELECT $columns, problem.id, kind, detail, resolved_millis IS NOT NULL FROM problem " +
            "JOIN event ON event.id = event_id WHERE ? OR resolved_millis IS NULL ORDER BY problem.id",
        includeResolved,
    ) { Problem(it.getLong(4), timed(it), ProblemKind.valueOf(it.getString(5)), it.getString(6), it.getBoolean(7)) }

    fun resolveProblem(id: Long, by: PersonId) = resolve("problem", id, by)

    fun refusedUploads(includeResolved: Boolean): List<RefusedUpload> = db.query(
        "SELECT id, device_id, reason, received_millis, json, resolved_millis IS NOT NULL FROM refused_event " +
            "WHERE ? OR resolved_millis IS NULL ORDER BY received_millis, id",
        includeResolved,
    ) {
        RefusedUpload(
            it.getLong(1), DeviceId(it.getString(2)), RefusalReason.valueOf(it.getString(3)), it.getLong(4),
            it.getString(5), it.getBoolean(6),
        )
    }

    fun resolveRefused(id: Long, by: PersonId) = resolve("refused_event", id, by)

    private fun resolve(table: String, id: Long, by: PersonId) = db.write {
        accounts.requirePerson(by)
        db.update(
            "UPDATE $table SET resolved_by = ?, resolved_millis = ? WHERE id = ? AND resolved_millis IS NULL",
            by.value, now(), id,
        )
    }

    private companion object {
        /** Not an error of its own: the event it corrects could not be stored. */
        const val WAITS = "WaitsForOriginal"
    }
}

internal fun JsonObject.text(name: String): String? =
    (get(name) as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
