package org.kena.hub.api

import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.kena.core.GroupId
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.LinkedCard
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.QrCard
import org.kena.hub.MINUTE
import org.kena.hub.TestHub
import org.kena.hub.data.HubDataException
import org.kena.hub.data.ProblemKind
import org.kena.hub.withServer

class CardAndGroupTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub
    private lateinit var learners: List<Learner>
    private val teacher = MadeUpSchool.teachers[0].id
    private val clerk = MadeUpSchool.clerk.id
    private val card = QrCard.random()

    @BeforeTest
    fun open() {
        hub = TestHub(folder)
        learners = hub.importSchool()
    }

    @AfterTest
    fun close() = hub.close()

    private fun link(n: Int) = Payload.CardLinked(learners[n].id, listOf(card))

    @Test
    fun `a card is not moved, and the phone is sent the true owner again`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        p.upload(p.event(link(0)))
        val cursor = p.changes().first.cursor
        assertEquals(1, p.upload(p.event(link(1))).stored.size)
        assertEquals(listOf(LinkedCard(card, learners[0].id)), hub.store.cards())
        assertEquals(listOf(LinkedCard(card, learners[0].id)), p.changes(cursor).first.cards)
        assertEquals(listOf(ProblemKind.CARD_TAKEN to card.text), hub.store.problems().map { it.kind to it.detail })
    }

    @Test
    fun `a blocked card works again when linked to the same learner, and late events do not undo newer ones`() =
        withServer(hub) { phone ->
            val p = phone().pair(teacher)
            val oldLink = p.event(link(0))
            hub.clock.advance(MINUTE)
            val block = p.event(Payload.CardBlocked(card))
            hub.clock.advance(MINUTE)
            val newLink = p.event(link(0))

            p.upload(block)
            assertEquals(ProblemKind.UNKNOWN_CARD, hub.store.problems().single().kind)
            // The link made before the block arrives after it: the card stays blocked.
            p.upload(oldLink)
            assertEquals(false, hub.store.cards().single().active)
            p.upload(newLink)
            assertEquals(true, hub.store.cards().single().active)

            // And a block that is older than the link does not take the card away.
            val q = phone().pair(clerk)
            hub.clock.advance(-90_000)
            val oldBlock = q.event(Payload.CardBlocked(card))
            hub.clock.advance(90_000)
            q.upload(oldBlock)
            assertEquals(true, hub.store.cards().single().active)
        }

    @Test
    fun `a phone cannot save a register class, and unknown members are left out`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val registerClass = hub.store.groups().first { it.name == "8A" }
        assertEquals(1, p.upload(p.event(Payload.GroupSaved(registerClass.id, "Mine", emptyList()))).stored.size)
        assertEquals(registerClass, hub.store.groups().single { it.id == registerClass.id })
        assertEquals(ProblemKind.GROUP_NOT_ALLOWED, hub.store.problems().single().kind)

        val id = GroupId("maths")
        p.upload(p.event(Payload.GroupSaved(id, "Maths", listOf(learners[0].id, LearnerId("who")))))
        assertEquals(listOf(learners[0].id), hub.store.groups().single { it.id == id }.members)
        assertTrue(hub.store.problems().any { it.kind == ProblemKind.UNKNOWN_LEARNER && it.detail == "who" })
    }

    @Test
    fun `an older group arriving late does not overwrite a newer one`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val id = GroupId("art")
        val older = p.event(Payload.GroupSaved(id, "Art", listOf(learners[0].id)))
        hub.clock.advance(MINUTE)
        val newer = p.event(Payload.GroupSaved(id, "Art 2", listOf(learners[1].id)))
        p.upload(newer)
        p.upload(older)
        assertEquals("Art 2", hub.store.groups().single { it.id == id }.name)
        assertEquals(listOf(learners[1].id), hub.store.groups().single { it.id == id }.members)
    }

    @Test
    fun `QR cards are issued once, recorded by the clerk's hub device, which is not a phone`() {
        val ids = learners.take(3).map { it.id }
        assertEquals(3, hub.store.issueQrCards(ids, clerk).size)
        assertTrue(hub.store.issueQrCards(ids, clerk).isEmpty())
        assertEquals(3, hub.store.cards().size)
        assertEquals(3, hub.count("event"))
        assertTrue(hub.store.phones().isEmpty())
    }

    @Test
    fun `what the hub pages record follows the same rules as a phone`() {
        val incident = Payload.Incident(learners[0].id, "D501", 5, 50)
        val recorded = hub.store.record(MadeUpSchool.principal.id, incident)
        assertFailsWith<HubDataException> { hub.store.record(teacher, incident.copy(level = 1, code = "D101"), recorded.id) }
        assertFailsWith<HubDataException> { hub.store.record(clerk, Payload.IncidentReview(recorded.id, true)) }
        assertEquals(1, hub.count("event"))
        assertEquals(0, hub.count("refused_event"))
        val second = hub.store.record(MadeUpSchool.principal.id, incident)
        assertEquals(2, second.sequence)
    }
}
