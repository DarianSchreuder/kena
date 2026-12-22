package org.kena.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kena.app.data.PinCheck
import org.kena.app.data.PinRules
import org.kena.app.sync.PairOutcome
import org.kena.app.sync.parseInvite
import org.kena.app.sync.typedInvite
import org.kena.core.PairingInvite

@Composable
fun PairScreen(sameHubOnly: Boolean, onBack: (() -> Unit)?, onPaired: () -> Unit) {
    val app = LocalApp.current
    val scanner = LocalScanner.current
    val context = LocalContext.current
    var camera by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    var fingerprint by rememberSaveable { mutableStateOf("") }
    // The code works once and for ten minutes; it is not worth saving.
    var code by remember { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun allowed() = Build.VERSION.SDK_INT < 37 ||
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    var permitted by remember { mutableStateOf(allowed()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(RequestPermission()) {
        permitted = it
        denied = !it
    }

    fun pair(invite: PairingInvite) {
        if (busy) return
        busy = true
        camera = false
        message = "Pairing…"
        app.scope.launch {
            val outcome = app.pairing.pair(invite, sameHubOnly)
            busy = false
            when (outcome) {
                is PairOutcome.Failed -> message = outcome.message
                PairOutcome.Done -> {
                    message = ""
                    app.sendSoon()
                    app.syncNow()
                    onPaired()
                }
            }
        }
    }

    Screen("Pair this phone", onBack) {
        Text("Ask the clerk or principal to show your pairing code on the hub computer. It works once, for 10 minutes.")
        if (!permitted) {
            Text("Kena needs permission to reach the hub on the school network. It is used only for that.")
            Button({ ask.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }) { Text("Allow") }
            if (denied) {
                Text("If Android no longer asks, turn the permission on in the app's settings.")
                OutlinedButton({
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                    )
                    permitted = allowed()
                }) { Text("Open app settings") }
            }
            LaunchedEffect(Unit) {
                // Coming back from Android's settings does not tell the app anything.
                while (!permitted) {
                    delay(1000)
                    permitted = allowed()
                }
            }
            return@Screen
        }
        Button({ camera = !camera }, Modifier.fillMaxWidth(), enabled = !busy) {
            Text(if (camera) "Stop camera" else "Scan the QR code")
        }
        if (camera) {
            scanner.QrTextCamera(Modifier.widthIn(max = 320.dp).fillMaxWidth().aspectRatio(1f)) { text ->
                val invite = parseInvite(text)
                if (invite == null) message = "That is not a pairing code from the hub." else pair(invite)
            }
        }
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.titleMedium)
        Text("Or type what the hub shows:", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Hub address") }, singleLine = true)
        OutlinedTextField(fingerprint, { fingerprint = it }, Modifier.fillMaxWidth(), label = { Text("Fingerprint") })
        OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), label = { Text("Pairing code") }, singleLine = true)
        Button(
            {
                val invite = typedInvite(address, fingerprint, code)
                if (invite == null) {
                    message = "Check the address, the fingerprint (64 letters and digits) and the code."
                } else {
                    pair(invite)
                }
            },
            Modifier.fillMaxWidth(),
            enabled = !busy,
        ) { Text("Pair") }
    }
}

@Composable
private fun PinField(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value,
        { text -> onChange(text.filter { it in '0'..'9' }.take(PinRules.MAX)) },
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    )
}

/** Choosing a PIN. PINs are deliberately not kept when the screen is rebuilt. */
@Composable
fun SetPinScreen(onBack: (() -> Unit)? = null, onSet: () -> Unit) {
    val app = LocalApp.current
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Screen("Choose a PIN", onBack) {
        Text("You will need it to open Kena. It stays on this phone. Use ${PinRules.MIN} to ${PinRules.MAX} digits.")
        PinField(first, "New PIN") { first = it }
        PinField(second, "The same PIN again") { second = it }
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        Button(
            {
                val problem = PinRules.problem(first) ?: "The two PINs are not the same.".takeIf { first != second }
                if (problem != null) {
                    message = problem
                } else {
                    busy = true
                    app.scope.launch {
                        app.pins.set(first)
                        onSet()
                    }
                }
            },
            Modifier.fillMaxWidth(),
            enabled = !busy,
        ) { Text("Save PIN") }
    }
}

/** Asks for the PIN, on the lock screen and before changing it. */
@Composable
fun AskPin(title: String, onBack: (() -> Unit)?, onForgot: (() -> Unit)?, onRight: () -> Unit) {
    val app = LocalApp.current
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var waitSeconds by remember { mutableStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var waits by remember { mutableStateOf(0) }

    LaunchedEffect(waits) {
        while (true) {
            waitSeconds = (app.pins.waitRemaining() + 999) / 1000
            if (waitSeconds == 0L) break
            delay(1000)
        }
    }

    Screen(title, onBack) {
        PinField(pin, "PIN") { pin = it }
        if (wrong) Text("That PIN is not right.", color = MaterialTheme.colorScheme.error)
        if (waitSeconds > 0) Text("Too many wrong tries. Wait $waitSeconds seconds.")
        Button(
            {
                busy = true
                app.scope.launch {
                    val result = app.pins.check(pin)
                    busy = false
                    pin = ""
                    wrong = result is PinCheck.Wrong
                    if (result == PinCheck.Right) onRight() else waits++
                }
            },
            Modifier.fillMaxWidth(),
            enabled = !busy && waitSeconds == 0L && pin.length >= PinRules.MIN,
        ) { Text("Unlock") }
        if (onForgot != null) TextButton(onForgot) { Text("Forgot your PIN?") }
    }
}
