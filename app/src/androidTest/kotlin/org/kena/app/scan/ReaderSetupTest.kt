package org.kena.app.scan

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.core.LfFormat
import org.kena.core.MadeUpSchool
import org.kena.core.QrCard

@RunWith(AndroidJUnit4::class)
class ReaderSetupTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var rig: ScannerRig
    private var open by mutableStateOf(true)

    private fun start(saved: LfFormat? = null) {
        rig = rule.runOnUiThread { ScannerRig(rule.activity) }
        saved?.let { rig.saved[READER] = it }
        rule.setContent { MaterialTheme { if (open) rig.scanner.ReaderSetup(Modifier) { open = false } } }
        rule.waitForIdle()
    }

    private fun tap(number: String) {
        rule.runOnUiThread { rig.scan(number) }
        rule.waitForIdle()
    }

    private fun save() = rule.onNodeWithText("Save")

    private fun see(text: String) = rule.onNodeWithText(text, substring = true)

    @Test
    fun threeAmbiguousCardsThenAChoiceIsSaved() {
        start()
        tap("0010597059")
        save().assertIsNotEnabled()
        see("(1 of 3)").assertExists()
        tap("0447923156")
        tap("0000123456")
        see("The card shows 0000123456").performScrollTo().assertExists()
        save().assertIsNotEnabled()
        see("The card shows 0000123456").performClick()
        save().performScrollTo().assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(mapOf(READER to LfFormat.DECIMAL), rig.saved)
        assertTrue(!open)
        assertTrue("the wizard's cards are not scans", rig.cards.isEmpty())
        assertTrue(rig.problems.isEmpty())
        // Afterwards the reader works.
        tap("0010597059")
        assertEquals(1, rig.cards.size)
    }

    @Test
    fun cancelKeepsTheOldFormat() {
        start(saved = LfFormat.HEX_6)
        tap("0F00A1B2C3")
        see("Kena now understands").assertExists()
        see("Cancel").performClick()
        rule.waitForIdle()
        assertEquals(mapOf(READER to LfFormat.HEX_6), rig.saved)
        assertTrue(!open)
    }

    @Test
    fun aQrScannerNeedsNothingAndItsCardIsNotAScan() {
        start()
        tap(MadeUpSchool.cards.map { it.card }.filterIsInstance<QrCard>().first().token)
        see("This reader scans QR codes").assertExists()
        see("Done").performClick()
        rule.waitForIdle()
        assertTrue(rig.saved.isEmpty())
        assertTrue(rig.cards.isEmpty())
    }

    @Test
    fun aReaderWithoutEnterIsExplained() {
        start()
        rule.runOnUiThread { rig.send(keys("0010597059")) }
        rule.waitUntil(5000) {
            rule.onAllNodes(hasText("did not press Enter", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        save().assertIsNotEnabled()
    }
}
