package org.kena.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import java.net.ServerSocket
import java.time.LocalDate
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.HubLinkRow
import org.kena.app.data.PhotoRow
import org.kena.app.sync.PairOutcome
import org.kena.app.sync.SyncOutcome
import org.kena.app.sync.SyncSettings
import org.kena.app.ui.watchSchool
import org.kena.core.AttendanceStatus
import org.kena.core.ChangesReply
import org.kena.core.MadeUpSchool
import org.kena.core.PairingInvite
import org.kena.core.Payload
import org.kena.core.Refusal
import org.kena.core.RefusalReason
import org.kena.core.SessionKey

@RunWith(AndroidJUnit4::class)
class SyncEngineTest {
    private lateinit var phone: TestPhone
    private lateinit var hub: FakeHub
    private val db get() = phone.db
    private val learners = MadeUpSchool.learners

    @Before
    fun open() = runBlocking {
        phone = TestPhone()
        hub = FakeHub()
        phone.link(hub)
    }

    @After
    fun close() {
        phone.close()
        hub.close()
    }

    private suspend fun record(count: Int, note: String = "") = repeat(count) {
        phone.app.recorder.record(Payload.Incident(learners[it].id, "D101", 1, 1, note.ifEmpty { null }))
    }

    private suspend fun sync() = phone.app.engine.sync()

    private suspend fun waiting() = db.events().waitingCount()

    /** Another certificate is another computer. A hub that stops while the phone connects is only out of reach. */
    @Test
    fun onlyAnotherCertificateIsCalledAnotherComputer() = runBlocking {
        record(1)
        FakeHub().use { other ->
            db.hubLink().save(db.hubLink().get()!!.copy(url = other.url))

            val outcome = sync()

            assertTrue("$outcome", outcome is SyncOutcome.Failed && "is not your school's hub" in outcome.message)
            assertEquals(emptyList<Any>(), other.requests)
        }
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { dying ->
            thread(isDaemon = true) {
                // Takes the first bytes of the handshake, then hangs up.
                runCatching { while (true) dying.accept().use { it.getInputStream().read(ByteArray(8192)) } }
            }
            val url = "https://127.0.0.1:${dying.localPort}"
            db.hubLink().save(db.hubLink().get()!!.copy(url = url))

            val outcome = sync()
            val pairing = phone.app.pairing.pair(PairingInvite(url, hub.pin, "123456"), sameHubOnly = false)

            assertTrue("$outcome", outcome is SyncOutcome.Failed && "Could not reach the hub" in outcome.message)
            assertTrue("$pairing", pairing is PairOutcome.Failed && "Could not reach the hub" in pairing.message)
        }
        assertEquals(1, waiting())
    }

    @Test
    fun downloadsThenSendsInOrderThenDownloadsAgain() = runBlocking {
        record(3)
        hub.changes = { hub.page(school(5)) }

        assertEquals(SyncOutcome.Done, sync())

        assertEquals(
            listOf("GET /v1/status", "GET /v1/stored", "GET /v1/changes", "POST /v1/events", "GET /v1/changes"),
            hub.requests.map { it.first },
        )
        assertEquals(listOf(1L, 2L, 3L), hub.stored.values.map { it.sequence })
        assertEquals(0, waiting())
        assertEquals(5L, db.hubLink().get()!!.cursor)
        assertEquals(30, db.watchSchool().first().learners.size)
        assertNotNull(db.settings().get(SyncSettings.LAST_CONTACT))
    }

