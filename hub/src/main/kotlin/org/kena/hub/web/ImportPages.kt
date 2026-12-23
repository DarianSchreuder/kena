package org.kena.hub.web

import kotlinx.html.*
import org.kena.hub.data.ColumnMapping
import org.kena.hub.data.ImportPreview
import org.kena.hub.data.LearnerField
import org.kena.hub.data.SheetSummary

private const val MAX_ROWS_SHOWN = 100

private fun LearnerField.words() = when (this) {
    LearnerField.SASAMS_NUMBER -> "Learner number"
    LearnerField.SURNAME -> "Surname"
    LearnerField.FIRST_NAMES -> "First names"
    LearnerField.GRADE -> "Grade"
    LearnerField.REGISTER_CLASS -> "Register class"
}

private fun Context.upload(): Upload = session?.upload ?: refuse("Upload the file again. It is no longer held.")

/** The form for one sheet, filled with the guess if the guess is for it. */
private fun Context.columnForm(on: FlowContent, upload: Upload, summary: SheetSummary, index: Int) = with(on) {
    val sheet = summary.sheets[index]
    val chosen = (upload.columns?.takeIf { it.sheet == index } ?: summary.guess?.takeIf { it.sheet == index })?.columns
    val headings = listOf("" to "Choose a column") +
        sheet.headings.mapIndexed { i, heading -> "$i" to heading.ifBlank { "Column ${i + 1}" } }
    listing(sheet.headings, sheet.sample, "The sheet has no rows.") { row -> row.forEach { cell(it) } }
    post("/import/preview", classes = "stack") {
        hiddenInput(name = "upload") { value = upload.id }
        hiddenInput(name = "sheet") { value = "$index" }
        LearnerField.entries.forEach {
            choice(it.name, it.words(), headings, chosen?.get(it)?.toString().orEmpty())
        }
        button { +"Show what would change" }
    }
}

private fun Context.columnsPage(upload: Upload, index: Int): Reply {
    val summary = data.readSpreadsheet(upload.file)
    if (index !in summary.sheets.indices) refuse("The file has no such sheet.")
    return Reply.Page("Choose the columns") {
        walk(1)
        if (summary.sheets.size > 1) {
            p {
                +"Sheet: "
                summary.sheets.forEachIndexed { i, sheet ->
                    if (i == index) +"${sheet.name} " else a(href = "/import/columns?sheet=$i") { +"${sheet.name} " }
                }
            }
        }
        columnForm(this, upload, summary, index)
        action("/import/cancel", "Cancel")
    }
}

/** Where the import stands, as three words. */
private fun FlowContent.walk(at: Int) = ol("walk") {
    listOf("Choose the file", "Match the columns", "Check and import").forEachIndexed { i, name ->
        li(if (i == at) "here" else null) { +"${i + 1}. $name" }
    }
}

private fun row(row: ImportPreview.Row) =
    "${row.surname}, ${row.firstNames}, grade ${row.grade}, class ${row.registerClass}, number ${row.sasamsNumber}"

private fun FlowContent.counts(preview: ImportPreview) {
    p {
        +"${preview.added.size} new, ${preview.changed.size} changed, ${preview.unchanged} unchanged, "
        +"${preview.missing.size} not in the file, ${preview.problems.size} rows with problems."
    }
}

private fun <T> FlowContent.part(heading: String, rows: List<T>, text: (T) -> String) {
    if (rows.isEmpty()) return
    h2 { +"$heading (${rows.size})" }
    listing(listOf("Details"), rows.take(MAX_ROWS_SHOWN)) { cell(text(it)) }
    if (rows.size > MAX_ROWS_SHOWN) p("quiet") { +"and ${rows.size - MAX_ROWS_SHOWN} more." }
}

internal val importRoutes = listOf(
    get("/import", Access.ADMIN) {
        session()
        Reply.Page("Import learners") {
            walk(0)
            p { +"Choose the Excel file exported from SA-SAMS. Nothing changes until you confirm." }
            post("/import/upload", files = true, classes = "stack box") {
                label {
                    +"Excel file"
                    fileInput(name = "file") { accept = ".xlsx,.xls" }
                }
                button { +"Upload" }
            }
        }
    },

    post("/import/upload", Access.ADMIN, upload = true) {
        val upload = Upload(form.file("file"))
        val summary = data.readSpreadsheet(upload.file) // Refuses an unreadable file before it is held.
        if (summary.sheets.isEmpty()) refuse("The file has no sheets.")
        sessions.hold(checkNotNull(session), upload)
        redirect("/import/columns?sheet=${summary.guess?.sheet ?: 0}")
    },

    get("/import/columns", Access.ADMIN) { columnsPage(upload(), query("sheet").toIntOrNull() ?: 0) },

    post("/import/preview", Access.ADMIN) {
        val upload = upload()
        if (form["upload"] != upload.id) refuse("Another file was uploaded since. Start again.")
        val summary = data.readSpreadsheet(upload.file)
        val index = form["sheet"].toIntOrNull()?.takeIf { it in summary.sheets.indices } ?: refuse("Choose a sheet.")
        val sheet = summary.sheets[index]
        val columns = LearnerField.entries.associateWith { field ->
            form[field.name].toIntOrNull()?.takeIf { it in sheet.headings.indices }
                ?: refuse("Choose a column for ${field.words().lowercase()}.")
        }
        if (columns.values.distinct().size != columns.size) refuse("Each field needs its own column.")
        val mapping = ColumnMapping(index, sheet.headerRow, columns)
        val preview = data.previewImport(upload.file, mapping)
        upload.columns = mapping
        Reply.Page("Check the import") {
            walk(2)
            counts(preview)
            if (preview.newClasses.isNotEmpty()) p { +"New classes: ${preview.newClasses.joinToString()}" }
            part("Rows that will be skipped", preview.problems) { "Row ${it.row}: ${it.message}" }
            part("New learners", preview.added, ::row)
            part("Changed learners", preview.changed) {
                "${it.before.surname}, ${it.before.firstNames}, grade ${it.before.grade}, class ${it.classBefore ?: "none"}" +
                    " becomes ${row(it.after)}"
            }
            part("On the hub but not in this file", preview.missing) { "${it.surname}, ${it.firstNames}, number ${it.sasamsNumber}" }
            post("/import/apply", classes = "stack") {
                hiddenInput(name = "upload") { value = upload.id }
                if (preview.missing.isNotEmpty()) {
                    checkbox(
                        "deactivate",
                        "Also mark the ${preview.missing.size} learners not in the file as having left",
                        checked = false,
                    )
                }
                button { +"Import" }
            }
            action("/import/cancel", "Cancel")
        }
    },

    post("/import/apply", Access.ADMIN) {
        val upload = upload()
        val columns = upload.columns
        if (form["upload"] != upload.id || columns == null) refuse("Check the preview again before importing.")
        val result = data.applyImport(upload.file, columns, deactivateMissing = form["deactivate"] == "yes")
        session?.upload = null
        Reply.Page("Import done") {
            counts(result)
            part("Rows that were skipped", result.problems) { "Row ${it.row}: ${it.message}" }
            p { a(href = "/learners", classes = "button main") { +"See the learners" } }
        }
    },

    post("/import/cancel", Access.ADMIN) {
        session?.upload = null
        redirect("/import", "Cancelled. Nothing was changed.")
    },
)
