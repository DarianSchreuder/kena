package org.kena.app.scan

import org.kena.core.CardId
import org.kena.core.HfCard
import org.kena.core.LfFormat
import org.kena.core.QrCard
import org.kena.core.readKeyboardInput

/** What one read from a card reader, camera or NFC means. */
internal sealed interface Reading {
    data class Card(val card: CardId) : Reading
    data class Problem(val problem: ScanProblem) : Reading
}

private val unreadable = Reading.Problem(ScanProblem.Unreadable)

/**
 * A keyboard reader's burst. Without Enter only a QR code is safe to accept, because its check character
 * shows that it is whole; a card number cut short would look like another card.
 */
internal fun readingOfKeys(read: WedgeReader.Read, format: LfFormat?): Reading {
    QrCard.parse(read.text)?.let { return Reading.Card(it) }
    if (!read.terminated || LfFormat.possible(read.text).isEmpty()) return unreadable
    if (format == null) return Reading.Problem(ScanProblem.ReaderNotSetUp(read.reader))
    return readKeyboardInput(read.text, format)?.let(Reading::Card) ?: unreadable
}

/** Phones and some secure cards give a new number on every tap, which could never be matched to a learner. */
internal fun readingOfNfc(uid: ByteArray): Reading =
    HfCard.of(uid)?.takeUnless { it.changesEveryTap }?.let(Reading::Card) ?: unreadable

/** The camera sees the same code many times a second, so other people's QR codes are only reported now and then. */
internal class QrCameraFilter(private val clock: () -> Long) {
    private var reported: Long? = null

    /** Null means there is nothing to say. */
    fun read(text: String): Reading? {
        QrCard.parse(text)?.let { return Reading.Card(it) }
        val now = clock()
        if (reported?.let { now - it < QUIET_MILLIS } == true) return null
        reported = now
        return unreadable
    }

    companion object {
        const val QUIET_MILLIS = 4000L
    }
}

/** Passes on each different text once, however long the camera looks at it. */
internal fun eachOnce(onText: (String) -> Unit): (String) -> Unit {
    val given = mutableSetOf<String>()
    return { text -> if (given.add(text)) onText(text) }
}
