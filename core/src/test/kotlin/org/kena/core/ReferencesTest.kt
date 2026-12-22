package org.kena.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReferencesTest {
    private val group = rollCall.group
    private val other = GroupId("new-group")

    /** What each kind of event names, and the same event with every one of those IDs replaced. */
    private val cases = listOf(
        Triple(mark(ann, AttendanceStatus.LATE, reason = "bus"), setOf(ann) to group,
            mark(new(ann), AttendanceStatus.LATE, rollCall.copy(group = other), "bus")),
        Triple(submitted(ann, ben), setOf(ann, ben) to group,
            submitted(new(ann), new(ben), session = rollCall.copy(group = other))),
        Triple(Payload.Incident(ann, "D101", 1, 2, "note", "gate"), setOf(ann) to null,
            Payload.Incident(new(ann), "D101", 1, 2, "note", "gate")),
        Triple(Payload.CardLinked(ann, emptyList()), setOf(ann) to null, Payload.CardLinked(new(ann), emptyList())),
        Triple(Payload.GroupSaved(group, "Maths", listOf(ben, cat)), setOf(ben, cat) to group,
            Payload.GroupSaved(other, "Maths", listOf(new(ben), new(cat)))),
        Triple(Payload.IncidentReview(EventId("e"), true), emptySet<LearnerId>() to null, Payload.IncidentReview(EventId("e"), true)),
        Triple(Payload.Withdrawn("wrong"), emptySet<LearnerId>() to null, Payload.Withdrawn("wrong")),
    )

    private fun new(learner: LearnerId) = LearnerId("new-${learner.value}")

    @Test
    fun `every learner and group an event names is found and replaced, and nothing else changes`() {
        for ((payload, names, changed) in cases) {
            assertEquals(names, payload.learners() to payload.group(), "$payload")
            assertEquals(changed, payload.withIds(::new) { other }, "$payload")
        }
    }

    @Test
    fun `messages from a version without the new fields can still be read`() {
        val reply = KenaJson.decodeFromString<UploadReply>("""{"stored":[],"refused":[],"hubTimeMillis":1}""")
        assertEquals(emptyList(), reply.failed)
        assertNull(KenaJson.decodeFromString<StoredReply>("""{"sequences":[{"first":1,"last":3}],"hubTimeMillis":1}""").carried)
        val pair = KenaJson.decodeFromString<PairRequest>("""{"code":"1","deviceName":"x","sentAtMillis":1}""")
        assertNull(pair.elsewhere)
        assertEquals(
            false,
            KenaJson.decodeFromString<PairReply>("""{"device":"d","person":"p","token":"t","hubTimeMillis":1}""").carryOver,
        )
    }
}
