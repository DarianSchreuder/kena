package org.kena.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.EventRow
import org.kena.app.data.HUB_HAS_COPY
import org.kena.app.data.SyncState
import org.kena.app.sync.Outbox
import org.kena.app.sync.PairOutcome
import org.kena.app.sync.SyncOutcome
import org.kena.app.sync.SyncSettings
import org.kena.app.ui.watchSchool
import org.kena.core.AttendanceStatus
import org.kena.core.CarriedKind
import org.kena.core.CarriedName
import org.kena.core.ChangesReply
import org.kena.core.DeviceId
import org.kena.core.ElsewhereRecords
import org.kena.core.Event
import org.kena.core.Failure
import org.kena.core.KenaJson
import org.kena.core.MadeUpSchool
import org.kena.core.PairingInvite
import org.kena.core.Payload
import org.kena.core.PersonId
import org.kena.core.PreviousPairing
import org.kena.core.SessionKey

/** What the phone does when the hub fails on an event, is in trouble, was restored, or is lost. */
@RunWith(AndroidJUnit4::class)
class SyncRecoveryTest {
    private lateinit var phone: TestPhone
    private lateinit var hub: FakeHub
    private val db get() = phone.db
    private val learners = MadeUpSchool.learners
    private val group = MadeUpSchool.registerClasses[0]

    /** Sequence numbers the hub fails on. */
    private val bad = mutableSetOf<Long>()

    /** Sequence numbers of every upload the hub received, and of all it stored, repeats included. */
    private val uploads = mutableListOf<List<Long>>()
    private val arrived = mutableListOf<Long>()

    @Before
    fun open() = runBlocking {
        phone = TestPhone()
        hub = FakeHub()
        phone.link(hub)
        failWith500()
    }

    @After
    fun close() {
        phone.close()
        hub.close()
    }

    private fun accept(events: List<Event>) {
        hub.store(events)
        arrived += events.map { it.sequence }
    }

    /** The hub answers 500 to every upload with a bad event in it. */
    private fun failWith500() {
        hub.onUpload = { events ->
            uploads += events.map { it.sequence }
            if (events.any { it.sequence in bad }) {
                hub.error(500)
            } else {
                accept(events)
                hub.reply(events)
            }
        }
    }

    /** The hub finds out itself which events are bad, and keeps copies of them. */
    private fun failInReply() {
        hub.onUpload = { events ->
            uploads += events.map { it.sequence }
            val good = events.filter { it.sequence !in bad }
            accept(good)
            hub.reply(good, failed = events.mapIndexedNotNull { i, e -> Failure(i, e.id).takeIf { e.sequence in bad } })
        }
    }

    private suspend fun record(count: Int = 1): List<Event> = (0 until count).map {
        phone.app.recorder.record(Payload.Incident(learners[it].id, "D101", 1, 1))
    }

    private suspend fun sync() = phone.app.engine.sync()

    private suspend fun rows(): List<EventRow> {
        val ids = db.query("SELECT id FROM event", null).use { rows -> List(rows.count) { rows.moveToNext(); rows.getString(0) } }
        return db.events().byIds(ids)
    }

    private suspend fun row(sequence: Long) = rows().single { it.sequence == sequence }

    private suspend fun numbers(state: SyncState) = rows().filter { it.syncState == state }.map { it.sequence }

    private fun hubNumbers() = hub.stored.values.map { it.sequence }.sorted()

    private fun later(millis: Long) {
        phone.clockAheadMillis += millis
        hub.clockAheadMillis += millis
    }

    /** Syncs, each with something new to store, until [sequence] is set aside. */
    private suspend fun untilSetAside(sequence: Long): Int {
        for (n in 1..10) {
            record()
            sync()
            if (row(sequence).syncState == SyncState.SET_ASIDE) return n
        }
        throw AssertionError("$sequence was never set aside")
    }

    // One event the hub fails on.

