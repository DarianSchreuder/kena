package org.kena.hub.web

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import kotlinx.html.*
import org.kena.core.AttendanceStatus
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.LinkedCard
import org.kena.core.QrCard
import org.kena.core.LearnerAttendance
import org.kena.core.SessionKey
import org.kena.hub.packs.IncidentLine
import org.kena.hub.packs.registerClasses
import org.kena.hub.packs.bySurname
import org.kena.hub.packs.classNames
import org.kena.hub.packs.listName

private const val MAX_LISTED = 200
private const val DAYS_SHOWN = 365L

internal fun Context.learner(id: String): Learner =
    data.learners().firstOrNull { it.id.value == id } ?: refuse("There is no such learner.", HttpStatusCode.NotFound)

internal fun learnerPath(id: LearnerId) = "/learners/${id.value.encodeURLParameter()}"

internal val learnerRoutes = listOf(
    get("/learners", Access.OFFICE) {
        val search = query("q").trim()
        val classes = classNames(data.groups())
        val found = data.learners()
            .filter { learner ->
                search.split(' ').all { word ->
                    listOf(learner.surname, learner.firstNames, learner.sasamsNumber, classes[learner.id].orEmpty())
                        .any { it.contains(word, ignoreCase = true) }
                }
            }
            .sortedWith(compareBy<Learner> { !it.active }.then(bySurname))
        Reply.Page("Learners") {
            div("bar") {
                a(href = "/learners", classes = if (search.isEmpty()) "button main" else "button") { +"Everyone" }
                registerClasses(data.groups(), data.learners()).filter { it.active }.groupBy { it.name.takeWhile(Char::isDigit) }
                    .forEach { (grade, some) ->
                        details("menu") {
                            attributes["name"] = "grade"
                            summary("button") { +if (grade.isEmpty()) "Other" else "Grade $grade" }
                            div { some.forEach { a(href = "/learners?q=${it.name.encodeURLParameter()}") { +it.name } } }
                        }
                    }
            }
            if (search.isNotEmpty()) p("quiet") { +"${found.size} found for \u201c$search\u201d." }
            if (found.size > MAX_LISTED) p("quiet") { +"Showing the first $MAX_LISTED. Search, or choose a grade, to see fewer." }
            listing(listOf("Learner", "Class", "Grade", "Learner number", ""), found.take(MAX_LISTED), "No learners found.") {
                td { a(href = learnerPath(it.id)) { +it.listName } }
                cell(classes[it.id].orEmpty())
                cell(it.grade.toString())
                cell(it.sasamsNumber)
                td { if (!it.active) pill("Not at the school", Tone.QUIET) }
            }
        }
    },

    get("/learners/{id}", Access.OFFICE) {
        val learner = learner(path("id"))
        val cards = data.cards().filter { it.learner == learner.id }
        val groups = data.groups()
        val from = today.minusDays(DAYS_SHOWN)
        val groupById = groups.associateBy { it.id }
        val attendance = bySession(data.registerEvents(from, LAST_DATE, learner.id))
            .mapNotNull { (session, events) ->
                val register = register(session, groupById[session.group], events)
                // A register that was not submitted says nothing about learners without a mark.
                val entry = register.learners[learner.id]
                entry?.status?.let { Triple(session, entry, register.submitted) }
            }
            .sortedWith(compareByDescending<Triple<SessionKey, *, *>> { it.first.date }.thenBy { it.first.period })
        val incidents = incidents(from).filter { it.learner?.id == learner.id }.sortedByDescending { it.date }
        session()
        Reply.Page(learner.listName) {
            div("two") {
                div { aboutLearner(this, learner, classNames(groups)[learner.id], cards) }
                div { lastYear(attendance, incidents) { session -> groupById[session.group]?.name.orEmpty() } }
            }
        }
    },

    get("/learners/{id}/photo", Access.OFFICE) {
        val photo = data.photo(learner(path("id")).id) ?: refuse("No photo.", HttpStatusCode.NotFound)
        Reply.Download(ContentType.Image.JPEG, photo)
    },

    post("/learners/{id}/photo", Access.OFFICE, upload = true) {
        val learner = learner(path("id"))
        data.savePhoto(learner.id, form.file("photo"))
        redirect(learnerPath(learner.id), "Photo saved.")
    },
)

