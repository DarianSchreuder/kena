package org.kena.app.scan

import android.nfc.NfcAdapter
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.core.LfCard
import org.kena.core.LfFormat
import org.kena.core.MadeUpSchool
import org.kena.core.QrCard

@RunWith(AndroidJUnit4::class)
class KeyboardScannerTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val qr = MadeUpSchool.cards.map { it.card }.filterIsInstance<QrCard>().first()

    private fun rig(nfc: NfcAdapter? = null) = rule.runOnUiThread { ScannerRig(rule.activity, nfc) }

    @Test
    fun aQrScannerTypingWithShiftGivesItsCardAndEveryKeyIsTaken() {
        val rig = rig()
        val events = keys(qr.token + "\n")
        assertTrue("capital letters need Shift", events.any { it.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT })
        val taken = rule.runOnUiThread { rig.send(events) }
        events.zip(taken).filterNot { KeyEvent.isModifierKey(it.first.keyCode) }.forEach { (event, was) ->
            assertTrue(event.toString(), was)
        }
        rule.waitForIdle()
        assertEquals(listOf(qr), rig.cards)
    }

    @Test
    fun aCardReaderIsReportedUntilItsFormatIsSaved() {
        val rig = rig()
        rule.runOnUiThread { rig.scan("0010597059") }
        rule.waitForIdle()
        assertEquals(listOf<ScanProblem>(ScanProblem.ReaderNotSetUp(READER)), rig.problems)
        rig.saved[READER] = LfFormat.DECIMAL
        rule.runOnUiThread { rig.scan("0010597059") }
        // Twice within a moment is one scan.
        rule.runOnUiThread { rig.scan("0010597059") }
        rule.waitForIdle()
        assertEquals(listOf(LfCard.of(0xA1B2C3, 24)), rig.cards)
    }

    @Test
    fun tabNumberPadEnterAndNumberPadDigitsWithNumLockOffWork() {
        val rig = rig()
        rig.saved[READER] = LfFormat.HEX_6
        rule.runOnUiThread {
            rig.send(keys("a1b2c3") + press(KeyEvent.KEYCODE_TAB))
            val digits = (1..6).flatMap { press(KeyEvent.KEYCODE_NUMPAD_0 + it) }
            assertTrue(rig.send(digits).all { it })
            assertTrue(rig.send(press(KeyEvent.KEYCODE_NUMPAD_ENTER)).all { it })
        }
        rule.waitForIdle()
        assertEquals(listOf(LfCard.of(0xA1B2C3, 24), LfCard.of(0x123456, 24)), rig.cards)
    }

    @Test
    fun theOnScreenKeyboardAndSystemKeysAreLeftAlone() {
        val rig = rig()
        rule.runOnUiThread {
            val soft = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents("0010597059\n".toCharArray())
            assertEquals(KeyCharacterMap.VIRTUAL_KEYBOARD, soft.first().deviceId)
            assertTrue(rig.send(soft.toList()).none { it })
            val flagged = press(KeyEvent.KEYCODE_1, flags = KeyEvent.FLAG_SOFT_KEYBOARD)
            assertTrue(rig.send(flagged + press(KeyEvent.KEYCODE_ENTER, flags = KeyEvent.FLAG_SOFT_KEYBOARD)).none { it })
            for (code in listOf(
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
                KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_ENTER,
            )) {
                assertTrue(KeyEvent.keyCodeToString(code), rig.send(press(code)).none { it })
            }
            val shortcut = press(KeyEvent.KEYCODE_C, meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
            assertTrue(rig.send(shortcut).none { it })
        }
        rule.waitForIdle()
        assertTrue(rig.cards.isEmpty())
    }

    @Test
    fun systemKeysInTheMiddleOfAScanStillReachThePhone() {
        val rig = rig()
        rig.saved[READER] = LfFormat.HEX_6
        rule.runOnUiThread {
            rig.send(keys("a1b"))
            assertTrue(rig.send(press(KeyEvent.KEYCODE_BACK) + press(KeyEvent.KEYCODE_VOLUME_UP)).none { it })
            rig.send(keys("2c3\n"))
        }
        rule.waitForIdle()
        assertEquals(listOf(LfCard.of(0xA1B2C3, 24)), rig.cards)
    }

    @Test
    fun aHeldKeyRepeatsNothingAndReleasesFollowTheirPresses() {
        val rig = rig()
        rule.runOnUiThread {
            assertTrue(rig.scanner.onKeyEvent(event(KeyEvent.KEYCODE_1)))
            assertTrue(rig.scanner.onKeyEvent(event(KeyEvent.KEYCODE_1, repeat = 1)))
            assertTrue(rig.scanner.onKeyEvent(event(KeyEvent.KEYCODE_1, KeyEvent.ACTION_UP)))
            // A release without a taken press belongs to the screen.
            assertFalse(rig.scanner.onKeyEvent(event(KeyEvent.KEYCODE_1, KeyEvent.ACTION_UP)))
            assertFalse(rig.scanner.onKeyEvent(event(KeyEvent.KEYCODE_ENTER)))
            assertFalse(rig.scanner.onKeyEvent(event(KeyEvent.KEYCODE_ENTER, repeat = 1)))
            assertFalse(rig.scanner.onKeyEvent(event(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP)))
        }
    }

    @Test
    fun aQrScannerWithoutEnterIsAcceptedAfterAPauseButAHalfReadIsNot() {
        val rig = rig()
        rule.runOnUiThread { rig.send(keys(qr.token)) }
        rule.waitUntil(5000) { rig.cards.size == 1 }
        rule.runOnUiThread { rig.send(keys(qr.token.take(10))) }
        rule.waitUntil(5000) { rig.problems.size == 1 }
        assertEquals(listOf(qr), rig.cards)
        assertEquals(listOf<ScanProblem>(ScanProblem.Unreadable), rig.problems)
    }

    @Test
    fun typingInATextBoxReachesItAndOnlyAFastCardKeepsItsEnter() {
        val rig = rig()
        rig.saved[READER] = LfFormat.DECIMAL
        rule.setContent {
            val focus = remember { FocusRequester() }
            BasicTextField(rememberTextFieldState(), Modifier.focusRequester(focus))
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
        rule.waitUntil(5000) { rule.runOnUiThread { rule.activity.currentFocus?.onCheckIsTextEditor() == true } }
        rule.runOnUiThread {
            val slow = rig.send(keys("0010597059\n", gap = 70))
            assertTrue("ordinary typing is untouched", slow.none { it })
        }
        rule.runOnUiThread {
            // Later than the typing above, which ran ahead of the clock.
            android.os.SystemClock.sleep(900)
            val events = keys("0447923156\n")
            val taken = rig.send(events)
            events.zip(taken).forEach { (event, was) ->
                assertEquals(event.toString(), event.keyCode == KeyEvent.KEYCODE_ENTER, was)
            }
        }
        rule.waitForIdle()
        assertEquals(listOf(LfCard.of(447923156, 32)), rig.cards)
    }

    @Test
    fun aRealEventNamesItsDevice() {
        val typed = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents("1".toCharArray()).first()
        val device = readerDevice(typed)
        assertTrue(device.isVirtual)
        assertTrue(device.name, device.name.matches(Regex("[0-9a-f]{4}:[0-9a-f]{4} .+")))
    }

    @Test
    fun aPhoneWithoutNfcHasNoneAndCanStillBeResumedAndPaused() {
        val rig = rig(nfc = null)
        assertFalse(rig.scanner.hasNfc)
        rule.runOnUiThread {
            rig.scanner.resume()
            rig.scanner.pause()
        }
    }

    @Test
    fun turningNfcReadingOnAndOffDoesNotCrashWhateverThePhoneHas() {
        val adapter = NfcAdapter.getDefaultAdapter(rule.activity)
        val rig = rig(adapter)
        assertEquals(adapter != null, rig.scanner.hasNfc)
        rule.runOnUiThread {
            rig.scanner.resume()
            rig.scanner.pause()
        }
        // Android refuses reader mode for an activity that is not in front, which must not reach the app.
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.onActivity {
            rig.scanner.resume()
            rig.scanner.pause()
        }
    }
}
