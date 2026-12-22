package org.kena.hub.packs

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.kena.core.AttendanceStatus
import org.kena.core.MadeUpSchool
import org.kena.core.MarkKey
import org.kena.core.Payload
import org.kena.core.SessionKey
import org.kena.hub.web.FakeHubData

/** A tick is not called wrong because of a mark that nobody has looked at yet. */
class UnsettledMarkTest {
    @Test
    fun `a captured absence with a mark that could not be stored cannot be checked`() {
        val hub = FakeHubData()
        val date = LocalDate.parse("2027-01-20")
        val group = MadeUpSchool.registerClasses[0]
        val session = SessionKey(group.id, date)
        val absent = group.members[0]
        val teacher = MadeUpSchool.teachers[0].id
        hub.upload(teacher, Payload.Attendance(session, absent, AttendanceStatus.ABSENT))
        hub.upload(teacher, Payload.Submitted(session, listOf(absent)))
        val item = CapturedKey.Absence(date, absent, group.id, excused = true, reason = null).encode()
        fun check(unsettled: Set<MarkKey>) = checkCaptured(
            listOf(item), hub.learners(), hub.groups(), hub.people(), hub.codes(), hub.zone,
            { hub.registerEvents(it, it) }, { hub.incidentEvents(it, it) }, unsettled,
        )
        assertEquals(1, check(emptySet()).fixes.size)
        val waiting = check(setOf(MarkKey(session, absent)))
        assertTrue(waiting.fixes.isEmpty())
        assertTrue("Problems" in waiting.unchecked.single().why)
    }
}
