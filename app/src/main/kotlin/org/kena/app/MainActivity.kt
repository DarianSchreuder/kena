package org.kena.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kena.app.data.StoredReaderFormats
import org.kena.app.scan.AndroidCardScanner
import org.kena.app.scan.CardScanner
import org.kena.app.scan.ReaderFormats
import org.kena.app.ui.AppContainer
import org.kena.app.ui.Kena
import org.kena.app.ui.Root
import org.kena.core.LfFormat

/** The one place that says which scanner the app uses. Tests put a fake one here. */
var createScanner: (ComponentActivity, ReaderFormats) -> CardScanner =
    { activity, formats -> AndroidCardScanner(activity, formats) }

class MainActivity : ComponentActivity() {
    private lateinit var scanner: CardScanner
    private var app by mutableStateOf<AppContainer?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keeps learner details out of screenshots and the list of recent apps.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        scanner = createScanner(this, formats())
        // Known at once after a rotation, so that the time in the background is still noticed in onStart.
        app = Kena.current()
        setContent {
            app?.let { Root(it, scanner) } ?: Text("Opening…", Modifier.safeDrawingPadding())
        }
        lifecycleScope.launch {
            val opened = Kena.container(applicationContext)
            app = opened
            while (true) {
                opened.lock.check()
                delay(5000)
            }
        }
    }

    /** The scanner is made before the database is open, so the formats are looked up only when needed. */
    private fun formats() = object : ReaderFormats {
        private suspend fun stored() = StoredReaderFormats(Kena.container(applicationContext).db.settings())
        override suspend fun get(reader: String) = stored().get(reader)
        override suspend fun save(reader: String, format: LfFormat) = stored().save(reader, format)
    }

    // Public in Android itself; only the androidx override is marked as restricted.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        scanner.onKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun onUserInteraction() {
        super.onUserInteraction()
        app?.lock?.used()
    }

    override fun onStart() {
        super.onStart()
        app?.lock?.shown()
        // Whoever opens the app may have just come back to school.
        app?.run {
            scope.launch { if (db.events().waitingCount() > 0) sendSoon() }
        }
    }

    override fun onStop() {
        app?.lock?.hidden()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        scanner.resume()
    }

    override fun onPause() {
        scanner.pause()
        super.onPause()
    }
}
