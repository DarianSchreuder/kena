package org.kena.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.kena.app.data.KenaDatabase
import org.kena.app.data.Setting
import org.kena.app.sync.HubClient
import org.kena.core.CertificatePin

/** M0 check screen: proves the encrypted database and the hub connection. Replaced by pairing in M2. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    CheckScreen(
                        initialUrl = intent.getStringExtra("hubUrl").orEmpty(),
                        initialPin = intent.getStringExtra("hubPin").orEmpty(),
                        openDatabase = ::countLaunch,
                        hasPermission = ::mayUseLocalNetwork,
                    )
                }
            }
        }
    }

    private suspend fun countLaunch(): Int = withContext(Dispatchers.IO) {
        val database = KenaDatabase.open(applicationContext)
        try {
            val count = (database.settings().get("launches")?.toInt() ?: 0) + 1
            database.settings().put(Setting("launches", count.toString()))
            count
        } finally {
            database.close()
        }
    }

    private fun mayUseLocalNetwork() = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
}

@Composable
private fun CheckScreen(
    initialUrl: String,
    initialPin: String,
    openDatabase: suspend () -> Int,
    hasPermission: () -> Boolean,
) {
    var url by rememberSaveable { mutableStateOf(initialUrl) }
    var pin by rememberSaveable { mutableStateOf(initialPin) }
    var databaseResult by remember { mutableStateOf("Opening…") }
    var hubResult by remember { mutableStateOf("Not checked") }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        databaseResult = describe { "Encrypted database OK, opened ${openDatabase()} time(s)" }
    }

    fun check() {
        hubResult = "Connecting…"
        scope.launch {
            hubResult = describe {
                val status = HubClient(url.trim(), CertificatePin.parse(pin)).status()
                "Connected to ${status.service}, protocol ${status.protocolVersion}"
            }
        }
    }
    val askPermission = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (granted) check() else hubResult = "Kena needs local network access to reach the hub"
    }

    Column(
        Modifier.safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Kena", style = MaterialTheme.typography.headlineLarge)
        Text(databaseResult)
        OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Hub address") })
        OutlinedTextField(pin, { pin = it }, Modifier.fillMaxWidth(), label = { Text("Certificate fingerprint") })
        Button(onClick = {
            if (hasPermission()) check() else askPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }) { Text("Check connection") }
        Text(hubResult)
    }
}

private suspend fun describe(action: suspend () -> String): String =
    try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "Failed: ${e.message ?: e.javaClass.simpleName}"
    }
