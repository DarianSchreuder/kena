package org.kena.app.sync

import androidx.room.withTransaction
import java.io.IOException
import javax.net.ssl.SSLException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.kena.app.data.HubLinkRow
import org.kena.app.data.KenaDatabase
import org.kena.app.data.PinStore
import org.kena.app.data.clearDownloaded
import org.kena.core.CertificatePin
import org.kena.core.Clock
import org.kena.core.DeviceId
import org.kena.core.KenaJson
import org.kena.core.PairReply
import org.kena.core.PairRequest
import org.kena.core.PairingInvite
import org.kena.core.PersonId
import org.kena.core.PreviousPairing

/** Null if the text is not a usable pairing code from a Kena hub. */
fun parseInvite(qrText: String): PairingInvite? =
    runCatching { KenaJson.decodeFromString<PairingInvite>(qrText) }.getOrNull()
        ?.let { typedInvite(it.url, it.pin, it.code) }

/** What was typed by hand from the hub's screen. Null if something is missing or wrong. */
fun typedInvite(address: String, fingerprint: String, code: String): PairingInvite? {
    val url = hubUrl(address) ?: return null
    val pin = runCatching { CertificatePin.parse(fingerprint) }.getOrNull() ?: return null
    return PairingInvite(url, pin.hex, code.trim()).takeIf { it.code.isNotEmpty() }
}

/** Accepts `192.168.1.10:8443` or a full https address. Plain http is refused. */
fun hubUrl(address: String): String? {
    val text = address.trim()
    if (text.isEmpty() || text.any { it.isWhitespace() }) return null
    val url = if ("://" in text) text else "https://$text"
    return url.trimEnd('/').takeIf { url.toHttpUrlOrNull()?.isHttps == true }
}

sealed interface PairOutcome {
    data object Done : PairOutcome
    data class Failed(val message: String) : PairOutcome
}

class Pairing(
    private val db: KenaDatabase,
    private val engine: SyncEngine,
    private val finder: HubFinder,
    private val now: () -> Long,
    private val deviceName: String,
) {
    /**
     * [sameHubOnly] is for a forgotten PIN: otherwise anyone holding a locked phone could pair it with their
     * own hub and set a new PIN.
     */
    suspend fun pair(invite: PairingInvite, sameHubOnly: Boolean): PairOutcome = engine.exclusive {
        val link = db.hubLink().get()
        if (sameHubOnly && link != null && link.pin != invite.pin) {
            return@exclusive PairOutcome.Failed("This is not your school's hub.")
        }
        val previous = link?.let {
            PreviousPairing(DeviceId(it.deviceId), PersonId(it.personId), db.events().waitingCountOf(it.deviceId))
        }
        var asked = false
        try {
            val hub = finder.find(invite.url, CertificatePin.parse(invite.pin))
            val before = now()
            asked = true
            val reply = hub.client.pair(PairRequest(invite.code, deviceName, before, previous))
            val offset = Clock.offset(reply.hubTimeMillis, before + (now() - before) / 2)
            save(link, HubLinkRow(1, hub.url, invite.pin, reply.token, reply.device.value, reply.person.value, offset), reply)
        } catch (e: HubError) {
            PairOutcome.Failed(refused(e.code, previous))
        } catch (e: SSLException) {
            PairOutcome.Failed("That computer is not the hub shown in the code. Make a new code on the hub.")
        } catch (e: IOException) {
            PairOutcome.Failed(
                if (asked) "The hub did not answer in time. Make a new code on the hub and try again."
                else "Could not reach the hub. Check that you are on the school Wi-Fi.",
            )
        } catch (e: IllegalArgumentException) {
            PairOutcome.Failed("That address or code cannot be used. Make a new code on the hub.")
        }
    }

    /** The new pairing, from cursor 0, and the end of the old PIN are saved together. */
    private suspend fun save(old: HubLinkRow?, link: HubLinkRow, reply: PairReply): PairOutcome =
        try {
            db.withTransaction {
                // Another hub's records have nothing to do with this one.
                if (old != null && old.pin != link.pin) db.clearDownloaded()
                db.hubLink().save(link)
                listOf(PinStore.HASH, PinStore.TRIES, SyncSettings.PAIR_AGAIN, SyncSettings.MESSAGE, SyncSettings.LAST_CONTACT)
                    .forEach { db.settings().remove(it) }
            }
            PairOutcome.Done
        } catch (e: RuntimeException) {
            PairOutcome.Failed("The hub accepted the code, but this phone could not save it. Make a new code on the hub.")
        }

    private suspend fun refused(code: Int, previous: PreviousPairing?): String = when (code) {
        403 -> "That code is wrong, already used or too old. Make a new one on the hub."
        409 -> {
            val name = previous?.let { db.school().person(it.person.value)?.name } ?: "the previous person"
            "This phone still has ${previous?.unsent ?: 0} record(s) from $name that the hub does not have. " +
                "First pair it for $name again, so that they can be sent."
        }
        429 -> "Too many wrong codes. Wait a minute and try again."
        else -> "The hub could not pair this phone (error $code)."
    }
}
