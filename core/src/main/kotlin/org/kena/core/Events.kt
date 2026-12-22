package org.kena.core

import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One group on one date, for one period, or for the morning roll call when [period] is null. */
@Serializable
data class SessionKey(
    val group: GroupId,
    @Serializable(with = LocalDateSerializer::class) val date: LocalDate,
    val period: Int? = null,
) {
    init {
        require(period == null || period in 1..12) { "Period must be 1 to 12" }
    }

    val isRollCall: Boolean get() = period == null
}

@Serializable
enum class AttendanceStatus {
    PRESENT, LATE, ABSENT,

    /** Not in class, with permission. */
    EXCUSED,
}

/**
 * Something a person recorded. Events are only ever added. A correction is a new event whose
 * [replaces] names the old one, so the history stays complete.
 */
@Serializable
data class Event(
    val id: EventId,
    val device: DeviceId,
    val person: PersonId,
    /** Counts 1, 2, 3… on each device, so the hub can notice a gap. */
    val sequence: Long,
    val phoneTimeMillis: Long,
    /** Hub time minus phone time, as measured at the last contact before this event. */
    val clockOffsetMillis: Long,
    val payload: Payload,
    val replaces: EventId? = null,
)

@Serializable
sealed interface Payload {
    @Serializable
    @SerialName("attendance")
    data class Attendance(
        val session: SessionKey,
        val learner: LearnerId,
        val status: AttendanceStatus,
        val reason: String? = null,
    ) : Payload

    /** The teacher finished the register. Everyone on [roster] without a mark is now absent. */
    @Serializable
    @SerialName("submitted")
    data class Submitted(val session: SessionKey, val roster: List<LearnerId>) : Payload

    /** [level] and [points] are copied from the code, in case the school changes the code later. */
    @Serializable
    @SerialName("incident")
    data class Incident(
        val learner: LearnerId,
        val code: String,
        val level: Int?,
        val points: Int,
        val note: String? = null,
        val place: String? = null,
    ) : Payload

    /** The principal or a designated person accepts or rejects a level 5 incident. */
    @Serializable
    @SerialName("incidentReview")
    data class IncidentReview(val incident: EventId, val accepted: Boolean) : Payload

    @Serializable
    @SerialName("cardLinked")
    data class CardLinked(val learner: LearnerId, val cards: List<CardId>) : Payload

    @Serializable
    @SerialName("cardBlocked")
    data class CardBlocked(val card: CardId) : Payload

    /** A subject group built on a phone, sent whole each time it changes. */
    @Serializable
    @SerialName("groupSaved")
    data class GroupSaved(val group: GroupId, val name: String, val members: List<LearnerId>) : Payload

    /**
     * Takes back the event named by [Event.replaces] without putting anything in its place. Taking back a
     * correction does not bring the original back; to do that, record the original value again.
     */
    @Serializable
    @SerialName("withdrawn")
    data class Withdrawn(val reason: String) : Payload
}

/** An event with the time the hub gave it. All ordering uses [hubTimeMillis]. */
@Serializable
data class TimedEvent(
    val event: Event,
    val hubTimeMillis: Long,
    /** The phone's clock was changed around this time, so the order may be wrong. */
    val timeUncertain: Boolean = false,
) : Comparable<TimedEvent> {
    // The last three only break ties, so that every device puts events in the same order.
    override fun compareTo(other: TimedEvent): Int = compareValuesBy(
        this, other, { it.hubTimeMillis }, { it.event.device.value }, { it.event.sequence }, { it.event.id.value },
    )
}

object Clock {
    const val TOLERANCE_MILLIS = 2 * 60 * 1000L

    fun offset(hubTimeMillis: Long, phoneTimeMillis: Long): Long = hubTimeMillis - phoneTimeMillis

    /**
     * Uses the offset known when the event was made. [offsetAtUpload] is measured when it arrives.
     * If the two differ, the phone's clock changed in between and the time is marked uncertain.
     */
    fun toHubTime(event: Event, offsetAtUpload: Long): TimedEvent {
        val changed = kotlin.math.abs(offsetAtUpload - event.clockOffsetMillis) > TOLERANCE_MILLIS
        return TimedEvent(event, event.phoneTimeMillis + event.clockOffsetMillis, changed)
    }
}

/** Drops every event that a later correction or withdrawal replaced, and the withdrawals themselves. */
fun Collection<TimedEvent>.current(): List<TimedEvent> {
    val replaced = mapNotNullTo(mutableSetOf()) { it.event.replaces }
    return filter { it.event.id !in replaced && it.event.payload !is Payload.Withdrawn }.sorted()
}
