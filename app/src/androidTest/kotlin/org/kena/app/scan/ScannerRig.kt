package org.kena.app.scan

import android.nfc.NfcAdapter
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.launch
import org.kena.core.CardId
import org.kena.core.LfFormat

internal const val READER = "1111:2222 Made-up reader"
internal const val READER_ID = 5

/** A scanner with a made-up reader plugged in. Make it on the main thread. */
internal class ScannerRig(activity: ComponentActivity, nfc: NfcAdapter? = null) {
    val saved = mutableMapOf<String, LfFormat>()
    private val formats = object : ReaderFormats {
        override suspend fun get(reader: String) = saved[reader]
        override suspend fun save(reader: String, format: LfFormat) {
            saved[reader] = format
        }
    }
    val scanner = AndroidCardScanner(
        activity, formats, activity.lifecycleScope, SystemClock::uptimeMillis, nfc,
        deviceOf = { ReaderDevice(READER) },
    )
    val cards = CopyOnWriteArrayList<CardId>()
    val problems = CopyOnWriteArrayList<ScanProblem>()

    init {
        activity.lifecycleScope.launch { scanner.cards.collect { cards += it } }
        activity.lifecycleScope.launch { scanner.problems.collect { problems += it } }
    }

    /** Sends the events and says, for each one, whether the scanner took it. */
    fun send(events: List<KeyEvent>) = events.map(scanner::onKeyEvent)

    /** What a reader would send: [text] with Shift as needed, then Enter. */
    fun scan(text: String) = send(keys(text + "\n"))
}

/** The events Android makes for [text], as if a plugged-in keyboard had typed it with [gap] ms between keys. */
internal fun keys(text: String, deviceId: Int = READER_ID, gap: Long = 5): List<KeyEvent> {
    var time = SystemClock.uptimeMillis()
    return KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()).map {
        if (it.action == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(it.keyCode)) time += gap
        event(it.keyCode, it.action, time, it.metaState, deviceId)
    }
}

internal fun event(
    code: Int,
    action: Int = KeyEvent.ACTION_DOWN,
    time: Long = SystemClock.uptimeMillis(),
    meta: Int = 0,
    deviceId: Int = READER_ID,
    flags: Int = 0,
    repeat: Int = 0,
) = KeyEvent(time, time, action, code, repeat, meta, deviceId, 0, flags, InputDevice.SOURCE_KEYBOARD)

/** Press and release. */
internal fun press(code: Int, deviceId: Int = READER_ID, meta: Int = 0, flags: Int = 0) = listOf(
    event(code, deviceId = deviceId, meta = meta, flags = flags),
    event(code, KeyEvent.ACTION_UP, deviceId = deviceId, meta = meta, flags = flags),
)
