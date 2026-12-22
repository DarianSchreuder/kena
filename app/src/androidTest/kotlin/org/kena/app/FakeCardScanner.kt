package org.kena.app

import android.view.KeyEvent
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.kena.app.scan.CardScanner
import org.kena.app.scan.ScanProblem
import org.kena.core.CardId

/** A scanner the test holds: [scan] reads a card, and the cameras are a button. */
class FakeCardScanner : CardScanner {
    override val cards = MutableSharedFlow<CardId>()
    override val problems = MutableSharedFlow<ScanProblem>()
    override val hasNfc = false

    val listening get() = cards.subscriptionCount.value > 0

    /** Waits for a screen that reads cards. A real scan arrives on the main thread too. */
    fun scan(card: CardId) = runBlocking(Dispatchers.Main) {
        withTimeout(10_000) {
            while (!listening) delay(20)
            cards.emit(card)
        }
    }

    override fun resume() = Unit
    override fun pause() = Unit
    override fun onKeyEvent(event: KeyEvent) = false

    @Composable
    override fun CameraPreview(modifier: Modifier) = Text("Camera is on", modifier)

    @Composable
    override fun QrTextCamera(modifier: Modifier, onText: (String) -> Unit) = Text("QR camera", modifier)

    @Composable
    override fun PhotoCamera(modifier: Modifier, onJpeg: (ByteArray) -> Unit) {
        Button({ onJpeg(byteArrayOf(1)) }, modifier) { Text("Take it") }
    }

    @Composable
    override fun ReaderSetup(modifier: Modifier, onDone: () -> Unit) = Text("Reader setup", modifier)
}
