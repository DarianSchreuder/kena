package org.kena.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

class SyncTest {
    private val qr = QrCard.random(java.util.Random(5))
    private val device = DeviceId("phone-${teacherA.id.value}")

    private val payloads = listOf(
        mark(ann, AttendanceStatus.LATE, periodTwo, "bus"),
        mark(ann, AttendanceStatus.PRESENT),
        submitted(ann, ben),
        Payload.Incident(ann, "D101", 1, 1, "note", "hall"),
        Payload.Incident(ann, "M1", null, 5),
        Payload.IncidentReview(EventId("i"), true),
        Payload.CardLinked(ann, listOf(qr, LfCard.of(0xA1B2C3, 24), HfCard.parse("04A1B2C3")!!)),
        Payload.CardBlocked(LfCard.of(0x0F00A1B2C3, 40)),
        Payload.GroupSaved(GroupId("g"), "Maths", listOf(ann, ben)),
        Payload.Withdrawn("mistake"),
    )

    private fun event(payload: Payload, replaces: String? = null) =
        Event(EventId("e1"), device, teacherA.id, 7, 1_000, -50, payload, replaces?.let(::EventId))

    private fun json(event: Event) = KenaJson.encodeToJsonElement(event).jsonObject

    private fun jsonOf(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun reason(raw: JsonObject, person: Person = teacherA) =
        assertIs<Received.Refused>(receive(3, raw, device, person)).refusal.reason

    private fun reason(event: Event, person: Person = teacherA) = reason(json(event), person)

    @Test
    fun `every payload type survives JSON`() {
        for (payload in payloads) {
            val original = event(payload, replaces = "old")
            val decoded = KenaJson.decodeFromString<Event>(KenaJson.encodeToString(original))
            assertEquals(original, decoded)
        }
    }

    @Test
    fun `payload types and card IDs travel under their protocol names`() {
        val names = payloads.map { (json(event(it))["payload"] as JsonObject)["type"] }.toSet()
        val expected = listOf(
            "attendance", "submitted", "incident", "incidentReview", "cardLinked", "cardBlocked", "groupSaved", "withdrawn",
        )
        assertEquals(expected.map(::JsonPrimitive).toSet(), names)
        val text = KenaJson.encodeToString(event(payloads[0]))
        assertTrue("\"2027-01-20\"" in text)
        assertTrue("\"LF:0F00A1B2C3\"" in KenaJson.encodeToString(event(Payload.CardBlocked(LfCard.of(0x0F00A1B2C3, 40)))))
    }

    @Test
    fun `an upload survives JSON and every event in it is readable`() {
        val events = payloads.mapIndexed { i, payload ->
            event(payload, replaces = "old").copy(id = EventId("e$i"), sequence = i + 1L)
        }
        val sent = KenaJson.encodeToString(UploadRequest.of(5, events))
        val got = KenaJson.decodeFromString<UploadRequest>(sent)
        assertEquals(5, got.sentAtMillis)
        val read = got.events.mapIndexed { i, raw -> receive(i, raw, device, MadeUpSchool.principal.copy(id = teacherA.id)) }
        assertEquals(events.map { Received.Readable(it) }, read)
    }

    @Test
    fun `replies and stored events survive JSON`() {
        val reply = UploadReply(listOf(EventId("a")), listOf(Refusal(1, null, RefusalReason.UNREADABLE)), 9)
        assertEquals(reply, KenaJson.decodeFromString<UploadReply>(KenaJson.encodeToString(reply)))
        val changes = ChangesReply(
            cursor = 4, more = false, hubTimeMillis = 9, reset = true,
            learners = MadeUpSchool.learners.take(2), groups = MadeUpSchool.registerClasses.take(1),
            cards = MadeUpSchool.cards.take(2), people = MadeUpSchool.people, codes = MadeUpSchool.codes,
        )
        assertEquals(changes, KenaJson.decodeFromString<ChangesReply>(KenaJson.encodeToString(changes)))
        val stored = TimedEvent(event(payloads[0]), 950, timeUncertain = true)
        assertEquals(stored, KenaJson.decodeFromString<TimedEvent>(KenaJson.encodeToString(stored)))
    }

    @Test
    fun `unknown JSON fields are ignored`() {
        val original = event(payloads[0])
        val raw = json(original)
        val payload = raw["payload"] as JsonObject
        val extra = JsonObject(
            raw + ("newField" to JsonPrimitive(1)) +
                ("payload" to JsonObject(payload + ("another" to JsonPrimitive("x")))),
        )
        assertEquals(Received.Readable(original), receive(0, extra, device, teacherA))
    }

    private fun assertUnreadable(raw: JsonObject, id: String?) {
        val expected = Received.Refused(Refusal(3, id?.let(::EventId), RefusalReason.UNREADABLE))
        assertEquals(expected, receive(3, raw, device, teacherA), raw.toString())
    }

    private fun broken(payload: Payload, from: String, to: String): JsonObject {
        val text = KenaJson.encodeToString(event(payload))
        check(from in text)
        return jsonOf(text.replace(from, to))
    }

    @Test
    fun `events the hub cannot read are refused with their ID and place`() {
        val attendance = mark(ann, AttendanceStatus.LATE, periodTwo)
        assertUnreadable(broken(attendance, "\"attendance\"", "\"detention\""), "e1")
        assertUnreadable(broken(attendance, "2027-01-20", "2027-02-30"), "e1")
        assertUnreadable(broken(attendance, "2027-01-20", "20/01/2027"), "e1")
        assertUnreadable(broken(attendance, "\"LATE\"", "\"SLEEPING\""), "e1")
        assertUnreadable(broken(attendance, "\"period\":2", "\"period\":13"), "e1")
        assertUnreadable(broken(attendance, "\"sequence\":7", "\"sequence\":\"seven\""), "e1")
        val blocked = Payload.CardBlocked(LfCard.of(0xA1B2C3, 24))
        assertUnreadable(broken(blocked, "LF:A1B2C3", "LF:A1B2"), "e1")
        assertUnreadable(broken(blocked, "LF:A1B2C3", "QR:KNWRONG"), "e1")
        assertUnreadable(broken(blocked, "LF:A1B2C3", "A1B2C3"), "e1")
        assertUnreadable(broken(blocked, "\"card\":\"LF:A1B2C3\"", "\"card\":null"), "e1")
    }

    @Test
    fun `empty and malformed objects are refused without throwing`() {
        assertUnreadable(jsonOf("{}"), null)
        assertUnreadable(jsonOf("""{"id":"x"}"""), "x")
        assertUnreadable(jsonOf("""{"id":5}"""), null)
        assertUnreadable(jsonOf("""{"id":null}"""), null)
        assertUnreadable(jsonOf("""{"id":{"a":1}}"""), null)
        assertUnreadable(jsonOf("""{"id":["x"]}"""), null)
        val raw = json(event(payloads[0]))
        for (key in raw.keys) {
            assertUnreadable(JsonObject(raw - key), if (key == "id") null else "e1")
        }
        for (bad in listOf("null", "5", "\"x\"", "[]", "{}", """{"type":5}""")) {
            assertUnreadable(JsonObject(raw + ("payload" to Json.parseToJsonElement(bad))), "e1")
        }
    }

    @Test
    fun `an event from another device or person is refused`() {
        val good = event(payloads[0])
        assertEquals(RefusalReason.WRONG_DEVICE, reason(good.copy(device = DeviceId("other"))))
        assertEquals(RefusalReason.WRONG_PERSON, reason(good.copy(person = teacherB.id)))
        val refusal = assertIs<Received.Refused>(receive(3, json(good), device, teacherB)).refusal
        assertEquals(Refusal(3, EventId("e1"), RefusalReason.WRONG_PERSON), refusal)
    }

    @Test
    fun `events that make no sense are invalid`() {
        val good = event(payloads[0])
        val invalid = listOf(
            good.copy(sequence = 0),
            good.copy(sequence = -1),
            good.copy(id = EventId(" ")),
            good.copy(replaces = good.id),
            event(Payload.Withdrawn("no target")),
            event(submitted()),
            event(submitted(ann, ann)),
            event(Payload.Incident(ann, " ", 1, 1)),
            event(Payload.Incident(ann, "D101", 0, 1)),
            event(Payload.Incident(ann, "D101", 6, 1)),
            event(Payload.CardLinked(ann, emptyList())),
            event(Payload.CardLinked(ann, listOf(qr, HfCard.parse("08A1B2C3")!!))),
            event(Payload.GroupSaved(GroupId("g"), " ", listOf(ann))),
        )
        for (bad in invalid) assertEquals(RefusalReason.INVALID, reason(bad), bad.toString())
    }

    @Test
    fun `only the principal or a designated person may send a review`() {
        val review = event(Payload.IncidentReview(EventId("i"), true))
        for (role in Role.entries) {
            val person = teacherA.copy(role = role)
            val result = receive(0, json(review), device, person)
            if (role == Role.PRINCIPAL || role == Role.DESIGNATED) {
                assertEquals(Received.Readable(review), result)
            } else {
                assertEquals(RefusalReason.NOT_ALLOWED, assertIs<Received.Refused>(result).refusal.reason, role.name)
            }
        }
    }

    private fun replaces(old: Payload, new: Payload, author: Person, originalBy: Person = teacherA): Boolean {
        val original = event(old).copy(id = EventId("old"), person = originalBy.id)
        return mayReplace(original, event(new, replaces = "old").copy(person = author.id), author) { level(it) }
    }

    @Test
    fun `teachers correct only their own events, other roles correct anyone's`() {
        val old = mark(ann, AttendanceStatus.ABSENT)
        val new = mark(ann, AttendanceStatus.PRESENT)
        assertTrue(replaces(old, new, teacherA))
        assertFalse(replaces(old, new, teacherB))
        assertFalse(replaces(old, Payload.Withdrawn("x"), teacherB))
        for (author in listOf(MadeUpSchool.clerk, MadeUpSchool.deputy, MadeUpSchool.principal)) {
            assertTrue(replaces(old, new, author), author.name)
            assertTrue(replaces(old, Payload.Withdrawn("x"), author), author.name)
        }
    }

    @Test
    fun `a replacement must be about the same thing`() {
        val attendance = mark(ann, AttendanceStatus.ABSENT)
        val submission = submitted(ann)
        val incident = Payload.Incident(ann, "D101", 1, 1)
        val review = Payload.IncidentReview(EventId("i"), true)
        val group = Payload.GroupSaved(GroupId("g"), "Maths", listOf(ann))
        val linked = Payload.CardLinked(ann, listOf(qr))
        val blocked = Payload.CardBlocked(qr)
        val table = listOf(
            Triple(attendance, mark(ann, AttendanceStatus.LATE), true),
            Triple(attendance, mark(ben, AttendanceStatus.ABSENT), false),
            Triple(attendance, mark(ann, AttendanceStatus.ABSENT, periodTwo), false),
            Triple(submission, submitted(ann, ben), true),
            Triple(submission, submitted(ann, session = periodTwo), false),
            Triple(incident, incident.copy(code = "D201", level = 2), true),
            Triple(incident, incident.copy(learner = ben), false),
            Triple(review, review.copy(accepted = false), true),
            Triple(review, review.copy(incident = EventId("j")), false),
            Triple(group, group.copy(name = "Art", members = listOf(ben)), true),
            Triple(group, group.copy(group = GroupId("h")), false),
            Triple(linked, linked, false),
            Triple(blocked, blocked, false),
            Triple(attendance, submission, false),
            Triple(submission, attendance, false),
            Triple(incident, review, false),
        )
        // Only the principal or deputy can change a review, so those rows need the principal.
        fun author(old: Payload) = if (old is Payload.IncidentReview) MadeUpSchool.principal else teacherA
        for ((old, new, allowed) in table) {
            assertEquals(allowed, replaces(old, new, author(old), author(old)), "$old with $new")
        }
        for (old in listOf(attendance, submission, incident, review, group, linked, blocked)) {
            assertTrue(replaces(old, Payload.Withdrawn("x"), author(old), author(old)), "withdraw $old")
        }
    }

    @Test
    fun `a withdrawal cannot be replaced, and the replacement must name the original`() {
        val mark = mark(ann, AttendanceStatus.ABSENT)
        assertFalse(replaces(Payload.Withdrawn("x"), mark, MadeUpSchool.principal))
        assertFalse(replaces(Payload.Withdrawn("x"), Payload.Withdrawn("y"), teacherA))
        val original = event(mark).copy(id = EventId("old"))
        assertFalse(mayReplace(original, event(mark, replaces = "other"), teacherA) { level(it) })
        assertFalse(mayReplace(original, event(mark), teacherA) { level(it) })
    }

    @Test
    fun `the clock offset is hub time minus phone time`() {
        assertEquals(500, Clock.offset(1_500, 1_000))
        assertEquals(-500, Clock.offset(1_000, 1_500))
    }

    @Test
    fun `an event's hub time uses the offset known when it was made`() {
        val made = event(payloads[0]).copy(phoneTimeMillis = 10_000_000, clockOffsetMillis = 3_000_000)
        val timed = Clock.toHubTime(made, offsetAtUpload = 0)
        assertEquals(13_000_000, timed.hubTimeMillis)
        assertTrue(timed.timeUncertain)
    }

    @Test
    fun `a clock change beyond the tolerance makes the time uncertain`() {
        val made = event(payloads[0]).copy(clockOffsetMillis = -50)
        val limit = Clock.TOLERANCE_MILLIS
        assertEquals(120_000, limit)
        for (drift in listOf(0L, 1L, limit, -limit)) {
            assertFalse(Clock.toHubTime(made, -50 + drift).timeUncertain, "drift $drift")
        }
        for (drift in listOf(limit + 1, -limit - 1, 3_600_000L)) {
            assertTrue(Clock.toHubTime(made, -50 + drift).timeUncertain, "drift $drift")
        }
    }
}
