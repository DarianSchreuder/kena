package org.kena.hub.web

import kotlinx.html.*
import org.kena.core.GroupKind
import org.kena.core.IncidentState
import org.kena.core.Payload
import org.kena.core.Role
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

/** What the three steps of the day do not show already. */
private fun Context.officeAttention(): List<Attention> {
    fun count(path: String, number: Int, one: String, many: String) =
        Attention(path, "$number ${if (number == 1) one else many}").takeIf { number > 0 }
    return listOfNotNull(
        count("/packs/fixes", checkAllCaptured().fixes.size, "line to fix in SA-SAMS", "lines to fix in SA-SAMS"),
        count("/problems", data.problems().size, "problem to look at", "problems to look at"),
        count("/problems", data.refusedUploads().size, "refused upload", "refused uploads"),
        count("/problems", data.failedEvents().size, "record the hub could not store", "records the hub could not store"),
        count(
            "/reviews",
            if (user?.isReviewer == true) incidents().count { it.state == IncidentState.WAITING_FOR_PRINCIPAL } else 0,
            "level 5 incident waiting for your decision", "level 5 incidents waiting for your decision",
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

private fun FlowContent.step(number: Int, name: String, big: String, says: String, done: Boolean, path: String, button: String, bar: Pair<Int, Int>? = null) =
    div("step" + if (done) " done" else "") {
        h2 {
            span { if (done) icon(Icon.CHECK) else +"$number" }
            +name
        }
        p("big") { +big }
        bar?.let { (some, all) -> progressBar(some, all) }
        p("quiet") { +says }
        a(href = path, classes = if (done) "button" else "button main") { +button }
    }

/** The clerk's morning, in order. */
private fun Context.daySteps(on: FlowContent) = with(on) {
    val sessions = data.registerEvents(today, today).current()
        .mapNotNull { (it.event.payload as? Payload.Submitted)?.session }
        .filter { it.isRollCall }
        .mapTo(mutableSetOf()) { it.group }
    val classes = data.groups().filter { it.kind == GroupKind.REGISTER_CLASS && it.active && it.members.isNotEmpty() }
    val submitted = classes.count { it.id in sessions }
    val check = conflicts().size + data.problems().size + data.refusedUploads().size + data.failedEvents().size
    val lines = attendancePack(today).classes.flatMap { it.lines }
    val left = lines.count { !it.captured } + checkAllCaptured().fixes.size
    div("steps") {
        step(
            1, "Registers come in", "$submitted of ${classes.size}",
            when {
                classes.isEmpty() -> "Import the learners first."
                submitted == classes.size -> "Every class has submitted."
                else -> "Remind the classes that are missing."
            },
            classes.isNotEmpty() && submitted == classes.size, "/registers", "See the registers", submitted to classes.size,
        )
        step(
            2, "Check what is odd", if (check == 0) "All clear" else "$check to check",
            if (check == 0) "Nothing has to be settled." else "Different marks, or something the hub could not use.",
            check == 0, if (conflicts().isNotEmpty() || check == 0) "/conflicts" else "/problems", if (check == 0) "Look anyway" else "Check now",
        )
        step(
            3, "Type into SA-SAMS", if (left == 0) "Up to date" else "$left to type in",
            if (lines.isEmpty()) "Absent learners appear here once their class submits." else "Absent learners of today, and lines to fix.",
            left == 0, "/packs/attendance", if (left == 0) "See the list" else "Start typing", lines.count { it.captured } to lines.size,
        )
    }
}

/** What a new hub still needs, until all of it is done. */
private fun Context.gettingStarted(): List<Triple<Boolean, String, String>> = listOf(
    Triple(data.learners().isNotEmpty(), "/import", "Import the learners from SA-SAMS"),
    Triple(data.codes().isNotEmpty(), "/codes", "Add the incident codes"),
    Triple(data.people().any { it.role == Role.TEACHER }, "/people", "Add the teachers"),
    Triple(data.phones().isNotEmpty(), "/phones", "Pair the first phone"),
    Triple(data.backupStatus().folder != null, "/backup", "Set up the backup"),
)

private fun FlowContent.tasks(items: List<Triple<Boolean, String, String>>) = ul("tasks") {
    items.forEach { (done, path, text) ->
        li(if (done) "ok" else null) {
            a(href = path) {
                icon(if (done) Icon.CHECK else Icon.WARNING)
                +text
                icon(Icon.CHEVRON_RIGHT)
            }
        }
    }
}

internal val homeRoutes = listOf(
    get("/", Access.HOME) {
        val user = checkNotNull(user)
        val items = (if (user.isOffice) officeAttention() else emptyList()) +
            (if (user.isAdmin) adminAttention() else emptyList())
        val start = if (user.isAdmin) gettingStarted() else emptyList()
        val settled = start.all { it.first }
        Reply.Page("Today, ${today.words()}") {
            if (user.person == null) warning(NO_PERSON)
            if (!settled) {
                h2 { +"Setting up: ${start.count { it.first }} of ${start.size} done" }
                tasks(start)
            }
            if (user.isOffice && data.learners().isNotEmpty()) daySteps(this)
            if (items.isNotEmpty()) {
                h2 { +"Needs attention" }
                tasks(items.map { Triple(false, it.path, it.text) })
            } else if (settled) {
                p("message") { +"Nothing needs attention." }
            }
        }
    },
)
