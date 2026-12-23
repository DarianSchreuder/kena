package org.kena.hub.web

import kotlinx.html.*
import org.kena.core.EventId
import org.kena.core.IncidentState
import org.kena.core.Payload
import org.kena.hub.packs.IncidentLine
import org.kena.hub.packs.listName

private const val MAX_DECIDED_SHOWN = 100

internal fun stateWords(state: IncidentState) = when (state) {
    IncidentState.CONFIRMED -> "Confirmed"
    IncidentState.WAITING_FOR_PRINCIPAL -> "Waiting for the principal"
    IncidentState.REJECTED -> "Rejected"
}

private fun Context.levelFive() = incidents().filter { it.level == 5 }.sortedByDescending { it.date }

internal val reviewRoutes = listOf(
    get("/reviews", Access.REVIEWER) {
        val (waiting, decided) = levelFive().partition { it.state == IncidentState.WAITING_FOR_PRINCIPAL }
        session()
        Reply.Page("Level 5 incidents") {
            fun list(heading: String, lines: List<IncidentLine>) {
                h2 { +heading }
                listing(listOf("Date", "Learner", "Incident", "Teacher and note", "State", ""), lines, "None.") { line ->
                    cell(line.date.words())
                    td {
                        +(line.learner?.listName ?: "Unknown learner")
                        div("quiet") { +line.className }
                    }
                    cell("${line.code} ${line.description}")
                    td {
                        +line.teacher
                        line.note?.let { div("quiet") { +it } }
                    }
                    pillCell(
                        stateWords(line.state),
                        when (line.state) {
                            IncidentState.CONFIRMED -> Tone.GOOD
                            IncidentState.WAITING_FOR_PRINCIPAL -> Tone.WAIT
                            IncidentState.REJECTED -> Tone.QUIET
                        },
                    )
                    td {
                        if (line.state != IncidentState.CONFIRMED) {
                            action("/reviews/decide", "Accept", "incident" to line.eventId.value, "accepted" to "true", style = "good")
                            +" "
                        }
                        if (line.state != IncidentState.REJECTED) {
                            action("/reviews/decide", "Reject", "incident" to line.eventId.value, "accepted" to "false", style = "danger")
                        }
                    }
                }
            }
            list("Waiting for a decision", waiting)
            list("Already decided", decided.take(MAX_DECIDED_SHOWN))
            if (decided.size > MAX_DECIDED_SHOWN) p("quiet") { +"Showing the newest $MAX_DECIDED_SHOWN." }
        }
    },

    post("/reviews/decide", Access.REVIEWER) {
        val by = me()
        val incident = EventId(form["incident"])
        if (levelFive().none { it.eventId == incident }) {
            refuse("That incident has changed since the page was shown. Open the page again.")
        }
        val accepted = form["accepted"].toBooleanStrictOrNull() ?: refuse("Choose accept or reject.")
        data.record(by, Payload.IncidentReview(incident, accepted))
        redirect("/reviews", if (accepted) "Accepted." else "Rejected.")
    },
)
