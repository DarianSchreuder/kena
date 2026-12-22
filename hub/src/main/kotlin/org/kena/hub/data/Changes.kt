package org.kena.hub.data

import org.kena.core.ChangesReply
import org.kena.core.DeviceId

/** `lastSequence` goes into the reply header. See "Downloading changes" in the sync protocol. */
data class ChangesPage(val reply: ChangesReply, val lastSequence: Long)

internal class Changes(
    private val db: Db,
    private val accounts: Accounts,
    private val records: Records,
    private val events: EventLog,
    private val now: () -> Long,
) {
    fun page(device: DeviceId, since: Long, size: Int = PAGE_SIZE): ChangesPage = db.read {
        val counter = checkNotNull(db.first("SELECT value FROM change_counter") { it.getLong(1) })
        val base = db.setting(RESTORE_BASE)?.toLong() ?: 0
        if (since > counter || since in 1 until base) {
            // This phone downloaded before a restore. It is told what the backup held for it, not what has arrived
            // since, or events uploaded after the restore would hide the ones that were lost before them.
            val held = db.setting(RESTORE_SEQUENCE + device.value)?.toLong() ?: 0
            return@read ChangesPage(ChangesReply(cursor = 0, more = true, hubTimeMillis = now(), reset = true), held)
        }
        val next = db.query(
            "SELECT changed_at FROM (" +
                TABLES.joinToString(" UNION ALL ") { "SELECT changed_at FROM $it WHERE changed_at > ?1" } +
                ") ORDER BY changed_at LIMIT ?2",
            since, size + 1,
        ) { it.getLong(1) }
        val more = next.size > size
        val upTo = if (more) next[size - 1] else counter
        val reply = ChangesReply(
            cursor = upTo,
            more = more,
            hubTimeMillis = now(),
            learners = records.learners(since, upTo),
            groups = records.groups(since, upTo),
            cards = records.cards(since, upTo),
            people = accounts.people(since, upTo),
            codes = records.codes(since, upTo),
        )
        ChangesPage(reply, events.lastSequence(device))
    }

    companion object {
        const val PAGE_SIZE = 500
        const val RESTORE_BASE = "restore.base"
        const val RESTORE_SEQUENCE = "restore.sequence."

        /** Every table that has a `changed_at` column. */
        val TABLES = listOf("person", "learner", "learner_group", "card", "incident_code")
    }
}
