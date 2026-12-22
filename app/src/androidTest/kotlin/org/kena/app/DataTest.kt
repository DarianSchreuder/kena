package org.kena.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.Marked
import org.kena.app.data.PhotoRow
import org.kena.app.data.Setting
import org.kena.app.data.applyPage
import org.kena.app.data.timed
import org.kena.app.ui.watchSchool
import org.kena.core.AttendanceStatus
import org.kena.core.ChangesReply
import org.kena.core.Group
import org.kena.core.GroupId
import org.kena.core.GroupKind
import org.kena.core.LfCard
import org.kena.core.LinkedCard
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.SessionKey
import org.kena.core.buildRegister

@RunWith(AndroidJUnit4::class)
class DataTest {
    private lateinit var phone: TestPhone
    private val db get() = phone.db
    private val registers get() = phone.app.registers
    private val group = MadeUpSchool.registerClasses[0]
    private val session = SessionKey(group.id, LocalDate.of(2027, 1, 20))
    private val first = MadeUpSchool.learners[0].id
    private val second = MadeUpSchool.learners[1].id
    private val card = LfCard.of(0x0900000123L, 40)

    @Before
    fun open() = runBlocking {
        phone = TestPhone()
        FakeHub().use { phone.link(it) }
        phone.download()
    }

    @After
    fun close() = phone.close()

    private suspend fun register() = buildRegister(
        session,
        group.members,
        db.events().ofDate("teacher-01", "2027-01-20").map { it.timed() },
    )

    private suspend fun school() = db.watchSchool().first()

    @Test
    fun aPageReplacesGroupsWholeAndSavesItsCursor() = runBlocking {
        val smaller = Group(group.id, "8A", GroupKind.REGISTER_CLASS, listOf(second))
        db.applyPage(ChangesReply(7, false, 0, groups = listOf(smaller)))

        assertEquals(listOf(second), school().members(group.id))
        assertEquals(7L, db.hubLink().get()!!.cursor)
        assertEquals(30, school().learners.size)
    }

    @Test
    fun anActiveCardIsTakenFromItsOtherOwner() = runBlocking {
        db.applyPage(ChangesReply(2, false, 0, cards = listOf(LinkedCard(card, first))))
        db.applyPage(ChangesReply(3, false, 0, cards = listOf(LinkedCard(card, second))))

        assertEquals(listOf(second), school().cards.filter { it.card == card }.map { it.learner })
    }

    @Test
    fun resetClearsCopiesButNotEventsSettingsOrPhotosTheHubDoesNotHave() = runBlocking {
        registers.mark(session, first, AttendanceStatus.PRESENT, null)
        db.settings().put(Setting("kept", "yes"))
        db.school().putPhoto(PhotoRow(first.value, null, byteArrayOf(1)))
        db.school().putPhoto(PhotoRow(second.value, "v1", byteArrayOf(2)))

        db.applyPage(ChangesReply(0, false, 0, reset = true))

        assertEquals(0, school().learners.size)
        assertEquals(0, school().cards.size)
        assertEquals(1, db.events().waitingCount())
        assertEquals("yes", db.settings().get("kept"))
        assertNotNull(db.school().photo(first.value))
        assertNull(db.school().photo(second.value))
    }

    @Test
    fun cardAndGroupChangesShowAtOnce() = runBlocking {
        phone.app.recorder.record(Payload.CardLinked(first, listOf(card)))
        assertEquals(first, school().cards.single { it.card == card }.learner)

        phone.app.recorder.record(Payload.CardBlocked(card))
        assertEquals(false, school().cards.single { it.card == card }.active)

        val made = GroupId("made-here")
        phone.app.recorder.record(Payload.GroupSaved(made, "Chess", listOf(first, second)))
        phone.app.recorder.record(Payload.GroupSaved(made, "Chess club", listOf(second)))
        assertEquals("Chess club", school().group(made)!!.name)
        assertEquals(listOf(second), school().members(made))
        assertEquals(4, db.events().waitingCount())
        assertEquals(4, phone.sends)
    }

    @Test
    fun theSameStatusRecordsNothingNewAndAChangeReplaces() = runBlocking {
        assertEquals(Marked.Saved(AttendanceStatus.PRESENT), registers.scan(session, first, late = false))
        assertEquals(Marked.Already(AttendanceStatus.PRESENT), registers.scan(session, first, late = false))
        // A second tap in late mode does not turn someone who was on time into a late arrival.
        assertEquals(Marked.Already(AttendanceStatus.PRESENT), registers.scan(session, first, late = true))
        assertEquals(1, db.events().waitingCount())

        registers.mark(session, first, AttendanceStatus.EXCUSED, "Sick")
        val events = db.events().waiting(10).map { it.timed().event }
        assertEquals(events[0].id, events[1].replaces)
        assertEquals("Sick", register().learners.getValue(first).reason)
    }

    @Test
    fun simultaneousScansOfOneLearnerRecordOnce() = runBlocking {
        (1..10).map { async(Dispatchers.IO) { registers.scan(session, first, late = false) } }.awaitAll()
        assertEquals(1, db.events().waitingCount())
    }

    @Test
    fun unmarkedIsNotAbsentUntilSubmittedAndCanBeCorrectedAfter() = runBlocking {
        registers.scan(session, first, late = true)
        assertNull(register().learners.getValue(second).status)

        registers.submit(session, group.members)
        registers.submit(session, group.members)
        assertEquals(2, db.events().waitingCount())
        assertEquals(AttendanceStatus.ABSENT, register().learners.getValue(second).status)

        registers.mark(session, second, AttendanceStatus.PRESENT, null)
        assertEquals(AttendanceStatus.PRESENT, register().learners.getValue(second).status)
        registers.withdraw(session, second)
        assertEquals(AttendanceStatus.ABSENT, register().learners.getValue(second).status)
    }

    @Test
    fun aTakenBackMarkIsGoneForGoodAndCanBeGivenAgain() = runBlocking {
        registers.mark(session, first, AttendanceStatus.PRESENT, null)
        registers.mark(session, first, AttendanceStatus.LATE, null)
        registers.withdraw(session, first)
        assertNull(register().learners.getValue(first).status)

        registers.scan(session, first, late = false)
        assertEquals(AttendanceStatus.PRESENT, register().learners.getValue(first).status)
    }
}
