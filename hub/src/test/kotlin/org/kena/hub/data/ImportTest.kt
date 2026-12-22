package org.kena.hub.data

import java.nio.file.Path
import java.sql.DriverManager
import kotlin.io.path.createDirectories
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.apache.poi.ss.usermodel.Workbook
import org.junit.jupiter.api.io.TempDir
import org.kena.core.GroupId
import org.kena.core.GroupKind
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.hub.HEADINGS
import org.kena.hub.MAPPING
import org.kena.hub.TestHub
import org.kena.hub.importer.Spreadsheet
import org.kena.hub.schoolRows
import org.kena.hub.workbook

class ImportTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub
    private val store get() = hub.store

    @BeforeTest
    fun open() {
        hub = TestHub(folder)
    }

    @AfterTest
    fun close() = hub.close()

    private fun row(number: Any, grade: Any = 8, registerClass: String = "8A", surname: String = "Acacia") =
        listOf(number, surname, "Amber", grade, registerClass)

    private fun apply(rows: List<List<Any?>>, missing: Boolean = false) =
        store.applyImport(workbook(rows), MAPPING, missing)

    private fun members(name: String) = store.groups().single { it.name == name }.members

    private fun number(number: String) = store.learners().single { it.sasamsNumber == number }

    @Test
    fun `the headings are found below a title row`() {
        val summary = store.readSpreadsheet(workbook(schoolRows(10)))
        assertEquals(MAPPING, summary.guess)
        val sheet = summary.sheets.single()
        assertEquals(1, sheet.headerRow)
        assertEquals(HEADINGS, sheet.headings)
        assertEquals("TEST00001", sheet.sample.first().first())
        assertEquals(5, sheet.sample.size)
        assertNull(Spreadsheet.summarise(workbook(emptyList()) { it.getSheetAt(0).getRow(1).getCell(0).setCellValue("?") }).guess)
    }

    @Test
    fun `the sample file in testdata imports into its classes`() {
        val file = Path.of("../testdata/made-up-learners.xlsx")
        if (System.getenv("KENA_WRITE_TESTDATA") != null) {
            file.parent.createDirectories()
            val rows = (0 until 30).map { i ->
                val learner = MadeUpSchool.learners[i]
                listOf("%05d".format(101 + i), learner.surname, learner.firstNames, "Grade 8", if (i < 15) "8A" else "8B")
            }
            file.writeBytes(workbook(rows))
        }
        val guess = store.readSpreadsheet(file.readBytes()).guess!!
        val preview = store.applyImport(file.readBytes(), guess, deactivateMissing = false)
        assertEquals(30, preview.added.size)
        assertTrue(preview.problems.isEmpty())
        assertEquals(listOf("8A", "8B"), preview.newClasses)
        assertEquals(15, members("8A").size)
        assertEquals("00101", number("00101").sasamsNumber)
    }

    @Test
    fun `learner numbers stay text, from number cells too, and grades may be written several ways`() {
        fun padded(book: Workbook) {
            val style = book.createCellStyle().apply { dataFormat = book.createDataFormat().getFormat("00000") }
            book.getSheetAt(0).getRow(4).getCell(0).cellStyle = style
        }
        val rows = listOf(
            row("00012", "Grade 8"),
            row(1234567890123L, "Gr 08"),
            row(42, "8.0"),
            listOf(null, null, null, null, null),
            row(43, 9.0),
        )
        // Row 5 of the sheet (index 4) is learner 42.
        val preview = store.applyImport(workbook(rows) { padded(it) }, MAPPING, false)
        assertEquals(listOf("00012", "1234567890123", "00042", "43"), preview.added.map { it.sasamsNumber })
        assertEquals(listOf(8, 8, 8, 9), preview.added.map { it.grade })
        assertTrue(preview.problems.isEmpty(), "blank rows are not problems")
    }

    @Test
    fun `old xls files work, and formulas give their saved value`() {
        val file = workbook(listOf(row("A1"), row("x")), old = true) { book ->
            val cell = book.getSheetAt(0).getRow(3).getCell(0)
            cell.cellFormula = "\"A\"&\"2\""
            book.creationHelper.createFormulaEvaluator().evaluateFormulaCell(cell)
        }
        assertEquals(listOf("A1", "A2"), store.applyImport(file, MAPPING, false).added.map { it.sasamsNumber })
    }

    @Test
    fun `bad rows are reported by their Excel row number and neither of two duplicates is used`() {
        apply(listOf(row("1")))
        val preview = store.previewImport(
            workbook(listOf(row("1"), row("2"), row("1", surname = "Other"), row("3", grade = "eight"), row(""))), MAPPING,
        )
        assertEquals(listOf(3, 5, 6, 7), preview.problems.map { it.row })
        assertEquals(listOf("2"), preview.added.map { it.sasamsNumber })
        assertTrue(preview.changed.isEmpty())
        assertTrue(preview.missing.isEmpty(), "a learner on a bad row is still in the file")
        assertEquals(1, store.learners().size, "a preview changes nothing")
    }

    @Test
    fun `moving class, going missing and coming back`() {
        apply(listOf(row("1"), row("2")))
        val subject = GroupId("art")
        store.record(MadeUpSchool.clerk.id, Payload.GroupSaved(subject, "Art", store.learners().map { it.id }))
        val first = number("1").id

        val moved = apply(listOf(row("1", registerClass = " 8b ")))
        assertEquals("8A", moved.changed.single().classBefore)
        assertEquals(listOf("2"), moved.missing.map { it.sasamsNumber })
        assertEquals(listOf(first), members("8b"))
        assertEquals(listOf(number("2").id), members("8A"))
        assertTrue(number("2").active, "missing learners stay unless asked")

        apply(listOf(row("1", registerClass = "8B")), missing = true)
        assertEquals(false, number("2").active)
        assertTrue(members("8A").isEmpty())
        assertTrue(store.groups().single { it.name == "8A" }.active)
        assertEquals(2, store.groups().single { it.id == subject }.members.size)

        val back = apply(listOf(row("1", registerClass = "8B"), row("2")))
        assertEquals(1, back.changed.size)
        assertEquals(1, back.unchanged)
        assertTrue(number("2").active)
        assertEquals(1, store.groups().count { it.kind == GroupKind.REGISTER_CLASS && it.name.equals("8b", true) })
    }

    @Test
    fun `an import that fails changes nothing`() {
        apply(listOf(row("1")))
        DriverManager.getConnection("jdbc:sqlite:${folder.resolve("hub.db")}").use { db ->
            db.createStatement().use {
                it.executeUpdate(
                    "CREATE TRIGGER broken BEFORE INSERT ON learner WHEN new.sasams_number = '3' " +
                        "BEGIN SELECT RAISE(ABORT, 'x'); END",
                )
            }
        }
        assertFailsWith<Exception> { apply(listOf(row("1", surname = "New"), row("2"), row("3"))) }
        assertEquals("Acacia", store.learners().single().surname)
    }

    @Test
    fun `unreadable, huge and empty files are refused in plain words`() {
        assertFailsWith<HubDataException> { store.readSpreadsheet("not a workbook".toByteArray()) }
        assertFailsWith<HubDataException> { store.readSpreadsheet(ByteArray(Spreadsheet.MAX_BYTES + 1)) }
        apply(listOf(row("1")))
        assertFailsWith<HubDataException> { apply(emptyList(), missing = true) }
        assertFailsWith<HubDataException> { apply((1..Spreadsheet.MAX_ROWS + 1).map { row(it) }) }
        assertTrue(number("1").active)
    }

    @Test
    fun `the whole made-up school loads`() {
        val preview = apply(schoolRows(500))
        assertEquals(500, preview.added.size)
        assertEquals(20, preview.newClasses.size)
        assertEquals(500, store.learners().size)
        assertTrue(store.groups().all { it.members.size == 25 })
        assertEquals(500, apply(schoolRows(500)).unchanged)
    }
}
