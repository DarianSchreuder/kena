package org.kena.hub.web

import kotlinx.html.FlowContent
import kotlinx.html.button
import kotlinx.html.details
import kotlinx.html.h2
import kotlinx.html.p
import kotlinx.html.summary
import kotlinx.html.td
import org.kena.core.IncidentCode
import org.kena.core.IncidentKind

private fun Context.codeForm(on: FlowContent, code: IncidentCode?) = with(on) {
    post("/codes/save", classes = "row") {
        field("code", "Code", code?.code.orEmpty())
        field("description", "Description", code?.description.orEmpty())
        choice(
            "kind", "Kind",
            listOf(IncidentKind.DEMERIT.name to "Misconduct", IncidentKind.MERIT.name to "Merit"), code?.kind?.name.orEmpty(),
        )
        choice("level", "Level", listOf("" to "None (merit)") + (1..5).map { "$it" to "$it" }, code?.level?.toString().orEmpty())
        field("points", "Points", code?.points?.toString().orEmpty())
        checkbox("active", "In use", code?.active ?: true)
        button { +"Save" }
    }
}

internal val codeRoutes = listOf(
    get("/codes", Access.ADMIN) {
        val codes = data.codes().sortedWith(compareBy({ !it.active }, { it.kind }, { it.level }, { it.code }))
        session()
        Reply.Page("Incident codes") {
            p { +"Copy codes, levels and points from SA-SAMS menu 1.11." }
            listing(listOf("Code", "Description", "Level", "Points", "State", ""), codes, "No codes yet.") { code ->
                cell(code.code)
                cell(code.description)
                cell(code.level?.toString() ?: "Merit")
                cell(code.points.toString())
                cell(if (code.active) "In use" else "Not in use")
                td {
                    details {
                        summary { +"Change" }
                        codeForm(this, code)
                    }
                }
            }
            h2 { +"Add a code" }
            codeForm(this, null)
        }
    },

    post("/codes/save", Access.ADMIN) {
        val code = form["code"].trim()
        if (code.isEmpty() || code.length > 20) refuse("Give a code of at most 20 characters.")
        val description = form["description"].trim()
        if (description.isEmpty() || description.length > 200) refuse("Give a description of at most 200 characters.")
        val kind = IncidentKind.entries.firstOrNull { it.name == form["kind"] } ?: refuse("Choose a kind.")
        val level = form["level"].takeIf { it.isNotEmpty() }?.let { it.toIntOrNull()?.takeIf { l -> l in 1..5 } ?: refuse("Choose a level from 1 to 5.") }
        if ((kind == IncidentKind.DEMERIT) != (level != null)) refuse("Misconduct needs a level, and a merit has none.")
        val points = form["points"].trim().toIntOrNull()?.takeIf { it in -1000..1000 } ?: refuse("Points must be a whole number.")
        data.saveCode(IncidentCode(code, description, kind, level, points, active = form["active"] == "yes"))
        redirect("/codes", "Saved.")
    },
)
