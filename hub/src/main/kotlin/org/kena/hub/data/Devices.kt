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

/** A phone that showed a good token. With [mayCarry] it may hand over records from a lost hub. */
data class Caller(val device: DeviceId, val person: Person, val mayCarry: Boolean = false)

sealed interface Access {
    data class Granted(val caller: Caller) : Access

    /** The token is good, but the hub was restored and nobody has confirmed this phone since. */
    data object Held : Access
    data object Denied : Access
}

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

    fun invite(person: PersonId, carryOver: Boolean): PairingInvite = db.write {
        accounts.requireActivePerson(person)
        val url = addresses().firstOrNull() ?: throw HubDataException(
            "This PC has no network address. Connect it to the school network, or type the hub's address.",
        )
        val code = String(CharArray(CODE_LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })
        db.update("DELETE FROM pairing_code WHERE expires_at_millis <= ?", now())
        db.update("UPDATE pairing_code SET used = 1 WHERE person_id = ?", person.value)
        db.update(
            "INSERT INTO pairing_code (code_hash, person_id, expires_at_millis, may_carry) VALUES (?, ?, ?, ?)",
            sha256Hex(code), person.value, now() + CODE_MILLIS, carryOver,
        )
        PairingInvite(url, pin.hex, code)
    }

    /** Using the code and creating the device share one transaction, so a code cannot pair two phones. */
    fun pair(request: PairRequest): PairOutcome = db.write {
        if (now() < blockedUntil) return@write PairOutcome.Blocked
        val hash = sha256Hex(request.code.trim().uppercase())
        val found = db.first(
            "SELECT person_id, may_carry FROM pairing_code JOIN person ON person.id = person_id " +
                "WHERE code_hash = ? AND used = 0 AND expires_at_millis > ? AND active = 1",
            hash, now(),
        ) { PersonId(it.getString(1)) to it.getBoolean(2) }
        if (found == null) {
            if (++wrongCodes >= MAX_WRONG_CODES) {
                wrongCodes = 0
                blockedUntil = now() + BLOCK_MILLIS
            }
            return@write PairOutcome.WrongCode
        }
        wrongCodes = 0
        val (person, carryOver) = found
        val previous = request.previous
        if (mustSendFirst(request, person, carryOver)) return@write PairOutcome.SendFirst

        val kept = previous?.takeIf { it.person == person }?.device?.takeIf { mayKeep(it, person) }
        val device = kept ?: DeviceId(UUID.randomUUID().toString())
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(random.bytes(32))
        val name = request.deviceName.filterNot(Char::isISOControl).trim().take(MAX_NAME).ifBlank { "Phone" }
        db.update("UPDATE pairing_code SET used = 1 WHERE code_hash = ?", hash)
        db.update(
            "INSERT INTO device (id, person_id, name, token_hash, paired_at_millis, may_carry, elsewhere) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT (id) DO UPDATE SET name = excluded.name, token_hash = excluded.token_hash, " +
                "paired_at_millis = excluded.paired_at_millis, revoked = 0, held = 0, " +
                "may_carry = max(may_carry, excluded.may_carry), elsewhere = excluded.elsewhere",
            device.value, person.value, name, sha256Hex(token), now(), carryOver, request.elsewhere?.events ?: 0,
        )
        val mayCarry = db.exists("SELECT 1 FROM device WHERE id = ? AND may_carry = 1", device.value)
        PairOutcome.Paired(PairReply(device, person, token, now(), mayCarry))
    }

    /**
     * Whether pairing would strand events the phone has not sent. Permission to carry them over helps only if this
     * hub knows neither the old phone nor its person: otherwise they can still be sent in the normal way, under
     * the name of the person who made them.
     */
    private fun mustSendFirst(request: PairRequest, person: PersonId, carryOver: Boolean): Boolean {
        val leaving = request.elsewhere?.leaving ?: 0
        val previous = request.previous
        val unsent = previous != null && previous.person != person && previous.unsent != 0
        if (unsent) {
            val knownHere = db.exists("SELECT 1 FROM person WHERE id = ?", previous.person.value) ||
                db.exists("SELECT 1 FROM device WHERE id = ?", previous.device.value)
            if (knownHere || !carryOver) return true
        }
        return leaving != 0 && !carryOver
    }

    /** A known ID must be this person's own phone. An unknown one, as after a restore, must look like ours. */
    private fun mayKeep(device: DeviceId, person: PersonId): Boolean {
        val known = db.first("SELECT person_id, token_hash FROM device WHERE id = ?", device.value) {
            PersonId(it.getString(1)) to it.getString(2)
        } ?: return UUID_SHAPE.matches(device.value)
        return known.first == person && !known.second.startsWith("none:")
    }

    /** Denied if the token is unknown or revoked, or the person is no longer active. */
    fun authenticate(token: String): Access = db.write {
        data class Found(val device: DeviceId, val person: PersonId, val held: Boolean, val mayCarry: Boolean)
        val found = db.first(
            "SELECT device.id, person_id, held, may_carry FROM device JOIN person ON person.id = person_id " +
                "WHERE token_hash = ? AND revoked = 0 AND active = 1",
            sha256Hex(token),
        ) {
            Found(DeviceId(it.getString(1)), PersonId(it.getString(2)), it.getBoolean(3), it.getBoolean(4))
        } ?: return@write Access.Denied
        // Last seen stays as the backup had it, which helps the person who has to recognise the phone.
        if (found.held) return@write Access.Held
        db.update("UPDATE device SET last_seen_millis = ? WHERE id = ?", now(), found.device.value)
        Access.Granted(Caller(found.device, accounts.requirePerson(found.person), found.mayCarry))
    }

    fun confirm(device: DeviceId) = db.write { db.update("UPDATE device SET held = 0 WHERE id = ?", device.value) }

    fun phones(): List<Phone> = db.query(
        "SELECT id, person_id, name, paired_at_millis, last_seen_millis, revoked, held, elsewhere, may_carry " +
            "FROM device " +
            "WHERE token_hash NOT LIKE 'none:%' ORDER BY paired_at_millis, id",
    ) {
        val seen = it.getLong(5).takeUnless { _ -> it.wasNull() }
        Phone(
            DeviceId(it.getString(1)), PersonId(it.getString(2)), it.getString(3), it.getLong(4), seen, it.getBoolean(6),
            held = it.getBoolean(7), elsewhere = it.getInt(8), mayCarry = it.getBoolean(9),
        )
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
    }
}

/** What a phone's device ID looks like. The hub's own devices are named differently. */
internal val UUID_SHAPE = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
