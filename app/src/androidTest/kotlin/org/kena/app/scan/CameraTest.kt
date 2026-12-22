package org.kena.app.scan

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/** Run in name order: the permission cannot be taken back once the later tests have been given it. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class CameraTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun rig() = rule.runOnUiThread { ScannerRig(rule.activity) }

    private fun mayUseCamera() =
        rule.activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** Answers every permission question with no, as a user would. */
    private val refusing = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                dispatchResult(requestCode, false)
            }
        }
    }

    @Test
    fun a_refusingTheCameraIsExplainedReportedAndLeadsToTheSettings() {
        assumeTrue("the camera permission was already given", !mayUseCamera())
        val rig = rig()
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides refusing) {
                MaterialTheme { rig.scanner.CameraPreview(Modifier.fillMaxSize()) }
            }
        }
        rule.onNodeWithText("to read QR cards", substring = true).assertExists()
        rule.onNodeWithText("Open app settings").assertDoesNotExist()
        rule.onNodeWithText("Allow camera").performClick()
        rule.onNodeWithText("Open app settings").assertExists()
        rule.waitForIdle()
        assertTrue(rig.problems.single() is ScanProblem.CameraUnavailable)
    }

    @Test
    fun b_thePreviewStartsOnTheEmulatorCamera() {
        grant()
        val rig = rig()
        rule.setContent { MaterialTheme { rig.scanner.CameraPreview(Modifier.fillMaxSize()) } }
        // The light button or an error appears once the camera is bound; give it time to report trouble.
        Thread.sleep(4000)
        rule.waitForIdle()
        rule.onNodeWithText("Allow camera").assertDoesNotExist()
        assertEquals(emptyList<ScanProblem>(), rig.problems.toList())
    }

    @Test
    fun c_aPhotoIsTakenShownAndHandedOverOnlyWhenKept() {
        grant()
        val rig = rig()
        val photos = mutableListOf<ByteArray>()
        rule.setContent { MaterialTheme { rig.scanner.PhotoCamera(Modifier.fillMaxSize()) { photos += it } } }
        take()
        rule.onNodeWithText("Retake").performClick()
        assertTrue(photos.isEmpty())
        // Retake comes back to the camera; the other camera works too where there is one.
        take()
        rule.onNodeWithText("Retake").performClick()
        rule.waitUntil(30_000) { rule.onAllNodes(hasText("Take photo")).fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(2000)
        val switch = rule.onAllNodes(hasText("Switch camera"))
        if (switch.fetchSemanticsNodes().isNotEmpty()) switch[0].performClick()
        take()
        rule.onNodeWithText("Use photo").performClick()
        rule.waitForIdle()
        val photo = photos.single()
        val image = BitmapFactory.decodeByteArray(photo, 0, photo.size)
        assertTrue("${image.width}x${image.height}", maxOf(image.width, image.height) <= 640)
        assertTrue("Exif" !in String(photo, Charsets.ISO_8859_1))
    }

    private fun take() {
        // The first press can come before the camera is ready, so press again after a failure.
        rule.waitUntil(30_000) {
            if (rule.onAllNodes(hasText("Use photo")).fetchSemanticsNodes().isNotEmpty()) return@waitUntil true
            val button = rule.onAllNodes(hasText("Take photo"))
            if (button.fetchSemanticsNodes().isNotEmpty()) {
                button[0].performClick()
                Thread.sleep(2000)
            }
            false
        }
    }

    private fun grant() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(rule.activity.packageName, Manifest.permission.CAMERA)
    }
}
