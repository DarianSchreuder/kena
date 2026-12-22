package org.kena.hub.data

import org.kena.core.CardId
import org.kena.core.Group
import org.kena.core.GroupId
import org.kena.core.GroupKind
import org.kena.core.IncidentCode
import org.kena.core.IncidentKind
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.LinkedCard
import org.kena.core.PersonId

/**
 * The school records that phones download. Each list can be limited to one page of changes: rows with
 * `changed_at` above [after] and no higher than [upTo].
 */
internal class Records(private val db: Db) {
    fun learners(after: Long = -1, upTo: Long = Long.MAX_VALUE): List<Learner> = db.query(
        "SELECT id, sasams_number, surname, first_names, grade, photo_version, active FROM learner " +
            "WHERE changed_at > ? AND changed_at <= ? ORDER BY surname, first_names, id",
        after, upTo,
    ) {
        Learner(
            LearnerId(it.getString(1)), it.getString(2), it.getString(3), it.getString(4), it.getInt(5),
            it.getString(6), it.getBoolean(7),
        )
    }

    fun groups(after: Long = -1, upTo: Long = Long.MAX_VALUE): List<Group> = db.read {
        db.query(
            "SELECT id, name, kind, active FROM learner_group WHERE changed_at > ? AND changed_at <= ? " +
                "ORDER BY name, id",
            after, upTo,
        ) {
            val id = it.getString(1)
            val members = db.query("SELECT learner_id FROM group_member WHERE group_id = ? ORDER BY learner_id", id) { m ->
                LearnerId(m.getString(1))
            }
            Group(GroupId(id), it.getString(2), GroupKind.valueOf(it.getString(3)), members, it.getBoolean(4))
        }
    }

    fun setGroupActive(group: GroupId, active: Boolean): Unit = db.write {
        val kind = db.first("SELECT kind FROM learner_group WHERE id = ?", group.value) { it.getString(1) }
            ?: throw HubDataException("That group is not on the hub.")
        if (kind != GroupKind.SUBJECT.name) {
            throw HubDataException("Register classes can only be changed by importing from SA-SAMS.")
        }
        db.update("UPDATE learner_group SET active = ?, changed_at = ? WHERE id = ?", active, db.nextChange(), group.value)
    }

    fun cards(after: Long = -1, upTo: Long = Long.MAX_VALUE): List<LinkedCard> = db.query(
        "SELECT card, learner_id, active FROM card WHERE changed_at > ? AND changed_at <= ? ORDER BY changed_at",
        after, upTo,
    ) { LinkedCard(CardId.parse(it.getString(1)), LearnerId(it.getString(2)), it.getBoolean(3)) }

    fun codes(after: Long = -1, upTo: Long = Long.MAX_VALUE): List<IncidentCode> = db.query(
        "SELECT code, description, kind, level, points, active FROM incident_code " +
            "WHERE changed_at > ? AND changed_at <= ? ORDER BY code",
        after, upTo,
    ) {
        val level = it.getInt(4).takeUnless { _ -> it.wasNull() }
        IncidentCode(it.getString(1), it.getString(2), IncidentKind.valueOf(it.getString(3)), level, it.getInt(5), it.getBoolean(6))
    }

    fun levelOf(code: String): Int? = db.first("SELECT level FROM incident_code WHERE code = ?", code) {
        it.getInt(1).takeUnless { _ -> it.wasNull() }
    }

    fun saveCode(code: IncidentCode): Unit = db.write {
        if (code.code.isBlank()) throw HubDataException("An incident code needs a code.")
        db.update(
            "INSERT INTO incident_code VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (code) DO UPDATE SET " +
                "description = excluded.description, kind = excluded.kind, level = excluded.level, " +
                "points = excluded.points, active = excluded.active, changed_at = excluded.changed_at",
            code.code, code.description, code.kind.name, code.level, code.points, code.active, db.nextChange(),
        )
    }

    fun photo(learner: LearnerId): ByteArray? =
        db.first("SELECT jpeg FROM learner_photo WHERE learner_id = ?", learner.value) { it.getBytes(1) }

    fun learnerExists(learner: LearnerId): Boolean = db.exists("SELECT 1 FROM learner WHERE id = ?", learner.value)

    fun savePhoto(learner: LearnerId, upload: ByteArray): String {
        val jpeg = Photos.shrink(upload)
        val version = sha256Hex(jpeg).take(16)
        db.write {
            if (!learnerExists(learner)) throw HubDataException("That learner is not on the hub.")
            db.update(
                "INSERT INTO learner_photo VALUES (?, ?, ?) ON CONFLICT (learner_id) DO UPDATE SET " +
                    "version = excluded.version, jpeg = excluded.jpeg",
                learner.value, version, jpeg,
            )
            db.update(
                "UPDATE learner SET photo_version = ?, changed_at = ? WHERE id = ?",
                version, db.nextChange(), learner.value,
            )
        }
        return version
    }

    fun captured(): List<CapturedItem> =
        db.query("SELECT item, captured_by, captured_millis FROM captured_item ORDER BY captured_millis, item") {
            CapturedItem(it.getString(1), PersonId(it.getString(2)), it.getLong(3))
        }

    fun addCaptured(item: String, by: PersonId, atMillis: Long): Unit = db.write {
        db.update("INSERT INTO captured_item VALUES (?, ?, ?) ON CONFLICT (item) DO NOTHING", item, by.value, atMillis)
    }

    fun removeCaptured(item: String): Int = db.write { db.update("DELETE FROM captured_item WHERE item = ?", item) }
}
