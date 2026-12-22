package org.kena.app.scan

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.Flow
import org.kena.core.CardId
import org.kena.core.LfFormat

/** Anything that reads cards. Nothing is replayed to a new collector, so an old scan cannot reach a new screen. */
interface CardSource {
    val cards: Flow<CardId>
    val problems: Flow<ScanProblem>
}

sealed interface ScanProblem {
    /** Something was read, but it is not a card Kena knows how to use. */
    data object Unreadable : ScanProblem

    /** A keyboard reader was used before its number format was set up. Offer [CardScanner.ReaderSetup]. */
    data class ReaderNotSetUp(val reader: String) : ScanProblem

    /** Android withheld the camera, or it could not start. */
    data class CameraUnavailable(val message: String) : ScanProblem
}

/** Camera, keyboard readers and NFC together. One for the whole activity. Made by package C, used by package D. */
interface CardScanner : CardSource {
    val hasNfc: Boolean

    /** Call from `Activity.onResume` and `onPause`. Turns NFC reading on and off. */
    fun resume()
    fun pause()

    /**
     * Call from `Activity.dispatchKeyEvent` before the normal handling. True means a reader sent it, so do not
     * pass it on. Keys of the phone's on-screen keyboard and of ordinary typing in a text box are left alone.
     */
    fun onKeyEvent(event: KeyEvent): Boolean

    /** Live camera picture that reads Kena QR cards into [cards]. Asks for the camera permission itself. */
    @Composable
    fun CameraPreview(modifier: Modifier)

    /** Reads any QR code and gives its text to [onText] instead of [cards]. Used for pairing. */
    @Composable
    fun QrTextCamera(modifier: Modifier, onText: (String) -> Unit)

    /** Takes a learner photo: JPEG, upright, longest side at most 640 pixels, no location data, not saved to disk. */
    @Composable
    fun PhotoCamera(modifier: Modifier, onJpeg: (ByteArray) -> Unit)

    /** The wizard that finds out how a keyboard reader writes card numbers. */
    @Composable
    fun ReaderSetup(modifier: Modifier, onDone: () -> Unit)
}

/** Remembers the format of each keyboard reader. The key names the reader model, as Android reports it. */
interface ReaderFormats {
    suspend fun get(reader: String): LfFormat?
    suspend fun save(reader: String, format: LfFormat)
}
