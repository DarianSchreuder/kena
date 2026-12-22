package org.kena.hub.data

import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import org.kena.core.CertificatePin
import org.kena.core.DeviceId
import org.kena.core.PairReply
import org.kena.core.PairRequest
import org.kena.core.PairingInvite
import org.kena.core.Person
import org.kena.core.PersonId

/** A phone that showed a good token. */
data class Caller(val device: DeviceId, val person: Person)

sealed interface PairOutcome {
    data class Paired(val reply: PairReply) : PairOutcome
    data object WrongCode : PairOutcome
    data object Blocked : PairOutcome

    /** The phone still holds another person's events, which only its old pairing can send. */
    data object SendFirst : PairOutcome
}

/** Pairing, tokens and the list of phones. */
internal class Devices(
    private val db: Db,
    private val accounts: Accounts,
    private val pin: CertificatePin,
    private val port: Int,
    private val random: SecureRandom,
    private val now: () -> Long,
) {
    // Held in memory: a restart forgets them, which costs an attacker far more than it gains.
    private var wrongCodes = 0
    private var blockedUntil = 0L

    fun invite(person: PersonId): PairingInvite = db.write {
        accounts.requireActivePerson(person)
        val url = addresses().firstOrNull() ?: throw HubDataException(
            "This PC has no network address. Connect it to the school network, or type the hub's address.",
        )
        val code = String(CharArray(CODE_LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })
        db.update("DELETE FROM pairing_code WHERE expires_at_millis <= ?", now())
        db.update("UPDATE pairing_code SET used = 1 WHERE person_id = ?", person.value)
        db.update(
            "INSERT INTO pairing_code (code_hash, person_id, expires_at_millis) VALUES (?, ?, ?)",
            sha256Hex(code), person.value, now() + CODE_MILLIS,
        )
        PairingInvite(url, pin.hex, code)
    }

    /** Using the code and creating the device share one transaction, so a code cannot pair two phones. */
    fun pair(request: PairRequest): PairOutcome = db.write {
        if (now() < blockedUntil) return@write PairOutcome.Blocked
        val hash = sha256Hex(request.code.trim().uppercase())
        val person = db.first(
            "SELECT person_id FROM pairing_code JOIN person ON person.id = person_id " +
                "WHERE code_hash = ? AND used = 0 AND expires_at_millis > ? AND active = 1",
            hash, now(),
        ) { PersonId(it.getString(1)) }
        if (person == null) {
            if (++wrongCodes >= MAX_WRONG_CODES) {
                wrongCodes = 0
                blockedUntil = now() + BLOCK_MILLIS
            }
            return@write PairOutcome.WrongCode
        }
        wrongCodes = 0
        val previous = request.previous
        if (previous != null && previous.person != person && previous.unsent != 0) return@write PairOutcome.SendFirst

        val kept = previous?.takeIf { it.person == person }?.device?.takeIf { mayKeep(it, person) }
        val device = kept ?: DeviceId(UUID.randomUUID().toString())
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(random.bytes(32))
        val name = request.deviceName.filterNot(Char::isISOControl).trim().take(MAX_NAME).ifBlank { "Phone" }
        db.update("UPDATE pairing_code SET used = 1 WHERE code_hash = ?", hash)
        db.update(
            "INSERT INTO device (id, person_id, name, token_hash, paired_at_millis) VALUES (?, ?, ?, ?, ?) " +
                "ON CONFLICT (id) DO UPDATE SET name = excluded.name, token_hash = excluded.token_hash, " +
                "paired_at_millis = excluded.paired_at_millis, revoked = 0",
            device.value, person.value, name, sha256Hex(token), now(),
        )
        PairOutcome.Paired(PairReply(device, person, token, now()))
    }

    /** A known ID must be this person's own phone. An unknown one, as after a restore, must look like ours. */
    private fun mayKeep(device: DeviceId, person: PersonId): Boolean {
        val known = db.first("SELECT person_id, token_hash FROM device WHERE id = ?", device.value) {
            PersonId(it.getString(1)) to it.getString(2)
        } ?: return UUID_SHAPE.matches(device.value)
        return known.first == person && !known.second.startsWith("none:")
    }

    /** Null if the token is unknown or revoked, or the person is no longer active. */
    fun authenticate(token: String): Caller? = db.write {
        val found = db.first(
            "SELECT device.id, person_id FROM device JOIN person ON person.id = person_id " +
                "WHERE token_hash = ? AND revoked = 0 AND active = 1",
            sha256Hex(token),
        ) { DeviceId(it.getString(1)) to PersonId(it.getString(2)) } ?: return@write null
        db.update("UPDATE device SET last_seen_millis = ? WHERE id = ?", now(), found.first.value)
        Caller(found.first, accounts.requirePerson(found.second))
    }

    fun phones(): List<Phone> = db.query(
        "SELECT id, person_id, name, paired_at_millis, last_seen_millis, revoked FROM device " +
            "WHERE token_hash NOT LIKE 'none:%' ORDER BY paired_at_millis, id",
    ) {
        val seen = it.getLong(5).takeUnless { _ -> it.wasNull() }
        Phone(DeviceId(it.getString(1)), PersonId(it.getString(2)), it.getString(3), it.getLong(4), seen, it.getBoolean(6))
    }

    fun revoke(device: DeviceId) = db.write { db.update("UPDATE device SET revoked = 1 WHERE id = ?", device.value) }

    fun setAddress(url: String?): Unit = db.write {
        val address = url?.trim()?.removeSuffix("/")?.ifEmpty { null }
        if (address != null) {
            val uri = runCatching { URI(address) }.getOrNull()
            if (uri?.scheme != "https" || uri.host == null || !uri.path.isNullOrEmpty()) {
                throw HubDataException("Type the address like this: https://192.168.1.10:$port")
            }
        }
        db.setSetting(ADDRESS, address)
    }

    /** The address chosen by hand first, then guesses. */
    fun addresses(): List<String> =
        (listOfNotNull(db.read { db.setting(ADDRESS) }) + localAddresses().map { "https://${it.hostAddress}:$port" })
            .distinct()

    private companion object {
        const val ADDRESS = "hub.address"
        const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        const val CODE_LENGTH = 16 // 80 bits, in characters a QR code stores compactly.
        const val CODE_MILLIS = 10 * 60 * 1000L
        const val MAX_WRONG_CODES = 5
        const val BLOCK_MILLIS = 60 * 1000L
        const val MAX_NAME = 60
        val UUID_SHAPE = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    }
}
