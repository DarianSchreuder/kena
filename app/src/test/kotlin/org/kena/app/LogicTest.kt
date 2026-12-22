package org.kena.app

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.kena.app.data.PinRules
import org.kena.app.data.allowedToReplace
import org.kena.app.sync.hubUrl
import org.kena.app.sync.parseInvite
import org.kena.app.sync.typedInvite
import org.kena.app.ui.Grouping
import org.kena.app.ui.Lock
import org.kena.app.ui.Opened
import org.kena.app.ui.Pupil
import org.kena.app.ui.School
import org.kena.app.ui.countsText
import org.kena.app.ui.linkMessage
import org.kena.app.ui.sessionsOn
import org.kena.core.AttendanceStatus
import org.kena.core.DeviceId
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.LinkCheck
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.SessionKey
import org.kena.core.TimedEvent
import org.kena.core.buildRegister

private val today = LocalDate.of(2027, 1, 20)
private val pupils = MadeUpSchool.learners.take(30)
private val eightA = MadeUpSchool.registerClasses[0]
private val school = School(
    learners = pupils.associate {
        it.id to Pupil(it.id, it.surname, it.firstNames, it.grade, it.sasamsNumber, it.active)
    },
    groups = listOf(Grouping(eightA.id, "8A", registerClass = true, active = true, eightA.members)),
    cards = MadeUpSchool.cards.filter { it.learner in pupils.map { p -> p.id } },
    codes = MadeUpSchool.codes,
)

private fun event(n: Long, payload: Payload, replaces: String? = null) = Event(
    EventId("e$n"), DeviceId("d"), MadeUpSchool.teachers[0].id, n, n, 0, payload, replaces?.let(::EventId),
)

class PinRulesTest {
    @Test
    fun easyPinsAreRefused() {
        for (pin in listOf("0000", "111111", "1234", "4321", "7890", "0987", "1212", "123123", "2580", "1999", "2027")) {
            assertNotNull(PinRules.problem(pin), pin)
        }
    }

    @Test
    fun ordinaryPinsOfFourToEightDigitsAreAllowed() {
        for (pin in listOf("4826", "90317", "31415926")) assertNull(PinRules.problem(pin), pin)
        for (pin in listOf("482", "482615937", "48a6", "")) assertNotNull(PinRules.problem(pin), pin)
    }

    @Test
    fun waitsStartAtTheFifthWrongTryAndGrow() {
        assertEquals(listOf(0L, 0, 30_000, 60_000, 300_000, 900_000, 900_000), listOf(1, 4, 5, 6, 7, 8, 50).map(PinRules::waitMillis))
    }
}

class LockTest {
    private var time = 1000L
    private val lock = Lock { time }.also { it.unlock() }

    @Test
    fun itStartsLocked() {
        assertTrue(Lock { time }.locked.value)
    }

    @Test
    fun twoMinutesInTheBackgroundLock() {
        lock.hidden()
        time += 119_000
        lock.shown()
        assertFalse(lock.locked.value)
        lock.hidden()
        time += 120_000
        lock.shown()
        assertTrue(lock.locked.value)
    }

    @Test
    fun fiveMinutesWithoutUseLockAndALaterTouchDoesNotUndoThat() {
        time += 299_000
        lock.used()
        time += 299_000
        lock.check()
        assertFalse(lock.locked.value)
        time += 1_000
        lock.used()
        assertTrue(lock.locked.value)
    }
}

class InviteTest {
    private val pin = "ab".repeat(32)

    @Test
    fun theQrTextIsReadAndCheckedAsIfTyped() {
        val invite = parseInvite("""{"url":"https://192.168.1.10:8443","pin":"$pin","code":"123456"}""")
        assertEquals("https://192.168.1.10:8443", invite?.url)
        assertNull(parseInvite("""{"url":"http://192.168.1.10:8443","pin":"$pin","code":"1"}"""))
        assertNull(parseInvite("""{"url":"https://hub","pin":"1234","code":"1"}"""))
        assertNull(parseInvite("https://example.org"))
    }

