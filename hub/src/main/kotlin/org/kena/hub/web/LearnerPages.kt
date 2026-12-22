package org.kena.hub.web

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.fileInput
import kotlinx.html.form
import kotlinx.html.h2
import kotlinx.html.img
import kotlinx.html.label
import kotlinx.html.p
import kotlinx.html.td
import org.kena.core.AttendanceStatus
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.LinkedCard
import org.kena.core.QrCard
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
            form(action = "/learners", classes = "row") {
                field("q", "Name, learner number or class", search, InputType.search, required = false)
                button { +"Search" }
            }
            if (found.size > MAX_LISTED) p("quiet") { +"${found.size} found. Showing the first $MAX_LISTED." }
            listing(listOf("Learner", "Class", "Grade", "Learner number", ""), found.take(MAX_LISTED), "No learners found.") {
                td { a(href = learnerPath(it.id)) { +it.listName } }
                cell(classes[it.id].orEmpty())
                cell(it.grade.toString())
                cell(it.sasamsNumber)
                cell(if (it.active) "" else "Not at the school")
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
            .sortedWith(compareByDescending<Triple<org.kena.core.SessionKey, *, *>> { it.first.date }.thenBy { it.first.period })
        val incidents = incidents(from).filter { it.learner?.id == learner.id }.sortedByDescending { it.date }
        session()
        Reply.Page(learner.listName) {
            p {
                +"Class ${classNames(groups)[learner.id] ?: "none"}, grade ${learner.grade}, learner number ${learner.sasamsNumber}"
                if (!learner.active) +" (not at the school)"
            }
            photo(learner)
            post("${learnerPath(learner.id)}/photo", files = true, classes = "row") {
                label {
                    +"New photo (JPEG)"
                    fileInput(name = "photo") { accept = "image/jpeg" }
                }
                button { +"Upload photo" }
            }

            h2 { +"Cards" }
            cardList(this, learner, cards)

            h2 { +"Attendance in the last year" }
            val present = attendance.count { it.second.status == AttendanceStatus.PRESENT }
            p { +"Marked present $present times. Other marks:" }
            listing(
                listOf("Date", "Register", "Mark", "Reason", ""),
                attendance.filter { it.second.status != AttendanceStatus.PRESENT },
                "None.",
            ) { (session, entry, submitted) ->
                cell(session.date.words())
                val name = groupById[session.group]?.name.orEmpty()
                cell(if (session.isRollCall) "$name roll call" else "$name, period ${session.period}")
                cell(entry.status?.name?.lowercase().orEmpty())
                cell(entry.reason.orEmpty())
                cell(listOfNotNull("conflict".takeIf { entry.conflict }, "not submitted".takeIf { !submitted }).joinToString())
            }

            h2 { +"Merits and misconduct in the last year" }
            listing(listOf("Date", "Code", "Description", "Points", "Teacher", "Note", "State"), incidents, "None.") {
                cell(it.date.words())
                cell(it.code)
                cell(it.description)
                cell(it.points.toString())
                cell(it.teacher)
                cell(it.note.orEmpty())
                cell(stateWords(it.state))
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

private fun FlowContent.photo(learner: Learner) {
    if (learner.photoVersion == null) {
        p("quiet") { +"No photo yet." }
    } else {
        img(classes = "photo", src = "${learnerPath(learner.id)}/photo", alt = "Photo of ${learner.listName}")
    }
}

private fun Context.cardList(on: FlowContent, learner: Learner, cards: List<LinkedCard>) = with(on) {
    listing(listOf("Card", "State", ""), cards, "No cards.") { card ->
        val isQr = card.card is QrCard
        cell(if (isQr) "Printed QR card" else "Chip or tag ${card.card.text}")
        cell(if (card.active) "In use" else "Blocked")
        td {
            if (card.active) action("/cards/block", "Block", "learner" to learner.id.value, "card" to card.card.text)
        }
    }
    if (!learner.active) return@with
    if (cards.any { it.active && it.card is QrCard }) {
        p { a(href = "/cards/print?learner=${learner.id.value.encodeURLParameter()}") { +"Print this card" } }
        action("/cards/reissue", "Block it and make a new card", "learner" to learner.id.value)
    } else {
        action("/cards/issue", "Make a QR card", "learner" to learner.id.value)
    }
}
