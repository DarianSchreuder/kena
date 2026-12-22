package org.kena.app.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.kena.core.LfFormat
import org.kena.core.MadeUpSchool
import org.kena.core.QrCard

class ReaderSetupStateTest {
    private fun ReaderSetupState.tap(text: String, reader: String = "A", terminated: Boolean = true) =
        read(WedgeReader.Read(1, reader, text, terminated))

    private val start = ReaderSetupState()

    @Test
    fun `a number that fits one format can be saved at once`() {
        val cases = mapOf(
            "0F00A1B2C3" to LfFormat.HEX_10,
            "00A1B2C3" to LfFormat.HEX_8,
            "A1B2C3" to LfFormat.HEX_6,
            "1234567" to LfFormat.DECIMAL,
            "161,45763" to LfFormat.WIEGAND_26,
        )
        for ((text, format) in cases) assertEquals(format, start.tap(text).toSave, text)
    }

    @Test
    fun `more cards narrow the choice down`() {
        var state = start.tap("0010597059")
        assertEquals(setOf(LfFormat.HEX_10, LfFormat.DECIMAL), state.options)
        assertNull(state.toSave)
        state = state.tap("0F1AB2C3D4")
        assertEquals(LfFormat.HEX_10, state.toSave)
    }

    @Test
    fun `while ambiguous nothing can be saved or chosen until three different cards`() {
        var state = start.tap("0010597059").choose(LfFormat.DECIMAL)
        assertNull(state.toSave)
        state = state.tap("0447923156").choose(LfFormat.DECIMAL)
        assertNull(state.toSave)
        state = state.tap("0000123456")
        assertTrue(state.mustChoose)
        assertNull(state.toSave, "offering a choice does not make one")
        assertEquals(LfFormat.DECIMAL, state.choose(LfFormat.DECIMAL).toSave)
        assertNull(state.choose(LfFormat.HEX_6).toSave, "not one of the options")
    }

    @Test
    fun `another card after choosing asks again`() {
        val chosen = start.tap("0010597059").tap("0447923156").tap("0000123456").choose(LfFormat.DECIMAL)
        assertNull(chosen.tap("0000654321").toSave)
    }

    @Test
    fun `the same card again does not count`() {
        val state = start.tap("00a1b2c9").tap("00A1B2C9").tap("00A1B2C9")
        assertEquals(1, state.reads.size)
        assertEquals(ReaderSetupState.Note.SAME_CARD, state.note)
    }

    @Test
    fun `a QR scanner needs no format`() {
        val qr = MadeUpSchool.cards.map { it.card }.filterIsInstance<QrCard>().first().token
        for (terminated in listOf(true, false)) {
            val state = start.tap(qr, terminated = terminated)
            assertTrue(state.isQrScanner)
            assertNull(state.toSave)
        }
        // A scanner that reads cards too goes on to the cards.
        assertFalse(start.tap(qr).tap("A1B2C3").isQrScanner)
    }

    @Test
    fun `rubbish, another reader and a reader without Enter are explained and change nothing`() {
        val state = start.tap("0010597059")
        for ((other, note) in listOf(
            state.tap("hello") to ReaderSetupState.Note.NOT_A_CARD,
            state.tap("0447923156", reader = "B") to ReaderSetupState.Note.OTHER_READER,
            state.tap("0447923156", terminated = false) to ReaderSetupState.Note.NO_ENTER,
        )) {
            assertEquals(state.copy(note = note), other)
        }
    }

    @Test
    fun `cards that cannot come from one format start over`() {
        val state = start.tap("A1B2C3").tap("0F00A1B2C3")
        assertEquals(ReaderSetupState(note = ReaderSetupState.Note.CARDS_DISAGREE), state)
    }

    @Test
    fun `each option is shown as the numbers printed on a card`() {
        assertEquals("0010597059 or 161,45763", printedNumbers(LfFormat.DECIMAL, "0010597059"))
        assertEquals("0010597059 or 161,45763", printedNumbers(LfFormat.WIEGAND_26, "16145763"))
        assertEquals("0274296921 or 089,28761", printedNumbers(LfFormat.HEX_10, "0010597059"))
    }
}