    @Test
    fun typedDetailsNeedAllThreeAndNeverUsePlainHttp() {
        assertEquals("https://hub:8443", typedInvite(" hub:8443/ ", pin.uppercase().chunked(2).joinToString(":"), "1")?.url)
        assertNull(typedInvite("hub", pin, " "))
        assertNull(typedInvite("hub", "", "1"))
        assertNull(hubUrl("http://hub"))
        assertNull(hubUrl(""))
        assertNull(hubUrl("https://"))
    }
}

class ScreenLogicTest {
    private val rollCall = SessionKey(eightA.id, today)
    private val period = SessionKey(eightA.id, today, 3)
    private val learner = pupils[0].id

    @Test
    fun openedAndMarkedRegistersShowAndOnlySubmittedOnesSaySo() {
        val events = listOf(
            TimedEvent(event(1, Payload.Attendance(rollCall, learner, AttendanceStatus.PRESENT)), 1),
            TimedEvent(event(2, Payload.Submitted(rollCall, listOf(learner))), 2),
            TimedEvent(event(3, Payload.Attendance(rollCall.copy(date = today.minusDays(1)), learner, AttendanceStatus.LATE)), 3),
        )
        val shown = sessionsOn(today, events, listOf(period))
        assertEquals(listOf(rollCall to true, period to false), shown.map { it.session to it.submitted })
    }

    @Test
    fun openedRegistersSurviveAsTextForTodayOnly() {
        val yesterday = Opened.add(null, rollCall, today.minusDays(1))
        val text = Opened.add(yesterday, period.copy(date = today.plusDays(1)), today.plusDays(1))
        assertEquals(listOf(period.copy(date = today.plusDays(1))), Opened.parse(text))
        assertEquals(listOf(rollCall), Opened.parse("rubbish\n" + Opened.add(null, rollCall, today)))
    }

    @Test
    fun countsShowNotRecordedOnlyBeforeSubmitting() {
        val mark = TimedEvent(event(1, Payload.Attendance(rollCall, learner, AttendanceStatus.PRESENT)), 1)
        val open = buildRegister(rollCall, eightA.members, listOf(mark))
        assertEquals("Present 1 · Late 0 · Absent 0 · Excused 0 · Not recorded 24", countsText(open))
        val submitted = TimedEvent(event(2, Payload.Submitted(rollCall, eightA.members)), 2)
        val closed = buildRegister(rollCall, eightA.members, listOf(mark, submitted))
        assertEquals("Present 1 · Late 0 · Absent 24 · Excused 0", countsText(closed))
    }

    @Test
    fun searchMatchesNameClassAndNumber() {
        assertEquals(listOf(learner), school.search("${pupils[0].firstNames} ${pupils[0].surname}").map { it.id })
        assertEquals(25, school.search("8a").size)
        assertEquals(listOf(learner), school.search(pupils[0].sasamsNumber).map { it.id })
    }

    @Test
    fun linkingUsesCoresRules() {
        val (check, message) = linkMessage(school, school.cards[0].card, pupils[1].id)
        assertEquals(LinkCheck.Taken(learner), check)
        assertTrue(school.name(learner) in message)
    }

    @Test
    fun aTeacherMayNotLowerOrWithdrawALevelFiveIncident() {
        val teacher = MadeUpSchool.teachers[0]
        val serious = event(1, Payload.Incident(learner, "D501", 5, 50))
        val small = Payload.Incident(learner, "D101", 1, 1)
        assertFalse(allowedToReplace(serious, small, teacher, school.codes))
        assertFalse(allowedToReplace(serious, Payload.Withdrawn("x"), teacher, school.codes))
        assertTrue(allowedToReplace(serious, Payload.Incident(learner, "D501", 5, 50, "note"), teacher, school.codes))
        assertTrue(allowedToReplace(event(2, small), Payload.Withdrawn("x"), teacher, school.codes))
    }
}
