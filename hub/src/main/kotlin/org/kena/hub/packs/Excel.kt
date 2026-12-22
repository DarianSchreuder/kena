package org.kena.hub.packs

import java.io.ByteArrayOutputStream
import org.apache.poi.xssf.usermodel.XSSFWorkbook

/** One worksheet: a heading row, then text rows. */
data class SheetData(val name: String, val headings: List<String>, val rows: List<List<String>>)

/** Spreadsheet programs run a cell as a formula if it starts with one of these, at the latest after a save as CSV. */
private const val FORMULA_STARTS = "=+-@\t\r"
private const val MAX_CELL_LENGTH = 32_000
private const val COLUMN_WIDTH = 22 * 256

/** An .xlsx file in which every cell is text, so learner numbers keep their leading zeros. */
fun writeXlsx(sheets: List<SheetData>): ByteArray = XSSFWorkbook().use { book ->
    val plain = book.createCellStyle().apply { dataFormat = book.createDataFormat().getFormat("@") }
    val quoted = book.createCellStyle().apply { cloneStyleFrom(plain); quotePrefixed = true }
    for (data in sheets) {
        val sheet = book.createSheet(data.name)
        (listOf(data.headings) + data.rows).forEachIndexed { r, values ->
            val row = sheet.createRow(r)
            values.forEachIndexed { c, value ->
                // Characters that XML cannot hold would make the whole file unreadable.
                val text = value.filter { it == '\t' || it == '\n' || it == '\r' || it >= ' ' && it < '\uFFFE' }
                    .take(MAX_CELL_LENGTH)
                val risky = text.isNotEmpty() && text[0] in FORMULA_STARTS
                row.createCell(c).apply {
                    setCellValue(if (risky) "'$text" else text)
                    cellStyle = if (risky) quoted else plain
                }
            }
        }
        data.headings.indices.forEach { sheet.setColumnWidth(it, COLUMN_WIDTH) }
    }
    ByteArrayOutputStream().also(book::write).toByteArray()
}

private val fixHeadings = listOf("Date", "Class", "Learner number", "Learner", "Typed into SA-SAMS", "Should now be")

private fun fixSheet(fixes: List<FixLine>) = SheetData(
    "Fix in SA-SAMS", fixHeadings,
    fixes.map {
        listOf(
            it.key.date.toString(), it.className, it.learner?.sasamsNumber.orEmpty(), it.learner?.listName.orEmpty(),
            it.wasCaptured, it.now,
        )
    },
)

fun attendanceWorkbook(pack: AttendancePack, fixes: List<FixLine>): ByteArray = writeXlsx(
    listOf(
        SheetData(
            "Absent",
            listOf("Date", "Class", "Learner number", "Surname", "First names", "Absent or excused", "Reason", "Captured"),
            pack.classes.flatMap { group ->
                group.lines.map {
                    listOf(
                        pack.date.toString(), group.className, it.learner.sasamsNumber, it.learner.surname,
                        it.learner.firstNames, if (it.excused) "Excused" else "Absent", it.reason.orEmpty(),
                        if (it.captured) "Yes" else "",
                    )
                }
            },
        ),
        SheetData(
            "Not ready",
            listOf("Class", "Learner number", "Learner", "Why"),
            pack.notReady.map {
                listOf(it.className, it.learner?.sasamsNumber.orEmpty(), it.learner?.listName ?: "Whole class", it.why)
            },
        ),
        fixSheet(fixes),
    ),
)

fun incidentWorkbook(pack: IncidentPack, fixes: List<FixLine>): ByteArray {
    val headings = listOf(
        "Date", "Class", "Learner number", "Surname", "First names", "Code", "Description", "Level", "Points",
        "Teacher", "Note", "Captured",
    )
    fun rows(lines: List<IncidentLine>) = lines.map {
        listOf(
            it.date.toString(), it.className, it.learner?.sasamsNumber.orEmpty(), it.learner?.surname.orEmpty(),
            it.learner?.firstNames.orEmpty(), it.code, it.description, it.level?.toString().orEmpty(),
            it.points.toString(), it.teacher, it.note.orEmpty(), if (it.captured) "Yes" else "",
        )
    }
    return writeXlsx(
        listOf(
            SheetData("Incidents", headings, rows(pack.lines)),
            SheetData("Principal (menu 5.5.4)", headings, rows(pack.byPrincipal)),
            fixSheet(fixes),
        ),
    )
}