    @Test
    fun aConnectionDroppedBeforeOrAfterTheHubGotTheEventsLosesAndDoublesNothing() = runBlocking {
        for (fault in listOf(Fault.DROP_BEFORE, Fault.DROP_AFTER, Fault.TOO_SLOW)) {
            record(2)
            hub.fault = fault
            assertTrue("$fault", sync() is SyncOutcome.Failed)
            assertEquals("$fault", 2, waiting())

            hub.fault = Fault.NONE
            assertEquals("$fault", SyncOutcome.Done, sync())
            assertEquals("$fault", 0, waiting())
        }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), hub.stored.values.map { it.sequence })
    }

    @Test
    fun onlyEventsInTheReplyChangeState() = runBlocking {
        record(4)
        // Confirms the first, refuses the second, and says nothing about the rest, once.
        var first = true
        hub.onUpload = { events ->
            if (first) {
                first = false
                hub.reply(events.take(1), listOf(hub.refuse(1, events[1])))
            } else {
                hub.store(events)
                hub.reply(events)
            }
        }

        sync()

        assertEquals(listOf(4, 2), hub.uploadSizes)
        assertEquals(0, waiting())
        assertEquals(listOf(2L), db.events().refused().map { it.sequence })
        assertEquals("NOT_ALLOWED", db.events().refused().single().refusal)
    }

    @Test
    fun aReplyThatConfirmsNothingDoesNotLoop() = runBlocking {
        record(2)
        hub.onUpload = { hub.reply(emptyList()) }

        sync()

        assertEquals(listOf(2), hub.uploadSizes)
        assertEquals(2, waiting())
    }

    @Test
    fun aRevokedPhoneKeepsEverythingAndSaysToPairAgain() = runBlocking {
        phone.download()
        record(2)
        hub.revoked = true

        assertEquals(SyncOutcome.PairAgain, sync())

        assertEquals(2, waiting())
        assertEquals(30, db.watchSchool().first().learners.size)
        assertEquals("true", db.settings().get(SyncSettings.PAIR_AGAIN))
    }

    @Test
    fun aBatchTooBigIsHalved() = runBlocking {
        record(8)
        hub.onUpload = { events ->
            if (events.size > 2) {
                hub.error(413)
            } else {
                hub.store(events)
                hub.reply(events)
            }
        }

        assertEquals(SyncOutcome.Done, sync())

        assertEquals(8, hub.stored.size)
        assertEquals(listOf(8, 4, 2, 2, 2, 2), hub.uploadSizes)
    }

    @Test
    fun oneEventTooBigStaysAndDoesNotHoldUpTheOthers() = runBlocking {
        record(1, note = "x".repeat(100))
        record(3)
        hub.onUpload = { events ->
            if (events.any { (it.payload as Payload.Incident).note != null }) {
                hub.error(413)
            } else {
                hub.store(events)
                hub.reply(events)
            }
        }

        val outcome = sync()

        assertTrue((outcome as SyncOutcome.Failed).message.startsWith("1 record"))
        assertEquals(listOf(2L, 3L, 4L), hub.stored.values.map { it.sequence })
        assertEquals(listOf(1L), db.events().waiting(10).map { it.sequence })
    }

    @Test
    fun largeEventsAreSplitIntoRequestsUnderTheLimit() = runBlocking {
        record(6, note = "y".repeat(1_500_000))

        assertEquals(SyncOutcome.Done, sync())

        assertEquals(listOf(3, 3), hub.uploadSizes)
    }

    @Test
    fun aHubWithAnotherCertificateGetsNothing() = runBlocking {
        record(1)
        FakeHub().use { other ->
            db.hubLink().save(HubLinkRow(1, other.url, hub.pin, "token-1", "device-1", "teacher-01", 0))
            phone.discovered = listOf(other.url)

            assertTrue(sync() is SyncOutcome.Failed)

            assertEquals(emptyList<Pair<String, String?>>(), other.requests)
            assertEquals(1, waiting())
        }
    }

    @Test
    fun aHubThatMovedIsFoundByDiscoveryAndRemembered() = runBlocking {
        db.hubLink().setUrl("https://localhost:1")
        phone.discovered = listOf(hub.url)

        assertEquals(SyncOutcome.Done, sync())

        assertEquals(hub.url, db.hubLink().get()!!.url)
        // The status page is asked without the token.
        assertNull(hub.requests.first().second)
    }

    @Test
    fun resetClearsTheCopiesAndStartsAgainWithoutTouchingEvents() = runBlocking {
        phone.download(cursor = 40)
        record(1)
        hub.changes = { since ->
            if (since == 40L) hub.page(ChangesReply(0, true, hub.time(), reset = true))
            else hub.page(school(90).copy(learners = school(90).learners.take(5)))
        }

        assertEquals(SyncOutcome.Done, sync())

        assertEquals(5, db.watchSchool().first().learners.size)
        assertEquals(90L, db.hubLink().get()!!.cursor)
        assertEquals(1, hub.stored.size)
    }

    @Test
    fun aHubThatAlwaysSaysResetIsNotAskedForEver() = runBlocking {
        hub.changes = { hub.page(ChangesReply(0, true, hub.time(), reset = true)) }

        assertTrue(sync() is SyncOutcome.Failed)

        assertEquals(2, hub.requests.count { it.first == "GET /v1/changes" })
    }

    @Test
    fun anInterruptedDownloadCarriesOnFromTheSavedCursor() = runBlocking {
        val asked = mutableListOf<Long>()
        var broken = true
        hub.changes = { since ->
            asked += since
            when {
                since == 0L -> hub.page(school(3).copy(more = true))
                broken -> hub.error(500)
                else -> hub.page(ChangesReply(6, false, hub.time()))
            }
        }

        assertTrue(sync() is SyncOutcome.Failed)
        assertEquals(3L, db.hubLink().get()!!.cursor)
        assertEquals(30, db.watchSchool().first().learners.size)

        broken = false
        asked.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(listOf(3L), asked)
        assertEquals(6L, db.hubLink().get()!!.cursor)
    }

    @Test
    fun eventsARestoredHubLostAreSentAgainButOnlyThisDevices() = runBlocking {
        phone.link(hub, device = "old-device")
        record(2)
        sync()
        phone.link(hub)
        record(2)
        sync()
        hub.stored.clear()
        hub.lastSequence = 3
        hub.uploadSizes.clear()
        var restored = true
        hub.onUpload = { events ->
            hub.store(events)
            // The hub holds the events again once it has them.
            if (restored) hub.lastSequence = null
            restored = false
            hub.reply(events)
        }

        assertEquals(SyncOutcome.Done, sync())

        assertEquals(listOf(4L), hub.stored.values.map { it.sequence })
        assertEquals(0, waiting())
    }

    @Test
    fun aRestoredHubGetsLostOriginalsBeforeTheirCorrectionInOneSync() = runBlocking {
        phone.download()
        val session = SessionKey(MadeUpSchool.registerClasses[0].id, LocalDate.now())
        val registers = phone.app.registers
        repeat(3) { registers.mark(session, learners[it].id, AttendanceStatus.PRESENT, null) }
        sync()
        // Restored from a backup made after the first event.
        hub.stored.values.removeAll { it.sequence > 1 }
        registers.mark(session, learners[2].id, AttendanceStatus.LATE, null)
        hub.uploadSizes.clear()
        // As the protocol says: a correction of an event the hub does not have is refused.
        hub.onUpload = { events ->
            val refused = mutableListOf<Refusal>()
            val accepted = events.filterIndexed { index, event ->
                val known = event.replaces == null || event.replaces!!.value in hub.stored
                if (known) hub.store(listOf(event)) else refused += Refusal(index, event.id, RefusalReason.INVALID)
                known
            }
            hub.reply(accepted, refused)
        }

        assertEquals(SyncOutcome.Done, sync())

        assertEquals(listOf(3), hub.uploadSizes)
        assertEquals(listOf(1L, 2L, 3L, 4L), hub.stored.values.map { it.sequence })
        assertEquals(emptyList<Any>(), db.events().refused())
        assertEquals(0, waiting())
    }

    @Test
    fun aWrongPhoneClockIsMeasuredAndLeftAloneInStoredEvents() = runBlocking {
        record(1)
        phone.clockAheadMillis = 60 * 60_000
        sync()
        record(1)

        val offsets = db.events().let { listOf(hub.stored.values.first().clockOffsetMillis, it.waiting(1).single().clockOffsetMillis) }
        assertEquals(0L, offsets[0])
        assertEquals(-60 * 60_000.0, offsets[1].toDouble(), 5000.0)
    }

    @Test
    fun photosGoUpAndMissingOnesComeDown() = runBlocking {
        val mine = learners[0].id.value
        val theirs = learners[1]
        phone.download()
        db.school().putPhoto(PhotoRow(mine, null, byteArrayOf(1, 2, 3)))
        hub.photos[theirs.id.value] = byteArrayOf(4, 5)
        hub.changes = { hub.page(ChangesReply(2, false, hub.time(), learners = listOf(theirs.copy(photoVersion = "v7")))) }

        assertEquals(SyncOutcome.Done, sync())

        assertArrayEquals(byteArrayOf(1, 2, 3), hub.photos[mine])
        assertEquals("uploaded-1", db.school().photo(mine)!!.version)
        assertArrayEquals(byteArrayOf(4, 5), db.school().photo(theirs.id.value)!!.jpeg)
        assertEquals("v7", db.school().photo(theirs.id.value)!!.version)
    }

    @Test
    fun aSyncedRegisterIsNotSentTwice() = runBlocking {
        phone.download()
        val session = SessionKey(MadeUpSchool.registerClasses[0].id, LocalDate.now())
        phone.app.registers.mark(session, learners[0].id, AttendanceStatus.PRESENT, null)

        sync()
        sync()

        assertEquals(listOf(1), hub.uploadSizes)
    }
}
