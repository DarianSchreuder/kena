package org.kena.app.scan

import android.media.AudioManager
import android.media.ToneGenerator
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.kena.core.CardId

/**
 * @param scope must run on the main thread.
 * @param clock milliseconds on the same clock as [KeyEvent.getEventTime].
 */
class AndroidCardScanner internal constructor(
    private val activity: ComponentActivity,
    private val formats: ReaderFormats,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val nfc: NfcAdapter?,
    deviceOf: (KeyEvent) -> ReaderDevice,
) : CardScanner {
    constructor(
        activity: ComponentActivity,
        formats: ReaderFormats,
        scope: CoroutineScope = activity.lifecycleScope,
        clock: () -> Long = SystemClock::uptimeMillis,
    ) : this(activity, formats, scope, clock, NfcAdapter.getDefaultAdapter(activity), ::readerDevice)

    private val output = ScanOutput(clock)
    override val cards: Flow<CardId> = output.cards
    override val problems: Flow<ScanProblem> = output.problems
    override val hasNfc = nfc != null

    /** Set while the setup wizard is on screen. It then takes the reader's input, and no card is sent. */
    private var setup by mutableStateOf<ReaderSetupState?>(null)

    /** Looking up a reader's format takes a moment, so reads wait here to stay in order. */
    private val reads = Channel<WedgeReader.Read>(Channel.UNLIMITED)
    private var idle: Job? = null
    private val keyboards = KeyboardReaders(
        deviceOf,
        isTyping = { activity.currentFocus?.onCheckIsTextEditor() == true },
        onRead = { reads.trySend(it) },
    )

    init {
        scope.launch { for (read in reads) handle(read) }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val taken = keyboards.onKeyEvent(event)
        idle?.cancel()
        if (keyboards.isWaiting) {
            idle = scope.launch {
                delay(IDLE_MILLIS)
                keyboards.expire(clock())
            }
        }
        return taken
    }

    private suspend fun handle(read: WedgeReader.Read) {
        setup?.let {
            setup = it.read(read)
            return
        }
        val reading = readingOfKeys(read, formats.get(read.reader))
        send("reader:${read.device}", reading)
    }

    /** True if a card was sent on. */
    private fun send(source: String, reading: Reading): Boolean {
        if (setup != null) return false
        return when (reading) {
            is Reading.Card -> output.card(source, reading.card)
            is Reading.Problem -> {
                output.problem(reading.problem)
                false
            }
        }
    }

    private fun cameraProblem(message: String) = output.problem(ScanProblem.CameraUnavailable(message))

    override fun resume() {
        try {
            nfc?.enableReaderMode(activity, ::onTag, NFC_FLAGS, null)
        } catch (e: RuntimeException) {
            // NFC service not running. The camera and keyboard readers still work.
        }
    }

    override fun pause() {
        try {
            nfc?.disableReaderMode(activity)
        } catch (e: RuntimeException) {
            // As above: there is nothing to turn off.
        }
    }

    /** Called on an NFC thread. */
    private fun onTag(tag: Tag) {
        val reading = readingOfNfc(tag.id ?: return)
        scope.launch { if (send("nfc", reading)) confirm() }
    }

    /** A buzz and a beep for cards that make no sound of their own. Neither needs a permission. */
    private fun confirm() {
        activity.window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        try {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            scope.launch {
                delay(300)
                tone.release()
            }
        } catch (e: RuntimeException) {
            // No free audio channel; the buzz is enough.
        }
    }

    @Composable
    override fun CameraPreview(modifier: Modifier) {
        val filter = remember { QrCameraFilter(clock) }
        QrCamera(activity, modifier, ::cameraProblem) { text ->
            filter.read(text)?.let { if (send("camera", it)) confirm() }
        }
    }

    @Composable
    override fun QrTextCamera(modifier: Modifier, onText: (String) -> Unit) {
        val latest by rememberUpdatedState(onText)
        val once = remember { eachOnce { latest(it) } }
        QrCamera(activity, modifier, ::cameraProblem, once)
    }

    @Composable
    override fun PhotoCamera(modifier: Modifier, onJpeg: (ByteArray) -> Unit) =
        LearnerPhoto(activity, modifier, ::cameraProblem, onJpeg)

    @Composable
    override fun ReaderSetup(modifier: Modifier, onDone: () -> Unit) {
        val saving = rememberCoroutineScope()
        DisposableEffect(Unit) {
            setup = ReaderSetupState()
            onDispose { setup = null }
        }
        val state = setup ?: return
        var saved by remember { mutableStateOf(false) }
        ReaderSetupScreen(
            state,
            modifier,
            onChoose = { setup = state.choose(it) },
            onSave = {
                val reader = state.reader
                val format = state.toSave
                if (!saved && reader != null && format != null) {
                    saved = true
                    saving.launch {
                        formats.save(reader, format)
                        onDone()
                    }
                }
            },
            onCancel = onDone,
        )
    }

    private companion object {
        /** How long a reader must be quiet before an unfinished burst is given up. */
        const val IDLE_MILLIS = 400L
        const val NFC_FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or
            NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS
    }
}
