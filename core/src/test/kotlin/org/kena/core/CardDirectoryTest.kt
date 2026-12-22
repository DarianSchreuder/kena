package org.kena.core

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class CardDirectoryTest {
    private val qr = Random(3).let { random -> List(3) { QrCard.random(random) } }

    // Ann and Ben's chips share the lower 24 bits but differ above them.
    private val annChip = LfCard.of(0x0F00A1B2C3, 40)
    private val benChip = LfCard.of(0x0200A1B2C3, 40)
    private val shared24 = LfCard.of(0xA1B2C3, 24)

    private fun directory(vararg cards: LinkedCard) = CardDirectory(cards.toList())

    @Test
    fun `readers of every format find the same learner`() {
        val directory = directory(LinkedCard(annChip, ann), LinkedCard(LfCard.of(0x0100000009, 40), ben))
        val reads = listOf(
            LfFormat.HEX_10.read("0F00A1B2C3"),
            LfFormat.HEX_8.read("00A1B2C3"),
            LfFormat.HEX_6.read("A1B2C3"),
            LfFormat.DECIMAL.read("0010597059"),
            LfFormat.WIEGAND_26.read("161,45763"),
        )
        for (read in reads) assertEquals(ScanResult.Found(ann), directory.find(read!!), read.text)
    }

    @Test
    fun `a card linked from a short read is found by a long read`() {
        val directory = directory(LinkedCard(shared24, ann))
        assertEquals(ScanResult.Found(ann), directory.find(annChip))
    }

    @Test
    fun `a 24-bit clash is ambiguous and never a guess`() {
        val directory = directory(LinkedCard(annChip, ann), LinkedCard(benChip, ben))
        assertEquals(ScanResult.Ambiguous(setOf(ann, ben)), directory.find(shared24))
    }

    @Test
    fun `a full read settles a 24-bit clash`() {
        val directory = directory(LinkedCard(annChip, ann), LinkedCard(benChip, ben))
        assertEquals(ScanResult.Found(ann), directory.find(annChip))
        assertEquals(ScanResult.Found(ben), directory.find(benChip))
    }

    @Test
    fun `a full read is certain even beside a card linked from a short read`() {
        val directory = directory(LinkedCard(shared24, ann), LinkedCard(benChip, ben))
        assertEquals(ScanResult.Found(ben), directory.find(benChip))
    }

    @Test
    fun `an unknown card is unknown`() {
        val directory = directory(LinkedCard(annChip, ann), LinkedCard(qr[0], ann))
        assertEquals(ScanResult.Unknown, directory.find(qr[1]))
        assertEquals(ScanResult.Unknown, directory.find(LfCard.of(0x123456, 24)))
        assertEquals(ScanResult.Unknown, directory.find(benChip))
        assertEquals(ScanResult.Unknown, directory().find(annChip))
    }

    @Test
    fun `a blocked card is reported as blocked`() {
        val directory = directory(LinkedCard(qr[0], ann, active = false), LinkedCard(annChip, ann, active = false))
        assertEquals(ScanResult.Blocked(ann), directory.find(qr[0]))
        assertEquals(ScanResult.Blocked(ann), directory.find(annChip))
        assertEquals(ScanResult.Blocked(ann), directory.find(shared24))
    }

    @Test
    fun `a replaced card stays blocked and the new one works`() {
        val directory = directory(LinkedCard(qr[0], ann, active = false), LinkedCard(qr[1], ann))
        assertEquals(ScanResult.Blocked(ann), directory.find(qr[0]))
        assertEquals(ScanResult.Found(ann), directory.find(qr[1]))
    }

    @Test
    fun `a blocked card given to another learner finds the new owner`() {
        val directory = directory(LinkedCard(annChip, ann, active = false), LinkedCard(annChip, ben))
        assertEquals(ScanResult.Found(ben), directory.find(annChip))
    }

    @Test
    fun `a full read of a blocked card does not find the learner whose card looks alike`() {
        val directory = directory(LinkedCard(annChip, ann, active = false), LinkedCard(benChip, ben))
        assertEquals(ScanResult.Blocked(ann), directory.find(annChip))
    }

    /** The card in hand may be Ann's lost one, so a 24-bit read must not name Ben as if it were certain. */
    @Test
    fun `a short read that fits a blocked card and another learner's card is not a guess`() {
        val directory = directory(LinkedCard(annChip, ann, active = false), LinkedCard(benChip, ben))
        assertNotEquals<ScanResult>(ScanResult.Found(ben), directory.find(shared24))
    }

    @Test
    fun `a learner can have several cards`() {
        val hf = HfCard.parse("04A1B2C3")!!
        val directory = directory(LinkedCard(qr[0], ann), LinkedCard(annChip, ann), LinkedCard(hf, ann))
        for (card in listOf(qr[0], annChip, shared24, hf)) assertEquals(ScanResult.Found(ann), directory.find(card))
    }

    @Test
    fun `two cards of one learner that look alike are not ambiguous`() {
        val directory = directory(LinkedCard(annChip, ann), LinkedCard(benChip, ann))
        assertEquals(ScanResult.Found(ann), directory.find(shared24))
    }

    @Test
    fun `a new card may be linked`() {
        val directory = directory(LinkedCard(annChip, ann))
        assertEquals(LinkCheck.Allowed, directory.checkLink(qr[0], ben))
        assertEquals(LinkCheck.Allowed, directory.checkLink(LfCard.of(0x123456, 40), ben))
    }

    @Test
    fun `linking the same card again says it is already linked`() {
        val directory = directory(LinkedCard(annChip, ann), LinkedCard(qr[0], ann))
        assertEquals(LinkCheck.AlreadyLinked, directory.checkLink(annChip, ann))
        assertEquals(LinkCheck.AlreadyLinked, directory.checkLink(qr[0], ann))
    }

    @Test
    fun `another learner's card is refused`() {
        val directory = directory(LinkedCard(annChip, ann), LinkedCard(qr[0], ann))
        assertEquals(LinkCheck.Taken(ann), directory.checkLink(annChip, ben))
        assertEquals(LinkCheck.Taken(ann), directory.checkLink(qr[0], ben))
    }

    @Test
    fun `a short read that fits another learner's card gets a warning`() {
        val directory = directory(LinkedCard(annChip, ann))
        assertEquals(LinkCheck.LooksLike(setOf(ann)), directory.checkLink(shared24, ben))
    }

    /** Ben's chip and Ann's are one and the same to a 24 or 32-bit reader, though their 40 bits differ. */
    @Test
    fun `a full read that short readers cannot tell from another learner's card gets a warning`() {
        val directory = directory(LinkedCard(annChip, ann))
        assertEquals(LinkCheck.LooksLike(setOf(ann)), directory.checkLink(benChip, ben))
    }

    @Test
    fun `a learner's own look-alike cards get no warning`() {
        val directory = directory(LinkedCard(annChip, ann))
        assertEquals(LinkCheck.Allowed, directory.checkLink(benChip, ann))
        assertEquals(LinkCheck.Allowed, directory.checkLink(shared24, ann))
    }

    @Test
    fun `the warning names every learner who looks alike`() {
        val directory = directory(LinkedCard(annChip, ann), LinkedCard(benChip, ben))
        assertEquals(LinkCheck.LooksLike(setOf(ann, ben)), directory.checkLink(shared24, cat))
    }

    @Test
    fun `a blocked card may be linked again`() {
        val directory = directory(LinkedCard(annChip, ann, active = false))
        assertEquals(LinkCheck.Allowed, directory.checkLink(annChip, ben))
        assertEquals(LinkCheck.Allowed, directory.checkLink(benChip, ben))
    }

    @Test
    fun `a chip with a random UID cannot be linked`() {
        val random = HfCard.parse("08A1B2C3")!!
        assertEquals(LinkCheck.Unusable, directory().checkLink(random, ann))
        assertEquals(LinkCheck.Unusable, directory(LinkedCard(random, ann)).checkLink(random, ann))
    }
}
