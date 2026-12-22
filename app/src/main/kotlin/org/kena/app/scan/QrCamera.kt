package org.kena.app.scan

import android.app.Activity
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors

/** QR codes only: other barcodes on books and food would just be noise. */
internal fun qrScanner(): BarcodeScanner =
    BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())

/** Camera picture that gives the text of every QR code it sees, many times a second, to [onText]. */
@Composable
internal fun QrCamera(
    activity: Activity,
    modifier: Modifier,
    onProblem: (String) -> Unit,
    onText: (String) -> Unit,
) = CameraPermission(activity, modifier, onProblem) {
    val latest by rememberUpdatedState(onText)
    val analysis = remember {
        // Enough detail for a small card held at arm's length.
        val size = ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
        ImageAnalysis.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(size).build())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
    }
    DisposableEffect(analysis) {
        val executor = Executors.newSingleThreadExecutor()
        val scanner = qrScanner()
        var open = true
        analysis.setAnalyzer(executor) { frame -> read(frame, scanner) { if (open) latest(it) } }
        onDispose {
            open = false
            analysis.clearAnalyzer()
            scanner.close()
            executor.shutdown()
        }
    }
    CameraBox(modifier, analysis, front = false, onProblem)
}

/** The frame is closed when ML Kit is done with it; until then the camera sends no newer one. */
@OptIn(ExperimentalGetImage::class)
private fun read(frame: ImageProxy, scanner: BarcodeScanner, onText: (String) -> Unit) {
    val image = frame.image ?: return frame.close()
    scanner.process(InputImage.fromMediaImage(image, frame.imageInfo.rotationDegrees))
        .addOnSuccessListener { codes -> codes.mapNotNull { it.rawValue }.forEach(onText) }
        .addOnCompleteListener { frame.close() }
}
