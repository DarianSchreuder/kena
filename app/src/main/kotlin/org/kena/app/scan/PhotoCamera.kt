package org.kena.app.scan

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Size
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

private const val PHOTO_SIDE = 640
private const val PHOTO_QUALITY = 80

/**
 * Upright, at most [PHOTO_SIDE] pixels on the longest side, and encoded anew, so nothing the camera
 * wrote into its own file (place, time, phone model) comes along.
 */
internal fun photoJpeg(source: Bitmap, rotationDegrees: Int): ByteArray {
    val scale = minOf(1f, PHOTO_SIDE / maxOf(source.width, source.height).toFloat())
    val matrix = Matrix().apply {
        postScale(scale, scale)
        postRotate(rotationDegrees.toFloat())
    }
    val upright = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    return ByteArrayOutputStream().also { upright.compress(Bitmap.CompressFormat.JPEG, PHOTO_QUALITY, it) }.toByteArray()
}

internal fun ImageProxy.toPhotoJpeg(): ByteArray = photoJpeg(toBitmap(), imageInfo.rotationDegrees)

/** Takes a photo, shows it, and hands it over only when the user keeps it. It is never written to disk. */
@Composable
internal fun LearnerPhoto(
    activity: Activity,
    modifier: Modifier,
    onProblem: (String) -> Unit,
    onJpeg: (ByteArray) -> Unit,
) {
    var photo by remember { mutableStateOf<ByteArray?>(null) }
    // Kept out here so that Retake comes back to the same camera.
    var front by rememberSaveable { mutableStateOf(false) }
    val taken = photo
    if (taken != null) {
        PhotoReview(taken, modifier, onUse = { photo = null; onJpeg(taken) }, onRetake = { photo = null })
        return
    }
    CameraPermission(activity, modifier, onProblem) {
        var busy by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        val capture = remember {
            val size = ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
            ImageCapture.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(size).build())
                .build()
        }
        val take = {
            busy = true
            failed = false
            capture.takePicture(
                Dispatchers.Default.asExecutor(),
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        photo = image.use { it.toPhotoJpeg() }
                        busy = false
                    }

                    override fun onError(exception: ImageCaptureException) {
                        failed = true
                        busy = false
                    }
                },
            )
        }
        CameraBox(modifier, capture, front, onProblem) { canSwitch ->
            if (failed) Text("The photo could not be taken. Try again.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = take, enabled = !busy) { Text("Take photo") }
                if (canSwitch) Button(onClick = { front = !front }, enabled = !busy) { Text("Switch camera") }
            }
        }
    }
}

@Composable
internal fun PhotoReview(jpeg: ByteArray, modifier: Modifier, onUse: () -> Unit, onRetake: () -> Unit) {
    val image = remember(jpeg) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size).asImageBitmap() }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Image(image, contentDescription = "The photo just taken", Modifier.weight(1f).fillMaxWidth())
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onUse) { Text("Use photo") }
            Button(onClick = onRetake) { Text("Retake") }
        }
    }
}
