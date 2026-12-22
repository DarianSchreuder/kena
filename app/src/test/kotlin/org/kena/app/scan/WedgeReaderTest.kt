package org.kena.app.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.kena.core.MadeUpSchool
import org.kena.core.QrCard

class WedgeReaderTest {
    private val qr = MadeUpSchool.cards.map { it.card }.filterIsInstance<QrCard>().first().token
    private val typist = Typist()

    @Test
    fun `a burst ending in Enter is one read and every key of it is taken`() {
        typist.type("0010597059")
        assertTrue(typist.enter())
        assertEquals(listOf(WedgeReader.Read(1, "reader 1", "0010597059", terminated = true)), typist.reads)
        assertTrue(typist.consumed.all { it })
        assertTrue(typist.wedge.isEmpty)
    }

    @Test
    fun `lower and upper case and whitespace around the number are kept for the card rules`() {
        for (text in listOf(qr, qr.lowercase(), " 0f00a1b2c3 ", "161 45763", "161,45763 ")) {
            typist.reads.clear()
            typist.type(text)
            assertTrue(typist.enter())
            assertEquals(listOf(text), typist.texts)
        }
    }

    @Test
    fun `a leading space is collected but not kept from the screen`() {
        typist.type(" 123456")
        assertFalse(typist.consumed.first())
        assertTrue(typist.consumed.drop(1).all { it })
    }

    @Test
    fun `slow human typing makes no read and leaves Enter alone`() {
        for (gap in listOf(101L, 180L, 600L)) {
            typist.type("0010597059", gap = gap)
            assertFalse(typist.enter(gap = gap))
            assertFalse(typist.enter(gap = 5), "a second Enter after typing is not a reader's either")
        }
        assertEquals(emptyList(), typist.reads)
    }

    @Test
    fun `a pause in the middle drops what came before`() {
        typist.type("99999").type("0010597059", gap = 5)
        typist.reads.clear()
        typist.time += 200
        typist.type("123456")
        assertTrue(typist.enter())
        // The abandoned burst is reported, then the new one stands alone.
        assertEquals(listOf("999990010597059" to false, "123456" to true), typist.reads.map { it.text to it.terminated })
    }

    @Test
    fun `short input is not a scan, so keyboard Enter still works`() {
        typist.type("123")
        assertFalse(typist.enter())
        typist.type("ab").wait(1000)
        assertEquals(emptyList(), typist.reads)
        assertFalse(typist.enter())
    }

    @Test
    fun `a reader without Enter, or unplugged midway, is given up after a pause`() {
        typist.type("00105").wait(400)
        assertEquals(listOf(WedgeReader.Read(1, "reader 1", "00105", terminated = false)), typist.reads)
        assertTrue(typist.wedge.isEmpty)
        // Plugged in again as another device: nothing of the old half remains.
        typist.reads.clear()
        typist.type("0010597059", device = 7)
        assertTrue(typist.enter(device = 7))
        assertEquals(listOf("0010597059"), typist.texts)
    }

    @Test
    fun `nothing expires while a reader is still typing`() {
        typist.type("0010").wait(WedgeReader.GAP_MILLIS)
        assertEquals(emptyList(), typist.reads)
        assertFalse(typist.wedge.isEmpty)
    }

    @Test
    fun `two readers typing at once do not mix`() {
        val first = "0010597059"
        val second = "0F00A1B2C3"
        for (i in first.indices) {
            typist.type(first[i].toString(), device = 1, gap = 2)
            typist.type(second[i].toString(), device = 2, gap = 2)
        }
        assertTrue(typist.enter(device = 2))
        assertTrue(typist.enter(device = 1))
        assertEquals(listOf(2 to second, 1 to first), typist.reads.map { it.device to it.text })
    }

    @Test
    fun `overlong garbage is cut off and its Enter is still taken`() {
        typist.type("7".repeat(5000))
        assertTrue(typist.enter())
        assertEquals(WedgeReader.MAX_LENGTH + 1, typist.texts.single().length)
        assertTrue(typist.consumed.all { it })
    }

    @Test
    fun `a second terminator right after a read is taken too`() {
        typist.type("123456")
        assertTrue(typist.enter())
        assertTrue(typist.enter())
        assertFalse(typist.enter(gap = 500))
        assertEquals(1, typist.reads.size)
    }

    @Test
    fun `in a text box characters always reach the box`() {
        typist.type("0010597059", inTextBox = true)
        assertTrue(typist.consumed.none { it })
        assertTrue(typist.enter(inTextBox = true), "but the Enter of a reader does not")
        assertEquals(listOf("0010597059"), typist.texts)
    }

    @Test
    fun `in a text box only a very fast burst that looks like a card is a scan`() {
        // Quick typing: fast enough for a burst, too slow to be believed.
        typist.type("123456", gap = 60, inTextBox = true)
        assertFalse(typist.enter(gap = 60, inTextBox = true))
        // Too short, and words.
        typist.wait(500).type("12345", inTextBox = true)
        assertFalse(typist.enter(inTextBox = true))
        typist.wait(500).type("Acacia Amber", inTextBox = true)
        assertFalse(typist.enter(inTextBox = true))
        assertEquals(emptyList(), typist.reads)
    }

    @Test
    fun `in a text box an unfinished burst is silent unless it is a whole QR code`() {
        typist.type("0010597059", inTextBox = true).wait(500)
        assertEquals(emptyList(), typist.reads)
        typist.type(qr, inTextBox = true).wait(500)
        assertEquals(listOf(qr), typist.texts)
    }

    @Test
    fun `dropping a device forgets its half burst`() {
        typist.type("12345")
        typist.wedge.drop(1)
        assertFalse(typist.enter())
        assertEquals(emptyList(), typist.reads)
    }
}
