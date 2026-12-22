package org.kena.hub.importer

import java.io.ByteArrayInputStream
import java.math.BigDecimal
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.kena.hub.data.ColumnMapping
import org.kena.hub.data.HubDataException
import org.kena.hub.data.ImportPreview
import org.kena.hub.data.LearnerField
import org.kena.hub.data.SheetSummary

/** Reads learner lists exported from SA-SAMS, as `.xls` or `.xlsx`. Everything is read as text. */
object Spreadsheet {
    const val MAX_BYTES = 10 * 1024 * 1024
    const val MAX_ROWS = 20_000
    private const val MAX_COLUMNS = 200
    private const val HEADING_SEARCH_ROWS = 20

    /** The good rows, the bad ones, and every learner number seen, including on bad rows. */
    class Contents(
        val rows: List<ImportPreview.Row>,
        val problems: List<ImportPreview.RowProblem>,
        val numbers: Set<String>,
    )

    /** Headings as written in exports and by hand, without spaces and punctuation. */
    private val headings = mapOf(
        LearnerField.SASAMS_NUMBER to setOf(
            "learnerno", "learnernumber", "learnernr", "learnerid", "accessionno", "accessionnumber", "accessionnr",
            "accno", "admissionno", "admissionnumber", "admissionnr", "sasamsnumber",
        ),
        LearnerField.SURNAME to setOf("surname", "learnersurname", "lastname", "familyname"),
        LearnerField.FIRST_NAMES to setOf("firstnames", "firstname", "names", "forenames", "givennames", "learnernames"),
        LearnerField.GRADE to setOf("grade", "gr", "learnergrade"),
        LearnerField.REGISTER_CLASS to setOf("class", "registerclass", "regclass", "registrationclass", "classname"),
    )

    fun summarise(file: ByteArray): SheetSummary = open(file) { sheets ->
        var guess: ColumnMapping? = null
        val summaries = sheets.mapIndexed { index, sheet ->
            val candidates = (0..minOf(sheet.lastRowNum, HEADING_SEARCH_ROWS - 1)).map { it to texts(sheet, it) }
                .filter { (_, cells) -> cells.count(String::isNotEmpty) > 1 }
            val best = candidates.maxByOrNull { (_, cells) -> match(cells).size }
            val headerRow = best?.first ?: 0
            val titles = best?.second.orEmpty()
            val columns = match(titles)
            if (guess == null && columns.size == LearnerField.entries.size) guess = ColumnMapping(index, headerRow, columns)
            val sample = (headerRow + 1..sheet.lastRowNum).asSequence()
                .map { row -> texts(sheet, row) }
                .filter { cells -> cells.any(String::isNotEmpty) }
                .take(5)
                .toList()
            SheetSummary.Sheet(sheet.sheetName, headerRow, titles, sample)
        }
        SheetSummary(summaries, guess)
    }

