package org.kena.hub.packs

import java.io.ByteArrayInputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.jupiter.api.Test

class ExcelTest {
    private fun read(values: List<String>) =
        XSSFWorkbook(ByteArrayInputStream(writeXlsx(listOf(SheetData("S", List(values.size) { "h" }, listOf(values))))))

    @Test
    fun `text that could start a formula cannot, even after a save as CSV`() {
        val risky = listOf("=1+1", "+27", "-5", "@SUM(A1)", "\tx", "\rx", "=cmd|'/c calc'!A1")
        read(risky).use { book ->
            val row = book.getSheetAt(0).getRow(1)
            risky.forEachIndexed { i, value ->
                val cell = row.getCell(i)
                assertEquals(CellType.STRING, cell.cellType)
                assertTrue(cell.stringCellValue.startsWith("'"), "not prefixed: $value")
                assertTrue(cell.cellStyle.quotePrefixed)
            }
        }
    }

    @Test
    fun `everything is text and leading zeros stay`() {
        read(listOf("0012345", "42", "2027-01-20", "Plain", "bad\u0000char", "")).use { book ->
            val row = book.getSheetAt(0).getRow(1)
            assertEquals(listOf("0012345", "42", "2027-01-20", "Plain", "badchar", ""), row.map { it.stringCellValue })
            assertTrue(row.all { it.cellType == CellType.STRING && !it.cellStyle.quotePrefixed })
        }
    }
}
