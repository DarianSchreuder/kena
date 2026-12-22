package org.kena.app.sync

import androidx.room.withTransaction
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import org.kena.app.data.EventRow
import org.kena.app.data.KenaDatabase
import org.kena.app.data.PhotoRow
import org.kena.app.data.Setting
import org.kena.app.data.applyPage
import org.kena.core.CertificatePin
import org.kena.core.KenaJson
import org.kena.core.LearnerId
import org.kena.core.MAX_BODY_BYTES
import org.kena.core.MAX_EVENTS_PER_UPLOAD
import org.kena.core.UploadRequest

sealed interface SyncOutcome {
    data object Done : SyncOutcome
    data object NotPaired : SyncOutcome

    /** The hub no longer accepts this phone. Everything is kept. */
    data object PairAgain : SyncOutcome

    /** [message] is shown to the teacher. Trying later may work. */
    data class Failed(val message: String) : SyncOutcome
}

/** What the home screen shows about syncing, kept in the settings table. */
object SyncSettings {
    const val LAST_CONTACT = "sync.lastContact"
    const val MESSAGE = "sync.message"
    const val PAIR_AGAIN = "sync.pairAgain"
}

private const val PHOTOS_PER_RUN = 50

/** Leaves room for the rest of the request below the hub's limit. */
private const val MAX_EVENT_BYTES = MAX_BODY_BYTES - 64 * 1024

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
            // Downloading comes first: it shows what a restored hub has lost, which then goes up again in order.
            var complete = download(hub.client, link.token, link.deviceId)
            var tooBig = 0
            // The second round sends what was recorded during the first one.
            for (round in 1..2) {
                val upload = upload(hub.client, link.token)
                tooBig = upload.tooBig
                if (!upload.stored) break
                complete = download(hub.client, link.token, link.deviceId)
            }
            photos(hub.client, link.token)
            db.settings().put(Setting(SyncSettings.LAST_CONTACT, now().toString()))
            when {
                !complete -> SyncOutcome.Failed("The hub keeps asking to start again. Ask the clerk to check it.")
                tooBig > 0 -> SyncOutcome.Failed("$tooBig record(s) are too big for the hub. They stay on this phone.")
                else -> SyncOutcome.Done
            }
        } catch (e: HubError) {
            if (e.code == 401) {
                SyncOutcome.PairAgain
            } else {
                SyncOutcome.Failed("The hub could not do this (error ${e.code}).")
            }
        } catch (e: WrongVersion) {
            SyncOutcome.Failed("The hub and this app are different versions. One of them needs an update.")
        } catch (e: SSLException) {
            SyncOutcome.Failed("The computer at the hub's address is not your school's hub.")
        } catch (e: IOException) {
            SyncOutcome.Failed("Could not reach the hub. Check that you are on the school Wi-Fi.")
        } catch (e: IllegalArgumentException) { // Includes JSON that cannot be read.
            SyncOutcome.Failed("The hub sent something this app cannot read. The app may need an update.")
        }
    }

    private suspend fun note(outcome: SyncOutcome) {
        when (outcome) {
            SyncOutcome.NotPaired -> return
            SyncOutcome.PairAgain -> db.settings().put(Setting(SyncSettings.PAIR_AGAIN, "true"))
            is SyncOutcome.Failed -> db.settings().put(Setting(SyncSettings.MESSAGE, outcome.message))
            SyncOutcome.Done -> {
                db.settings().remove(SyncSettings.MESSAGE)
                db.settings().remove(SyncSettings.PAIR_AGAIN)
            }
        }
    }

    /** [tooBig] events were passed over; [stored] says whether the hub confirmed any. */
    private class Upload(val tooBig: Int, val stored: Boolean)

    /**
     * Sends waiting events in order while the hub keeps confirming them. An event too big on its own is left
     * waiting and passed over, so it cannot hold up the rest.
     */
    private suspend fun upload(hub: HubClient, token: String): Upload {
        val events = db.events()
        val tooBig = mutableSetOf<String>()
        var size = MAX_EVENTS_PER_UPLOAD
        var stored = false
        while (true) {
            val batch = fitting(events.waitingExcept(tooBig, size))
            if (batch.isEmpty()) break
            val request = UploadRequest(now(), batch.map { it.second })
            val sent = batch.map { it.first.id }
            val reply = try {
                hub.upload(token, request)
            } catch (e: HubError) {
                if (e.code != 413) throw e
                if (sent.size == 1) tooBig += sent.single() else size = sent.size / 2
                continue
            }
            events.applyReply(sent, reply)
            val confirmed = reply.stored.any { it.value in sent }
            stored = stored || confirmed
            // A reply that settles none of what was sent would only get the same answer again.
            if (!confirmed && reply.refused.none { it.index in sent.indices }) break
        }
        return Upload(tooBig.size, stored)
    }

    /** As many rows as fit in one request. Always at least one, so that the hub decides about a big one. */
    private fun fitting(rows: List<EventRow>): List<Pair<EventRow, JsonObject>> {
        var bytes = 0
        return rows.takeWhile { row ->
            val first = bytes == 0
            bytes += row.json.toByteArray().size + 1
            first || bytes <= MAX_EVENT_BYTES
        }.map { it to KenaJson.decodeFromString<JsonObject>(it.json) }
    }

    /** Downloads until there is no more. False if the hub would not let it finish. */
    private suspend fun download(hub: HubClient, token: String, device: String): Boolean {
        var resets = 0
        while (true) {
            val cursor = db.hubLink().get()?.cursor ?: return false
            val page = hub.changes(token, cursor)
            if (page.reply.reset && ++resets > 1) return false
            db.withTransaction {
                db.applyPage(page.reply)
                page.lastSequence?.let { db.events().rewind(device, it) }
            }
            if (page.reply.reset) continue
            if (!page.reply.more) return true
            if (page.reply.cursor <= cursor) return false
        }
    }

    private suspend fun photos(hub: HubClient, token: String) {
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
            if (e.code !in setOf(403, 404, 413, 415)) throw e
            null
        }
}
