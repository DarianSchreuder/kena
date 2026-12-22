package org.kena.hub.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import org.kena.core.CarriedKind
import org.kena.core.CarriedName
import org.kena.core.CarriedRequest
import org.kena.core.Clock
import org.kena.core.DeviceId
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.Failure
import org.kena.core.GroupId
import org.kena.core.GroupKind
import org.kena.core.KenaJson
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.MAX_EVENTS_PER_UPLOAD
import org.kena.core.Payload
import org.kena.core.PersonId
import org.kena.core.Refusal
import org.kena.core.RefusalReason
import org.kena.core.SessionKey
import org.kena.core.UploadReply
import org.kena.core.group
import org.kena.core.learners
import org.kena.core.withIds

/**
 * Records phones made for a hub that was lost without a backup. They are kept exactly as they came, apart from the
 * event log, until someone here accepts them. Accepting writes a copy with this hub's IDs into the log.
 *
 * A phone's records can only go to the person the phone is paired for here. So whatever a phone claims, its
 * teacher cannot add anything under someone else's name.
 */
internal class Carried(
    private val db: Db,
    private val accounts: Accounts,
    private val records: Records,
    private val events: EventLog,
    private val now: () -> Long,
) {
    fun count(device: DeviceId): Int =
        checkNotNull(db.first("SELECT count(*) FROM carried_event WHERE device_id = ?", device.value) { it.getInt(1) })

    /** Returns only after the transaction is committed, as for a normal upload. */
    fun receive(device: DeviceId, request: CarriedRequest): UploadReply {
        require(request.events.size <= MAX_EVENTS_PER_UPLOAD) { "Too many events" }
        val stored = mutableListOf<EventId>()
        val refused = mutableListOf<Refusal>()
        val failed = mutableListOf<Failure>()
        db.write {
            val offset = Clock.offset(now(), request.sentAtMillis)
            request.names.forEach { saveName(device, it) }
            request.events.forEachIndexed { index, raw ->
                val event = runCatching { KenaJson.decodeFromJsonElement<Event>(raw) }.getOrNull()
                val reason = if (event == null) RefusalReason.UNREADABLE else keep(device, event, raw, offset)
                if (reason == null) {
                    stored += checkNotNull(event).id
                } else {
                    events.keepRefused(device, reason, raw)
                    refused += Refusal(index, event?.id ?: raw.text("id")?.let(::EventId), reason)
                }
            }
        }
        return UploadReply(stored, refused, now(), failed)
    }

    /** Null if it is now kept, or was already. */
    private fun keep(device: DeviceId, event: Event, raw: JsonObject, offset: Long): RefusalReason? {
        val before = db.first(
            "SELECT json FROM carried_event WHERE device_id = ? AND id = ?", device.value, event.id.value,
        ) { KenaJson.decodeFromString<Event>(it.getString(1)) }
        if (before != null) return if (before == event) null else RefusalReason.ID_REUSED
        // Only records of another hub come this way. Those of phones and people known here have to be sent normally.
        val known = db.first("SELECT token_hash FROM device WHERE id = ?", event.device.value) { it.getString(1) }
        if (!UUID_SHAPE.matches(event.device.value) || known != null && !known.startsWith("none:")) {
            return RefusalReason.WRONG_DEVICE
        }
        if (accounts.person(event.person) != null) return RefusalReason.WRONG_PERSON
        db.update(
            "INSERT INTO carried_event (device_id, id, old_device, old_person, sequence, hub_time_millis, " +
                "offset_millis, received_millis, json) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            device.value, event.id.value, event.device.value, event.person.value, event.sequence,
            event.phoneTimeMillis + event.clockOffsetMillis, offset, now(), raw.toString(),
        )
        // Everything it names is listed, even if the phone sent no name for it.
        event.payload.learners().forEach { mention(device, CarriedKind.LEARNER, it.value) }
        event.payload.group()?.let { group ->
            if (!db.exists("SELECT 1 FROM carried_name WHERE device_id = ? AND old_id = ?", device.value, group.value)) {
                mention(device, CarriedKind.SUBJECT_GROUP, group.value)
            }
            if (event.payload is Payload.GroupSaved) {
                db.update("UPDATE carried_name SET saved = 1 WHERE device_id = ? AND old_id = ?", device.value, group.value)
            }
        }
        return null
    }

    private fun mention(device: DeviceId, kind: CarriedKind, id: String) = saveName(device, CarriedName(kind, id, ""))

    private fun saveName(device: DeviceId, name: CarriedName) {
        db.update(
            "INSERT INTO carried_name (device_id, kind, old_id, name, number) VALUES (?, ?, ?, ?, ?) " +
                "ON CONFLICT (device_id, kind, old_id) DO UPDATE SET name = excluded.name, number = excluded.number " +
                "WHERE excluded.name <> ''",
            device.value, name.kind.name, name.id, name.name.trim(), name.number,
        )
    }

    fun phones(): List<CarriedPhone> = db.read {
        db.query(
            "SELECT id, person_id FROM device WHERE id IN (SELECT device_id FROM carried_event) ORDER BY paired_at_millis, id",
        ) { DeviceId(it.getString(1)) to PersonId(it.getString(2)) }.map { (device, person) ->
            CarriedPhone(device, person, recordsOf(device), matches(device).filter { it.kind != CarriedKind.PERSON })
        }
    }

    private fun recordsOf(device: DeviceId): List<CarriedRecords> = db.query(
        "SELECT old_person, (SELECT name FROM carried_name n WHERE n.device_id = e.device_id AND n.kind = 'PERSON' " +
            "AND n.old_id = e.old_person), count(*), count(accepted_millis), min(hub_time_millis), max(hub_time_millis) " +
            "FROM carried_event e WHERE device_id = ? GROUP BY old_person ORDER BY max(hub_time_millis) DESC",
        device.value,
    ) {
        val person = it.getString(1)
        CarriedRecords(
            PersonId(person), it.getString(2).orEmpty(), it.getInt(3), it.getInt(4), it.getLong(5), it.getLong(6),
            notes = db.query(
                "SELECT note, count(*) FROM carried_event WHERE device_id = ? AND old_person = ? " +
                    "AND accepted_millis IS NULL AND note IS NOT NULL GROUP BY note ORDER BY 2 DESC, 1",
                device.value, person,
            ) { row -> row.getString(1) to row.getInt(2) }.toMap(),
        )
    }

    /**
     * What each old ID is on this hub. Found without a person's help only when there can be no doubt: the same
     * SA-SAMS number and the same name, or the only register class of that name. Anything else is left open.
     */
    private fun matches(device: DeviceId): List<CarriedMatch> {
        val learners = records.learners()
        val byId = learners.associateBy { it.id.value }
        val byNumber = learners.associateBy { it.sasamsNumber }
        val groups = records.groups()
        val groupIds = groups.mapTo(mutableSetOf()) { it.id.value }
        val classes = groups.filter { it.kind == GroupKind.REGISTER_CLASS && it.active }.groupBy { it.name.key() }
        return db.query(
            "SELECT kind, old_id, name, number, new_id, saved FROM carried_name WHERE device_id = ? ORDER BY kind, name, old_id",
            device.value,
        ) {
            val kind = CarriedKind.valueOf(it.getString(1))
            val old = it.getString(2)
            val name = it.getString(3)
            val number: String? = it.getString(4)
            val chosen: String? = it.getString(5)
            val found = when (kind) {
                CarriedKind.PERSON -> null
                CarriedKind.LEARNER ->
                    old.takeIf(byId::containsKey) ?: byNumber[number]?.takeIf { l -> l.fullName().key() == name.key() }?.id?.value
                CarriedKind.REGISTER_CLASS -> old.takeIf(groupIds::contains) ?: classes[name.key()]?.singleOrNull()?.id?.value
                CarriedKind.SUBJECT_GROUP -> old.takeIf { _ -> old in groupIds || it.getBoolean(6) }
            }
            CarriedMatch(kind, old, name, number, chosen ?: found, chosen != null)
        }
    }

    private fun Learner.fullName() = "$surname, $firstNames"
    private fun String.key() = trim().lowercase().replace(Regex("\\s+"), " ")

    fun match(device: DeviceId, kind: CarriedKind, oldId: String, choice: CarriedChoice?): Unit = db.write {
        val newId = when (choice) {
            null -> null
            CarriedChoice.NotHere -> oldId
            is CarriedChoice.Is -> choice.newId.also { id ->
                val exists = when (kind) {
                    CarriedKind.LEARNER -> records.learnerExists(LearnerId(id))
                    else -> db.exists("SELECT 1 FROM learner_group WHERE id = ?", id)
                }
                if (!exists) throw HubDataException("That is not on this hub.")
                if (matches(device).any { it.newId == id && it.oldId != oldId }) {
                    throw HubDataException("Another one from the lost hub is already matched to that. Two cannot be the same.")
                }
            }
        }
        val changed = db.update(
            "UPDATE carried_name SET new_id = ? WHERE device_id = ? AND kind = ? AND old_id = ? AND kind <> 'PERSON'",
            newId, device.value, kind.name, oldId,
        )
        if (changed == 0) throw HubDataException("There is no such record any more.")
    }

    fun accept(device: DeviceId, oldPerson: PersonId, by: String): Int = db.write {
        val person = db.first("SELECT person_id FROM device WHERE id = ?", device.value) { PersonId(it.getString(1)) }
            ?.let(accounts::requirePerson) ?: throw HubDataException("There is no such phone.")
        val matches = matches(device).associateBy { it.kind to it.oldId }
        fun learner(id: LearnerId) = matches[CarriedKind.LEARNER to id.value]?.newId?.let(::LearnerId)
        fun group(id: GroupId) = (matches[CarriedKind.REGISTER_CLASS to id.value] ?: matches[CarriedKind.SUBJECT_GROUP to id.value])
            ?.newId?.let(::GroupId)

        val open = db.query(
            "SELECT json, offset_millis FROM carried_event WHERE device_id = ? AND old_person = ? " +
                "AND accepted_millis IS NULL ORDER BY old_device, sequence",
            device.value, oldPerson.value,
        ) { KenaJson.decodeFromString<Event>(it.getString(1)) to it.getLong(2) }
        // Submissions go last: once a register counts as submitted, a mark left behind would look like an absence.
        val aboutSubmitting = mutableSetOf<EventId>()
        open.forEach { (event, _) ->
            if (event.payload is Payload.Submitted || event.replaces in aboutSubmitting) aboutSubmitting += event.id
        }
        val behind = mutableSetOf<EventId>()
        val incomplete = mutableSetOf<SessionKey>()

        fun place(event: Event, offset: Long): String? {
            events.find(event.id)?.let { return if (it.person == person.id) null else "It is already recorded for someone else" }
            if (event.replaces in behind) return "It corrects a record that is still waiting"
            val payload = event.payload
            if (payload is Payload.Submitted && payload.session in incomplete) return "Marks of this register are still waiting"
            if (payload.learners().any { learner(it) == null }) return "It names a learner without a match"
            if (payload.group()?.let { group(it) == null } == true) return "It is about a group without a match"
            if (!ownDevice(event.device, person.id)) return "That phone belongs to someone else here"
            val here = event.copy(person = person.id, payload = payload.withIds({ learner(it)!! }, { group(it)!! }))
            return events.takeCarried(here, event.device, person, offset)
        }

        val (last, first) = open.partition { it.first.id in aboutSubmitting }
        (first + last).count { (event, offset) ->
            val note = place(event, offset)
            if (note != null) {
                behind += event.id
                (event.payload as? Payload.Attendance)?.let { incomplete += it.session }
            }
            db.update(
                "UPDATE carried_event SET note = ?, accepted_by = ?, accepted_millis = ? WHERE device_id = ? AND id = ?",
                note, by.takeIf { note == null }, now().takeIf { note == null }, device.value, event.id.value,
            )
            note == null
        }
    }

    /** The phone as it was known to the lost hub, so that its records keep their own numbers. No phone can log in as it. */
    private fun ownDevice(old: DeviceId, person: PersonId): Boolean {
        db.update(
            "INSERT INTO device (id, person_id, name, token_hash, paired_at_millis, revoked) VALUES (?, ?, 'Lost hub', ?, ?, 1) " +
                "ON CONFLICT (id) DO NOTHING",
            old.value, person.value, "none:${old.value}", now(),
        )
        return db.exists("SELECT 1 FROM device WHERE id = ? AND person_id = ? AND token_hash LIKE 'none:%'", old.value, person.value)
    }
}
