package org.kena.hub.data

import java.util.UUID
import org.kena.core.GroupKind
import org.kena.core.Learner
import org.kena.hub.importer.Spreadsheet

/** Compares a learner list with the hub and, if asked, applies the differences in one transaction. */
internal class LearnerImport(private val db: Db, private val records: Records) {
    fun preview(file: ByteArray, columns: ColumnMapping): ImportPreview {
        val contents = Spreadsheet.read(file, columns)
        return db.read { compare(contents) }
    }

    fun apply(file: ByteArray, columns: ColumnMapping, deactivateMissing: Boolean): ImportPreview {
        val contents = Spreadsheet.read(file, columns)
        if (contents.rows.isEmpty()) throw HubDataException("No learners could be read from this file. Nothing was changed.")
        return db.write {
            val preview = compare(contents)
            val classes = registerClasses()
            val changedGroups = mutableSetOf<String>()

            fun place(learner: String, className: String?) {
                val target = className?.let { name ->
                    classes.getOrPut(name.lowercase()) {
                        UUID.randomUUID().toString().also { id ->
                            db.update("INSERT INTO learner_group VALUES (?, ?, 'REGISTER_CLASS', 1, 0)", id, name)
                            changedGroups += id
                        }
                    }
                }
                val current = db.query(
                    "SELECT group_id FROM group_member JOIN learner_group ON id = group_id " +
                        "WHERE learner_id = ? AND kind = ?",
                    learner, GroupKind.REGISTER_CLASS.name,
                ) { it.getString(1) }
                current.filter { it != target }.forEach {
                    db.update("DELETE FROM group_member WHERE group_id = ? AND learner_id = ?", it, learner)
                    changedGroups += it
                }
                if (target != null && target !in current) {
                    db.update("INSERT INTO group_member VALUES (?, ?)", target, learner)
                    changedGroups += target
                }
            }

            preview.added.forEach { row ->
                val id = UUID.randomUUID().toString()
                db.update(
                    "INSERT INTO learner VALUES (?, ?, ?, ?, ?, NULL, 1, ?)",
                    id, row.sasamsNumber, row.surname, row.firstNames, row.grade, db.nextChange(),
                )
                place(id, row.registerClass)
            }
            preview.changed.forEach { change ->
                val id = change.before.id.value
                val row = change.after
                db.update(
                    "UPDATE learner SET surname = ?, first_names = ?, grade = ?, active = 1, changed_at = ? WHERE id = ?",
                    row.surname, row.firstNames, row.grade, db.nextChange(), id,
                )
                place(id, row.registerClass)
            }
            if (deactivateMissing) {
                preview.missing.forEach {
                    db.update("UPDATE learner SET active = 0, changed_at = ? WHERE id = ?", db.nextChange(), it.id.value)
                    place(it.id.value, null)
                }
            }
            changedGroups.forEach { id ->
                // A class that was out of use comes back when learners join it.
                db.update(
                    "UPDATE learner_group SET changed_at = ?, " +
                        "active = max(active, EXISTS (SELECT 1 FROM group_member WHERE group_id = id)) WHERE id = ?",
                    db.nextChange(), id,
                )
            }
            preview
        }
    }

    /** Register class IDs by lower-case name. */
    private fun registerClasses(): MutableMap<String, String> = db.query(
        "SELECT name, id FROM learner_group WHERE kind = ? ORDER BY active, id", GroupKind.REGISTER_CLASS.name,
    ) { it.getString(1).trim().lowercase() to it.getString(2) }.toMap().toMutableMap()

    private fun compare(contents: Spreadsheet.Contents): ImportPreview {
        val learners = records.learners().associateBy(Learner::sasamsNumber)
        val classOf = db.query(
            "SELECT learner_id, name FROM group_member JOIN learner_group ON id = group_id WHERE kind = ?",
            GroupKind.REGISTER_CLASS.name,
        ) { it.getString(1) to it.getString(2) }.toMap()
        val known = registerClasses()

        val added = mutableListOf<ImportPreview.Row>()
        val changed = mutableListOf<ImportPreview.Change>()
        var unchanged = 0
        for (row in contents.rows) {
            val before = learners[row.sasamsNumber]
            if (before == null) {
                added += row
                continue
            }
            val classBefore = classOf[before.id.value]
            val same = before.active && before.surname == row.surname && before.firstNames == row.firstNames &&
                before.grade == row.grade && classBefore?.trim()?.lowercase() == row.registerClass.lowercase()
            if (same) unchanged++ else changed += ImportPreview.Change(before, classBefore, row)
        }
        val missing = learners.values.filter { it.active && it.sasamsNumber !in contents.numbers }
        val newClasses = contents.rows.map { it.registerClass }.distinctBy(String::lowercase)
            .filter { it.lowercase() !in known }
        return ImportPreview(added, changed, unchanged, missing, contents.problems, newClasses)
    }
}
