package org.kena.hub

import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.security.SecureRandom
import java.sql.DriverManager
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import javax.net.ssl.SSLContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.kena.core.ChangesReply
import org.kena.core.CarriedName
import org.kena.core.CarriedRequest
import org.kena.core.DeviceId
import org.kena.core.ElsewhereRecords
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.KenaJson
import org.kena.core.LAST_SEQUENCE_HEADER
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.MadeUpSchool
import org.kena.core.PairReply
import org.kena.core.PairRequest
import org.kena.core.Payload
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.PinnedTrustManager
import org.kena.core.PreviousPairing
import org.kena.core.StoredReply
import org.kena.core.UploadReply
import org.kena.core.UploadRequest
import org.kena.hub.data.ColumnMapping
import org.kena.hub.data.HubStore
import org.kena.hub.data.LearnerField

class TestClock(var millis: Long = Instant.parse("2027-01-20T06:00:00Z").toEpochMilli()) : Clock() {
    override fun instant(): Instant = Instant.ofEpochMilli(millis)
    override fun millis(): Long = millis
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    fun advance(by: Long) {
        millis += by
    }
}

const val MINUTE = 60_000L
const val ADDRESS = "https://127.0.0.1:8443"
val TODAY: LocalDate = LocalDate.parse("2027-01-20")
val ZONE: ZoneId = ZoneId.of("Africa/Johannesburg")

/** A real store on a real database, with the made-up people and codes. */
class TestHub(
    val folder: Path,
    val clock: TestClock = TestClock(),
    people: List<Person> = MadeUpSchool.people,
) : AutoCloseable {
    val identity = HubIdentity.loadOrCreate(folder)
    var store = open()

    init {
        if (store.people().isEmpty()) {
            people.forEach(store::savePerson)
            MadeUpSchool.codes.forEach(store::saveCode)
            store.setHubAddress(ADDRESS)
        }
    }

    private fun open() = HubStore(folder, identity.pin, 8443, ZONE, clock, SecureRandom(), keyIterations = 1000)

    fun restart() {
        store.close()
        store = open()
    }

    /** Imports the first [count] made-up learners and returns them with the IDs the hub gave them. */
    fun importSchool(count: Int = 40): List<Learner> {
        store.applyImport(workbook(schoolRows(count)), MAPPING, deactivateMissing = false)
        return store.learners().sortedBy { it.sasamsNumber }
    }

    /** A look straight into the database, for what [HubStore] does not show. */
    fun <T> sql(query: String, read: (java.sql.ResultSet) -> T): T =
        DriverManager.getConnection("jdbc:sqlite:${folder.resolve("hub.db")}").use { db ->
            db.createStatement().use { s -> s.executeQuery(query).use { it.next(); read(it) } }
        }

    /** Changes the database behind the hub's back, to break something. */
    fun breakWith(statement: String) {
        DriverManager.getConnection("jdbc:sqlite:${folder.resolve("hub.db")}").use { db ->
            db.createStatement().use { it.executeUpdate(statement) }
        }
    }

    fun count(table: String): Int = sql("SELECT count(*) FROM $table") { it.getInt(1) }

    override fun close() = store.close()
}

// --- Workbooks ---
val HEADINGS = listOf("Accession No", "Surname", "First Names", "Grade", "Register Class")
val MAPPING = ColumnMapping(
    sheet = 0,
    headerRow = 1,
    columns = LearnerField.entries.withIndex().associate { it.value to it.index },
)

fun schoolRows(count: Int): List<List<Any?>> = MadeUpSchool.learners.take(count).map { learner ->
    val registerClass = MadeUpSchool.registerClasses.single { learner.id in it.members }.name
    listOf(learner.sasamsNumber, learner.surname, learner.firstNames, learner.grade, registerClass)
}

/** A title row, the headings, then the rows. Numbers become numeric cells and text stays text. */
fun workbook(rows: List<List<Any?>>, old: Boolean = false, change: (Workbook) -> Unit = {}): ByteArray {
    val book: Workbook = if (old) HSSFWorkbook() else XSSFWorkbook()
    book.use {
        val sheet = it.createSheet("Learners")
        sheet.createRow(0).createCell(0).setCellValue("MadeUp High School: learner list")
        (listOf<List<Any?>>(HEADINGS) + rows).forEachIndexed { r, values ->
            val row = sheet.createRow(r + 1)
            values.forEachIndexed { c, value ->
                when (value) {
                    null -> Unit
                    is Number -> row.createCell(c).setCellValue(value.toDouble())
                    else -> row.createCell(c).setCellValue(value.toString())
                }
            }
        }
        change(it)
        return ByteArrayOutputStream().also(it::write).toByteArray()
    }
}

