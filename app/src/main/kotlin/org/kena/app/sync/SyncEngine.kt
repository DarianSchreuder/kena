package org.kena.app.sync

import androidx.room.withTransaction
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.kena.app.data.EventRow
import org.kena.app.data.KenaDatabase
import org.kena.app.data.PhotoRow
import org.kena.app.data.Setting
import org.kena.app.data.applyPage
import org.kena.app.data.event
import org.kena.core.CarriedKind
import org.kena.core.CarriedName
import org.kena.core.CarriedRequest
import org.kena.core.CertificatePin
import org.kena.core.LearnerId
import org.kena.core.MAX_BODY_BYTES
import org.kena.core.UploadRequest
import org.kena.core.group
import org.kena.core.learners

sealed interface SyncOutcome {
    data object Done : SyncOutcome
    data object NotPaired : SyncOutcome

    /** The hub no longer accepts this phone. Everything is kept. */
    data object PairAgain : SyncOutcome

    /** The hub was restored, and someone there has to confirm this phone. Everything is kept and trying goes on. */
    data object Held : SyncOutcome

    /** [message] is shown to the teacher. Trying later may work. */
    data class Failed(val message: String) : SyncOutcome
}

/** What the home screen shows about syncing, kept in the settings table. */
object SyncSettings {
    const val LAST_CONTACT = "sync.lastContact"
    const val MESSAGE = "sync.message"
    const val PAIR_AGAIN = "sync.pairAgain"
    const val HELD = "sync.held"
}

private const val PHOTOS_PER_RUN = 50
private const val MAX_PHOTO_ERRORS = 3

/** Leaves room for the rest of the request below the hub's limit. */
private const val MAX_EVENT_BYTES = MAX_BODY_BYTES - 64 * 1024

/** Leaves room for the names as well. */
private const val MAX_CARRIED_BYTES = MAX_BODY_BYTES - 1024 * 1024

/**
 * Sends what was recorded and fetches what changed. Only one run at a time, and pairing waits its turn too,
 * so a run never mixes the old pairing with the new one.
 */