    @Test
    fun anEventTheHubFailsOnIsIsolatedSetAsideAndTriedAgainLater() = runBlocking {
        record(20)
        bad += 10

        assertTrue(sync() is SyncOutcome.Failed)
        assertEquals((1L..20L) - 10L, hubNumbers())
        assertEquals(listOf(10L), numbers(SyncState.WAITING))

        // Without anything else to store, nothing proves that the hub works.
        repeat(5) { assertTrue(sync() is SyncOutcome.Failed) }
        assertEquals(1, row(10).tries)

        repeat(2) {
            record()
            assertTrue(sync() is SyncOutcome.Failed)
            assertEquals(SyncState.WAITING, row(10).syncState)
        }
        record()
        sync()
        assertEquals(listOf(10L), numbers(SyncState.SET_ASIDE))
        assertEquals(emptyList<Long>(), numbers(SyncState.WAITING))

        uploads.clear()
        record()
        repeat(3) { assertEquals(SyncOutcome.Done, sync()) }
        assertEquals(listOf(listOf(24L)), uploads)
        assertEquals(listOf(10L), db.events().watchSetAside().first().map { it.sequence })
        assertEquals(1, db.events().unsentCountOf("device-1"))

        // Tried again by itself, first in vain.
        uploads.clear()
        later(Outbox.RETRY_MILLIS - 10 * 60_000)
        sync()
        assertEquals(emptyList<List<Long>>(), uploads)
        later(11 * 60_000)
        repeat(3) { sync() }
        assertEquals(listOf(listOf(10L)), uploads)
        assertEquals(SyncState.SET_ASIDE, row(10).syncState)

        bad.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(SyncState.SET_ASIDE, row(10).syncState)
        later(Outbox.RETRY_MILLIS + 60_000)
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(SyncState.STORED, row(10).syncState)
        assertEquals((1L..24L).toList(), arrived.sorted())
        assertEquals(0, db.events().unsentCountOf("device-1"))
    }

    @Test
    fun oneSyncCountsAtMostOneFailure() = runBlocking {
        record(2)
        bad += 1
        // Recorded between the two rounds, so both rounds store something and fail on the bad one.
        var more = true
        hub.changes = {
            if (more && hub.stored.isNotEmpty()) {
                more = false
                runBlocking { record() }
            }
            hub.page(ChangesReply(it, false, hub.time()))
        }

        sync()

        assertEquals(listOf(2L, 3L), hubNumbers())
        assertEquals(1, row(1).tries)
    }

    @Test
    fun badEventsAtTheFrontDoNotBlockTheOthers() = runBlocking {
        record(10)
        bad += 1L..5L

        repeat(3) { sync() }

        assertEquals((6L..10L).toList(), hubNumbers())
        assertEquals((1L..5L).toList(), rows().filter { it.syncState != SyncState.STORED }.map { it.sequence })
        bad.clear()
        db.events().wakeAll()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals((1L..10L).toList(), arrived.sorted())
    }

    @Test
    fun anEventTheHubKeptACopyOfIsSetAsideAtOnce() = runBlocking {
        failInReply()
        record(3)
        bad += 2

        assertEquals(SyncOutcome.Done, sync())

        assertEquals(listOf(1L, 3L), hubNumbers())
        assertEquals(SyncState.SET_ASIDE, row(2).syncState)
        assertEquals(HUB_HAS_COPY, row(2).refusal)
        assertEquals(0, db.events().unsentCountOf("device-1"))
        assertEquals(1, db.events().notStoredCountOf("device-1"))
        repeat(3) { sync() }
        assertEquals(listOf(listOf(1L, 2L, 3L)), uploads)

        // "Try again" while it is still broken, and once it is repaired.
        db.events().wakeAll()
        sync()
        assertEquals(listOf(2L), uploads.last())
        assertEquals(SyncState.SET_ASIDE, row(2).syncState)
        assertEquals(HUB_HAS_COPY, row(2).refusal)
        bad.clear()
        db.events().wakeAll()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(SyncState.STORED, row(2).syncState)
        assertNull(row(2).refusal)
    }

    @Test
    fun anEventTheHubStoredMeanwhileIsConfirmedAtTheNextSync() = runBlocking {
        failInReply()
        val events = record(3)
        bad += 2
        sync()
        assertEquals(SyncState.SET_ASIDE, row(2).syncState)

        // "Try again" on the hub.
        bad.clear()
        hub.store(listOf(events[1]))
        assertEquals(SyncOutcome.Done, sync())

        assertEquals(SyncState.STORED, row(2).syncState)
        assertNull(row(2).refusal)
    }

