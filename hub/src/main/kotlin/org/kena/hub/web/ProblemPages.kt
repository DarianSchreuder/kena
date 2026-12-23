package org.kena.hub.web

import kotlinx.html.*
import org.kena.core.Payload
import org.kena.core.RefusalReason
import org.kena.hub.data.Problem
import org.kena.hub.data.ProblemKind
import org.kena.hub.packs.listName

private const val MAX_JSON_SHOWN = 4000

private fun ProblemKind.words() = when (this) {
    ProblemKind.CARD_TAKEN -> "This card already belongs to another learner, so it was not moved"
    ProblemKind.UNKNOWN_CARD -> "A card the hub does not know"
    ProblemKind.UNKNOWN_LEARNER -> "A learner the hub does not know"
    ProblemKind.UNKNOWN_GROUP -> "A group the hub does not know"
    ProblemKind.UNKNOWN_CODE -> "An incident code the hub does not know"
    ProblemKind.GROUP_NOT_ALLOWED -> "A phone may not change this group"
    ProblemKind.TIME_UNCERTAIN -> "The phone's clock was changed, so the time may be wrong"
}

private fun RefusalReason.words() = when (this) {
    RefusalReason.UNREADABLE -> "The hub could not read it"
    RefusalReason.WRONG_DEVICE -> "It came from another phone"
    RefusalReason.WRONG_PERSON -> "It was made by another person"
    RefusalReason.SEQUENCE_REUSED -> "Its number was already used"
    RefusalReason.ID_REUSED -> "Its ID was already used"
    RefusalReason.NOT_ALLOWED -> "This person may not do that"
    RefusalReason.INVALID -> "It is incomplete or wrong"
}

private fun Context.describe(problem: Problem): String {
    val learners = data.learners().associateBy { it.id }
    fun name(id: org.kena.core.LearnerId) = learners[id]?.listName ?: "unknown learner"
    return when (val payload = problem.event.event.payload) {
        is Payload.Attendance -> "Attendance mark for ${name(payload.learner)} on ${payload.session.date.words()}"
        is Payload.Submitted -> "Register submitted for ${payload.session.date.words()}"
        is Payload.Incident -> "Incident ${payload.code} for ${name(payload.learner)}"
        is Payload.IncidentReview -> "Level 5 decision"
        is Payload.CardLinked -> "Card linked to ${name(payload.learner)}"
        is Payload.CardBlocked -> "Card blocked"
        is Payload.GroupSaved -> "Group ${payload.name} saved"
        is Payload.Withdrawn -> "Something was taken back: ${payload.reason}"
    }
}

/** Only of use to whoever repairs the hub, so it is folded away. */
private fun TR.sent(json: String) = td {
    details {
        summary { +"Show" }
        pre { +json.take(MAX_JSON_SHOWN) }
    }
}

internal val problemRoutes = listOf(
    get("/problems", Access.OFFICE) {
        val names = data.people().associate { it.id to it.name }
        val problems = data.problems().map { it to describe(it) }
        val refused = data.refusedUploads()
        val failed = data.failedEvents()
        val phones = data.phones().associate { it.id to (names[it.person] ?: it.name) }
        session()
        Reply.Page("Problems") {
            if (problems.isEmpty() && refused.isEmpty() && failed.isEmpty()) {
                p("message") { +"No problems." }
                return@Page
            }
            h2 { +"To check" }
            listing(listOf("When", "Who", "What", "Problem", "Concerns", ""), problems, "No problems.") { (problem, what) ->
                cell(time(problem.event.hubTimeMillis))
                cell(names[problem.event.event.person] ?: "Unknown")
                cell(what)
                cell(problem.kind.words())
                cell(problem.detail)
                td { action("/problems/resolve", "Done", "id" to problem.id.toString()) }
            }
            h2 { +"Refused uploads" }
            listing(listOf("Received", "Phone", "Why", "What the phone sent", ""), refused, "Nothing was refused.") {
                cell(time(it.receivedMillis))
                cell(phones[it.device] ?: "Unknown phone")
                cell(it.reason.words())
                sent(it.json)
                td { action("/refused/resolve", "Done", "id" to it.id.toString()) }
            }
            h2 { +"Records the hub could not store" }
            p("quiet") {
                +"The hub failed on these although it was working. They are also still on the phone, and are tried again "
                +"now and then. If one keeps failing, write it down by hand and report the kind of error. Done only hides it here."
            }
            listing(listOf("First tried", "Phone", "Tries", "Kind of error", "What the phone sent", "", ""), failed, "None.") {
                cell(time(it.firstMillis))
                cell(phones[it.device] ?: "Unknown phone")
                cell(it.tries.toString())
                cell(it.error)
                sent(it.json)
                td { action("/failed/retry", "Try again", "id" to it.id.toString()) }
                td { action("/failed/resolve", "Done", "id" to it.id.toString()) }
            }
        }
    },

    post("/problems/resolve", Access.OFFICE) {
        data.resolveProblem(form["id"].toLongOrNull() ?: refuse("There is no such problem."), me())
        redirect("/problems", "Marked as done.")
    },

    post("/failed/retry", Access.OFFICE) {
        val id = form["id"].toLongOrNull() ?: refuse("There is no such record.")
        val stored = data.retryFailed(id) > 0
        redirect("/problems", if (stored) "Stored." else "It could not be stored this time either.")
    },

    post("/failed/resolve", Access.OFFICE) {
        data.resolveFailed(form["id"].toLongOrNull() ?: refuse("There is no such record."), me())
        redirect("/problems", "Marked as done.")
    },

    post("/refused/resolve", Access.OFFICE) {
        data.resolveRefused(form["id"].toLongOrNull() ?: refuse("There is no such upload."), me())
        redirect("/problems", "Marked as done.")
    },
)
