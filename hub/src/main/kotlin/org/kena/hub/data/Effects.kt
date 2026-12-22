package org.kena.hub.data

import org.kena.core.CardId
import org.kena.core.Event
import org.kena.core.GroupId
import org.kena.core.GroupKind
import org.kena.core.KenaJson
import org.kena.core.LearnerId
import org.kena.core.Payload
import org.kena.core.TimedEvent

/**
 * What a newly stored event changes in the school records, and what it leaves for the clerk to look at.
 * Events can arrive days late, so for cards and groups the newest by hub time wins.
 */
internal class Effects(private val db: Db, private val records: Records) {
    fun apply(timed: TimedEvent) {
        if (timed.timeUncertain) problem(timed, ProblemKind.TIME_UNCERTAIN, timed.event.id.value)
        when (val payload = timed.event.payload) {
            is Payload.Attendance -> {
                checkGroup(timed, payload.session.group)
                checkLearner(timed, payload.learner)
            }
            is Payload.Submitted -> {
                checkGroup(timed, payload.session.group)
                payload.roster.forEach { checkLearner(timed, it) }
            }
            is Payload.Incident -> {
                checkLearner(timed, payload.learner)
                if (!db.exists("SELECT 1 FROM incident_code WHERE code = ?", payload.code)) {
                    problem(timed, ProblemKind.UNKNOWN_CODE, payload.code)
                }
            }
            is Payload.CardLinked -> if (checkLearner(timed, payload.learner)) {
                payload.cards.forEach { link(timed, it, payload.learner) }
            }
            is Payload.CardBlocked -> block(timed, payload.card)
            is Payload.GroupSaved -> save(timed, payload)
            is Payload.IncidentReview, is Payload.Withdrawn -> Unit
        }
    }

    private fun problem(timed: TimedEvent, kind: ProblemKind, detail: String) {
        db.update(
            "INSERT INTO problem (event_id, kind, detail) VALUES (?, ?, ?) ON CONFLICT (event_id, kind, detail) DO NOTHING",
            timed.event.id.value, kind.name, detail,
        )
    }

    private fun checkLearner(timed: TimedEvent, learner: LearnerId): Boolean =
        records.learnerExists(learner).also { if (!it) problem(timed, ProblemKind.UNKNOWN_LEARNER, learner.value) }

    private fun checkGroup(timed: TimedEvent, group: GroupId) {
        if (!db.exists("SELECT 1 FROM learner_group WHERE id = ?", group.value)) {
            problem(timed, ProblemKind.UNKNOWN_GROUP, group.value)
        }
    }

    private fun owner(card: CardId): LearnerId? =
        db.first("SELECT learner_id FROM card WHERE card = ? AND active = 1", card.text) { LearnerId(it.getString(1)) }

    private fun link(timed: TimedEvent, card: CardId, learner: LearnerId) {
        val owner = owner(card)
        if (owner != null) {
            if (owner != learner) {
                problem(timed, ProblemKind.CARD_TAKEN, card.text)
                // Send the true owner again, so the phone replaces what it assumed.
                touch(card, owner, active = true)
            }
            return
        }
        // A link made before the card was blocked must not bring a lost card back.
        val blockedSince = newer(timed, "cardBlocked").any { (it.payload as Payload.CardBlocked).card == card }
        db.update(
            "INSERT INTO card VALUES (?, ?, ?, ?) ON CONFLICT (card, learner_id) DO UPDATE SET " +
                "active = excluded.active, changed_at = excluded.changed_at",
            card.text, learner.value, !blockedSince, db.nextChange(),
        )
    }

    private fun block(timed: TimedEvent, card: CardId) {
        val owner = owner(card)
        if (owner == null) {
            if (!db.exists("SELECT 1 FROM card WHERE card = ?", card.text)) {
                problem(timed, ProblemKind.UNKNOWN_CARD, card.text)
            }
            return
        }
        val linkedSince = newer(timed, "cardLinked").any {
            val linked = it.payload as Payload.CardLinked
            linked.learner == owner && card in linked.cards
        }
        if (!linkedSince) touch(card, owner, active = false)
    }

    private fun touch(card: CardId, learner: LearnerId, active: Boolean) {
        db.update(
            "UPDATE card SET active = ?, changed_at = ? WHERE card = ? AND learner_id = ?",
            active, db.nextChange(), card.text, learner.value,
        )
    }

    private fun newer(timed: TimedEvent, type: String): List<Event> =
        db.query("SELECT json FROM event WHERE type = ? AND hub_time_millis > ?", type, timed.hubTimeMillis) {
            KenaJson.decodeFromString<Event>(it.getString(1))
        }

    private fun save(timed: TimedEvent, saved: Payload.GroupSaved) {
        val id = saved.group.value
        val kind = db.first("SELECT kind FROM learner_group WHERE id = ?", id) { it.getString(1) }
        if (kind == GroupKind.REGISTER_CLASS.name) {
            problem(timed, ProblemKind.GROUP_NOT_ALLOWED, id)
            return
        }
        val overtaken = db.exists(
            "SELECT 1 FROM event WHERE type = 'groupSaved' AND group_id = ? AND hub_time_millis > ?",
            id, timed.hubTimeMillis,
        )
        if (overtaken) return
        val members = saved.members.distinct().filter { checkLearner(timed, it) }
        // Whether the group is in use is the clerk's choice, so saving it again does not change that.
        db.update(
            "INSERT INTO learner_group VALUES (?, ?, 'SUBJECT', 1, ?) ON CONFLICT (id) DO UPDATE SET " +
                "name = excluded.name, changed_at = excluded.changed_at",
            id, saved.name.trim(), db.nextChange(),
        )
        db.update("DELETE FROM group_member WHERE group_id = ?", id)
        members.forEach { db.update("INSERT INTO group_member VALUES (?, ?)", id, it.value) }
    }
}