    @Test
    fun aResetTriesWhatWasSetAsideAgain() = runBlocking {
        failInReply()
        phone.download(cursor = 40)
        record(2)
        bad += 1
        sync()
        assertEquals(SyncState.SET_ASIDE, row(1).syncState)
        bad.clear()

        hub.changes = { since ->
            if (since == 40L) hub.page(ChangesReply(0, true, hub.time(), reset = true)) else hub.page(school(90))
        }
        assertEquals(SyncOutcome.Done, sync())

        assertEquals(SyncState.STORED, row(1).syncState)
    }

    // What depends on a stuck event.

    @Test
    fun aStuckMarkHoldsBackItsCorrectionAndItsRegisterButNothingElse() = runBlocking {
        phone.download()
        val first = SessionKey(group.id, LocalDate.now())
        val second = SessionKey(group.id, LocalDate.now(), 3)
        val registers = phone.app.registers
        registers.mark(first, learners[0].id, AttendanceStatus.PRESENT, null) // 1
        registers.mark(first, learners[1].id, AttendanceStatus.PRESENT, null) // 2, stuck
        registers.mark(first, learners[1].id, AttendanceStatus.LATE, null) // 3 corrects 2
        registers.submit(first, group.members) // 4
        registers.mark(second, learners[1].id, AttendanceStatus.PRESENT, null) // 5
        registers.submit(second, group.members) // 6
        record() // 7
        bad += 2

        sync()
        assertEquals(listOf(1L, 5L, 6L, 7L), hubNumbers())
        assertEquals(listOf(2L, 3L, 4L), numbers(SyncState.WAITING))

        untilSetAside(2)
        repeat(2) { sync() }
        assertEquals(listOf(3L, 4L), numbers(SyncState.WAITING))
        assertFalse(3L in arrived || 4L in arrived)

        bad.clear()
        db.events().wakeAll()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(listOf(2L, 3L, 4L), arrived.filter { it in 2L..4L })
        assertEquals(rows().size, numbers(SyncState.STORED).size)
    }

    @Test
    fun aRegisterGoesWithoutAMarkTheHubHasACopyOf() = runBlocking {
        failInReply()
        phone.download()
        val session = SessionKey(group.id, LocalDate.now())
        phone.app.registers.mark(session, learners[0].id, AttendanceStatus.PRESENT, null)
        bad += 1
        sync()
        phone.app.registers.submit(session, group.members)

        assertEquals(SyncOutcome.Done, sync())

        assertEquals(listOf(2L), hubNumbers())
        assertEquals(SyncState.SET_ASIDE, row(1).syncState)
    }

    @Test
    fun aRegisterSetAsideIsNotTriedAgainWhileAMarkInItIsStuck() = runBlocking {
        phone.download()
        val session = SessionKey(group.id, LocalDate.now())
        phone.app.registers.mark(session, learners[0].id, AttendanceStatus.ABSENT, null) // 1
        phone.app.registers.submit(session, group.members) // 2
        bad += 2
        untilSetAside(2)
        phone.app.registers.mark(session, learners[0].id, AttendanceStatus.PRESENT, null)
        val correction = rows().last().sequence
        bad.clear()
        bad += correction

        later(Outbox.RETRY_MILLIS + 60_000)
        repeat(2) { sync() }
        assertFalse(2L in hubNumbers())

        bad.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(listOf(correction, 2L), arrived.filter { it == 2L || it == correction })
    }

    @Test
    fun aRegisterIsNotTriedASecondTimeOnceAMarkInItIsStuck() = runBlocking {
        phone.download()
        val session = SessionKey(group.id, LocalDate.now())
        phone.app.registers.mark(session, learners[0].id, AttendanceStatus.ABSENT, null) // 1
        sync()
        phone.app.registers.submit(session, group.members) // 2
        record() // 3
        bad += listOf(2L, 4L)
        val normal = hub.onUpload!!
        hub.onUpload = { events ->
            normal(events).also {
                // The hub fails on the register once. Meanwhile the teacher corrects a mark, and it fails on that.
                if (events.singleOrNull()?.sequence == 2L && bad.remove(2L)) {
                    runBlocking { phone.app.registers.mark(session, learners[0].id, AttendanceStatus.PRESENT, null) } // 4
                }
            }
        }

        assertTrue(sync() is SyncOutcome.Failed)

        assertEquals(listOf(1L, 3L), hubNumbers())
        bad.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(listOf(4L, 2L), arrived.takeLast(2))
    }

