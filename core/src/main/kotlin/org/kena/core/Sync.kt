package org.kena.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/** The only JSON settings to use for sync. Unknown fields are skipped, so hub and app can be updated separately. */
val KenaJson = Json { ignoreUnknownKeys = true }

const val MAX_EVENTS_PER_UPLOAD = 500

/** Bigger request bodies get `413`. */
const val MAX_BODY_BYTES = 5 * 1024 * 1024

/**
 * On every `/v1/changes` reply: the highest sequence number the hub holds for this phone. It cannot show a gap
 * below that number, so phones use [StoredReply] to find what the hub is missing.
 */
const val LAST_SEQUENCE_HEADER = "X-Kena-Last-Sequence"

/** How the hub announces itself on the local network (mDNS). */
const val HUB_MDNS_TYPE = "_kena-hub._tcp"

/** Contents of the pairing QR code on the hub's screen. */
@Serializable
data class PairingInvite(val url: String, val pin: String, val code: String)

/**
 * [previous] is set when this phone was paired before, so that it can keep its device ID. Without that,
 * events still waiting on the phone would be refused, because they carry the old ID.
 */
@Serializable
data class PairRequest(
    val code: String,
    val deviceName: String,
    val sentAtMillis: Long,
    val previous: PreviousPairing? = null,
    val elsewhere: ElsewhereRecords? = null,
)

/** [unsent] is how many events on the phone the hub has not confirmed. */
@Serializable
data class PreviousPairing(val device: DeviceId, val person: PersonId, val unsent: Int)

/**
 * What a phone still holds that was made for another hub. [leaving] is how many unsent events were made for the
 * hub it is paired with now, if that is not the hub it is asking.
 */
@Serializable
data class ElsewhereRecords(val events: Int, val leaving: Int = 0)

/**
 * [token] is shown once. The hub keeps only its hash. A phone belongs to one person. With [carryOver], someone at
 * the hub has allowed this phone to hand over what it recorded for a hub that is lost.
 */
@Serializable
data class PairReply(
    val device: DeviceId,
    val person: PersonId,
    val token: String,
    val hubTimeMillis: Long,
    val carryOver: Boolean = false,
)

/** Events stay as raw JSON here, so one the hub cannot read does not block the others. */
@Serializable
data class UploadRequest(val sentAtMillis: Long, val events: List<JsonObject>) {
    companion object {
        fun of(sentAtMillis: Long, events: List<Event>) =
            UploadRequest(sentAtMillis, events.map { KenaJson.encodeToJsonElement(it).jsonObject })
    }
}

@Serializable
enum class RefusalReason {
    UNREADABLE, WRONG_DEVICE, WRONG_PERSON, SEQUENCE_REUSED, ID_REUSED, NOT_ALLOWED, INVALID,
}

@Serializable
data class Refusal(val index: Int, val id: EventId?, val reason: RefusalReason)

/** An event the hub fails on although it is working otherwise. The hub has kept a copy and shows it to the clerk. */
@Serializable
data class Failure(val index: Int, val id: EventId?)

/**
 * [stored] includes events the hub already had. The phone keeps refused events and shows them to the
 * teacher. It keeps [failed] ones too, sets them aside and tries them again now and then. An event in no list
 * must be sent again.
 */
@Serializable
data class UploadReply(
    val stored: List<EventId>,
    val refused: List<Refusal>,
    val hubTimeMillis: Long,
    val failed: List<Failure> = emptyList(),
)

/** Both ends included. */
@Serializable
data class SequenceRange(val first: Long, val last: Long)

/**
 * Exactly which of this phone's sequence numbers the hub holds, lowest first. A phone asks before it uploads, so
 * that it notices what a restored hub has lost. [carried] is how many events from a lost hub this phone has
 * handed over, or null if it may not do that.
 */
@Serializable
data class StoredReply(val sequences: List<SequenceRange>, val hubTimeMillis: Long, val carried: Int? = null)

@Serializable
enum class CarriedKind { PERSON, LEARNER, REGISTER_CLASS, SUBJECT_GROUP }

/** What an ID meant on the lost hub. [number] is the SA-SAMS number of a learner. */
@Serializable
data class CarriedName(val kind: CarriedKind, val id: String, val name: String, val number: String? = null)

