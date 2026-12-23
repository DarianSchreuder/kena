package org.kena.app.ui

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import org.kena.app.data.KenaDatabase
import org.kena.app.data.isRegisterClass
import org.kena.app.data.toCard
import org.kena.app.data.toCode
import org.kena.core.AttendanceStatus
import org.kena.core.CardDirectory
import org.kena.core.GroupId
import org.kena.core.HfCard
import org.kena.core.IncidentCode
import org.kena.core.IncidentState
import org.kena.core.LearnerId
import org.kena.core.LfCard
import org.kena.core.LinkedCard
import org.kena.core.Payload
import org.kena.core.QrCard
import org.kena.core.SessionKey
import org.kena.core.TimedEvent
import org.kena.core.current

data class Pupil(
    val id: LearnerId,
    val surname: String,
    val firstNames: String,
    val grade: Int,
    val number: String,
    val active: Boolean,
) {
    val name get() = "$firstNames $surname"
}

data class Grouping(
    val id: GroupId,
    val name: String,
    val registerClass: Boolean,
    val active: Boolean,
    val members: List<LearnerId>,
)

/** Classes first, and 8A before 10A. */
fun List<Grouping>.inOrder(): List<Grouping> =
    sortedWith(compareBy({ !it.registerClass }, { it.name.takeWhile(Char::isDigit).toIntOrNull() ?: 99 }, { it.name }))

/** The downloaded school records, as the screens need them. */
data class School(
    val learners: Map<LearnerId, Pupil> = emptyMap(),
    val groups: List<Grouping> = emptyList(),
    val cards: List<LinkedCard> = emptyList(),
    val codes: List<IncidentCode> = emptyList(),
) {
    val directory by lazy { CardDirectory(cards) }

    fun name(learner: LearnerId) = learners[learner]?.name ?: "Unknown learner"

    fun group(id: GroupId) = groups.find { it.id == id }

    /** Learners in the group who are still at the school. */
    fun members(id: GroupId): List<LearnerId> =
        group(id)?.members.orEmpty().filter { learners[it]?.active == true }

    fun classOf(learner: LearnerId): String? =
        groups.find { it.registerClass && it.active && learner in it.members }?.name

    fun code(code: String) = codes.find { it.code == code }

    fun sorted(ids: Collection<LearnerId>): List<LearnerId> =
        ids.sortedWith(compareBy({ learners[it]?.surname }, { learners[it]?.firstNames }, { it.value }))

    fun search(text: String): List<Pupil> {
        val words = text.trim().split(' ').filter { it.isNotEmpty() }
        return learners.values
            .filter { pupil ->
                pupil.active && words.all { word ->
                    pupil.name.contains(word, ignoreCase = true) || pupil.number.equals(word, ignoreCase = true) ||
                        classOf(pupil.id).equals(word, ignoreCase = true)
                }
            }
            .sortedWith(compareBy({ it.surname }, { it.firstNames }))
    }
}

fun KenaDatabase.watchSchool(): Flow<School> {
    val school = school()
    val groups = combine(school.watchGroups(), school.watchMembers()) { groups, members ->
        val byGroup = members.groupBy({ it.groupId }, { LearnerId(it.learnerId) })
        groups.map {
            Grouping(GroupId(it.id), it.name, it.isRegisterClass, it.active, byGroup[it.id].orEmpty())
        }
    }
    return combine(school.watchLearners(), groups, school.watchCards(), school.watchCodes()) { learners, all, cards, codes ->
        School(
            learners.associate {
                LearnerId(it.id) to
                    Pupil(LearnerId(it.id), it.surname, it.firstNames, it.grade, it.sasamsNumber, it.active)
            },
            all,
            cards.mapNotNull { it.toCard() },
            codes.map { it.toCode() },
        )
    }
}

/** A register that was opened or has something recorded in it. */
data class SessionSummary(val session: SessionKey, val submitted: Boolean)

/** [opened] are registers opened today, so that one without any marks still shows as not submitted. */
fun sessionsOn(date: LocalDate, events: Collection<TimedEvent>, opened: Collection<SessionKey>): List<SessionSummary> {
    val payloads = events.current().map { it.event.payload }
    val submitted = payloads.mapNotNull { (it as? Payload.Submitted)?.session }.toSet()
    val marked = payloads.mapNotNull { (it as? Payload.Attendance)?.session }
    return (opened + marked + submitted)
        .filter { it.date == date }
        .distinct()
        .sortedWith(compareBy({ it.period ?: 0 }, { it.group.value }))
        .map { SessionSummary(it, it in submitted) }
}

/** Opened registers are kept in the settings table as `date|group|period` lines. */
object Opened {
    const val SETTING = "registers.opened"

    fun parse(text: String?): List<SessionKey> = text.orEmpty().lines().mapNotNull { line ->
        runCatching {
            val (date, group, period) = line.split('|')
            SessionKey(GroupId(group), LocalDate.parse(date), period.toInt().takeIf { it > 0 })
        }.getOrNull()
    }

    /** Only the newest date and the one being opened are kept. */
    fun add(text: String?, session: SessionKey, today: LocalDate): String =
        (parse(text) + session).filter { it.date == today || it == session }.distinct()
            .joinToString("\n") { "${it.date}|${it.group.value}|${it.period ?: 0}" }
}

private val dayFormat = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.UK)

fun LocalDate.text(): String = format(dayFormat)

fun sessionType(period: Int?) = if (period == null) "Roll call" else "Period $period"

fun AttendanceStatus?.text() = when (this) {
    AttendanceStatus.PRESENT -> "Present"
    AttendanceStatus.LATE -> "Late"
    AttendanceStatus.ABSENT -> "Absent"
    AttendanceStatus.EXCUSED -> "Excused"
    null -> "Not recorded"
}

fun IncidentState.text() = when (this) {
    IncidentState.CONFIRMED -> "Recorded"
    IncidentState.WAITING_FOR_PRINCIPAL -> "Level 5: the principal decides"
    IncidentState.REJECTED -> "Not accepted"
}

fun IncidentCode.text() = "$code · $description" + (level?.let { " (level $it)" } ?: " (merit)")

fun LinkedCard.kindText() = when (card) {
    is QrCard -> "QR card …" + card.text.takeLast(4)
    is LfCard -> "Card or tag …" + card.text.takeLast(4)
    is HfCard -> "NFC tag …" + card.text.takeLast(4)
}

/** One line about a recorded event, for the list of refused records. */
fun School.describe(payload: Payload): String = when (payload) {
    is Payload.Attendance -> "${payload.status.text()}: ${name(payload.learner)}, ${describe(payload.session)}"
    is Payload.Submitted -> "Register submitted: ${describe(payload.session)}"
    is Payload.Incident -> "Incident ${payload.code}: ${name(payload.learner)}"
    is Payload.IncidentReview -> "Level 5 decision"
    is Payload.CardLinked -> "Card linked to ${name(payload.learner)}"
    is Payload.CardBlocked -> "Card blocked"
    is Payload.GroupSaved -> "Group saved: ${payload.name}"
    is Payload.Withdrawn -> "Something taken back"
}

fun School.describe(session: SessionKey) =
    "${group(session.group)?.name ?: "Unknown group"}, ${sessionType(session.period)}, ${session.date.text()}"