    @Test
    fun aCorrectionSetAsideIsNotTriedAgainWhileItsLostOriginalIsStuck() = runBlocking {
        val original = record().single() // 1
        phone.app.recorder.record(Payload.Withdrawn("Made-up mistake"), original.id) // 2
        bad += 2
        untilSetAside(2)
        // Restored from before the original, which the hub now fails on.
        hub.stored.remove(original.id.value)
        bad.clear()
        bad += 1

        later(Outbox.RETRY_MILLIS + 60_000)
        uploads.clear()
        sync()
        assertTrue("$uploads", uploads.isNotEmpty() && uploads.all { it == listOf(1L) })

        bad.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(listOf(1L, 2L), arrived.takeLast(2))
    }

    // A hub in trouble.

    @Test
    fun aLoneEventIsNotBlamedWhileNothingElseIsStored() = runBlocking {
        record()
        bad += 1

        repeat(6) { assertTrue(sync() is SyncOutcome.Failed) }

        assertEquals(SyncState.WAITING, row(1).syncState)
        assertEquals(0, row(1).tries)
    }

    @Test
    fun anOutageNeverSetsAnythingAside() = runBlocking {
        record(12)
        var answer: () -> MockResponse = { hub.error(500) }
        val normal = hub.onUpload!!
        hub.onUpload = { answer() }
        for (code in listOf(500, 502, 503, 400)) {
            answer = { hub.error(code) }
            repeat(6) { assertTrue("$code", sync() is SyncOutcome.Failed) }
        }
        answer = { hub.dropped() }
        repeat(3) { assertTrue(sync() is SyncOutcome.Failed) }
        assertEquals((1L..12L).toList(), numbers(SyncState.WAITING))
        assertTrue(rows().all { it.tries == 0 })

        hub.onUpload = normal
        assertEquals(SyncOutcome.Done, sync())
        assertEquals((1L..12L).toList(), arrived.sorted())
        assertEquals((1L..12L).toList(), numbers(SyncState.STORED))
    }

    @Test
    fun anOutageThatStartsDuringASyncCountsForNothing() = runBlocking {
        val normal = hub.onUpload!!
        for (trouble in listOf({ hub.error(503) }, { hub.dropped() })) {
            repeat(6) {
                record(4)
                bad += rows().first { it.syncState != SyncState.STORED }.sequence
                val before = arrived.size
                // Works until it has stored something.
                hub.onUpload = { events -> if (arrived.size > before) trouble() else normal(events) }
                assertTrue(sync() is SyncOutcome.Failed)
                assertTrue(arrived.size > before)
            }
        }
        assertEquals(emptyList<Long>(), numbers(SyncState.SET_ASIDE))
        assertTrue(rows().all { it.tries == 0 })

        hub.onUpload = normal
        bad.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals((1L..48L).toList(), arrived.sorted())
        assertEquals(0, db.events().waitingCount())
    }

    @Test
    fun aHubThatSaysItIsInTroubleIsAskedOnlyOnce() = runBlocking {
        record(40)
        hub.onUpload = { hub.error(503) }

        assertTrue(sync() is SyncOutcome.Failed)

        assertEquals(listOf(40), hub.uploadSizes)
        assertEquals(40, db.events().waitingCount())
    }

    @Test
    fun aListThatCannotBeDownloadedDoesNotKeepEventsFromBeingSent() = runBlocking {
        for ((n, answer) in listOf({ hub.error(500) }, { hub.json("not JSON") }, { hub.dropped() }).withIndex()) {
            hub.changes = { answer() }
            record()

            assertTrue("$n", sync() is SyncOutcome.Failed)

            assertEquals("$n", n + 1, hub.stored.size)
            assertEquals("$n", 0, db.events().waitingCount())
            assertTrue("$n", db.settings().get(SyncSettings.MESSAGE) != null)
        }
    }

    // A restored hub.