// --- A phone ---
class Answer(val code: Int, val body: ByteArray, val lastSequence: Long?) {
    val text get() = body.decodeToString()
}

/** Talks to a real HTTPS server the way the app does, trusting only the hub's certificate. */
class TestPhone(private val hub: TestHub, private val port: Int) {
    private val trust = PinnedTrustManager(hub.identity.pin)
    private val client = OkHttpClient.Builder()
        .sslSocketFactory(
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }.socketFactory, trust,
        )
        .hostnameVerifier { _, _ -> true }
        .build()

    var token: String? = null
    var device = DeviceId("not paired")
    var person = PersonId("nobody")
    var sequence = 0L

    fun send(method: String, path: String, body: RequestBody? = null, bearer: String? = token): Answer {
        val request = Request.Builder().url("https://127.0.0.1:$port$path").method(method, body)
        bearer?.let { request.header("Authorization", "Bearer $it") }
        return client.newCall(request.build()).execute().use {
            Answer(it.code, it.body.bytes(), it.header(LAST_SEQUENCE_HEADER)?.toLong())
        }
    }

    fun post(path: String, json: String) = send("POST", path, json.toRequestBody("application/json".toMediaType()))

    /** What the hub answered when this phone was paired. */
    var carryOver = false

    fun tryPair(
        code: String,
        previous: PreviousPairing? = null,
        name: String = "Phone",
        elsewhere: ElsewhereRecords? = null,
    ): Answer {
        val request = PairRequest(code, name, hub.clock.millis, previous, elsewhere)
        val answer = post("/v1/pair", KenaJson.encodeToString(request))
        if (answer.code == 200) {
            val reply = KenaJson.decodeFromString<PairReply>(answer.text)
            token = reply.token
            device = reply.device
            person = reply.person
            carryOver = reply.carryOver
        }
        return answer
    }

    fun pair(who: PersonId, previous: PreviousPairing? = null): TestPhone {
        check(tryPair(hub.store.invite(who).code, previous).code == 200)
        return this
    }

    fun event(payload: Payload, replaces: EventId? = null): Event =
        Event(EventId.random(), device, person, ++sequence, hub.clock.millis, 0, payload, replaces)

    fun upload(vararg events: Event): UploadReply = upload(UploadRequest.of(hub.clock.millis, events.toList()))

    fun upload(request: UploadRequest): UploadReply {
        val answer = post("/v1/events", KenaJson.encodeToString(request))
        check(answer.code == 200) { "Upload answered ${answer.code}" }
        return KenaJson.decodeFromString(answer.text)
    }

    fun uploadRaw(vararg events: JsonObject) = upload(UploadRequest(hub.clock.millis, events.toList()))

    fun carry(events: List<Event>, names: List<CarriedName>): UploadReply {
        val request = CarriedRequest(hub.clock.millis, UploadRequest.of(0, events).events, names)
        val answer = post("/v1/carried", KenaJson.encodeToString(request))
        check(answer.code == 200) { "Handing over answered ${answer.code}" }
        return KenaJson.decodeFromString(answer.text)
    }

    fun stored(): StoredReply {
        val answer = send("GET", "/v1/stored")
        check(answer.code == 200) { "Stored answered ${answer.code}" }
        return KenaJson.decodeFromString(answer.text)
    }

    fun changes(since: Long = 0): Pair<ChangesReply, Long> {
        val answer = send("GET", "/v1/changes?since=$since")
        check(answer.code == 200) { "Changes answered ${answer.code}" }
        return KenaJson.decodeFromString<ChangesReply>(answer.text) to checkNotNull(answer.lastSequence)
    }
}

/** Runs [block] with a server in front of [hub]. */
fun withServer(hub: TestHub, block: (phone: () -> TestPhone) -> Unit) {
    val server = hubServer(hub.identity, port = 0, host = "127.0.0.1", store = hub.store).start()
    try {
        val port = runBlocking { server.engine.resolvedConnectors().single().port }
        block { TestPhone(hub, port) }
    } finally {
        server.stop(0, 1000)
    }
}

fun learner(n: Int): LearnerId = MadeUpSchool.learners[n].id
