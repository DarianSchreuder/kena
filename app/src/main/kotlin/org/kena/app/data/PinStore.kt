package org.kena.app.data

import androidx.room.withTransaction
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object PinRules {
    const val MIN = 4
    const val MAX = 8

    private val common = setOf("2580", "0852", "1379", "2468", "1357", "1122", "1004")

    /** Why [pin] may not be used, or null if it may. */
    fun problem(pin: String): String? = when {
        pin.length !in MIN..MAX || pin.any { it !in '0'..'9' } -> "Use $MIN to $MAX digits."
        isEasy(pin) -> "That PIN is too easy to guess. Choose another one."
        else -> null
    }

    private fun isEasy(pin: String): Boolean {
        // 1111, 1234, 9876 and 7890 all move by the same step from digit to digit.
        val steps = pin.zipWithNext { a, b -> (b - a + 10) % 10 }.toSet()
        val repeats = (1..pin.length / 2).any { n -> pin.length % n == 0 && pin == pin.take(n).repeat(pin.length / n) }
        val year = pin.length == 4 && pin.toInt() in 1940..2040
        return pin in common || repeats || year || steps.size == 1 && steps.single() in setOf(0, 1, 9)
    }

    /** How long to wait after this many wrong tries in a row. */
    fun waitMillis(wrongTries: Int): Long = when {
        wrongTries < 5 -> 0
        wrongTries == 5 -> 30_000
        wrongTries == 6 -> 60_000
        wrongTries == 7 -> 5 * 60_000
        else -> 15 * 60_000
    }
}

sealed interface PinCheck {
    data object Right : PinCheck

    /** [waitMillis] is how long until another try is allowed; 0 if at once. */
    data class Wrong(val waitMillis: Long) : PinCheck

    /** Not looked at: too soon after the last wrong try. */
    data class Wait(val waitMillis: Long) : PinCheck
}

/**
 * The PIN, as a salted slow hash inside the encrypted database. Wrong tries are counted there too. Waits are
 * measured with [elapsed], which the user cannot set, and start again in full after a restart.
 */
class PinStore(
    private val db: KenaDatabase,
    private val elapsed: () -> Long,
    private val iterations: Int = 120_000,
) {
    private val mutex = Mutex()
    private var allowedAt: Long? = null

    suspend fun set(pin: String) = mutex.withLock {
        require(PinRules.problem(pin) == null) { "Weak PIN" }
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val stored = salt.hex() + ":" + hash(pin, salt).hex()
        db.withTransaction {
            db.settings().put(Setting(HASH, stored))
            db.settings().remove(TRIES)
        }
        allowedAt = null
    }

    suspend fun waitRemaining(): Long = mutex.withLock { remaining() }

    suspend fun check(pin: String): PinCheck = mutex.withLock {
        val wait = remaining()
        if (wait > 0) return PinCheck.Wait(wait)
        val stored = checkNotNull(db.settings().get(HASH)) { "No PIN is set" }
        // Counted before it is checked, so that closing the app does not give a free try.
        val tries = tries() + 1
        db.settings().put(Setting(TRIES, tries.toString()))
        val (salt, expected) = stored.split(':').map { it.unhex() }
        if (MessageDigest.isEqual(hash(pin, salt), expected)) {
            db.settings().remove(TRIES)
            allowedAt = null
            PinCheck.Right
        } else {
            val next = PinRules.waitMillis(tries)
            allowedAt = elapsed() + next
            PinCheck.Wrong(next)
        }
    }

    private suspend fun tries() = db.settings().get(TRIES)?.toInt() ?: 0

    private suspend fun remaining(): Long {
        val until = allowedAt ?: (elapsed() + PinRules.waitMillis(tries())).also { allowedAt = it }
        return (until - elapsed()).coerceAtLeast(0)
    }

    private suspend fun hash(pin: String, salt: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private fun String.unhex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    companion object {
        const val HASH = "pin.hash"
        const val TRIES = "pin.wrongTries"
    }
}
