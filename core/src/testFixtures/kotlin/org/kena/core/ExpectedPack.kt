package org.kena.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Compares a capture pack with `testdata/full-loop-expected.csv`, which was worked out by hand. The page and the
 * Excel file come from the `pack` and `excel` commands of the hub lab.
 */
class ExpectedPack(csv: String) {
    /** The columns after the stage. */
    data class Row(
        val list: String,
        val className: String,
        val number: String,
        val surname: String,
        val firstNames: String,
        val mark: String,
        val reason: String,
        val captured: String,
        val typed: String,
        val now: String,
    )

    private val stages: Map<String, List<Row>> = csv.trim().lines().drop(1).map { line ->
        val c = line.trim().split(',')
        require(c.size == 11) { "Not 11 columns: $line" }
        c[0] to Row(c[1], c[2], c[3], c[4], c[5], c[6], c[7], c[8], c[9], c[10])
    }.groupBy({ it.first }, { it.second })

    val stageNames: Set<String> get() = stages.keys

    /** Fails with both lists if the page or the Excel file for [date] is not as expected at [stage]. */
    fun check(stage: String, date: String, page: JsonObject, excel: JsonObject) {
        val expected = stages.getValue(stage)
        compare("$stage, page", expected, fromPage(page))
        compare("$stage, Excel", expected, fromExcel(date, excel))
    }

    private fun compare(what: String, expected: List<Row>, found: List<Row>) {
        for (list in listOf("not ready", "absent", "fix")) {
            val want = expected.filter { it.list == list }
            val got = found.filter { it.list == list }
            val same = want.size == got.size && want.zip(got).all { (a, b) -> matches(a, b) }
            if (!same) {
                throw AssertionError(
                    "$what, list '$list'\nexpected by hand:\n${want.joinToString("\n")}\nfound:\n${got.joinToString("\n")}",
                )
            }
        }
        val other = found.map { it.list }.toSet() - setOf("not ready", "absent", "fix")
        if (other.isNotEmpty()) throw AssertionError("$what also shows $other: $found")
    }

    /** Every cell is exact, except the two that name the words a sentence must hold. */
    private fun matches(want: Row, got: Row): Boolean {
        val whyOpen = want.list == "not ready"
        return got.copy(mark = want.mark, now = want.now) == want &&
            (if (whyOpen) want.mark in got.mark else want.mark == got.mark) &&
            (if (want.now.isEmpty()) got.now.isEmpty() else want.now in got.now)
    }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.rows(name: String) = getValue(name).jsonArray.map { it.jsonObject }

    /** "Surname, First names" as the lists write it. A whole class has no learner. */
    private fun names(learner: String): Pair<String, String> =
        if (learner == "Whole class") "" to "" else learner.substringBefore(", ") to learner.substringAfter(", ")

    private fun fromPage(page: JsonObject): List<Row> =
        page.rows("notReady").map {
            val (surname, first) = names(it.text("learner"))
            Row("not ready", it.text("class"), "", surname, first, it.text("why"), "", "", "", "")
        } + page.rows("absent").map {
            val (surname, first) = names(it.text("learner"))
            val mark = it.text("mark")
            val reason = if (REASON in mark) mark.substringAfter(REASON) else ""
            val captured = if (it.text("captured") == "true") "yes" else "no"
            Row("absent", it.text("class"), it.text("number"), surname, first, mark.substringBefore(REASON), reason, captured, "", "")
        } + page.rows("fixes").map {
            // "Surname, First names (number)"
            val (surname, first) = names(it.text("learner").substringBeforeLast(" ("))
            val number = it.text("learner").substringAfterLast("(").removeSuffix(")")
            Row("fix", it.text("class"), number, surname, first, "", "", "", it.text("typed"), it.text("now"))
        } + page.rows("unchecked").map {
            Row("cannot be checked", it.text("class"), "", it.text("learner"), "", it.text("why"), "", "", "", "")
        }

    private fun fromExcel(date: String, excel: JsonObject): List<Row> {
        fun sheet(name: String, vararg headings: String): List<List<String>> {
            val rows = (excel.getValue("sheets").jsonObject.getValue(name) as JsonArray)
                .map { row -> row.jsonArray.map { it.jsonPrimitive.content } }
            if (rows.first() != headings.toList()) throw AssertionError("Sheet '$name' has the columns ${rows.first()}")
            return rows.drop(1)
        }

        fun sameDay(row: List<String>) {
            if (row[0] != date) throw AssertionError("A row for ${row[0]} instead of $date: $row")
        }
        return sheet("Not ready", "Class", "Learner number", "Learner", "Why").map {
            val (surname, first) = names(it[2])
            Row("not ready", it[0], it[1], surname, first, it[3], "", "", "", "")
        } + sheet(
            "Absent",
            "Date", "Class", "Learner number", "Surname", "First names", "Absent or excused", "Reason", "Captured",
        ).onEach(::sameDay).map {
            Row("absent", it[1], it[2], it[3], it[4], it[5], it[6], if (it[7] == "Yes") "yes" else "no", "", "")
        } + sheet(
            "Fix in SA-SAMS",
            "Date", "Class", "Learner number", "Learner", "Typed into SA-SAMS", "Should now be",
        ).onEach(::sameDay).map {
            val (surname, first) = names(it[3])
            Row("fix", it[1], it[2], surname, first, "", "", "", it[4], it[5])
        }
    }

    private companion object {
        const val REASON = ", reason: "
    }
}