private fun Context.aboutLearner(on: FlowContent, learner: Learner, className: String?, cards: List<LinkedCard>) = with(on) {
    div("box") {
        if (learner.photoVersion == null) {
            div("photo") { +"${learner.firstNames.take(1)}${learner.surname.take(1)}" }
        } else {
            img(classes = "photo", src = "${learnerPath(learner.id)}/photo", alt = "Photo of ${learner.listName}")
        }
        if (!learner.active) pill("Not at the school", Tone.BAD)
        dl("facts") {
            dt { +"Class" }
            dd { +(className ?: "None") }
            dt { +"Grade" }
            dd { +learner.grade.toString() }
            dt { +"Number" }
            dd { +learner.sasamsNumber }
        }
        popup("photo", if (learner.photoVersion == null) "Add a photo" else "New photo", "Photo of ${learner.listName}", icon = Icon.PHOTO_CAMERA) {
            post("${learnerPath(learner.id)}/photo", files = true, classes = "stack") {
                label {
                    +"Photo (JPEG)"
                    fileInput(name = "photo") { accept = "image/jpeg" }
                }
                button { +"Upload photo" }
            }
        }
    }
    div("box") {
        h2 { +"Cards" }
        cardList(this, learner, cards)
    }
}

private fun FlowContent.lastYear(
    attendance: List<Triple<SessionKey, LearnerAttendance, Boolean>>,
    incidents: List<IncidentLine>,
    groupName: (SessionKey) -> String,
) {
    h2 { +"Attendance in the last year" }
    div("numbers") {
        AttendanceStatus.entries.forEach { status ->
            div {
                b { +attendance.count { it.second.status == status }.toString() }
                +status.words()
            }
        }
    }
    listing(
        listOf("Date", "Register", "Mark", "Reason", ""),
        attendance.filter { it.second.status != AttendanceStatus.PRESENT },
        "Never absent, late or excused.",
    ) { (session, entry, submitted) ->
        cell(session.date.words())
        cell(if (session.isRollCall) "${groupName(session)} roll call" else "${groupName(session)}, period ${session.period}")
        td { entry.status?.let { pill(it.words(), it.tone()) } }
        cell(entry.reason.orEmpty())
        cell(listOfNotNull("conflict".takeIf { entry.conflict }, "not submitted".takeIf { !submitted }).joinToString())
    }

    h2 { +"Merits and misconduct in the last year" }
    listing(listOf("Date", "What", "Points", "Teacher", "Note", "State"), incidents, "None.") {
        cell(it.date.words())
        td {
            +"${it.code} ${it.description} "
            levelPill(it.level)
        }
        cell(it.points.toString())
        cell(it.teacher)
        cell(it.note.orEmpty())
        cell(stateWords(it.state))
    }
}

internal fun FlowOrPhrasingContent.levelPill(level: Int?) = when {
    level == null -> pill("Merit", Tone.GOOD)
    level >= 4 -> pill("Level $level", Tone.BAD)
    else -> pill("Level $level", Tone.WAIT)
}

private fun Context.cardList(on: FlowContent, learner: Learner, cards: List<LinkedCard>) = with(on) {
    listing(listOf("Card", ""), cards, "No cards.") { card ->
        val isQr = card.card is QrCard
        cell(if (isQr) "Printed QR card" else "Chip or tag ${card.card.text}")
        td {
            if (card.active) {
                careful(
                    "block-${cards.indexOf(card)}", "/cards/block", "Block", "Block this card?",
                    "It stops working at once, for example because it was lost. It cannot be used again.",
                    "learner" to learner.id.value, "card" to card.card.text,
                )
            } else {
                pill("Blocked", Tone.BAD)
            }
        }
    }
    if (!learner.active) return@with
    if (cards.any { it.active && it.card is QrCard }) {
        div("bar") {
            a(href = "/cards/print?learner=${learner.id.value.encodeURLParameter()}", classes = "button") {
                icon(Icon.PRINT)
                +"Print this card"
            }
            popup("replace", "Replace it", "Replace the card?") {
                p { +"The old card stops working, and a new one is made for you to print." }
                action("/cards/reissue", "Block it and make a new card", "learner" to learner.id.value, style = "main")
            }
        }
    } else {
        action("/cards/issue", "Make a QR card", "learner" to learner.id.value, style = "main")
    }
}
