package org.kena.hub.packs

import java.net.URLDecoder
import java.net.URLEncoder
import java.time.LocalDate
import org.kena.core.EventId
import org.kena.core.GroupId
import org.kena.core.LearnerId

/**
 * What the clerk typed into SA-SAMS for one pack line. It is stored as text and keeps the values themselves,
 * so that a later correction on the hub can be shown next to what SA-SAMS still says.
 */
sealed interface CapturedKey {
    val date: LocalDate
    val learner: LearnerId

    data class Absence(
        override val date: LocalDate,
        override val learner: LearnerId,
        val group: GroupId,
        val excused: Boolean,
        val reason: String?,
    ) : CapturedKey

    /** [date] is when the incident was first recorded, whatever corrections came later. */
    data class Incident(
        val event: EventId,
        override val date: LocalDate,
        override val learner: LearnerId,
        val code: String,
        val points: Int,
        val note: String?,
    ) : CapturedKey

    fun encode(): String = when (this) {
        is Absence -> join(ABSENCE, date, learner.value, if (excused) EXCUSED else ABSENT, reason.orEmpty(), group.value)
        is Incident -> join(INCIDENT, event.value, date, learner.value, code, points, note.orEmpty())
    }

    companion object {
        private const val ABSENCE = "absence"
        private const val INCIDENT = "incident"
        private const val ABSENT = "ABSENT"
        private const val EXCUSED = "EXCUSED"

        /** Each part is encoded, so a `|` in a reason or note cannot shift the fields. */
        private fun join(vararg parts: Any) = parts.joinToString("|") { URLEncoder.encode(it.toString(), Charsets.UTF_8) }

        /** Null if this is not a key written by [encode]. */
        fun parse(item: String): CapturedKey? = try {
            val p = item.split('|').map { URLDecoder.decode(it, Charsets.UTF_8) }
            when {
                p[0] == ABSENCE && p.size == 6 && (p[3] == ABSENT || p[3] == EXCUSED) -> Absence(
                    LocalDate.parse(p[1]), LearnerId(p[2]), GroupId(p[5]), p[3] == EXCUSED, p[4].ifEmpty { null },
                )
                p[0] == INCIDENT && p.size == 7 -> Incident(
                    EventId(p[1]), LocalDate.parse(p[2]), LearnerId(p[3]), p[4], p[5].toInt(), p[6].ifEmpty { null },
                )
                else -> null
            }
        } catch (e: RuntimeException) { // Bad escape, date or number.
            null
        }
    }
}
