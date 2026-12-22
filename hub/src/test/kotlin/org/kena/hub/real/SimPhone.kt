package org.kena.hub.real

import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.kena.core.CertificatePin
import org.kena.core.ChangesReply
import org.kena.core.Clock
import org.kena.core.DeviceId
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.Group
import org.kena.core.GroupId
import org.kena.core.HubStatus
import org.kena.core.IncidentCode
import org.kena.core.KenaJson
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.LinkedCard
import org.kena.core.MAX_EVENTS_PER_UPLOAD
import org.kena.core.PairReply
import org.kena.core.PairRequest
import org.kena.core.PairingInvite
import org.kena.core.Payload
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.PreviousPairing
import org.kena.core.SequenceRange
import org.kena.core.StoredReply
import org.kena.core.UploadReply
import org.kena.core.UploadRequest

class Timing(val what: String, val nanos: Long)

class Reply(val code: Int, val text: String)

/** The hub answered, but not with 200. */
class HubSaid(val code: Int, what: String) : IOException("$what answered $code")

/**
 * A phone as the protocol describes it, talking to 127.0.0.1:[port] (the hub, or a [FaultProxy]). It keeps what it
 * recorded in [recorded]; tests compare the hub's database with that, not with what the hub says.
 */
class SimPhone(
    pin: CertificatePin,
    var port: Int,
    private val timings: ConcurrentLinkedQueue<Timing> = ConcurrentLinkedQueue(),
) {
    private val client = pinnedClient(pin)
        .retryOnConnectionFailure(false) // A repeat must be the test's own doing.
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    var token: String? = null
    var device = DeviceId("not paired")
    var person = PersonId("nobody")

    /** How far this phone's clock is from the hub's. */
    var skewMillis = 0L
    private var offsetMillis = 0L
    fun now(): Long = System.currentTimeMillis() + skewMillis

    val recorded = LinkedHashMap<EventId, Event>()
    private val waiting = LinkedHashSet<EventId>()

    /** Everything the hub has ever confirmed to this phone. */
    val confirmed = HashSet<EventId>()
    val refused = mutableListOf<String>()
    val failed = mutableListOf<String>()
    val unsent: Int get() = waiting.size

    var cursor = 0L
        private set
    val learners = HashMap<LearnerId, Learner>()
    val groups = HashMap<GroupId, Group>()
    val cards = HashMap<String, LinkedCard>()
    val people = HashMap<PersonId, Person>()
    val codes = HashMap<String, IncidentCode>()

    fun send(method: String, path: String, json: String? = null): Reply {
        val request = Request.Builder().url("https://127.0.0.1:$port$path")
            .method(method, json?.toRequestBody("application/json".toMediaType()))
        token?.let { request.header("Authorization", "Bearer $it") }
        val start = System.nanoTime()
        return client.newCall(request.build()).execute().use { Reply(it.code, it.body.string()) }
            .also { timings += Timing("$method ${path.substringBefore('?')}", System.nanoTime() - start) }
    }

    private fun get(path: String): String = send("GET", path).also { if (it.code != 200) throw HubSaid(it.code, path) }.text

    fun tryPair(invite: PairingInvite, previous: PreviousPairing? = null): Int {
        val request = PairRequest(invite.code, "Simulated phone", now(), previous)
        val reply = send("POST", "/v1/pair", KenaJson.encodeToString(request))
        if (reply.code != 200) return reply.code
        val paired = KenaJson.decodeFromString<PairReply>(reply.text)
        token = paired.token
        device = paired.device
        person = paired.person
        offsetMillis = Clock.offset(paired.hubTimeMillis, now())
        return 200
    }

    fun pair(invite: PairingInvite): SimPhone {
        check(tryPair(invite) == 200) { "Pairing failed" }
        return this
    }

    fun record(payload: Payload, replaces: EventId? = null): Event {
        val event = Event(EventId.random(), device, person, recorded.size + 1L, now(), offsetMillis, payload, replaces)
        recorded[event.id] = event
        waiting += event.id
        return event
    }

    fun status() {
        val status = KenaJson.decodeFromString<HubStatus>(get("/v1/status"))
        offsetMillis = Clock.offset(status.timeMillis, now())
    }

    /** Asks what the hub holds. What it lacks waits again. */
    fun stored(): List<SequenceRange> {
        val reply = KenaJson.decodeFromString<StoredReply>(get("/v1/stored"))
        offsetMillis = Clock.offset(reply.hubTimeMillis, now())
        recorded.values.forEach { event ->
            if (reply.sequences.any { event.sequence in it.first..it.last }) waiting -= event.id else waiting += event.id
        }
        return reply.sequences
    }

    /** Downloads from the last cursor until there is no more. */
    fun changes() {
        do {
            val page = KenaJson.decodeFromString<ChangesReply>(get("/v1/changes?since=$cursor"))
            if (page.reset) listOf(learners, groups, cards, people, codes).forEach { it.clear() }
            cursor = page.cursor
            page.learners.forEach { learners[it.id] = it }
            page.groups.forEach { groups[it.id] = it }
            page.cards.forEach { cards[it.card.text] = it }
            page.people.forEach { people[it.id] = it }
            page.codes.forEach { codes[it.code] = it }
        } while (page.more || page.reset)
    }

    /** The waiting events, in sequence order. */
    fun waitingEvents(): List<Event> = recorded.values.filter { it.id in waiting }

    fun uploadJson(events: List<Event>): String = KenaJson.encodeToString(UploadRequest.of(now(), events))

    /** Takes in the answer to an upload of these events. */
    fun take(reply: Reply): UploadReply {
        if (reply.code != 200) throw HubSaid(reply.code, "/v1/events")
        val result = KenaJson.decodeFromString<UploadReply>(reply.text)
        confirmed += result.stored
        waiting -= result.stored.toSet()
        result.refused.forEach { refused += "${it.reason} ${it.id?.value}" }
        result.failed.forEach { failed += "${it.id?.value}" }
        return result
    }

    fun upload(events: List<Event>): UploadReply = take(send("POST", "/v1/events", uploadJson(events)))

    fun uploadWaiting(batch: Int = MAX_EVENTS_PER_UPLOAD): Boolean {
        val batches = waitingEvents().chunked(batch)
        batches.forEach { upload(it) }
        return batches.isNotEmpty()
    }

    /** One sync, in the protocol's order. */
    fun sync(batch: Int = MAX_EVENTS_PER_UPLOAD) {
        status()
        stored()
        changes()
        if (uploadWaiting(batch)) changes()
        stored()
    }
}
