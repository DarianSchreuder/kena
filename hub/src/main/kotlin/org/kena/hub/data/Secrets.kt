package org.kena.hub.data

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal fun sha256Hex(text: String): String = sha256Hex(text.toByteArray())

internal fun pbkdf2(secret: String, salt: ByteArray, iterations: Int): ByteArray {
    val spec = PBEKeySpec(secret.toCharArray(), salt, iterations, 256)
    try {
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    } finally {
        spec.clearPassword()
    }
}

internal fun SecureRandom.bytes(count: Int): ByteArray = ByteArray(count).also(::nextBytes)

/** Stored as `pbkdf2-sha256$iterations$salt$hash`, so the cost can be raised later without locking anyone out. */
internal class Passwords(private val iterations: Int, private val random: SecureRandom) {
    /** Checked for unknown names, so that they take as long as a wrong password. */
    val dummy: String by lazy { hash("no such login") }

    fun hash(password: String): String {
        val salt = random.bytes(16)
        val base64 = Base64.getEncoder()
        return "pbkdf2-sha256\$$iterations\$${base64.encodeToString(salt)}\$" +
            base64.encodeToString(pbkdf2(password, salt, iterations))
    }

    fun matches(password: String, stored: String): Boolean {
        val (_, cost, salt, hash) = stored.split('$')
        val base64 = Base64.getDecoder()
        return MessageDigest.isEqual(pbkdf2(password, base64.decode(salt), cost.toInt()), base64.decode(hash))
    }
}
