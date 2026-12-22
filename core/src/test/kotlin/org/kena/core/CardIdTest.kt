package org.kena.core

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CardIdTest {
    private val alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private val samples = Random(1).let { random -> List(25) { QrCard.random(random) } }

    @Test
    fun `a QR token has the prefix, 16 random characters and a check character`() {
        for (card in samples) {
            assertEquals(19, card.token.length)
            assertTrue(card.token.startsWith("KN"))
            assertTrue(card.token.drop(2).all { it in alphabet })
            assertEquals(card, QrCard.parse(card.token))
        }
        assertEquals(samples.size, samples.toSet().size)
    }

    @Test
    fun `every single wrong character is rejected`() {
        for (card in samples) {
            for (i in 2 until card.token.length) {
                for (wrong in alphabet + "U-* ") {
                    if (wrong == card.token[i]) continue
                    val misread = card.token.substring(0, i) + wrong + card.token.substring(i + 1)
                    assertNull(QrCard.parse(misread), "${card.token} read as $misread")
                }
            }
        }
    }

    @Test
    fun `every swap of two different characters is rejected`() {
        for (card in samples) {
            for (i in 2 until card.token.length) {
                for (j in i + 1 until card.token.length) {
                    if (card.token[i] == card.token[j]) continue
                    val chars = card.token.toCharArray()
                    chars[i] = card.token[j]
                    chars[j] = card.token[i]
                    assertNull(QrCard.parse(String(chars)), "${card.token} read as ${String(chars)}")
                }
            }
        }
    }

    @Test
    fun `a missing or extra character and a wrong prefix are rejected`() {
        val token = samples[0].token
        assertNull(QrCard.parse(token.dropLast(1)))
        assertNull(QrCard.parse(token + "0"))
        assertNull(QrCard.parse("KM" + token.drop(2)))
        assertNull(QrCard.parse("NK" + token.drop(2)))
        assertNull(QrCard.parse(token.drop(2)))
        assertNull(QrCard.parse("KN"))
        assertNull(QrCard.parse(""))
    }

    @Test
    fun `lower case and surrounding whitespace are accepted`() {
        for (card in samples) {
            assertEquals(card, QrCard.parse(card.token.lowercase()))
            assertEquals(card, QrCard.parse(" \t${card.token}\r\n"))
        }
    }

    @Test
    fun `typed O, I and L are read as 0 and 1`() {
        // A body of zeros has a zero check character.
        val zeros = "KN" + "0".repeat(17)
        val card = QrCard.parse(zeros)!!
        assertEquals(card, QrCard.parse("KN" + "O".repeat(17)))
        assertEquals(card, QrCard.parse("kn" + "o".repeat(17)))

        val withOnes = Random(2).let { random -> generateSequence { QrCard.random(random) } }
            .first { '1' in it.token.drop(2) }
        for (lookalike in "IiLl") {
            assertEquals(withOnes, QrCard.parse("KN" + withOnes.token.drop(2).replace('1', lookalike)))
        }
    }

    @Test
    fun `every kind of card survives its text form`() {
        val cards = listOf(
            samples[0],
            LfCard.of(0, 24),
            LfCard.of(0xA1B2C3, 24),
            LfCard.of(0x00A1B2C3, 32),
            LfCard.of(0x0F00A1B2C3, 40),
            LfCard.of(0xFFFFFFFFFF, 40),
            HfCard.parse("04A1B2C3")!!,
            HfCard.parse("04A1B2C3D4E5F6")!!,
            HfCard.parse("E004010203040506")!!,
            HfCard.parse("0102030405060708090A")!!,
        )
        for (card in cards) assertEquals(card, CardId.parse(card.text), card.text)
    }

    @Test
    fun `text forms keep the width of the read`() {
        assertEquals("LF:000001", LfCard.of(1, 24).text)
        assertEquals("LF:00000001", LfCard.of(1, 32).text)
        assertEquals("LF:0000000001", LfCard.of(1, 40).text)
        assertEquals("HF:04A1B2C3", HfCard.parse("04a1b2c3")!!.text)
        assertTrue(samples[0].text.startsWith("QR:KN"))
    }

    @Test
    fun `invalid text throws`() {
        val token = samples[0].token
        val wrongCheck = token.dropLast(1) + alphabet.first { it != token.last() }
        val invalid = listOf(
            "", "QR", "LF", ":", "QR:", "LF:", "HF:", token, "XX:A1B2C3", "QR:$wrongCheck", "QR:hello",
            "LF:A1B2", "LF:A1B2C3D", "LF:A1B2C3D4E5F6", "LF:G1B2C3", "LF:-1B2C3", "LF:+1B2C3",
            "HF:A1B2C3", "HF:04A1B2C3D4", "HF:ZZZZZZZZ",
        )
        for (text in invalid) assertFailsWith<IllegalArgumentException>(text) { CardId.parse(text) }
    }

    @Test
    fun `impossible 125 kHz numbers are refused`() {
        for ((value, bits) in listOf(-1L to 24, (1L shl 24) to 24, (1L shl 32) to 32, (1L shl 40) to 40, 1L to 16, 1L to 64)) {
            assertFailsWith<IllegalArgumentException>("$value in $bits bits") { LfCard.of(value, bits) }
        }
    }

    // One card: 40 bits 0F00A1B2C3, lower 32 bits 00A1B2C3 = 10597059, lower 24 bits A1 = 161 and B2C3 = 45763.
    @Test
    fun `each reader format is read with the bits it gives`() {
        assertEquals(LfCard.of(0x0F00A1B2C3, 40), LfFormat.HEX_10.read("0F00A1B2C3"))
        assertEquals(LfCard.of(0x00A1B2C3, 32), LfFormat.HEX_8.read("00A1B2C3"))
        assertEquals(LfCard.of(0xA1B2C3, 24), LfFormat.HEX_6.read("a1b2c3"))
        assertEquals(LfCard.of(0xA1B2C3, 24), LfFormat.DECIMAL.read("0010597059"))
        assertEquals(LfCard.of(0xA1B2C3, 24), LfFormat.DECIMAL.read("10597059"))
        for (input in listOf("161,45763", "161 45763", "16145763", " 161,45763\r\n")) {
            assertEquals(LfCard.of(0xA1B2C3, 24), LfFormat.WIEGAND_26.read(input), input)
        }
    }

    // Another card: 40 bits 0F1AB2C3D4, lower 32 bits = 447923156, lower 24 bits 178 and 50132.
    @Test
    fun `all formats agree about one card`() {
        val full = LfFormat.HEX_10.read("0F1AB2C3D4")!!
        val reads = listOf(
            LfFormat.HEX_8.read("1AB2C3D4")!!,
            LfFormat.HEX_6.read("B2C3D4")!!,
            LfFormat.DECIMAL.read("0447923156")!!,
            LfFormat.WIEGAND_26.read("178,50132")!!,
        )
        assertEquals(LfCard.of(447923156, 32), LfFormat.DECIMAL.read("447923156"))
        for (read in reads) {
            assertTrue(full.couldBe(read), read.text)
            assertTrue(read.couldBe(full), read.text)
        }
    }

    @Test
    fun `decimal numbers claim 24 bits below 2 to the 24 and 32 bits from there`() {
        assertEquals(LfCard.of(0, 24), LfFormat.DECIMAL.read("0"))
        assertEquals(LfCard.of(0xFFFFFF, 24), LfFormat.DECIMAL.read("16777215"))
        assertEquals(LfCard.of(0x1000000, 32), LfFormat.DECIMAL.read("16777216"))
        assertEquals(LfCard.of(0xFFFFFFFF, 32), LfFormat.DECIMAL.read("4294967295"))
    }

    @Test
    fun `out of range and malformed reader input is rejected`() {
        val bad = mapOf(
            LfFormat.HEX_10 to listOf("0F00A1B2C", "0F00A1B2C3D", "0F00A1B2CG", ""),
            LfFormat.HEX_8 to listOf("A1B2C3", "0F00A1B2C3", "-0A1B2C3"),
            LfFormat.HEX_6 to listOf("A1B2", "00A1B2C3", "A1 B2C3"),
            LfFormat.DECIMAL to listOf("4294967296", "9999999999", "00000000001", "-1", "+1", "1.5", "A1", " "),
            LfFormat.WIEGAND_26 to listOf("256,00001", "001,65536", "999,99999", "16,45763", "161,4576", "161;45763", "161,,45763"),
        )
        for ((format, inputs) in bad) {
            for (input in inputs) assertNull(format.read(input), "$format $input")
        }
        assertEquals(LfCard.of(0xFFFFFF, 24), LfFormat.WIEGAND_26.read("255,65535"))
    }

    @Test
    fun `ambiguous input lists every format that fits`() {
        assertEquals(setOf(LfFormat.HEX_10, LfFormat.DECIMAL), LfFormat.possible("0010597059"))
        assertEquals(setOf(LfFormat.HEX_8, LfFormat.DECIMAL, LfFormat.WIEGAND_26), LfFormat.possible("16145763"))
        assertEquals(setOf(LfFormat.HEX_6, LfFormat.DECIMAL), LfFormat.possible("123456"))
        assertEquals(setOf(LfFormat.HEX_10), LfFormat.possible("0F00A1B2C3"))
        assertEquals(setOf(LfFormat.WIEGAND_26), LfFormat.possible("161,45763"))
        assertEquals(emptySet(), LfFormat.possible("hello"))
        assertEquals(emptySet(), LfFormat.possible(""))
    }

    @Test
    fun `keyboard input is a QR code whatever the reader format, otherwise a card number`() {
        val card = samples[0]
        for (format in LfFormat.entries + null) {
            assertEquals(card, readKeyboardInput(card.token.lowercase() + "\n", format))
        }
        assertEquals(LfCard.of(0xA1B2C3, 24), readKeyboardInput("0010597059\n", LfFormat.DECIMAL))
        assertEquals(LfCard.of(0x0010597059, 40), readKeyboardInput("0010597059", LfFormat.HEX_10))
        assertNull(readKeyboardInput("0010597059", null))
        assertNull(readKeyboardInput("hello", LfFormat.DECIMAL))
        assertNull(readKeyboardInput(card.token.dropLast(1), LfFormat.HEX_10))
    }

    @Test
    fun `125 kHz reads match on the bits both have`() {
        val full = LfCard.of(0x0F00A1B2C3, 40)
        assertNotEquals<CardId>(full, LfCard.of(0x00A1B2C3, 32))
        assertTrue(full.couldBe(LfCard.of(0xA1B2C3, 24)))
        assertFalse(full.couldBe(LfCard.of(0x0100A1B2C3, 40)))
        assertFalse(full.couldBe(LfCard.of(0x01A1B2C3, 32)))
        assertFalse(full.couldBe(LfCard.of(0xA1B2C4, 24)))
        assertFalse(full.couldBe(HfCard.parse("00A1B2C3")!!))
        assertFalse(HfCard.parse("00A1B2C3")!!.couldBe(full))
    }

    @Test
    fun `a random NFC UID is recognised`() {
        assertTrue(HfCard.parse("08A1B2C3")!!.changesEveryTap)
        assertTrue(HfCard.of(byteArrayOf(8, 1, 2, 3))!!.changesEveryTap)
        assertFalse(HfCard.parse("04A1B2C3")!!.changesEveryTap)
        assertFalse(HfCard.parse("80A1B2C3")!!.changesEveryTap)
        // Only 4-byte UIDs are random ones.
        assertFalse(HfCard.parse("08A1B2C3D4E5F6")!!.changesEveryTap)
    }

    @Test
    fun `an NFC UID is read from bytes`() {
        assertEquals("04A1FF00", HfCard.of(byteArrayOf(4, 0xA1.toByte(), -1, 0))!!.uid)
        assertNull(HfCard.of(byteArrayOf()))
        assertNull(HfCard.of(byteArrayOf(1, 2, 3)))
    }
}
