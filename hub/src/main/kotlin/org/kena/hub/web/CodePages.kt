package org.kena.hub.web

import kotlinx.html.*
import org.kena.core.IncidentCode
import org.kena.core.IncidentKind

private fun Context.codeForm(on: FlowContent, code: IncidentCode?) = with(on) {
    post("/codes/save", classes = "stack") {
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
            div("bar") {
                span("quiet") { +"Copy codes, levels and points from SA-SAMS menu 1.11." }
                span("end") {}
                popup("add-code", "Add a code", "Add a code", "main", Icon.ADD) { codeForm(this, null) }
            }
            listing(listOf("Code", "Description", "Level", "Points", "State", ""), codes, "No codes yet.") { code ->
                cell(code.code)
                cell(code.description)
                td { levelPill(code.level) }
                cell(code.points.toString())
                pillCell(if (code.active) "In use" else "Not in use", if (code.active) Tone.GOOD else Tone.QUIET)
                td { popup("code-${codes.indexOf(code)}", "Change", "${code.code} ${code.description}") { codeForm(this, code) } }
            }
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
