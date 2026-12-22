package org.kena.hub.real

import java.io.IOException
import java.net.Socket
import java.nio.file.Path
import java.time.LocalDate
import kotlin.concurrent.thread
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.io.TempDir
import org.kena.core.AttendanceStatus
import org.kena.core.CarriedKind
import org.kena.core.CarriedName
import org.kena.core.CarriedRequest
import org.kena.core.CertificatePin
import org.kena.core.ElsewhereRecords
import org.kena.core.Event
import org.kena.core.ExpectedPack
import org.kena.core.KenaJson
import org.kena.core.LearnerId
import org.kena.core.PairReply
import org.kena.core.PairRequest
import org.kena.core.PairingInvite
import org.kena.core.Payload
import org.kena.core.PreviousPairing
import org.kena.core.QrCard
import org.kena.core.SessionKey
import org.kena.core.UploadReply

/** The commands the app's tests use from the emulator, tried here over the same socket with a simulated phone. */
class HubLabTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var lab: HubLab
    private lateinit var socket: Socket

    @BeforeTest
    fun open() {
        lab = HubLab(folder, testdata("made-up-learners.xlsx").readBytes())
        socket = Socket("127.0.0.1", lab.port)
        ask("fresh")
    }

    @AfterTest
    fun close() {
        socket.close()
        lab.close()
    }

    private val replies by lazy { socket.getInputStream().bufferedReader() }

    private fun send(command: JsonObject): JsonObject {
        socket.getOutputStream().write("$command\n".toByteArray())
        return KenaJson.parseToJsonElement(replies.readLine()).jsonObject
    }

    private fun ask(what: String, vararg fields: Pair<String, String>, hub: String = "main"): JsonObject {
        val answer = send(buildJsonObject { put("do", what); put("hub", hub); fields.forEach { (k, v) -> put(k, v) } })
        assertTrue(answer.getValue("ok").jsonPrimitive.boolean, "$what: $answer")
        return answer
    }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.number(name: String) = getValue(name).jsonPrimitive.int
    private fun JsonObject.rows(name: String) = getValue(name).jsonArray.map(JsonElement::jsonObject)

    private fun invite(person: String = TEACHER, hub: String = "main") =
        ask("invite", "person" to person, hub = hub).let { PairingInvite(it.text("url"), it.text("pin"), it.text("code")) }

    /** A phone paired through the proxy, with the lists downloaded. */
    private fun phone(person: String = TEACHER, hub: String = "main"): SimPhone {
        val invite = invite(person, hub)
        assertEquals("https://10.0.2.2:${ask("info", hub = hub).number("proxyPort")}", invite.url)
        return SimPhone(CertificatePin.parse(invite.pin), invite.url.substringAfterLast(':').toInt()).pair(invite).also { it.sync() }
    }

    private val today = LocalDate.now()

    /** The learner with this number, on the phone's own lists. */
    private fun SimPhone.learner(number: String): LearnerId = learners.values.single { it.sasamsNumber == number }.id
    private fun SimPhone.rollCall(className: String) = SessionKey(groups.values.single { it.name == className }.id, today)

    private fun SimPhone.mark(number: String, status: AttendanceStatus, reason: String? = null, className: String = "8A"): Event {
        val session = rollCall(className)
        val learner = learner(number)
        val before = recorded.values.lastOrNull { it.payload.let { p -> p is Payload.Attendance && p.learner == learner } }
        return record(Payload.Attendance(session, learner, status, reason), before?.id)
    }

    /** The app's part of `testdata/full-loop-expected.md`, here by a simulated phone, so the hub's half is checked without an emulator. */
    @Test
    fun `the pack is as worked out by hand, on the page and in Excel, before and after ticking`() {
        val expected = ExpectedPack(testdata("full-loop-expected.csv").readText())
        val checked = mutableSetOf<String>()
        fun check(stage: String) {
            expected.check(stage, "$today", ask("pack", "date" to "$today"), ask("excel", "date" to "$today"))
            checked += stage
        }

        val phone = phone()
        val codes = ask("cards", "class" to "8A").rows("cards").associate { it.text("learner") to it.text("code") }
        assertEquals(15, codes.size)
        fun scan(number: String, status: AttendanceStatus = AttendanceStatus.PRESENT) {
            val learner = phone.learners.getValue(phone.learner(number))
            val card = QrCard.parse(codes.getValue("${learner.firstNames} ${learner.surname}"))!!
            assertEquals(learner.id, phone.cards.getValue(card.text).learner, "The printed card is not the downloaded one")
            phone.mark(number, status)
        }

        ask("proxy", "mode" to "offline")
        listOf("00101", "00102", "00104", "00108", "00110", "00112", "00115").forEach { scan(it) }
        scan("00103", AttendanceStatus.LATE)
        phone.mark("00105", AttendanceStatus.ABSENT, "Clinic visit")
        phone.mark("00106", AttendanceStatus.EXCUSED, "Sports day")
        phone.mark("00111", AttendanceStatus.EXCUSED)
        phone.mark("00114", AttendanceStatus.LATE)
        phone.mark("00116", AttendanceStatus.PRESENT, className = "8B")
        phone.mark("00117", AttendanceStatus.PRESENT, className = "8B")
        phone.mark("00118", AttendanceStatus.ABSENT, "Phoned in", className = "8B")
        phone.mark("00119", AttendanceStatus.EXCUSED, className = "8B")
        val session = phone.rollCall("8A")
        phone.record(Payload.Submitted(session, phone.groups.getValue(session.group).members))
        phone.mark("00109", AttendanceStatus.LATE)
        phone.mark("00110", AttendanceStatus.ABSENT, "Left with parent")
        assertFailsWith<IOException> { phone.sync() }
        check("offline")

        ask("proxy", "mode" to "pass")
        phone.sync()
        assertFailsWith<AssertionError>("The comparison notices nothing") { check("offline") }
        check("synced")
        val registers = ask("registers", "date" to "$today").rows("registers").associateBy { it.text("class") }
        assertTrue(registers.getValue("8A").text("state").startsWith("Submitted"))
        assertEquals("Not submitted: 4 marks", registers.getValue("8B").text("state"))

        listOf("00105", "00106", "00107", "00110", "00111", "00113").forEach { ask("tick", "date" to "$today", "number" to it) }
        check("ticked")
        ask("untick", "date" to "$today", "number" to "00113")
        ask("tick", "date" to "$today", "number" to "00113")

        phone.mark("00107", AttendanceStatus.LATE)
        phone.mark("00112", AttendanceStatus.ABSENT)
        phone.sync()
        check("corrected")
        ask("fixed", "date" to "$today", "number" to "00107")
        check("fixed")
        assertEquals(expected.stageNames, checked)

        val stored = ask("events").getValue("events").jsonObject
        phone.recorded.values.forEach {
            assertEquals(it, KenaJson.decodeFromString<Event>(stored.getValue(it.id.value).jsonPrimitive.content))
        }
    }

    @Test
    fun `the proxy cuts uploads and drops replies on command`() {
        val phone = phone()
        listOf("00101", "00102").forEach { phone.mark(it, AttendanceStatus.PRESENT) }
        ask("proxy", "mode" to "cut", "bytes" to "100")
        assertFailsWith<IOException> { phone.sync() }
        val cut = ask("proxy", "mode" to "dropReply")
        assertEquals(1, cut.number("cuts"))
        assertEquals(0, cut.number("phoneEvents"))

        assertFailsWith<IOException> { phone.sync() }
        val dropped = ask("info")
        assertEquals(1, dropped.number("drops"))
        assertEquals(2, dropped.number("phoneEvents"), "The hub had stored them")
        assertEquals(2, phone.unsent)
        // It happens once; then everything passes again.
        phone.sync()
        assertEquals(0, phone.unsent)
        assertEquals(2, ask("info").number("phoneEvents"))
    }

    @Test
    fun `the hub stops, is killed, and is restored from a backup, and phones are revoked and confirmed`() {
        val phone = phone()
        val other = phone("Teacher Basil")
        ask("setUpBackup")
        phone.mark("00101", AttendanceStatus.PRESENT)
        phone.sync()
        val file = ask("backUpNow").text("file")
        phone.mark("00102", AttendanceStatus.PRESENT)
        phone.sync()

        assertEquals("false", ask("stop").text("alive"))
        assertFailsWith<IOException> { phone.sync() }
        assertEquals("true", ask("start").text("alive"))
        phone.sync()
        assertEquals("false", ask("kill").text("alive"))
        assertEquals("true", ask("start").text("alive"))
        phone.sync()
        assertEquals(2, ask("info").number("phoneEvents"))

        assertEquals(1, ask("restore").number("phoneEvents"))
        assertEquals(423, assertFailsWith<HubSaid> { phone.sync() }.code)
        val states = ask("phones").rows("phones").associate { it.text("person") to it.text("state") }
        assertEquals("Waiting to be confirmed", states[TEACHER])
        assertEquals(phone.device.value, ask("confirm", "person" to TEACHER).text("device"))
        phone.sync()
        assertEquals(2, ask("info").number("phoneEvents"))

        ask("revoke", "device" to other.device.value)
        assertEquals(401, assertFailsWith<HubSaid> { other.sync() }.code)
        ask("restore", "file" to file)
    }

    @Test
    fun `a second hub at the same time has other IDs and takes in a phone from the lost one`() {
        val phone = phone()
        phone.mark("00101", AttendanceStatus.PRESENT)
        ask("fresh", hub = "new")
        assertNotEquals(ask("info").text("pin"), ask("info", hub = "new").text("pin"))
        val there = phone("Teacher Basil", hub = "new")
        assertTrue(phone.learners.keys.intersect(there.learners.keys).isEmpty())
        assertTrue(phone.groups.keys.intersect(there.groups.keys).isEmpty())
        ask("kill")

        // Only a code made with the box ticked lets it in while it holds unsent records.
        val previous = PreviousPairing(phone.device, phone.person, phone.unsent)
        val moved = SimPhone(CertificatePin.parse(ask("info", hub = "new").text("pin")), ask("info", hub = "new").number("proxyPort"))
        fun pair(code: String): Reply = moved.send(
            "POST", "/v1/pair",
            KenaJson.encodeToString(PairRequest(code, "Moved phone", System.currentTimeMillis(), previous, ElsewhereRecords(1))),
        )
        assertEquals(409, pair(invite(hub = "new").code).code)
        val allowed = send(buildJsonObject { put("do", "invite"); put("hub", "new"); put("person", TEACHER); put("carryOver", true) })
        val reply = pair(allowed.text("code"))
        assertEquals(200, reply.code)
        assertTrue(KenaJson.decodeFromString<PairReply>(reply.text).carryOver)
    }

    /** Hands [events] over as the app does, with what the lost hub's IDs meant. */
    private fun SimPhone.carry(from: SimPhone, events: List<Event>) {
        val names = from.learners.values.map {
            CarriedName(CarriedKind.LEARNER, it.id.value, "${it.surname}, ${it.firstNames}", it.sasamsNumber)
        } + from.groups.values.map { CarriedName(CarriedKind.REGISTER_CLASS, it.id.value, it.name) } +
            from.people.values.map { CarriedName(CarriedKind.PERSON, it.id.value, it.name) }
        val raw = events.map { KenaJson.encodeToJsonElement(it).jsonObject }
        val reply = send("POST", "/v1/carried", KenaJson.encodeToString(CarriedRequest(now(), raw, names)))
        assertEquals(events.map { it.id }, KenaJson.decodeFromString<UploadReply>(reply.text).stored)
    }

    private fun sendForm(path: String, hub: String, vararg fields: Pair<String, String>): String = send(
        buildJsonObject {
            put("do", "send")
            put("hub", hub)
            put("path", path)
            put("fields", buildJsonObject { fields.forEach { (k, v) -> put(k, v) } })
        },
    ).also { assertTrue(it.getValue("ok").jsonPrimitive.boolean, "$path: $it") }.text("text")

    @Test
    fun `records from a lost hub are accepted through its pages, and an unknown learner is only listed`() {
        ask("fresh", "surnames" to "00105=Renamed", "numbers" to "00118=90118")
        val old = phone()
        old.mark("00101", AttendanceStatus.ABSENT, "Clinic visit")
        old.mark("00102", AttendanceStatus.PRESENT)
        old.mark("00105", AttendanceStatus.LATE)
        old.record(Payload.Submitted(old.rollCall("8A"), old.groups.getValue(old.rollCall("8A").group).members))
        old.mark("00116", AttendanceStatus.PRESENT, className = "8B")
        old.mark("90118", AttendanceStatus.PRESENT, className = "8B")
        old.record(Payload.Submitted(old.rollCall("8B"), old.groups.getValue(old.rollCall("8B").group).members))
        ask("kill")
        ask("fresh", hub = "new")

        val invite = send(buildJsonObject { put("do", "invite"); put("hub", "new"); put("person", TEACHER); put("carryOver", true) })
        val port = ask("info", hub = "new").number("proxyPort")
        val phone = SimPhone(CertificatePin.parse(invite.text("pin")), port)
        assertEquals(
            200, phone.tryPair(PairingInvite(invite.text("url"), invite.text("pin"), invite.text("code")), PreviousPairing(old.device, old.person, old.unsent)),
        )
        phone.sync()
        phone.carry(old, old.recorded.values.toList())

        fun carried() = ask("carried", hub = "new").rows("carried")
        assertEquals(
            old.recorded.values.associateBy { it.id.value },
            carried().associate { it.text("id") to KenaJson.decodeFromString<Event>(it.text("json")) },
        )
        fun states() = ask("registers", "date" to "$today", hub = "new").rows("registers").associate { it.text("class") to it.text("state") }
        assertEquals(setOf("Not started"), states().values.toSet())
        assertEquals(0, ask("info", hub = "new").number("phoneEvents"))
        val page = ask("page", "path" to "/carried", hub = "new").text("text")
        assertTrue("Renamed, Eden (00105)" in page && "Rooibos, Rain (90118)" in page, page)

        fun accept() = sendForm("/carried/accept", "new", "device" to phone.device.value, "person" to old.person.value)
        accept().let { assertTrue("3 records accepted. 4 are still waiting" in it, it) }
        assertEquals("Not submitted: 2 marks", states()["8A"])
        assertEquals("Not submitted: 1 marks", states()["8B"])
        assertEquals(emptyList(), ask("pack", "date" to "$today", hub = "new").rows("absent"))

        fun match(oldNumber: String, new: String) = sendForm(
            "/carried/match", "new", "device" to phone.device.value, "kind" to "LEARNER", "old" to old.learner(oldNumber).value, "new" to new,
        )
        match("00105", phone.learner("00105").value)
        accept().let { assertTrue("2 records accepted. 2 are still waiting" in it, it) }
        assertTrue(states().getValue("8A").startsWith("Submitted"))
        fun pack() = ask("pack", "date" to "$today", hub = "new")
        // Everyone in 8A without a mark, and the one marked absent.
        val absent = listOf("00101", "00103", "00104") + (106..115).map { "00$it" }
        assertEquals(absent, pack().rows("absent").map { it.text("number") }.sorted())
        assertEquals("Not submitted: 1 marks", states()["8B"])

        match("90118", "not-here")
        accept().let { assertTrue("2 records accepted." in it && "still waiting:" !in it, it) }
        assertTrue(states().getValue("8B").startsWith("Submitted"))
        // The learner of that name here was not on the register, so nobody knows about them; they are not absent.
        assertTrue(pack().rows("absent").none { it.text("number") == "00118" })
        val open = pack().rows("notReady").map { it.text("learner") to it.text("why") }
        assertEquals(2, open.size, "$open")
        assertTrue(open.any { "Rooibos, Rain" in it.first && "not on the register" in it.second }, "$open")
        assertTrue(open.any { "1 on this register are not in the learner list" in it.second }, "$open")
        assertTrue("A learner the hub does not know" in ask("page", "path" to "/problems", hub = "new").text("text"))
        assertTrue(carried().all { it.text("accepted") == "true" })
        assertEquals(old.recorded.keys.map { it.value }.toSet(), ask("rows", hub = "new").rows("rows").map { it.text("id") }.toSet())
    }

    @Test
    fun `the hub is killed once enough has arrived, and nothing passes after a dropped reply if so asked`() {
        val phone = phone()
        phone.mark("00101", AttendanceStatus.PRESENT)
        ask("proxy", "mode" to "dropReply", "then" to "offline")
        repeat(2) { assertFailsWith<IOException> { phone.sync() } }
        assertEquals(1, ask("info").number("phoneEvents"))
        assertEquals(1, phone.unsent)
        ask("proxy", "mode" to "pass")
        phone.sync()

        phone.mark("00102", AttendanceStatus.PRESENT)
        val before = ask("info").text("fromPhones").toLong()
        val sending = thread { runCatching { phone.sync() } }
        assertEquals("false", ask("killAt", "events" to "2").text("alive"))
        sending.join()
        ask("start")
        phone.sync()
        val row = ask("rows").rows("rows").last()
        assertEquals(phone.recorded.keys.last().value, row.text("id"))
        assertEquals(listOf("2", "false"), listOf(row.text("sequence"), row.text("uncertain")))
        val info = ask("info")
        assertTrue(info.text("fromPhones").toLong() > before)
        assertEquals(listOf(2, 0, 0), listOf(info.number("phoneEvents"), info.number("refused"), info.number("failed")))
    }

    @Test
    fun `other pages and forms can be reached, and mistakes are answered, not fatal`() {
        assertTrue("Teacher Amber" in ask("page", "path" to "/people").text("text"))
        val saved = send(
            buildJsonObject {
                put("do", "send")
                put("path", "/phones/address")
                put("fields", buildJsonObject { put("url", "https://10.0.2.2:1") })
            },
        )
        assertTrue("https://10.0.2.2:1" in saved.text("text"), "$saved")

        for (wrong in listOf(
            buildJsonObject { put("do", "nonsense") },
            buildJsonObject { put("do", "info"); put("hub", "nobody") },
            buildJsonObject { put("do", "tick"); put("date", "$today"); put("number", "00101") },
            buildJsonObject { put("do", "invite"); put("person", "Nobody") },
            buildJsonObject { put("do", "page"); put("path", "/no-such-page") },
        )) {
            val answer = send(wrong)
            assertFalse(answer.getValue("ok").jsonPrimitive.boolean, "$wrong")
            assertTrue(answer.text("error").isNotEmpty())
        }
        assertEquals("true", ask("info").text("alive"))
    }

    private companion object {
        const val TEACHER = "Teacher Amber"
    }
}
