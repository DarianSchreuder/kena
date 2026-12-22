package org.kena.app.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.kena.core.HfCard
import org.kena.core.LfCard
import org.kena.core.LfFormat
import org.kena.core.MadeUpSchool
import org.kena.core.QrCard

class CardRulesTest {
    private val qr = MadeUpSchool.cards.map { it.card }.filterIsInstance<QrCard>().first()
    private val unreadable = Reading.Problem(ScanProblem.Unreadable)

    private fun keys(text: String, format: LfFormat?, terminated: Boolean = true) =
        readingOfKeys(WedgeReader.Read(1, "1111:2222 Made-up reader", text, terminated), format)

    @Test
    fun `every reader format typed with Enter gives its card`() {
        val outputs = listOf(
            Triple(LfFormat.HEX_10, "0F00A1B2C3", LfCard.of(0x0F00A1B2C3, 40)),
            Triple(LfFormat.HEX_10, "0f00a1b2c3", LfCard.of(0x0F00A1B2C3, 40)),
            Triple(LfFormat.HEX_8, "00A1B2C3", LfCard.of(0x00A1B2C3, 32)),
            Triple(LfFormat.HEX_6, "a1b2c3", LfCard.of(0xA1B2C3, 24)),
            Triple(LfFormat.DECIMAL, "0010597059", LfCard.of(0xA1B2C3, 24)),
            Triple(LfFormat.DECIMAL, "  0447923156 ", LfCard.of(447923156, 32)),
            Triple(LfFormat.WIEGAND_26, "161,45763", LfCard.of(0xA1B2C3, 24)),
            Triple(LfFormat.WIEGAND_26, "161 45763 ", LfCard.of(0xA1B2C3, 24)),
            Triple(LfFormat.WIEGAND_26, "16145763", LfCard.of(0xA1B2C3, 24)),
        )
        for ((format, text, card) in outputs) {
            val typist = Typist()
            typist.type(text)
            typist.enter()
            assertEquals(Reading.Card(card), readingOfKeys(typist.reads.single(), format), "$format $text")
        }
    }

    @Test
    fun `a QR code needs no setup and no Enter`() {
        for (format in LfFormat.entries + null) {
            assertEquals(Reading.Card(qr), keys(qr.token, format))
            assertEquals(Reading.Card(qr), keys(" ${qr.token.lowercase()} ", format, terminated = false))
        }
    }

    @Test
    fun `a card number without a saved format asks for the reader to be set up`() {
        assertEquals(
            Reading.Problem(ScanProblem.ReaderNotSetUp("1111:2222 Made-up reader")),
            keys("0010597059", null),
        )
    }

    @Test
    fun `half reads and rubbish are unreadable, never another card`() {
        assertEquals(unreadable, keys(qr.token.dropLast(3), null))
        assertEquals(unreadable, keys("0F00A1B", LfFormat.HEX_10))
        assertEquals(unreadable, keys("hello there", null))
        assertEquals(unreadable, keys("7".repeat(65), LfFormat.DECIMAL))
        // Cut short, this would be a valid and different decimal number.
        assertEquals(unreadable, keys("00105970", LfFormat.DECIMAL, terminated = false))
    }

    @Test
    fun `NFC numbers that change every tap or have an unknown length are unreadable`() {
        assertEquals(Reading.Card(HfCard.parse("04A1B2C3")!!), readingOfNfc(byteArrayOf(4, -95, -78, -61)))
        assertEquals(unreadable, readingOfNfc(byteArrayOf(8, 1, 2, 3)))
        assertEquals(unreadable, readingOfNfc(byteArrayOf(1, 2, 3)))
        assertEquals(unreadable, readingOfNfc(byteArrayOf()))
    }

    @Test
    fun `the camera sends Kena codes every time and complains about others only now and then`() {
        var now = 0L
        val filter = QrCameraFilter { now }
        assertEquals(Reading.Card(qr), filter.read(qr.token))
        assertEquals(unreadable, filter.read("https://example.org"))
        for (frame in 1..100) {
            now = frame * 30L
            assertNull(filter.read("https://example.org"))
        }
        assertEquals(Reading.Card(qr), filter.read(qr.token), "quiet about others, not about cards")
        now = QrCameraFilter.QUIET_MILLIS
        assertEquals(unreadable, filter.read(qr.token.dropLast(1)))
    }

    @Test
    fun `raw QR text is passed on once each`() {
        val seen = mutableListOf<String>()
        val once = eachOnce { seen += it }
        for (text in listOf("pair-a", "pair-a", "pair-b", "pair-a", "pair-b")) once(text)
        assertEquals(listOf("pair-a", "pair-b"), seen)
    }
}
