package org.kena.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.PinStore
import org.kena.app.sync.PairOutcome
import org.kena.core.DeviceId
import org.kena.core.MadeUpSchool
import org.kena.core.PairingInvite
import org.kena.core.Payload
import org.kena.core.PersonId
import org.kena.core.PreviousPairing

@RunWith(AndroidJUnit4::class)
class PairingTest {
    private lateinit var phone: TestPhone
    private lateinit var hub: FakeHub
    private val db get() = phone.db

    @Before
    fun open() {
        phone = TestPhone()
        hub = FakeHub()
    }

    @After
    fun close() {
        phone.close()
        hub.close()
    }

    private fun invite(of: FakeHub = hub) = PairingInvite(of.url, of.pin, "123456")

    private suspend fun pair(sameHubOnly: Boolean = false, invite: PairingInvite = invite()) =
        phone.app.pairing.pair(invite, sameHubOnly)

    private fun message(outcome: PairOutcome) = (outcome as PairOutcome.Failed).message

    private suspend fun pairedWithWaitingEvents() {
        phone.link(hub)
        phone.download(cursor = 9)
        phone.app.pins.set("4826")
        phone.app.recorder.record(Payload.CardLinked(MadeUpSchool.learners[0].id, listOf(MadeUpSchool.cards[2].card)))
    }

    @Test
    fun aFirstPairingSendsNoPreviousOneAndStartsFromZero() = runBlocking {
        assertEquals(PairOutcome.Done, pair())

        val link = db.hubLink().get()!!
        assertEquals("token-2", link.token)
        assertEquals(0L, link.cursor)
        assertEquals("teacher-01", link.personId)
        assertNull(hub.pairRequests.single().previous)
    }

    @Test
    fun pairingAgainTellsTheHubWhatWaitsAndAsksForANewPin() = runBlocking {
        pairedWithWaitingEvents()

        assertEquals(PairOutcome.Done, pair())

        assertEquals(
            PreviousPairing(DeviceId("device-1"), PersonId("teacher-01"), unsent = 1),
            hub.pairRequests.single().previous,
        )
        assertEquals(0L, db.hubLink().get()!!.cursor)
        assertNull(db.settings().get(PinStore.HASH))
        assertEquals(1, db.events().waitingCount())
    }

    @Test
    fun anotherPersonWithUnsentEventsIsExplainedAndNothingChanges() = runBlocking {
        pairedWithWaitingEvents()
        hub.pairStatus = 409

        val text = message(pair())

        assertTrue(text, "1 record(s) from Teacher Amber" in text)
        assertEquals("token-1", db.hubLink().get()!!.token)
        assertNotNull(db.settings().get(PinStore.HASH))
    }

    @Test
    fun badCodesAndTooManyTriesAreExplained() = runBlocking {
        hub.pairStatus = 403
        assertTrue("wrong" in message(pair()))
        hub.pairStatus = 429
        assertTrue("Wait a minute" in message(pair()))
        assertNull(db.hubLink().get())
    }

    @Test
    fun theCodeIsNotSentToAComputerWithAnotherCertificate() = runBlocking {
        FakeHub().use { other ->
            val outcome = pair(invite = PairingInvite(other.url, hub.pin, "123456"))

            assertTrue(outcome is PairOutcome.Failed)
            assertTrue(other.pairRequests.isEmpty())
            assertTrue(other.requests.isEmpty())
        }
    }

    @Test
    fun aForgottenPinCannotBeResetByAnotherHub() = runBlocking {
        pairedWithWaitingEvents()
        FakeHub().use { other ->
            val outcome = pair(sameHubOnly = true, invite = invite(other))

            assertEquals("This is not your school's hub.", message(outcome))
            assertTrue(other.requests.isEmpty())
            assertNotNull(db.settings().get(PinStore.HASH))
        }
        assertEquals(PairOutcome.Done, pair(sameHubOnly = true))
    }
}
