package org.kena.app

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.applyPage
import org.kena.app.ui.Kena
import org.kena.core.AttendanceStatus
import org.kena.core.MadeUpSchool
import org.kena.core.SessionKey

/**
 * Pictures of the screens with the made-up school, for looking at the design. Runs only when asked:
 * `am instrument -e gallery yes -e class org.kena.app.ScreenGallery …`. The pictures land in the app's files/gallery.
 */
@RunWith(AndroidJUnit4::class)
class ScreenGallery {
    @get:Rule
    val compose = createEmptyComposeRule()

    private lateinit var phone: TestPhone
    private lateinit var activity: ActivityScenario<MainActivity>
    private val scanner = FakeCardScanner()
    private val original = createScanner
    private val learners = MadeUpSchool.learners
    private val group = MadeUpSchool.registerClasses[0]
    private val session = SessionKey(group.id, LocalDate.now())
    private val folder by lazy { File(phone.context.filesDir, "gallery").apply { mkdirs() } }

    @Before
    fun open() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("gallery") == "yes")
        phone = TestPhone()
        FakeHub().use { phone.link(it) }
        phone.db.applyPage(
            school(1).copy(
                learners = MadeUpSchool.learners,
                groups = MadeUpSchool.registerClasses + MadeUpSchool.subjectGroups,
                cards = MadeUpSchool.cards,
            ),
        )
        phone.app.pins.set("4826")
        phone.app.lock.unlock()
        listOf(0, 1, 2, 3, 4, 5, 6, 7).forEach { phone.app.registers.scan(session, learners[it].id, late = it == 5) }
        phone.app.registers.mark(session, learners[8].id, AttendanceStatus.EXCUSED, "Clinic")
        Kena.install(phone.app)
        createScanner = { _, _ -> scanner }
        activity = ActivityScenario.launch(MainActivity::class.java)
        // Only here, where every learner is made up. The app itself never allows pictures.
        activity.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    @After
    fun close() {
        if (!::activity.isInitialized) return
        activity.close()
        createScanner = original
        Kena.install(null)
        phone.close()
    }

    private fun see(text: String) = compose.waitUntil("$text to show", 10_000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun press(text: String) {
        see(text)
        val node = compose.onAllNodesWithText(text, substring = true).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    private fun back() {
        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun picture(name: String) {
        compose.waitForIdle()
        Thread.sleep(700)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(folder, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tab(name: String) {
        see(name)
        compose.onAllNodesWithText(name).onLast().performClick()
        compose.waitForIdle()
    }

    private fun pressExactly(text: String) = compose.onAllNodesWithText(text).onLast().performClick()

    @Test
    fun teaching() {
        see("Take a register")
        picture("01-home")
        tab("Register")
        see("Classes")
        picture("02-register-start")
        pressExactly("Roll call")
        see("Period 3")
        picture("03-dropdown")
        pressExactly("Period 3")
        press(group.name)
        see("Submit register")
        back()
        tab("Home")
        press("Continue register")
        see("Submit register")
        picture("04-register")
        runBlocking { scanner.scan(MadeUpSchool.cards[2 * 10].card) }
        see("Present")
        picture("05-scanned")
        press(learners[1].surname)
        see("Reason")
        picture("06-mark")
        back()
        press("Submit register")
        see("Submit register?")
        picture("07-submit")
    }

    @Test
    fun learners() {
        tab("Learners")
        see("All classes")
        picture("08-learners")
        press(learners[0].surname)
        see("Take photo")
        picture("09-profile")
        press("Cards (")
        picture("10-cards")
        press("Log incident")
        see("What happened?")
        press("Misconduct")
        picture("11-incident")
        press("What happened?")
        see("Homework not done")
        picture("12-reasons")
        press("Homework not done")
        press("Save misconduct")
        see("Save this incident?")
        picture("13-check")
        press("Save")
    }

    @Test
    fun more() {
        tab("More")
        see("Change PIN")
        picture("14-more")
        press("Sync with the hub")
        see("Last contact")
        picture("15-sync")
        back()
        press("My groups")
        see("New group")
        press("Maths")
        see("Save group")
        picture("16-group")
        back()
        back()
        press("Pair this phone")
        see("Scan the QR code")
        picture("17-pair")
        back()
        press("Lock Kena now")
        see("Kena is locked")
        picture("18-lock")
    }
}
