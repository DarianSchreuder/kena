package org.kena.app.sync

import kotlinx.serialization.json.JsonObject
import org.kena.app.data.EventDao
import org.kena.app.data.EventRow
import org.kena.app.data.HUB_HAS_COPY
import org.kena.app.data.SyncState
import org.kena.app.data.Unsent
import org.kena.core.KenaJson
import org.kena.core.MAX_EVENTS_PER_UPLOAD
import org.kena.core.UploadReply

/**
 * Sends waiting events in order, and keeps one that the hub cannot take from holding up the rest.
 *
 * The hub answers `503`, or not at all, when it is in trouble itself: then this stops, and no event is blamed. When
 * it answers `500`, the events are sent in smaller and smaller parts until the one it fails on is alone. That one is
 * set aside only if, in several syncs, the hub stored other events and still failed on this one twice.
 *
 * After [MAX_IN_A_ROW] such events without a success between them this takes the hub to be in trouble and stops, so
 * that an outage starting halfway is not blamed on them. If that many really are bad they are never set aside, and
 * each sync ends as failed; new events still go before them.
 */
internal class Outbox(
    private val events: EventDao,
    private val maxBytes: Int,
    private val hubNow: () -> Long,
    /** Events that already had a failure counted in this sync, which may send more than once. */
    private val counted: MutableSet<String>,
    private val load: suspend () -> List<Unsent>,
    private val send: suspend (List<EventRow>) -> UploadReply,
) {
    private val tooBig = mutableSetOf<String>()
    private val failing = linkedMapOf<String, Int>()
    private var failuresInARow = 0

    val tooBigCount get() = tooBig.size

    /** Events the hub failed on in this run and that still wait. */
    var troubled = 0
        private set

    /** Whether the hub confirmed any event. */
    var stored = false
        private set

    suspend fun run() {
        sendWaiting()
        troubled = 0
        for ((id, tries) in failing) {
            // Once more, now that the others are through. Only a hub that stores other events counts as working.
            val proven = stored && mayGo(id) && !settles(id)
            if (!proven && !stillWaiting(id)) continue
            val now = if (proven && counted.add(id)) tries + 1 else tries
            val setAside = proven && now > PROVEN_TRIES
            events.noteFailure(id, now, hubNow(), setAside)
            if (!setAside) troubled++
        }
        retrySetAside()
    }

    private suspend fun sendWaiting() {
        var most = MAX_EVENTS_PER_UPLOAD
        var size = most
        while (true) {
            val rows = load()
            val held = heldBack(rows, tooBig + failing.keys)
            // Those the hub failed on before go last, together with what depends on them. Of those, registers go after
            // the marks, also marks made later: one of them may turn out to be stuck.
            val doubtful = heldBack(rows, rows.filter { it.triedMillis != null }.map { it.id })
            val registers = mutableSetOf<String>()
            rows.forEach { if (it.id in doubtful && (it.isSubmission || it.replaces in registers)) registers += it.id }
            val ready = rows.filter { it.syncState == SyncState.WAITING && it.id !in held }
                .sortedWith(compareBy({ it.id in doubtful }, { it.id in registers })).take(size)
            if (ready.isEmpty()) return
            val order = ready.withIndex().associate { it.value.id to it.index }
            val batch = fitting(events.byIds(order.keys).sortedBy { order.getValue(it.id) })
            val reply = try {
                send(batch)
            } catch (e: HubError) {
                when {
                    e.code == TOO_LARGE && batch.size > 1 -> {
                        most = batch.size / 2
                        size = most
                    }
                    e.code == TOO_LARGE -> tooBig += batch.single().id
                    !e.mayBeTheEvent -> throw e
                    batch.size > 1 -> size = batch.size / 2
                    else -> {
                        failing[batch.single().id] = batch.single().tries
                        if (++failuresInARow >= if (stored) MAX_IN_A_ROW else MAX_AT_START) giveUp(e)
                    }
                }
                continue
            }
            failuresInARow = 0
            size = minOf(size * 2, most)
            // A reply that settles none of what was sent would only get the same answer again.
            if (!apply(batch, reply)) return
        }
    }

    /** The hub seems to be in trouble. The events it failed on go last next time, in case it is them after all. */
    private suspend fun giveUp(cause: HubError): Nothing {
        failing.forEach { (id, tries) -> events.noteFailure(id, tries, hubNow(), setAside = false) }
        throw cause
    }

    private suspend fun apply(batch: List<EventRow>, reply: UploadReply): Boolean {
        val sent = batch.map { it.id }
        events.applyReply(sent, reply)
        val confirmed = reply.stored.any { it.value in sent }
        stored = stored || confirmed
        return confirmed || reply.refused.any { it.index in sent.indices } || reply.failed.any { it.index in sent.indices }
    }

    /** Sends one event alone. False if the hub failed on it. */
    private suspend fun settles(id: String): Boolean {
        val row = events.byIds(listOf(id))
        return try {
            apply(row, send(row))
        } catch (e: HubError) {
            if (!e.mayBeTheEvent) throw e
            false
        }
    }

    private suspend fun stillWaiting(id: String) = events.byIds(listOf(id)).single().syncState == SyncState.WAITING

    /** Now and then, in case the hub was updated or repaired. In order, so that an original goes before its correction. */
    private suspend fun retrySetAside() {
        var left = MAX_RETRIES
        for (row in load().filter { it.syncState == SyncState.SET_ASIDE && it.isDue() }) {
            if (!mayGo(row.id)) continue
            if (left-- == 0) return
            if (!settles(row.id)) events.noteFailure(row.id, row.tries + 1, hubNow(), setAside = true)
        }
    }

    /** False while something that must go before this event is still here. See [heldBack]. */
    private suspend fun mayGo(id: String): Boolean {
        val rows = load().map { if (it.id == id) it.copy(syncState = SyncState.WAITING) else it }
        return id !in heldBack(rows, rows.map { it.id } - id)
    }

    /** Also when the clock was turned back since. */
    private fun Unsent.isDue() = triedMillis == null || hubNow() - triedMillis !in 0 until RETRY_MILLIS

    /** As many rows as fit in one request. Always at least one, so that the hub decides about a big one. */
    private fun fitting(rows: List<EventRow>): List<EventRow> {
        var bytes = 0
        return rows.takeWhile { row ->
            val first = bytes == 0
            bytes += row.json.toByteArray().size + 1
            first || bytes <= maxBytes
        }
    }

    companion object {
        private const val TOO_LARGE = 413
        private const val PROVEN_TRIES = 3
        private const val MAX_AT_START = 3
        private const val MAX_IN_A_ROW = 10
        private const val MAX_RETRIES = 20
        const val RETRY_MILLIS = 6 * 60 * 60 * 1000L

        private val HubError.mayBeTheEvent get() = code == 500 || code == 400
    }
}

/** The event as it was made. */
internal fun EventRow.raw(): JsonObject = KenaJson.decodeFromString(json)

private val Unsent.isSubmission get() = sessionDate != null && learnerId == null

/**
 * [stuck] and everything that must not go without them. A correction needs its original, or the hub refuses it for
 * good. A submitted register needs every mark in it: without one, a learner marked present would count as absent. A
 * mark the hub has a copy of is no danger, because the hub then leaves that learner open.
 */
internal fun heldBack(rows: List<Unsent>, stuck: Collection<String>): Set<String> {
    val held = stuck.toMutableSet()
    rows.forEach { if (it.syncState == SyncState.SET_ASIDE || it.replaces in held) held += it.id }
    fun Unsent.session() = Triple(groupId, sessionDate, period)
    val incomplete = rows.filter { it.id in held && it.sessionDate != null && it.learnerId != null && it.refusal != HUB_HAS_COPY }
        .mapTo(mutableSetOf()) { it.session() }
    rows.forEach { row ->
        if (row.isSubmission && row.session() in incomplete || row.replaces in held) held += row.id
    }
    return held
}
