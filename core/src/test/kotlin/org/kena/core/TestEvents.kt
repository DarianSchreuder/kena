package org.kena.core

import java.time.LocalDate

internal val day: LocalDate = LocalDate.of(2027, 1, 20)
internal val rollCall = SessionKey(GroupId("class-8A"), day)
internal val periodTwo = SessionKey(GroupId("subject-8-Maths"), day, 2)

internal val ann = LearnerId("ann")
internal val ben = LearnerId("ben")
internal val cat = LearnerId("cat")

internal val teacherA = MadeUpSchool.teachers[0]
internal val teacherB = MadeUpSchool.teachers[1]

/** A stored event. The hub time defaults to the phone time, which is the sequence number. */
internal fun timed(
    id: String,
    payload: Payload,
    at: Long,
    by: Person = teacherA,
    replaces: String? = null,
    phoneTime: Long = at,
    device: String = "phone-${by.id.value}",
    sequence: Long = at,
) = TimedEvent(
    Event(
        EventId(id), DeviceId(device), by.id, sequence, phoneTime, at - phoneTime, payload,
        replaces?.let(::EventId),
    ),
    hubTimeMillis = at,
)

internal fun mark(learner: LearnerId, status: AttendanceStatus, session: SessionKey = rollCall, reason: String? = null) =
    Payload.Attendance(session, learner, status, reason)

// Value classes cannot be vararg parameters, hence the three optional ones.
internal fun submitted(
    first: LearnerId? = null,
    second: LearnerId? = null,
    third: LearnerId? = null,
    session: SessionKey = rollCall,
) = Payload.Submitted(session, listOfNotNull(first, second, third))

/** The made-up school's level for an incident code. */
internal fun level(code: String): Int? = MadeUpSchool.codes.firstOrNull { it.code == code }?.level
