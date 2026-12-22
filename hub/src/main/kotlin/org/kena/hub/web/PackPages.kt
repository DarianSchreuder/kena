package org.kena.hub.web

import io.ktor.http.ContentType
import io.ktor.http.encodeURLParameter
import java.time.LocalDate
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.form
import kotlinx.html.h2
import kotlinx.html.h3
import kotlinx.html.p
import kotlinx.html.td
import org.kena.hub.packs.AttendancePack
import org.kena.hub.packs.CapturedCheck
import org.kena.hub.packs.CapturedKey
import org.kena.hub.packs.IncidentLine
import org.kena.hub.packs.IncidentPack
import org.kena.hub.packs.absenceWords
import org.kena.hub.packs.attendanceWorkbook
import org.kena.hub.packs.buildAttendancePack
import org.kena.hub.packs.buildIncidentPack
import org.kena.hub.packs.incidentWorkbook
import org.kena.hub.packs.listName

private val XLSX = ContentType.parse("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
private const val INCIDENT_DAYS = 6L

private fun Context.captured(): Set<String> = data.captured().mapTo(mutableSetOf()) { it.item }

private fun Context.attendancePack(date: LocalDate): AttendancePack =
    buildAttendancePack(
        date, data.groups(), data.learners(), data.registerEvents(date, date), captured(), data.unsettledMarks(date, date),
    )

private fun Context.incidentRange(): Pair<LocalDate, LocalDate> {
    val to = date(query("to"))
    val from = date(query("from"), or = to.minusDays(INCIDENT_DAYS))
    if (from > to) refuse("The first date is after the last date.")
    return from to to
}

private fun Context.incidentPack(from: LocalDate, to: LocalDate): IncidentPack = buildIncidentPack(
    from, to, data.incidentEvents(from, to), data.learners(), data.groups(), data.people(), data.codes(),
    captured(), data.zone,
)

private fun packPath(key: CapturedKey) = when (key) {
    is CapturedKey.Absence -> "/packs/attendance?date=${key.date}"
    is CapturedKey.Incident -> "/packs/incidents?from=${key.date}&to=${key.date}"
}

/** Back to the pack the button was on. Only dates, checked here, are taken from the form. */
private fun Context.backToPack(): String = when (form["view"]) {
    "attendance" -> "/packs/attendance?date=${date(form["date"])}"
    "incidents" -> "/packs/incidents?from=${date(form["from"])}&to=${date(form["to"])}"
    else -> "/packs/fixes"
}

private fun Context.tickButton(on: FlowContent, key: String, done: Boolean, back: Array<Pair<String, String>>) = with(on) {
    if (done) {
        +"Captured "
        action("/packs/untick", "Undo", "item" to key, *back)
    } else {
        action("/packs/tick", "Tick: typed in", "item" to key, *back)
    }
}

private fun Context.fixSection(on: FlowContent, check: CapturedCheck, back: Array<Pair<String, String>>) = with(on) {
    if (check.fixes.isEmpty()) return@with
    h2 { +"Fix in SA-SAMS" }
    p { +"These were typed into SA-SAMS and have changed since. Change SA-SAMS, then tick the line." }
    listing(listOf("Date", "Class", "Learner", "You typed", "It should now be", ""), check.fixes) { fix ->
        cell(fix.key.date.words())
        cell(fix.className)
        cell(fix.learner?.let { "${it.listName} (${it.sasamsNumber})" } ?: "Unknown learner")
        cell(fix.wasCaptured)
        td {
            +"${fix.now}. "
            a(href = packPath(fix.key)) { +"Open that day" }
        }
        td { action("/packs/untick", "Tick: fixed", "item" to fix.item, *back) }
    }
}

private fun Context.attendancePage(on: FlowContent, pack: AttendancePack, check: CapturedCheck) = with(on) {
    val back = arrayOf("view" to "attendance", "date" to pack.date.toString())
    form(action = "/packs/attendance", classes = "row noprint") {
        field("date", "Date", pack.date.toString(), InputType.date)
        button { +"Show" }
    }
    p("noprint") {
        a(href = "/packs/attendance.xlsx?date=${pack.date}") { +"Download as Excel" }
        +". To print, press Ctrl+P."
    }
    fixSection(this, check, back)

    if (pack.notReady.isNotEmpty()) {
        h2 { +"Not ready: do not capture yet" }
        listing(listOf("Class", "Learner", "Why"), pack.notReady) {
            cell(it.className)
            cell(it.learner?.listName ?: "Whole class")
            cell(it.why)
        }
    }

    h2 { +"Absent learners" }
    if (pack.classes.isEmpty()) p { +"No register has been submitted for this day." }
    val fixing = check.fixes.map { it.key }
        .filterIsInstance<CapturedKey.Absence>()
        .filter { it.date == pack.date }
        .mapTo(mutableSetOf()) { it.learner }
    pack.classes.forEach { group ->
        h3 { +group.className }
        listing(listOf("Learner", "Learner number", "Mark", "Note", ""), group.lines, "Nobody absent.") { line ->
            cell(line.learner.listName)
            cell(line.learner.sasamsNumber)
            cell(absenceWords(line.excused, line.reason))
            val notes = listOfNotNull(
                line.presentIn.takeIf { it.isNotEmpty() }
                    ?.let { "Check first: marked present in ${it.joinToString()}" },
                "See Fix in SA-SAMS above".takeIf { line.learner.id in fixing && !line.captured },
            )
            cell(notes.joinToString(". "))
            td { tickButton(this, line.key, line.captured, back) }
        }
    }

    val waiting = check.unchecked.filter { it.key is CapturedKey.Absence && it.key.date == pack.date }
    if (waiting.isNotEmpty()) {
        h2 { +"Typed in already, but cannot be checked now" }
        listing(listOf("Class", "Learner", "Why"), waiting) {
            cell(it.className)
            cell(it.learner?.listName ?: "Unknown learner")
            cell(it.why)
        }
    }
}

private fun Context.incidentTable(on: FlowContent, lines: List<IncidentLine>, back: Array<Pair<String, String>>) = with(on) {
    val headings = listOf("Date", "Class", "Learner", "Learner number", "Code", "Description", "Level", "Points", "Teacher", "Note", "")
    listing(headings, lines, "Nothing to capture.") { line ->
        cell(line.date.words())
        cell(line.className)
        cell(line.learner?.listName ?: "Unknown learner")
        cell(line.learner?.sasamsNumber.orEmpty())
        cell(line.code)
        cell(line.description)
        cell(line.level?.toString() ?: "Merit")
        cell(line.points.toString())
        cell(line.teacher)
        cell(line.note.orEmpty())
        td { tickButton(this, line.key, line.captured, back) }
    }
}

internal val packRoutes = listOf(
    get("/packs/attendance", Access.OFFICE) {
        val pack = attendancePack(date(query("date")))
        val check = checkAllCaptured()
        session()
        Reply.Page("Attendance pack for ${pack.date.words()}") { attendancePage(this, pack, check) }
    },

    get("/packs/attendance.xlsx", Access.OFFICE) {
        val date = date(query("date"))
        val bytes = attendanceWorkbook(attendancePack(date), checkAllCaptured().fixes)
        Reply.Download(XLSX, bytes, "attendance-$date.xlsx")
    },

    get("/packs/incidents", Access.OFFICE) {
        val (from, to) = incidentRange()
        val pack = incidentPack(from, to)
        val check = checkAllCaptured()
        val back = arrayOf("view" to "incidents", "from" to from.toString(), "to" to to.toString())
        session()
        Reply.Page("Incident pack, ${from.words()} to ${to.words()}") {
            form(action = "/packs/incidents", classes = "row noprint") {
                field("from", "From", from.toString(), InputType.date)
                field("to", "To", to.toString(), InputType.date)
                button { +"Show" }
            }
            p("noprint") {
                a(href = "/packs/incidents.xlsx?from=${from.toString().encodeURLParameter()}&to=$to") { +"Download as Excel" }
                +". To print, press Ctrl+P."
            }
            fixSection(this, check, back)
            if (pack.waiting > 0 || pack.rejected > 0) {
                p("warning") {
                    +"Not listed: ${pack.waiting} level 5 waiting for the principal and ${pack.rejected} rejected."
                }
            }
            h2 { +"Merits and misconduct" }
            incidentTable(this, pack.lines, back)
            h2 { +"Level 5: captured by the principal, menu 5.5.4" }
            incidentTable(this, pack.byPrincipal, back)
        }
    },

    get("/packs/incidents.xlsx", Access.OFFICE) {
        val (from, to) = incidentRange()
        val bytes = incidentWorkbook(incidentPack(from, to), checkAllCaptured().fixes)
        Reply.Download(XLSX, bytes, "incidents-$from-to-$to.xlsx")
    },

    get("/packs/fixes", Access.OFFICE) {
        val check = checkAllCaptured()
        session()
        Reply.Page("Lines to fix in SA-SAMS") {
            p { +"Everything ever ticked off is checked here, however old." }
            if (check.fixes.isEmpty()) p { +"Nothing to fix." }
            fixSection(this, check, arrayOf("view" to "fixes"))
            if (check.unchecked.isNotEmpty()) {
                h2 { +"Cannot be checked now" }
                listing(listOf("Date", "Class", "Learner", "Why"), check.unchecked) {
                    cell(it.key.date.words())
                    cell(it.className)
                    cell(it.learner?.listName ?: "Unknown learner")
                    cell(it.why)
                }
            }
        }
    },

    post("/packs/tick", Access.OFFICE) {
        val by = me()
        val item = form["item"]
        // A line that changed after the page was shown is still stored: it is what was typed, and will show as a fix.
        val key = CapturedKey.parse(item) ?: refuse("That line is not recognised.")
        if (data.learners().none { it.id == key.learner }) refuse("That line is not recognised.")
        data.addCaptured(item, by)
        redirect(backToPack())
    },

    post("/packs/untick", Access.OFFICE) {
        val item = form["item"]
        if (data.captured().none { it.item == item }) refuse("That line was not ticked. Open the page again.")
        data.removeCaptured(item)
        redirect(backToPack())
    },
)