class SyncEngine(
    private val db: KenaDatabase,
    private val finder: HubFinder,
    private val now: () -> Long,
) {
    private val mutex = Mutex()
    private val busy = MutableStateFlow(false)
    val running: StateFlow<Boolean> = busy.asStateFlow()

    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    suspend fun sync(): SyncOutcome = exclusive {
        busy.value = true
        try {
            run().also { note(it) }
        } finally {
            busy.value = false
        }
    }

    private suspend fun run(): SyncOutcome {
        val link = db.hubLink().get() ?: return SyncOutcome.NotPaired
        return try {
            val hub = finder.find(link.url, CertificatePin.parse(link.pin))
            db.hubLink().reached(hub.url, hub.offsetMillis)
            offsetMillis = hub.offsetMillis
            counted.clear()
            // Nothing is sent before this answer. It shows what a restored hub has lost, which then goes up again
            // in order. Uploading first could hide that, and would send corrections before their lost originals.
            val held = hub.client.stored(link.token)
            db.withTransaction {
                db.events().applyHeld(link.deviceId, held.sequences)
                listOf(SyncSettings.PAIR_AGAIN, SyncSettings.HELD).forEach { db.settings().remove(it) }
            }
            var downloaded = tryDownload(hub.client, link.token)
            var sent = Sent()
            // The second round sends what was recorded during the first one.
            for (round in 1..2) {
                sent = upload(hub.client, link.token)
                if (!sent.stored) break
                downloaded = tryDownload(hub.client, link.token)
            }
            val carried = carryOver(hub.client, link.token, held.carried)
            val tooBig = sent.tooBig + carried.tooBig
            val troubled = sent.troubled + carried.troubled
            // Shown as the last contact because everything that could be sent has been.
            db.settings().put(Setting(SyncSettings.LAST_CONTACT, now().toString()))
            if (downloaded is SyncOutcome.Done) photos(hub.client, link.token)
            when {
                downloaded is SyncOutcome.Failed -> downloaded
                tooBig > 0 -> SyncOutcome.Failed("$tooBig record(s) are too big for the hub. They stay on this phone.")
                troubled > 0 -> SyncOutcome.Failed(
                    "The hub had an error with $troubled record(s). They stay on this phone and will be tried again.",
                )
                else -> SyncOutcome.Done
            }
        } catch (e: HubError) {
            when (e.code) {
                401 -> SyncOutcome.PairAgain
                423 -> SyncOutcome.Held
                else -> failed(e)
            }
        } catch (e: IOException) {
            failed(e)
        } catch (e: IllegalArgumentException) { // Includes JSON that cannot be read.
            failed(e)
        }
    }

    private fun failed(e: Exception) = SyncOutcome.Failed(
        when (e) {
            is HubError -> "The hub could not do this (error ${e.code})."
            is WrongVersion -> "The hub and this app are different versions. One of them needs an update."
            is IOException ->
                if (e.isFromAnotherComputer()) "The computer at the hub's address is not your school's hub."
                else "Could not reach the hub. Check that you are on the school Wi-Fi."
            else -> "The hub sent something this app cannot read. The app may need an update."
        },
    )

    private suspend fun note(outcome: SyncOutcome) {
        when (outcome) {
            SyncOutcome.NotPaired -> return
            SyncOutcome.PairAgain -> {
                db.settings().put(Setting(SyncSettings.PAIR_AGAIN, "true"))
                db.settings().remove(SyncSettings.HELD)
            }
            SyncOutcome.Held -> {
                db.settings().put(Setting(SyncSettings.HELD, "true"))
                db.settings().remove(SyncSettings.PAIR_AGAIN)
                db.settings().remove(SyncSettings.MESSAGE)
            }
            is SyncOutcome.Failed -> db.settings().put(Setting(SyncSettings.MESSAGE, outcome.message))
            SyncOutcome.Done -> db.settings().remove(SyncSettings.MESSAGE)
        }
    }

    private class Sent(val tooBig: Int = 0, val troubled: Int = 0, val stored: Boolean = false)

    private suspend fun upload(hub: HubClient, token: String): Sent {
        val outbox = Outbox(db.events(), MAX_EVENT_BYTES, ::hubNow, counted, db.events()::unsent) { rows ->
            hub.upload(token, UploadRequest(now(), rows.map { it.raw() }))
        }
        return send(outbox)
    }

    private suspend fun send(outbox: Outbox): Sent {
        outbox.run()
        return Sent(outbox.tooBigCount, outbox.troubled, outbox.stored)
    }

    private val counted = mutableSetOf<String>()

    /** Hub time, so that waits do not depend on the phone's clock. */
    private var offsetMillis = 0L
    private fun hubNow() = now() + offsetMillis

    /**
     * Hands over what was recorded for a lost hub, if someone at this one allowed it. [held] is how many of those
     * events the hub has, or null if it does not allow it, for example because it was restored since.
     */
    private suspend fun carryOver(hub: HubClient, token: String, held: Int?): Sent {
        val events = db.events()
        if (db.hubLink().get()?.carryOver != true) return Sent()
        if (held == null) {
            db.withTransaction {
                db.hubLink().setCarryOver(false)
                events.recallElsewhere()
            }
            return Sent()
        }
        if (held < events.handedOverCount()) events.recallElsewhere()
        return send(
            Outbox(events, MAX_CARRIED_BYTES, ::hubNow, counted, events::unsentElsewhere) { rows ->
                hub.carry(token, CarriedRequest(now(), rows.map { it.raw() }, names(rows)))
            },
        )
    }

    /** What the lost hub's IDs in [rows] meant. An ID without a name is left for someone at the hub to find out. */
    private suspend fun names(rows: List<EventRow>): List<CarriedName> {
        val ids = rows.flatMapTo(mutableSetOf()) { row ->
            val payload = row.event().payload
            payload.learners().map { it.value } + listOfNotNull(payload.group()?.value, row.personId)
        }
        return ids.chunked(500).flatMap { db.otherHubs().names(it) }
            .map { CarriedName(CarriedKind.valueOf(it.kind), it.id, it.name, it.number) }
    }

    /**
     * A list that cannot be downloaded must not keep events from being sent, so only an answer about this phone's
     * login stops the sync.
     */
    private suspend fun tryDownload(hub: HubClient, token: String): SyncOutcome =
        try {
            if (download(hub, token)) {
                SyncOutcome.Done
            } else {
                SyncOutcome.Failed("The hub keeps asking to start again. Ask the clerk to check it.")
            }
        } catch (e: HubError) {
            if (e.code == 401 || e.code == 423) throw e
            failed(e)
        } catch (e: IOException) {
            failed(e)
        } catch (e: IllegalArgumentException) {
            failed(e)
        }

    /** Downloads until there is no more. False if the hub would not let it finish. */
    private suspend fun download(hub: HubClient, token: String): Boolean {
        var resets = 0
        while (true) {
            val cursor = db.hubLink().get()?.cursor ?: return false
            val page = hub.changes(token, cursor)
            if (page.reset && ++resets > 1) return false
            db.applyPage(page)
            if (page.reset) continue
            if (!page.more) return true
            if (page.cursor <= cursor) return false
        }
    }

    private var photoErrors = 0

    private suspend fun photos(hub: HubClient, token: String) {
        photoErrors = 0
        val school = db.school()
        for (learner in school.photosToUpload()) {
            val photo = school.photo(learner) ?: continue
            val version = skipping { hub.putPhoto(token, LearnerId(learner), photo.jpeg) } ?: continue
            db.withTransaction {
                if (school.markUploaded(learner, photo.jpeg, version) > 0) school.setPhotoVersion(learner, version)
            }
        }
        for (learner in school.photosToDownload(PHOTOS_PER_RUN)) {
            val wanted = learner.photoVersion ?: continue
            val jpeg = skipping { hub.photo(token, LearnerId(learner.id), wanted) } ?: continue
            db.withTransaction {
                // A photo taken meanwhile on this phone is newer than the hub's.
                val local = school.photo(learner.id)
                if (local == null || local.version != null) school.putPhoto(PhotoRow(learner.id, wanted, jpeg))
            }
        }
    }

    /** One photo the hub will not give or take must not stop the others. */
    private suspend fun <T> skipping(request: suspend () -> T): T? =
        try {
            request()
        } catch (e: HubError) {
            // A photo the hub fails on is tried again at the next sync, but not when all of them fail.
            if (e.code !in setOf(403, 404, 413, 415) && (e.code != 500 || ++photoErrors > MAX_PHOTO_ERRORS)) throw e
            null
        }
}
