package org.kena.app.scan

import android.view.KeyCharacterMap
import android.view.KeyEvent

/** A keyboard-type device. [name] is the same for every unit of one model, however often it is plugged in. */
internal data class ReaderDevice(val name: String, val isVirtual: Boolean = false)

internal fun readerDevice(event: KeyEvent): ReaderDevice {
    val device = event.device ?: return ReaderDevice("Unknown reader")
    val name = "%04x:%04x %s".format(device.vendorId, device.productId, device.name)
    return ReaderDevice(name, device.isVirtual)
}

/** Hands Android key events to [WedgeReader], leaving the phone's own keys alone. */
internal class KeyboardReaders(
    private val deviceOf: (KeyEvent) -> ReaderDevice,
    private val isTyping: () -> Boolean,
    private val onRead: (WedgeReader.Read) -> Unit,
) {
    private val wedge = WedgeReader()

    /** Keys whose press was taken, so that the release is taken too. Buttons click on release. */
    private val taken = mutableSetOf<Pair<Int, Int>>()

    val isWaiting get() = !wedge.isEmpty

    fun onKeyEvent(event: KeyEvent): Boolean {
        val key = event.deviceId to event.keyCode
        if (event.action == KeyEvent.ACTION_UP) return taken.remove(key)
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount > 0) return key in taken
        taken -= key
        if (event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD || event.flags and KeyEvent.FLAG_SOFT_KEYBOARD != 0 ||
            event.isSystem
        ) {
            return false
        }
        val device = deviceOf(event)
        if (device.isVirtual) return false
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
            wedge.drop(event.deviceId)
            return false
        }
        val step = if (event.keyCode in TERMINATORS) {
            wedge.end(event.deviceId, event.eventTime, isTyping())
        } else {
            val char = charOf(event) ?: return false
            wedge.type(event.deviceId, device.name, char, event.eventTime, isTyping())
        }
        step.reads.forEach(onRead)
        if (step.consume) taken += key
        return step.consume
    }

    fun expire(now: Long) = wedge.expire(now).forEach(onRead)

    private fun charOf(event: KeyEvent): Char? {
        // Readers may type on the number pad with Num Lock off, when Android gives no character.
        if (event.keyCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) {
            return '0' + (event.keyCode - KeyEvent.KEYCODE_NUMPAD_0)
        }
        val code = event.unicodeChar
        if (code == 0 || code and KeyCharacterMap.COMBINING_ACCENT != 0 || code > Char.MAX_VALUE.code) return null
        return code.toChar().takeUnless { it.isISOControl() }
    }

    private companion object {
        val TERMINATORS = setOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_TAB)
    }
}
