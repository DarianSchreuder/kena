package org.kena.hub.web

import kotlinx.html.a
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.ul
import org.kena.core.GroupKind
import org.kena.core.IncidentState
import org.kena.core.Payload
import org.kena.core.current

private const val BACKUP_OLD_MILLIS = 48 * 60 * 60 * 1000L

/** Null if there is a recent backup. */
internal fun Context.backupWarning(): String? {
    val last = data.backupStatus().lastSuccessMillis
    return when {
        data.backupStatus().folder == null -> "Backup has not been set up. If this PC fails, the records are lost."
        last == null -> "No backup has been made yet."
        clock() - last > BACKUP_OLD_MILLIS -> "The last backup was on ${time(last)}. It is more than 48 hours old."
        else -> null
    }
}

private data class Attention(val path: String, val text: String)

private fun Context.officeAttention(): List<Attention> {
    fun count(path: String, number: Int, text: String) = Attention(path, "$number $text").takeIf { number > 0 }
    val today = today
    val submitted = data.registerEvents(today, today).current()
        .mapNotNull { (it.event.payload as? Payload.Submitted)?.session }
        .filter { it.isRollCall }
        .mapTo(mutableSetOf()) { it.group }
    val classes = data.groups().filter { it.kind == GroupKind.REGISTER_CLASS && it.active && it.members.isNotEmpty() }
    return listOfNotNull(
        count("/registers", classes.count { it.id !in submitted }, "register classes have not submitted today"),
        count("/conflicts", conflicts().size, "attendance conflicts to settle"),
        count("/packs/fixes", checkAllCaptured().fixes.size, "lines to fix in SA-SAMS"),
        count("/problems", data.problems().size, "problems to look at"),
        count("/problems", data.refusedUploads().size, "refused uploads"),
        count("/problems", data.failedEvents().size, "records the hub could not store"),
        count(
            "/reviews",
            if (user?.isReviewer == true) incidents().count { it.state == IncidentState.WAITING_FOR_PRINCIPAL } else 0,
            "level 5 incidents waiting for your decision",
        ),
    )
}

private fun Context.adminAttention(): List<Attention> {
    val held = data.phones().count { it.held && !it.revoked }
    val carried = data.carriedRecords().sumOf { phone -> phone.records.sumOf { it.total - it.accepted } }
    return listOfNotNull(
        backupWarning()?.let { Attention("/backup", it) },
        Attention("/phones", "$held phones wait to be confirmed, because this hub was restored").takeIf { held > 0 },
        Attention("/carried", "$carried records from a lost hub wait for a decision").takeIf { carried > 0 },
    )
}

internal val homeRoutes = listOf(
    get("/", Access.HOME) {
        val user = checkNotNull(user)
        val items = (if (user.isOffice) officeAttention() else emptyList()) +
            (if (user.isAdmin) adminAttention() else emptyList())
        Reply.Page("Home") {
            if (user.person == null) warning(NO_PERSON)
            if (items.isEmpty()) {
                p { +"Nothing needs attention." }
            } else {
                p { +"Needs attention:" }
                ul { items.forEach { item -> li { a(href = item.path) { +item.text } } } }
            }
        }
    },
)