    @Test
    fun nothingIsSentWithoutKnowingWhatTheHubHolds() = runBlocking {
        record(3)
        for (answer in listOf({ hub.error(500) }, { hub.error(404) }, { hub.json("not JSON") }, { hub.dropped() })) {
            hub.onStored = answer
            assertTrue(sync() is SyncOutcome.Failed)
        }
        assertEquals(emptyList<List<Long>>(), uploads)
        assertEquals(3, db.events().waitingCount())

        hub.onStored = null
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(listOf(1L, 2L, 3L), arrived)
    }

    @Test
    fun aGapBelowTheHighestNumberIsFilled() = runBlocking {
        record(5)
        sync()
        hub.stored.values.removeAll { it.sequence == 2L || it.sequence == 4L }
        uploads.clear()

        assertEquals(SyncOutcome.Done, sync())

        assertEquals(listOf(listOf(2L, 4L)), uploads)
        assertEquals((1L..5L).toList(), hubNumbers())
        assertEquals(0, db.events().waitingCount())
    }

    @Test
    fun aHeldPhoneKeepsEverythingAndCarriesOnByItself() = runBlocking {
        phone.download()
        record(2)
        hub.held = true

        assertEquals(SyncOutcome.Held, sync())

        assertNull(db.settings().get(SyncSettings.PAIR_AGAIN))
        assertEquals("true", db.settings().get(SyncSettings.HELD))
        assertEquals("token-1", db.hubLink().get()!!.token)
        assertEquals(30, db.watchSchool().first().learners.size)
        record()
        assertEquals(SyncOutcome.Held, sync())
        assertEquals(3, db.events().waitingCount())
        assertEquals(emptyList<List<Long>>(), uploads)

        hub.held = false
        assertEquals(SyncOutcome.Done, sync())
        assertNull(db.settings().get(SyncSettings.HELD))
        assertEquals(listOf(1L, 2L, 3L), arrived)

        // Revoked instead of confirmed.
        hub.held = true
        sync()
        hub.revoked = true
        assertEquals(SyncOutcome.PairAgain, sync())
        assertNull(db.settings().get(SyncSettings.HELD))
        assertEquals("true", db.settings().get(SyncSettings.PAIR_AGAIN))
    }

    // Another hub.

    private suspend fun pair(with: FakeHub) = phone.app.pairing.pair(PairingInvite(with.url, with.pin, "123456"), false)

    private fun raw(row: EventRow) = KenaJson.decodeFromString<JsonObject>(row.json)

    @Test
    fun recordsForALostHubAreKeptAndHandedOverOnlyWithPermission() = runBlocking {
        phone.download()
        phone.app.registers.mark(SessionKey(group.id, LocalDate.now()), learners[0].id, AttendanceStatus.PRESENT, null)
        record(2)
        bad += 3
        failInReply()
        sync()
        assertEquals(HUB_HAS_COPY, row(3).refusal)
        record() // 4, never sent
        val old = rows()

        FakeHub().use { new ->
            new.pairDevice = "device-2"
            new.pairPerson = "person-77"
            new.pairStatus = 409
            val refused = pair(new) as PairOutcome.Failed

            assertTrue(refused.message, "lost hub" in refused.message)
            assertTrue(refused.message, "2 record(s) from Teacher Amber" in refused.message)
            assertEquals(PreviousPairing(DeviceId("device-1"), PersonId("teacher-01"), 2), new.pairRequests.last().previous)
            assertEquals(ElsewhereRecords(4, 0), new.pairRequests.last().elsewhere)
            assertEquals("token-1", db.hubLink().get()!!.token)
            assertEquals(30, db.watchSchool().first().learners.size)
            assertEquals(old, rows())

            new.pairStatus = 200
            new.mayCarry = true
            assertEquals(PairOutcome.Done, pair(new))
            assertTrue(db.hubLink().get()!!.carryOver)
            // The copy the lost hub had is of no use here.
            assertTrue(rows().all { it.syncState == SyncState.WAITING && it.refusal == null })
            val added = record().single()

            assertEquals(SyncOutcome.Done, sync())

            assertEquals(old.associate { it.id to raw(it) }, new.carried)
            assertEquals(listOf(added.id.value), new.stored.keys.toList())
            val names = new.carriedNames
            val learner = learners[0]
            assertTrue(
                "$names",
                CarriedName(
                    CarriedKind.LEARNER, learner.id.value, "${learner.surname}, ${learner.firstNames}", learner.sasamsNumber,
                ) in names,
            )
            assertTrue("$names", CarriedName(CarriedKind.REGISTER_CLASS, group.id.value, group.name) in names)
            assertTrue("$names", CarriedName(CarriedKind.PERSON, "teacher-01", "Teacher Amber") in names)
            assertEquals(0, db.events().waitingCount())

            sync()
            assertEquals(listOf(4), new.carrySizes)

            // The new hub was itself restored from before the handover.
            new.carried.clear()
            assertEquals(SyncOutcome.Done, sync())
            assertEquals(listOf(4, 4), new.carrySizes)
            assertEquals(old.associate { it.id to raw(it) }, new.carried)

            // It no longer allows it.
            new.mayCarry = false
            assertEquals(SyncOutcome.Done, sync())
            assertFalse(db.hubLink().get()!!.carryOver)
            assertEquals(4, db.events().watchWaitingElsewhere().first())
            sync()
            assertEquals(listOf(4, 4), new.carrySizes)
            assertEquals(listOf(added.id.value), new.stored.keys.toList())
        }
    }

