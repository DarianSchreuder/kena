package org.kena.app.ui

import android.view.KeyEvent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.kena.app.scan.CardScanner
import org.kena.app.scan.ScanProblem
import org.kena.core.CardId

/** Stands in until the real scanner is joined to the app. It reads nothing. */
class NoCardScanner : CardScanner {
    override val cards: Flow<CardId> = emptyFlow()
    override val problems: Flow<ScanProblem> = emptyFlow()
    override val hasNfc = false

    override fun resume() = Unit
    override fun pause() = Unit
    override fun onKeyEvent(event: KeyEvent) = false

    @Composable
    override fun CameraPreview(modifier: Modifier) = Missing(modifier)

    @Composable
    override fun QrTextCamera(modifier: Modifier, onText: (String) -> Unit) = Missing(modifier)

    @Composable
    override fun PhotoCamera(modifier: Modifier, onJpeg: (ByteArray) -> Unit) = Missing(modifier)

    @Composable
    override fun ReaderSetup(modifier: Modifier, onDone: () -> Unit) = Missing(modifier)

    @Composable
    private fun Missing(modifier: Modifier) = Text("Scanning is not part of this version yet.", modifier)
}