    fun read(file: ByteArray, mapping: ColumnMapping): Contents = open(file) { sheets ->
        val sheet = sheets.getOrNull(mapping.sheet) ?: throw HubDataException("Choose a sheet from this file.")
        if (LearnerField.entries.any { (mapping.columns[it] ?: -1) !in 0 until MAX_COLUMNS } || mapping.headerRow < 0) {
            throw HubDataException("Choose a column for each of the five fields.")
        }
        val formatter = DataFormatter()
        val problems = mutableListOf<ImportPreview.RowProblem>()
        val rows = mutableListOf<Pair<Int, ImportPreview.Row>>()
        val seen = mutableMapOf<String, MutableList<Int>>()
        var count = 0
        for (index in mapping.headerRow + 1..sheet.lastRowNum) {
            val line = sheet.getRow(index) ?: continue
            val values = LearnerField.entries.associateWith { text(line.getCell(mapping.columns.getValue(it)), formatter) }
            if (values.values.all(String::isEmpty)) continue
            if (++count > MAX_ROWS) throw HubDataException("The file has more than $MAX_ROWS learners.")
            val shown = index + 1
            val number = values.getValue(LearnerField.SASAMS_NUMBER)
            if (number.isNotEmpty()) seen.getOrPut(number) { mutableListOf() } += shown
            val surname = values.getValue(LearnerField.SURNAME)
            val firstNames = values.getValue(LearnerField.FIRST_NAMES)
            val grade = grade(values.getValue(LearnerField.GRADE))
            val registerClass = values.getValue(LearnerField.REGISTER_CLASS)
            val problem = when {
                number.isEmpty() -> "There is no learner number."
                surname.isEmpty() -> "There is no surname."
                firstNames.isEmpty() -> "There are no first names."
                grade == null -> "The grade is missing or is not a number from 1 to 12."
                registerClass.isEmpty() -> "There is no register class."
                values.values.any { it.length > 100 } -> "One of the cells is too long."
                else -> null
            }
            if (problem != null) {
                problems += ImportPreview.RowProblem(shown, problem)
            } else {
                rows += shown to ImportPreview.Row(number, surname, firstNames, grade!!, registerClass)
            }
        }
        val repeated = seen.filterValues { it.size > 1 }
        repeated.values.forEach { lines ->
            lines.forEach { line ->
                problems.removeAll { it.row == line }
                problems += ImportPreview.RowProblem(
                    line, "The same learner number is on rows ${lines.joinToString()}. None of them is used.",
                )
            }
        }
        Contents(
            rows.map { it.second }.filter { it.sasamsNumber !in repeated },
            problems.sortedBy { it.row },
            seen.keys,
        )
    }

    private fun <T> open(file: ByteArray, block: (List<Sheet>) -> T): T {
        if (file.size > MAX_BYTES) throw HubDataException("The file is bigger than 10 MB.")
        return try {
            // POI's own limits against "zip bombs" stay as they are.
            WorkbookFactory.create(ByteArrayInputStream(file)).use { workbook ->
                block((0 until workbook.numberOfSheets).map(workbook::getSheetAt))
            }
        } catch (e: HubDataException) {
            throw e
        } catch (e: Exception) {
            // The cause is not attached: POI's messages can quote what is in the cells.
            throw HubDataException("This file cannot be read. Save it from Excel as .xlsx or .xls and try again.")
        }
    }

    private fun texts(sheet: Sheet, row: Int): List<String> {
        val line = sheet.getRow(row) ?: return emptyList()
        val formatter = DataFormatter()
        return (0 until minOf(line.lastCellNum.toInt(), MAX_COLUMNS)).map { text(line.getCell(it), formatter) }
    }

    private fun match(titles: List<String>): Map<LearnerField, Int> = buildMap {
        titles.forEachIndexed { column, title ->
            val key = title.lowercase().filter(Char::isLetterOrDigit)
            headings.entries.firstOrNull { key in it.value }?.let { putIfAbsent(it.key, column) }
        }
    }

    /** Formulas give the value Excel saved with them. They are never worked out here. */
    private fun text(cell: Cell?, formatter: DataFormatter): String {
        if (cell == null) return ""
        val type = if (cell.cellType == CellType.FORMULA) cell.cachedFormulaResultType else cell.cellType
        val text = when (type) {
            CellType.STRING -> cell.stringCellValue
            CellType.NUMERIC -> {
                val format = cell.cellStyle.dataFormatString.orEmpty()
                if (ZERO_PADDED.matches(format.substringBefore(';'))) {
                    formatter.formatRawCellContents(cell.numericCellValue, cell.cellStyle.dataFormat.toInt(), format)
                } else {
                    BigDecimal.valueOf(cell.numericCellValue).stripTrailingZeros().toPlainString()
                }
            }
            CellType.BOOLEAN -> cell.booleanCellValue.toString()
            else -> ""
        }
        return text.replace('\u00A0', ' ').trim()
    }

    private val ZERO_PADDED = Regex("0[0 \\-]*0")

    /** `8`, `Grade 8`, `Gr 08` and `8.0` all mean grade 8. */
    fun grade(text: String): Int? =
        GRADE.matchEntire(text.trim())?.groupValues?.get(1)?.toInt()?.takeIf { it in 1..12 }

    private val GRADE = Regex("(?:(?:grade|gr)\\.?\\s*)?0*([0-9]{1,2})(?:\\.0+)?", RegexOption.IGNORE_CASE)
}