    @Test
    fun troubleWhileHandingOverIsNotReportedAsDone() = runBlocking {
        phone.download()
        val old = record(3)
        FakeHub().use { new ->
            new.pairDevice = "device-2"
            new.pairPerson = "person-77"
            new.mayCarry = true
            assertEquals(PairOutcome.Done, pair(new))
            for ((code, words) in listOf(500 to "1 record(s). They stay", 413 to "1 record(s) are too big")) {
                new.carried.clear()
                new.onCarry = { events -> if (events.any { it.id == old[1].id }) new.error(code) else null }

                val outcome = sync()

                assertTrue("$code: $outcome", outcome is SyncOutcome.Failed && words in outcome.message)
                assertEquals("$code", setOf(old[0].id.value, old[2].id.value), new.carried.keys)
                assertEquals("$code", SyncState.WAITING, row(2).syncState)
            }
            new.onCarry = null
            assertEquals(SyncOutcome.Done, sync())
            assertEquals(3, new.carried.size)
        }
    }

    @Test
    fun backFromAWrongHubTheWaitingEventsGoWhereTheyBelong() = runBlocking {
        phone.download()
        record(2)
        FakeHub().use { wrong ->
            wrong.pairDevice = "device-w"
            wrong.pairPerson = "person-w"
            assertEquals(PairOutcome.Done, pair(wrong))
            record()
            assertEquals(SyncOutcome.Done, sync())
            assertEquals(listOf(3L), wrong.stored.values.map { it.sequence })
            assertEquals(2, db.events().watchWaitingElsewhere().first())

            assertEquals(PairOutcome.Done, pair(hub))
            assertEquals(PreviousPairing(DeviceId("device-1"), PersonId("teacher-01"), 2), hub.pairRequests.last().previous)
            assertEquals(ElsewhereRecords(1, 0), hub.pairRequests.last().elsewhere)
            assertEquals(SyncOutcome.Done, sync())

            assertEquals(listOf(1L, 2L), arrived)
            assertEquals(listOf(3L), wrong.stored.values.map { it.sequence })
            assertEquals(0, wrong.carried.size)
            assertEquals(3, numbers(SyncState.STORED).size)
        }
    }

    @Test
    fun aHubWithANewCertificateThatKnowsThePhoneGetsItsEventsAsUsual() = runBlocking {
        phone.download()
        record(2)
        sync()
        record()
        FakeHub().use { same ->
            // The same school and phone, but the hub had to make a new certificate; its data is from after event 1.
            same.store(hub.stored.values.take(1))
            assertEquals(PairOutcome.Done, pair(same))

            assertEquals(SyncOutcome.Done, sync())

            assertEquals(listOf(1L, 2L, 3L), same.stored.values.map { it.sequence })
            assertEquals(0, db.events().watchWaitingElsewhere().first())
            assertEquals(0, db.events().waitingCount())
        }
    }
}
