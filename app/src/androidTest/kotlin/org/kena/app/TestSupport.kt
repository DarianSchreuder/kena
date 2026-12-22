package org.kena.app

import android.content.Context
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.Closeable
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.kena.app.data.HubLinkRow
import org.kena.app.data.KenaDatabase
import org.kena.app.data.applyPage
import org.kena.app.sync.HubClient
import org.kena.app.ui.AppContainer
import org.kena.core.CarriedName
import org.kena.core.CarriedRequest
import org.kena.core.CertificatePin
import org.kena.core.ChangesReply
import org.kena.core.Event
import org.kena.core.Failure
import org.kena.core.HUB_SERVICE_NAME
import org.kena.core.HubStatus
import org.kena.core.KenaJson
import org.kena.core.LAST_SEQUENCE_HEADER
import org.kena.core.MadeUpSchool
import org.kena.core.PROTOCOL_VERSION
import org.kena.core.PairReply
import org.kena.core.PairRequest
import org.kena.core.Refusal
import org.kena.core.RefusalReason
import org.kena.core.SequenceRange
import org.kena.core.StoredReply
import org.kena.core.UploadReply
import org.kena.core.UploadRequest

enum class Fault {
    NONE,

    /** The connection drops and the hub never saw the events. */
    DROP_BEFORE,

    /** The hub stores the events and the connection drops before the reply. */
    DROP_AFTER,

    /** The hub stores the events and answers too late. */
    TOO_SLOW,
}

/** A hub that follows docs/sync-protocol.md closely enough to test the phone, over pinned TLS. */
class FakeHub : Closeable {
    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    val pin: String = CertificatePin.of(certificate.certificate).hex

    private val server = MockWebServer()
    val url: String

    /** Requests the hub received, as `POST /v1/events`, with their login. */
    val requests = mutableListOf<Pair<String, String?>>()
    val stored = LinkedHashMap<String, Event>()
    val uploadSizes = mutableListOf<Int>()
    val pairRequests = mutableListOf<PairRequest>()
    val photos = mutableMapOf<String, ByteArray>()

    var clockAheadMillis = 0L
    var fault = Fault.NONE
    var revoked = false

    /** Restored, and nobody has confirmed the phone since. */
    var held = false

    /** Whether someone allowed the phone to hand over records from a lost hub, and what it handed over. */
    var mayCarry = false
    val carried = LinkedHashMap<String, JsonObject>()
    val carriedNames = mutableSetOf<CarriedName>()
    val carrySizes = mutableListOf<Int>()

    /** Replaces the normal handling of a handover. */
    var onCarry: ((List<Event>) -> MockResponse?)? = null

    /** Replaces the normal answer about what is stored. */
    var onStored: (() -> MockResponse)? = null
    var pairStatus = 200
    var pairPerson = "teacher-01"
    var pairDevice = "device-1"

    /** Null means the highest sequence number stored here. */
    var lastSequence: Long? = null

    /** Replaces the normal handling of an upload. */
    var onUpload: ((List<Event>) -> MockResponse)? = null
    var changes: (since: Long) -> MockResponse = { page(ChangesReply(it, false, time())) }

    init {
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
        url = server.url("/").toString().trimEnd('/')
    }

    override fun close() = server.close()

    fun time() = System.currentTimeMillis() + clockAheadMillis

    fun json(text: String) = MockResponse.Builder().code(200).body(text).build()

    fun error(code: Int) = MockResponse.Builder().code(code).build()

    fun dropped() = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()

    fun page(reply: ChangesReply): MockResponse = MockResponse.Builder()
        .code(200)
        .addHeader(LAST_SEQUENCE_HEADER, lastSequence ?: stored.values.maxOfOrNull { it.sequence } ?: 0L)
        .body(KenaJson.encodeToString(reply))
        .build()

    fun reply(stored: List<Event>, refused: List<Refusal> = emptyList(), failed: List<Failure> = emptyList()) =
        json(KenaJson.encodeToString(UploadReply(stored.map { it.id }, refused, time(), failed)))

    fun refuse(index: Int, event: Event) = Refusal(index, event.id, RefusalReason.NOT_ALLOWED)

    fun store(events: List<Event>) = events.forEach { stored[it.id.value] = it }

