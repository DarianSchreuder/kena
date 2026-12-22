package org.kena.app.scan

/** Types into a [WedgeReader] the way a reader or a person would, and remembers what came out. */
internal class Typist(val wedge: WedgeReader = WedgeReader(), var time: Long = 1000) {
    val reads = mutableListOf<WedgeReader.Read>()
    val consumed = mutableListOf<Boolean>()

    fun type(text: String, device: Int = 1, gap: Long = 5, inTextBox: Boolean = false) = apply {
        for (char in text) {
            time += gap
            val step = wedge.type(device, "reader $device", char, time, inTextBox)
            consumed += step.consume
            reads += step.reads
        }
    }

    /** Presses Enter and says whether it was taken. */
    fun enter(device: Int = 1, gap: Long = 5, inTextBox: Boolean = false): Boolean {
        time += gap
        val step = wedge.end(device, time, inTextBox)
        reads += step.reads
        return step.consume
    }

    fun wait(millis: Long) = apply {
        time += millis
        reads += wedge.expire(time)
    }

    val texts get() = reads.map { it.text }
}
