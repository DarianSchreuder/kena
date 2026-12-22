package org.kena.app.scan

import org.kena.core.LfFormat
import org.kena.core.QrCard

/**
 * Turns the keys of keyboard-type readers into reads. A reader types a whole number in a burst and ends it
 * with Enter or Tab; a person does not type that fast. Each device has its own buffer, so two readers cannot mix.
 *
 * Outside a text box every typed character is kept from the screen. Inside one, characters always reach the box,
 * because the first key arrives before the speed is known: a scan made there also leaves its text in the box.
 * Only the Enter after a very fast burst that looks like a card is taken away.
 *
 * Times are in milliseconds from any clock that does not jump.
 */
internal class WedgeReader {
    /** One burst of typing. [terminated] is false when it stopped without Enter or Tab. */
    data class Read(val device: Int, val reader: String, val text: String, val terminated: Boolean)

    /** [consume] means the key belongs to a reader and must not reach the screen. */
    data class Step(val consume: Boolean, val reads: List<Read> = emptyList())

    private class Buffer(val reader: String) {
        val text = StringBuilder()
        var last = 0L
        var slowestGap = 0L
        var inTextBox = false
    }

    private val buffers = mutableMapOf<Int, Buffer>()

    /** When each device last finished a read, so that a second terminator is swallowed too. */
    private val finished = mutableMapOf<Int, Long>()

    val isEmpty get() = buffers.isEmpty()

    fun type(device: Int, reader: String, char: Char, time: Long, inTextBox: Boolean): Step {
        val reads = listOfNotNull(dropStale(device, time))
        val buffer = buffers.getOrPut(device) { Buffer(reader) }
        // A space on its own may be someone pressing a button from a keyboard.
        val consume = !inTextBox && !(buffer.text.isEmpty() && char == ' ')
        if (buffer.text.isNotEmpty()) buffer.slowestGap = maxOf(buffer.slowestGap, time - buffer.last)
        // One more than the limit is kept, which no card format accepts.
        if (buffer.text.length <= MAX_LENGTH) buffer.text.append(char)
        buffer.last = time
        buffer.inTextBox = inTextBox
        finished -= device
        return Step(consume, reads)
    }

    /** Enter, numpad Enter or Tab. */
    fun end(device: Int, time: Long, inTextBox: Boolean): Step {
        val reads = listOfNotNull(dropStale(device, time))
        val buffer = buffers.remove(device)
        if (buffer == null) {
            val second = finished[device]?.let { time - it <= GAP_MILLIS } == true
            return Step(second, reads)
        }
        val text = buffer.text.toString()
        val isScan = if (inTextBox) looksScanned(buffer, text) else text.trim().length >= MIN_LENGTH
        if (!isScan) return Step(false, reads)
        finished[device] = time
        return Step(true, reads + Read(device, buffer.reader, text, terminated = true))
    }

    /** Gives up on bursts that stopped: a reader without Enter, one unplugged midway, or someone typing. */
    fun expire(now: Long): List<Read> = buffers.keys.toList().mapNotNull { dropStale(it, now) }

    /** A shortcut or similar was pressed, so this is not a reader's burst. */
    fun drop(device: Int) {
        buffers -= device
    }

    private fun dropStale(device: Int, now: Long): Read? {
        val buffer = buffers[device] ?: return null
        if (now - buffer.last <= GAP_MILLIS) return null
        buffers -= device
        val text = buffer.text.toString()
        val worthReporting = when {
            text.trim().length < MIN_LENGTH -> false
            buffer.inTextBox -> QrCard.parse(text) != null
            else -> true
        }
        return if (worthReporting) Read(device, buffer.reader, text, terminated = false) else null
    }

    private fun looksScanned(buffer: Buffer, text: String) =
        text.trim().length >= MIN_LENGTH_IN_TEXT_BOX && buffer.slowestGap < GAP_IN_TEXT_BOX_MILLIS &&
            (QrCard.parse(text) != null || LfFormat.possible(text).isNotEmpty())

    companion object {
        const val GAP_MILLIS = 100L
        const val GAP_IN_TEXT_BOX_MILLIS = 50L
        const val MIN_LENGTH = 4
        const val MIN_LENGTH_IN_TEXT_BOX = 6
        const val MAX_LENGTH = 64
    }
}
