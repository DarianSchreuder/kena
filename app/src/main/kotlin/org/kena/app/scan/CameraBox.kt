package org.kena.app.scan

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

/** Shows [content] once Kena may use the camera, and explains why it asks until then. */
@Composable
internal fun CameraPermission(
    activity: Activity,
    modifier: Modifier,
    onProblem: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    fun allowed() = activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    var refused by rememberSaveable { mutableStateOf(false) }
    // The permission may have been changed in the phone's settings.
    LifecycleResumeEffect(Unit) {
        granted = allowed()
        onPauseOrDispose {}
    }
    val ask = rememberLauncherForActivityResult(RequestPermission()) { result ->
        granted = result
        if (!result) {
            refused = true
            onProblem("Kena is not allowed to use the camera")
        }
    }
    if (granted) {
        content()
    } else {
        CameraExplanation(
            modifier,
            // After a lasting refusal Android no longer shows its question, so only the settings can help.
            needsSettings = refused && !activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA),
            onAllow = { ask.launch(Manifest.permission.CAMERA) },
            onSettings = {
                val app = Uri.fromParts("package", activity.packageName, null)
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
            },
        )
    }
}

@Composable
internal fun CameraExplanation(modifier: Modifier, needsSettings: Boolean, onAllow: () -> Unit, onSettings: () -> Unit) {
    Column(
        modifier.padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "Kena uses the camera to read QR cards and to take learner photos. It does not record video.",
            textAlign = TextAlign.Center,
        )
        Button(onClick = onAllow) { Text("Allow camera") }
        if (needsSettings) {
            Text(
                "If nothing happens, open the app settings, tap Permissions and allow the camera.",
                textAlign = TextAlign.Center,
            )
            Button(onClick = onSettings) { Text("Open app settings") }
        }
    }
}

/**
 * The live picture, with [useCase] bound beside it for as long as this is on screen.
 * [buttons] are shown under the light switch; `canSwitch` says that there is a camera on both sides.
 */
@Composable
internal fun CameraBox(
    modifier: Modifier,
    useCase: UseCase,
    front: Boolean,
    onProblem: (String) -> Unit,
    buttons: @Composable (canSwitch: Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val preview = remember { Preview.Builder().build() }
    var request by remember { mutableStateOf<SurfaceRequest?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var canSwitch by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val report by rememberUpdatedState(onProblem)

    LaunchedEffect(useCase, front, owner) {
        // CameraX must be bound and unbound on the main thread, also when this effect is cancelled.
        withContext(Dispatchers.Main.immediate) {
            var provider: ProcessCameraProvider? = null
            failure = null
            try {
                val cameras = ProcessCameraProvider.awaitInstance(context)
                val hasBack = cameras.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                val hasFront = cameras.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                if (!hasBack && !hasFront) {
                    failure = "This device has no camera"
                    return@withContext
                }
                canSwitch = hasBack && hasFront
                val selector = if (hasFront && (front || !hasBack)) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                preview.surfaceProvider = Preview.SurfaceProvider { request = it }
                provider = cameras
                camera = cameras.bindToLifecycle(owner, selector, preview, useCase)
                awaitCancellation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = "The camera could not start"
            } finally {
                provider?.unbind(preview, useCase)
                camera = null
                request = null
            }
        }
    }
    // A camera taken by another app or blocked by the phone is only reported through its state.
    DisposableEffect(camera) {
        val state = camera?.cameraInfo?.cameraState
        val observer = Observer<CameraState> { failure = it.error?.let { error -> describe(error.code) } }
        state?.observe(owner, observer)
        onDispose { state?.removeObserver(observer) }
    }
    LaunchedEffect(failure) { failure?.let(report) }

    Box(modifier.clipToBounds()) {
        request?.let { CameraXViewfinder(it, Modifier.fillMaxSize()) }
        failure?.let { Surface(Modifier.align(Alignment.Center).padding(24.dp)) { Text(it, Modifier.padding(16.dp)) } }
        Column(
            Modifier.align(Alignment.BottomCenter).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row { camera?.let { if (it.cameraInfo.hasFlashUnit()) Torch(it) } }
            buttons(canSwitch)
        }
    }
}

@Composable
private fun Torch(camera: Camera) {
    var on by remember(camera) { mutableStateOf(false) }
    Button(onClick = {
        on = !on
        camera.cameraControl.enableTorch(on)
    }) { Text(if (on) "Light off" else "Light on") }
}

private fun describe(error: Int) = when (error) {
    CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE ->
        "Another app is using the camera. Close it and try again."
    CameraState.ERROR_CAMERA_DISABLED -> "The camera is switched off on this phone"
    else -> "The camera has a problem. Close this screen and try again."
}
