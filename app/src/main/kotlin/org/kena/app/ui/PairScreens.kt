package org.kena.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kena.app.R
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
    var typing by rememberSaveable { mutableStateOf(false) }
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
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconTile(R.drawable.ic_phone_android, size = 48.dp)
                Text(
                    "Ask the clerk or principal to show your pairing code on the hub computer. It works once, for 10 minutes.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (!permitted) {
            Note("Kena needs permission to reach the hub on the school network. It is used only for that.", LocalColors.current.warning)
            MainButton("Allow", { ask.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) })
            if (denied) {
                Muted("If Android no longer asks, turn the permission on in the app's settings.")
                SecondButton("Open app settings", {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                    )
                    permitted = allowed()
                })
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
        if (camera) {
            scanner.QrTextCamera(Modifier.fillMaxWidth().aspectRatio(1.2f).clip(MaterialTheme.shapes.medium)) { text ->
                val invite = parseInvite(text)
                if (invite == null) message = "That is not a pairing code from the hub." else pair(invite)
            }
        }
        MainButton(
            if (camera) "Stop camera" else "Scan the QR code",
            { camera = !camera },
            enabled = !busy,
            icon = R.drawable.ic_qr_code_scanner,
        )
        if (message.isNotEmpty()) Note(message, LocalColors.current.warning)
        Panel(padding = 0.dp) {
            MenuRow(R.drawable.ic_edit, "Type it in instead", "If the camera does not work", { typing = !typing }, trailing = {
                Glyph(if (typing) R.drawable.ic_expand_less else R.drawable.ic_expand_more)
            })
        }
        if (typing) {
            Field(address, { address = it }, "Hub address")
            Field(fingerprint, { fingerprint = it }, "Fingerprint", singleLine = false)
            Field(code, { code = it }, "Pairing code")
            MainButton("Pair", {
                val invite = typedInvite(address, fingerprint, code)
                if (invite == null) {
                    message = "Check the address, the fingerprint (64 letters and digits) and the code."
                } else {
                    pair(invite)
                }
            }, enabled = !busy)
        }
    }
}

/** A PIN with large keys of its own, so that no keyboard covers the screen. */
@Composable
private fun PinPad(
    title: String,
    text: String?,
    pin: String,
    onPin: (String) -> Unit,
    yes: String,
    enabled: Boolean,
    onYes: () -> Unit,
    onBack: (() -> Unit)?,
    below: @Composable () -> Unit = {},
) {
    val full = pin.length >= PinRules.MIN
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 4.dp)) {
            if (onBack != null) IconButton(onBack) { Glyph(R.drawable.ic_arrow_back, "Back", MaterialTheme.colorScheme.onSurface) }
        }
        Column(
            Modifier.weight(1f).widthIn(max = 380.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            IconTile(R.drawable.ic_lock, size = 60.dp)
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(
                text ?: "Enter your PIN",
                color = if (text == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            Row(Modifier.height(28.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                repeat(maxOf(pin.length, PinRules.MIN)) { i ->
                    val on = i < pin.length
                    Box(
                        Modifier.size(14.dp).clip(CircleShape)
                            .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                    )
                }
            }
            listOf("123", "456", "789", "<0").forEach { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    line.forEach { key ->
                        PinKey(Modifier.weight(1f), enabled, { onPin(if (key == '<') pin.dropLast(1) else (pin + key).take(PinRules.MAX)) }) {
                            if (key == '<') {
                                Glyph(R.drawable.ic_backspace, "Delete", MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                Text(key.toString(), style = MaterialTheme.typography.headlineSmall)
                            }
                        }
                    }
                    if (line.length == 2) {
                        Button(
                            onYes,
                            Modifier.weight(1f).height(60.dp),
                            enabled && full,
                            shape = MaterialTheme.shapes.medium,
                            contentPadding = PaddingValues(4.dp),
                        ) { Text(yes, style = MaterialTheme.typography.titleSmall, maxLines = 1) }
                    }
                }
            }
            below()
        }
    }
}

@Composable
private fun PinKey(modifier: Modifier, enabled: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) = Box(
    modifier.height(60.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surface)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
        .clickable(enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
) { content() }

/** Choosing a PIN. PINs are deliberately not kept when the screen is rebuilt. */
@Composable
fun SetPinScreen(onBack: (() -> Unit)? = null, onSet: () -> Unit) {
    val app = LocalApp.current
    var first by remember { mutableStateOf<String?>(null) }
    var pin by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    PinPad(
        if (first == null) "Choose a PIN" else "The same PIN again",
        message ?: if (first == null) {
            "You will need it to open Kena. It stays on this phone. Use ${PinRules.MIN} to ${PinRules.MAX} digits."
        } else {
            "To be sure you know it."
        },
        pin,
        { pin = it },
        if (first == null) "Next" else "Save",
        !busy,
        onYes = {
            val before = first
            val typed = pin
            pin = ""
            message = null
            if (before == null) {
                val problem = PinRules.problem(typed)
                if (problem == null) first = typed else message = problem
            } else if (before != typed) {
                first = null
                message = "The two PINs are not the same. Start again."
            } else {
                busy = true
                app.scope.launch {
                    app.pins.set(typed)
                    onSet()
                }
            }
        },
        onBack = onBack,
    )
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

    PinPad(
        title,
        when {
            waitSeconds > 0 -> "Too many wrong tries. Wait $waitSeconds seconds."
            wrong -> "That PIN is not right."
            else -> null
        },
        pin,
        { pin = it },
        if (onForgot == null) "Next" else "Unlock",
        !busy && waitSeconds == 0L,
        onYes = {
            busy = true
            app.scope.launch {
                val result = app.pins.check(pin)
                busy = false
                pin = ""
                wrong = result is PinCheck.Wrong
                if (result == PinCheck.Right) onRight() else waits++
            }
        },
        onBack = onBack,
    ) { if (onForgot != null) TextButton(onForgot) { Text("Forgot your PIN?") } }
}