    @Synchronized
    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        requests += "${request.method} $path" to request.headers["Authorization"]
        if (path == "/v1/status") {
            return json(KenaJson.encodeToString(HubStatus(HUB_SERVICE_NAME, PROTOCOL_VERSION, time())))
        }
        if (path == "/v1/pair") {
            val pair = KenaJson.decodeFromString<PairRequest>(request.body!!.utf8())
            pairRequests += pair
            if (pairStatus != 200) return error(pairStatus)
            return json(
                KenaJson.encodeToString(
                    PairReply(org.kena.core.DeviceId(pairDevice), org.kena.core.PersonId(pairPerson), "token-2", time(), mayCarry),
                ),
            )
        }
        if (revoked) return error(401)
        if (held) return error(423)
        return when {
            path == "/v1/events" -> upload(request)
            path == "/v1/stored" -> onStored?.invoke() ?: storedReply()
            path == "/v1/carried" -> carry(request)
            path == "/v1/changes" -> changes(request.url.queryParameter("since")!!.toLong())
            request.method == "PUT" -> {
                photos[path.substringAfterLast('/')] = request.body!!.toByteArray()
                json("uploaded-1")
            }
            else -> photos[path.substringAfterLast('/')]
                ?.let { MockResponse.Builder().code(200).body(Buffer().write(it)).build() }
                ?: error(404)
        }
    }

    private fun storedReply(): MockResponse {
        val numbers = lastSequence?.let { (1..it).toList() } ?: stored.values.map { it.sequence }.sorted()
        val ranges = mutableListOf<SequenceRange>()
        numbers.forEach { number ->
            val last = ranges.lastOrNull()
            if (last?.last == number - 1) ranges[ranges.lastIndex] = last.copy(last = number)
            else ranges += SequenceRange(number, number)
        }
        return json(KenaJson.encodeToString(StoredReply(ranges, time(), carried.size.takeIf { mayCarry })))
    }

    private fun carry(request: RecordedRequest): MockResponse {
        if (!mayCarry) return error(403)
        val body = KenaJson.decodeFromString<CarriedRequest>(request.body!!.utf8())
        val events = body.events.map { KenaJson.decodeFromJsonElement<Event>(it) }
        onCarry?.invoke(events)?.let { return it }
        events.forEachIndexed { i, event -> carried[event.id.value] = body.events[i] }
        carriedNames += body.names
        carrySizes += events.size
        return reply(events)
    }

    private fun upload(request: RecordedRequest): MockResponse {
        val events = KenaJson.decodeFromString<UploadRequest>(request.body!!.utf8()).events
            .map { KenaJson.decodeFromJsonElement<Event>(it) }
        uploadSizes += events.size
        onUpload?.let { return it(events) }
        return when (fault) {
            Fault.NONE -> {
                store(events)
                reply(events)
            }
            Fault.DROP_BEFORE -> dropped()
            Fault.DROP_AFTER -> {
                store(events)
                dropped()
            }
            Fault.TOO_SLOW -> {
                store(events)
                MockResponse.Builder().code(200).headersDelay(5, TimeUnit.SECONDS).build()
            }
        }
    }
}

/** An app with an empty database of its own, a settable clock and no background work. */
class TestPhone(private val name: String = "test-phone") : Closeable {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    var clockAheadMillis = 0L
    var waitedMillis = 0L
    var discovered = emptyList<String>()
    var sends = 0
    val db: KenaDatabase
    val app: AppContainer

    init {
        remove()
        db = KenaDatabase.open(context, name)
        app = newContainer()
    }

    /** As after a restart of the app: the same database, nothing remembered in memory. */
    fun newContainer() = AppContainer(
        context,
        db,
        hubClient = { url, pin -> HubClient(url, pin, timeoutMillis = 2000) },
        discover = { discovered },
        now = { System.currentTimeMillis() + clockAheadMillis },
        elapsed = { SystemClock.elapsedRealtime() + waitedMillis },
        sendSoon = { sends++ },
        pinIterations = 1000,
    )

    suspend fun link(hub: FakeHub, device: String = "device-1", person: String = "teacher-01") =
        db.hubLink().save(HubLinkRow(1, hub.url, hub.pin, "token-1", device, person, 0))

    /** The first 30 learners of the made-up school, with their class 8A, a subject group and their cards. */
    suspend fun download(cursor: Long = 1) = db.applyPage(school(cursor))

    override fun close() {
        db.close()
        remove()
    }

    private fun remove() {
        context.deleteDatabase("$name.db")
        File(context.noBackupFilesDir, "$name.key").delete()
    }
}

fun school(cursor: Long): ChangesReply {
    val learners = MadeUpSchool.learners.take(30)
    val ids = learners.map { it.id }.toSet()
    return ChangesReply(
        cursor = cursor,
        more = false,
        hubTimeMillis = System.currentTimeMillis(),
        learners = learners,
        groups = listOf(MadeUpSchool.registerClasses[0], MadeUpSchool.subjectGroups[0]),
        cards = MadeUpSchool.cards.filter { it.learner in ids },
        people = MadeUpSchool.people,
        codes = MadeUpSchool.codes,
    )
}