/**
 * Events made for a hub that is lost, unchanged, with [names] for the IDs they mention. The answer is an
 * [UploadReply]. Someone at the hub decides what happens to them next.
 */
@Serializable
data class CarriedRequest(val sentAtMillis: Long, val events: List<JsonObject>, val names: List<CarriedName>)

/** With [reset], the phone first clears its copies of these records. It never clears its own events. */
@Serializable
data class ChangesReply(
    val cursor: Long,
    val more: Boolean,
    val hubTimeMillis: Long,
    val reset: Boolean = false,
    val learners: List<Learner> = emptyList(),
    val groups: List<Group> = emptyList(),
    val cards: List<LinkedCard> = emptyList(),
    val people: List<Person> = emptyList(),
    val codes: List<IncidentCode> = emptyList(),
)

sealed interface Received {
    data class Readable(val event: Event) : Received
    data class Refused(val refusal: Refusal) : Received
}

/** Reads one uploaded event and checks everything that needs no database. */
fun receive(index: Int, raw: JsonObject, device: DeviceId, person: Person): Received {
    fun refuse(id: EventId?, reason: RefusalReason) = Received.Refused(Refusal(index, id, reason))
    val event = try {
        KenaJson.decodeFromJsonElement<Event>(raw)
    } catch (e: RuntimeException) { // Bad JSON shape, date, card ID or period.
        val id = (raw["id"] as? JsonPrimitive)?.takeIf { it.isString }?.let { EventId(it.content) }
        return refuse(id, RefusalReason.UNREADABLE)
    }
    return when {
        event.device != device -> refuse(event.id, RefusalReason.WRONG_DEVICE)
        event.person != person.id -> refuse(event.id, RefusalReason.WRONG_PERSON)
        !event.isValid() -> refuse(event.id, RefusalReason.INVALID)
        event.payload is Payload.IncidentReview && !person.role.mayConfirmLevel5 ->
            refuse(event.id, RefusalReason.NOT_ALLOWED)
        else -> Received.Readable(event)
    }
}

/**
 * Teachers may correct only their own events. The replacement must be about the same thing. Only someone who
 * may confirm level 5 incidents can change a review, or withdraw or lower a level 5 incident.
 *
 * [schoolLevel] is the level in the hub's own list, as for [buildIncidents].
 */
fun mayReplace(
    original: Event,
    replacement: Event,
    author: Person,
    schoolLevel: (code: String) -> Int?,
): Boolean {
    if (replacement.replaces != original.id || original.payload is Payload.Withdrawn) return false
    if (original.person != author.id && !author.role.mayCorrectOthers) return false
    val old = original.payload
    if (!author.role.mayConfirmLevel5) {
        fun Payload.isLevel5() = this is Payload.Incident && (level == 5 || schoolLevel(code) == 5)
        if (old is Payload.IncidentReview || old.isLevel5() && !replacement.payload.isLevel5()) return false
    }
    return when (val new = replacement.payload) {
        is Payload.Withdrawn -> true
        is Payload.Attendance -> old is Payload.Attendance && old.session == new.session && old.learner == new.learner
        is Payload.Submitted -> old is Payload.Submitted && old.session == new.session
        is Payload.Incident -> old is Payload.Incident && old.learner == new.learner
        is Payload.IncidentReview -> old is Payload.IncidentReview && old.incident == new.incident
        is Payload.GroupSaved -> old is Payload.GroupSaved && old.group == new.group
        is Payload.CardLinked, is Payload.CardBlocked -> false
    }
}

private fun Event.isValid(): Boolean = sequence > 0 && id.value.isNotBlank() && replaces != id && when (val p = payload) {
    is Payload.Withdrawn -> replaces != null
    is Payload.Submitted -> p.roster.isNotEmpty() && p.roster.distinct().size == p.roster.size
    is Payload.Incident -> p.code.isNotBlank() && (p.level == null || p.level in 1..5)
    is Payload.CardLinked -> p.cards.isNotEmpty() && p.cards.none { it is HfCard && it.changesEveryTap }
    is Payload.GroupSaved -> p.name.isNotBlank()
    is Payload.Attendance, is Payload.IncidentReview, is Payload.CardBlocked -> true
}
