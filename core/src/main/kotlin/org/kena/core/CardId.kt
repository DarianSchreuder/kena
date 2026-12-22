package org.kena.core

import java.security.SecureRandom
import java.util.Random
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** One way to identify a card. Its text form, e.g. `QR:KN…`, is what is stored and synced. */
@Serializable(with = CardIdSerializer::class)
sealed interface CardId {
    val text: String

    /** Whether two reads can be the same card. Only 125 kHz reads can be partial. */
    fun couldBe(other: CardId): Boolean = this == other

    companion object {
        fun parse(text: String): CardId {
            val value = text.substringAfter(':', "")
            return when (text.substringBefore(':')) {
                "QR" -> QrCard.parse(value)
                "LF" -> LfCard.parse(value)
                "HF" -> HfCard.parse(value)
                else -> null
            } ?: throw IllegalArgumentException("Not a card ID")
        }
    }
}

/**
 * `KN`, 16 random characters (80 bits), and a check character. Capital letters and digits only,
 * without I, L, O and U, so keyboard scanners and people can type it reliably.
 */
@ConsistentCopyVisibility
data class QrCard private constructor(val token: String) : CardId {
    override val text get() = "QR:$token"

    companion object {
        const val PREFIX = "KN"
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        private const val RANDOM_LENGTH = 16

        fun random(source: Random = SecureRandom()): QrCard {
            val body = String(CharArray(RANDOM_LENGTH) { ALPHABET[source.nextInt(ALPHABET.length)] })
            return QrCard(PREFIX + body + check(body))
        }

        /** Null if this is not a Kena code or was misread. */
        fun parse(input: String): QrCard? {
            val text = input.trim().uppercase()
            if (!text.startsWith(PREFIX) || text.length != PREFIX.length + RANDOM_LENGTH + 1) return null
            val body = text.drop(PREFIX.length)
                .map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }
                .joinToString("")
            if (body.any { it !in ALPHABET } || check(body.dropLast(1)) != body.last()) return null
            return QrCard(PREFIX + body)
        }

        /**
         * A weighted sum in GF(32), where character n is multiplied by 2^n. The weights are all different
         * and non-zero, so any single wrong character and any two swapped characters are caught.
         */
        private fun check(body: String): Char {
            val sum = body.fold(0) { sum, char -> double(sum) xor ALPHABET.indexOf(char) }
            return ALPHABET[double(sum)]
        }

        private fun double(value: Int): Int = (value shl 1).let { if (it >= 32) it xor 0b100101 else it }
    }
}

/**
 * A 125 kHz EM4100 card. The chip holds 40 bits, but many readers report only the lower 32 or 24.
 * Every bit the reader gave is kept.
 */
@ConsistentCopyVisibility
data class LfCard private constructor(val value: Long, val bits: Int) : CardId {
    override val text get() = "LF:" + "%0${bits / 4}X".format(value)

    override fun couldBe(other: CardId): Boolean {
        if (other !is LfCard) return false
        val shared = (1L shl minOf(bits, other.bits)) - 1
        return value and shared == other.value and shared
    }

    /** Whether the shortest readers, which report 24 bits, would see the same number for both cards. */
    fun looksLike(other: LfCard): Boolean = (value xor other.value) and SHORTEST_READ == 0L

    companion object {
        const val FULL_BITS = 40
        private const val SHORTEST_READ = 0xFFFFFFL

        fun of(value: Long, bits: Int): LfCard {
            require(bits in setOf(24, 32, FULL_BITS) && value in 0 until (1L shl bits)) { "Not a 125 kHz card number" }
            return LfCard(value, bits)
        }

        fun parse(hex: String): LfCard? =
            if (hex.length in setOf(6, 8, 10) && hex.isHex()) of(hex.toLong(16), hex.length * 4) else null
    }
}

/** A 13.56 MHz card or tag, read by the phone's NFC. */
@ConsistentCopyVisibility
data class HfCard private constructor(val uid: String) : CardId {
    override val text get() = "HF:$uid"

    /** Phones and some secure cards send a new random UID, starting with 08, on every tap. */
    val changesEveryTap get() = uid.length == 8 && uid.startsWith("08")

    companion object {
        fun of(uid: ByteArray): HfCard? = parse(uid.joinToString("") { "%02X".format(it) })

        fun parse(hex: String): HfCard? =
            if (hex.length in setOf(8, 14, 16, 20) && hex.isHex()) HfCard(hex.uppercase()) else null
    }
}

/** How a keyboard-type 125 kHz reader writes the card number. Set once per reader by the setup wizard. */
@Serializable
enum class LfFormat(private val pattern: Regex) {
    /** All 40 bits: `0F00A1B2C3`. */
    HEX_10(Regex("[0-9A-Fa-f]{10}")),

    /** Lower 32 bits: `00A1B2C3`. */
    HEX_8(Regex("[0-9A-Fa-f]{8}")),

    /** Lower 24 bits: `A1B2C3`. */
    HEX_6(Regex("[0-9A-Fa-f]{6}")),

    /** Lower 32 bits as a decimal number, often without its leading zeros: `0010597059`. */
    DECIMAL(Regex("[0-9]{1,10}")),

    /** Lower 24 bits as an 8-bit and a 16-bit decimal number: `161,45763` or `16145763`. */
    WIEGAND_26(Regex("[0-9]{3}[, ]?[0-9]{5}"));

    fun read(input: String): LfCard? {
        val text = input.trim()
        if (!pattern.matches(text)) return null
        return when (this) {
            HEX_10, HEX_8, HEX_6 -> LfCard.parse(text)
            DECIMAL -> {
                val value = text.toLong()
                when {
                    value >= 1L shl 32 -> null
                    // A 24-bit reader looks the same as a 32-bit one here, so claim only the bits that are certain.
                    value < 1L shl 24 -> LfCard.of(value, 24)
                    else -> LfCard.of(value, 32)
                }
            }
            WIEGAND_26 -> {
                val site = text.take(3).toLong()
                val number = text.takeLast(5).toLong()
                if (site > 0xFF || number > 0xFFFF) null else LfCard.of((site shl 16) or number, 24)
            }
        }
    }

    companion object {
        /**
         * Formats that could have produced this text. There is often more than one: ten digits can be
         * hex or decimal. The wizard then tries more cards, or compares with the number printed on the card.
         */
        fun possible(input: String): Set<LfFormat> = entries.filterTo(mutableSetOf()) { it.read(input) != null }
    }
}

/** A keyboard-type device may be a QR scanner or a card reader. A QR code is recognised by its own format. */
fun readKeyboardInput(input: String, format: LfFormat?): CardId? = QrCard.parse(input) ?: format?.read(input)

internal object CardIdSerializer : KSerializer<CardId> {
    override val descriptor = PrimitiveSerialDescriptor("org.kena.CardId", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: CardId) = encoder.encodeString(value.text)
    override fun deserialize(decoder: Decoder): CardId = CardId.parse(decoder.decodeString())
}

private fun String.isHex() = isNotEmpty() && all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }
