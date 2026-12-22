package org.kena.app.scan

import org.kena.core.LfFormat
import org.kena.core.QrCard

/** What the reader setup wizard knows so far. Each change returns a new state; nothing is saved here. */
internal data class ReaderSetupState(
    val reader: String? = null,
    /** Different numbers read so far. */
    val reads: List<String> = emptyList(),
    /** Formats that fit every number read so far. */
    val options: Set<LfFormat> = emptySet(),
    val chosen: LfFormat? = null,
    val isQrScanner: Boolean = false,
    val note: Note? = null,
) {
    enum class Note { NOT_A_CARD, OTHER_READER, SAME_CARD, CARDS_DISAGREE, NO_ENTER }

    /** The user may pick by comparing with the printed number once more cards are unlikely to settle it. */
    val mustChoose get() = options.size > 1 && reads.size >= CARDS_BEFORE_CHOOSING

    /** What Save would store. Null while several formats are possible and the user has not picked one. */
    val toSave get() = chosen ?: options.singleOrNull()

    fun read(read: WedgeReader.Read): ReaderSetupState {
        if (QrCard.parse(read.text) != null) return ReaderSetupState(reader = read.reader, isQrScanner = true)
        if (!read.terminated) return copy(note = Note.NO_ENTER)
        val text = read.text.trim()
        val fits = LfFormat.possible(text)
        if (fits.isEmpty()) return copy(note = Note.NOT_A_CARD)
        if (isQrScanner) return ReaderSetupState().read(read)
        if (reader != null && reader != read.reader) return copy(note = Note.OTHER_READER)
        if (reads.any { it.equals(text, ignoreCase = true) }) return copy(note = Note.SAME_CARD)
        val left = if (reads.isEmpty()) fits else options intersect fits
        if (left.isEmpty()) return ReaderSetupState(note = Note.CARDS_DISAGREE)
        return ReaderSetupState(read.reader, reads + text, left)
    }

    fun choose(format: LfFormat) = if (mustChoose && format in options) copy(chosen = format) else this

    companion object {
        const val CARDS_BEFORE_CHOOSING = 3
    }
}

/** The number as printed on many cards: ten digits, then the shorter form with a comma. */
internal fun printedNumbers(format: LfFormat, read: String): String {
    val value = checkNotNull(format.read(read)).value
    return "%010d or %03d,%05d".format(value and 0xFFFFFFFF, value shr 16 and 0xFF, value and 0xFFFF)
}
