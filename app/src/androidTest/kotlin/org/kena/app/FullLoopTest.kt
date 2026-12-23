package org.kena.app

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.LearnerRow
import org.kena.app.data.timed
import org.kena.app.sync.SyncSettings
import org.kena.app.ui.AppContainer
import org.kena.app.ui.Kena
import org.kena.core.AttendanceStatus
import org.kena.core.Event
import org.kena.core.ExpectedPack
import org.kena.core.GroupId
import org.kena.core.KenaJson
import org.kena.core.LearnerId
import org.kena.core.Payload
import org.kena.core.QrCard
import org.kena.core.SessionKey
import org.kena.core.buildRegister

/**
 * The whole loop of build plan section 1 with nothing faked but the camera and the clerk's hands: import, print,
 * pair, download, two registers without Wi-Fi, sync, capture pack, tick off, correct. The app's own screens,
 * encrypted database, sync and pinned TLS on one side; a real hub, driven only through its pages, on the other.
 *
 * What the pack must show was worked out by hand: see testdata/full-loop-expected.md. Run tools/m3-check.sh.
 */
@RunWith(AndroidJUnit4::class)
class FullLoopTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val localNetwork: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 37) GrantPermissionRule.grant(Manifest.permission.ACCESS_LOCAL_NETWORK)
        else GrantPermissionRule.grant()

    /** Read once, so that a run over midnight stays on one school day. */
    private val today = LocalDate.now()
    private val scanner = FakeCardScanner()
    private val original = createScanner
    private lateinit var lab: HubLabClient
    private lateinit var phone: TestPhone
    private lateinit var app: AppContainer
    private lateinit var activity: ActivityScenario<MainActivity>

    /** What the camera reads off the printed sheets, by the name printed beside it. */
    private lateinit var printed: Map<String, String>
    private lateinit var learners: Map<String, LearnerRow>

    @Before
    fun open() {
        lab = HubLabClient("full-loop")
        lab.ask("fresh")
        phone = TestPhone("full-loop")
        // The app's own hub client and route. Sending starts when the test presses "Sync now", not in the background.
        app = AppContainer(
            phone.context, phone.db, discover = { emptyList() }, today = { today }, sendSoon = {}, pinIterations = 1000,
        )
        Kena.install(app)
        createScanner = { _, _ -> scanner }
        activity = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun close() {
        if (::activity.isInitialized) activity.close()
        createScanner = original
        Kena.install(null)
        if (::phone.isInitialized) phone.close()
        if (::lab.isInitialized) lab.close()
    }

    // --- The teacher's hands ---

    private fun shows(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun see(text: String) = compose.waitUntil("$text to show", WAIT) { shows(text) }

    private fun await(what: String, check: suspend () -> Boolean) = compose.waitUntil(what, WAIT) { runBlocking { check() } }

    private fun press(text: String) {
        compose.waitUntil("$text to show", WAIT) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onAllNodesWithText(text).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    private fun type(label: String, text: String) {
        val field = compose.onNode(hasSetTextAction() and hasText(label))
        runCatching { field.performScrollTo() }
        field.performTextInput(text)
    }

    private fun list() = compose.onNode(hasScrollToNodeAction())

    private fun name(number: String) = learners.getValue(number).let { "${it.firstNames} ${it.surname}" }

    // --- Registers ---

    private fun session(className: String) = runBlocking {
        SessionKey(GroupId(phone.db.school().groups().single { it.name == className }.id), today)
    }

    private fun openRegister(className: String) {
        tab("Register")
        see("Classes")
        press(className)
        see("$className · Roll call")
    }

    private fun register(session: SessionKey) = runBlocking {
        val person = phone.db.hubLink().get()!!.personId
        val members = phone.db.school().members(session.group.value).map(::LearnerId)
        buildRegister(session, members, phone.db.events().ofDate(person, today.toString()).map { it.timed() })
    }

    private fun awaitStatus(session: SessionKey, number: String, status: AttendanceStatus) =
        await("$number to be $status") { register(session).learners[LearnerId(learners.getValue(number).id)]?.status == status }

    private fun lateSwitch(on: Boolean) {
        val switch = compose.onNode(isToggleable() and hasText("Late"))
        switch.performClick()
        switch.run { if (on) assertIsOn() else assertIsOff() }
    }

    /** Holds the learner's printed card in front of the camera. */
    private fun scan(session: SessionKey, number: String, status: AttendanceStatus = AttendanceStatus.PRESENT) {
        val card = checkNotNull(QrCard.parse(printed.getValue(name(number)))) { "The printed code of $number is no card" }
        compose.waitUntil("a screen that reads cards", WAIT) { scanner.listening }
        scanner.scan(card)
        awaitStatus(session, number, status)
    }

    /** Finds the learner in the list and chooses the status by hand. */
    private fun byHand(session: SessionKey, number: String, status: AttendanceStatus, reason: String? = null) {
        list().performScrollToNode(hasText(name(number)))
        // The message about the last scan may show a name too, above the list.
        compose.onAllNodesWithText(name(number)).onLast().performClick()
        see("Reason (if any)")
        if (reason != null) type("Reason (if any)", reason)
        // The buttons come after the counts, which have the same names.
        compose.onAllNodesWithText(status.name.lowercase().replaceFirstChar(Char::uppercase)).onLast().performClick()
        awaitStatus(session, number, status)
    }

    private fun count(kind: String, number: Int) = compose.waitUntil("$number $kind", WAIT) {
        compose.onAllNodes(isSelectable() and hasText(kind) and hasText("$number")).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waiting() = runBlocking { phone.db.events().waitingCount() }

    /** With the phone's own back button. */
    private fun backHome() {
        while (!shows("Today's registers")) {
            activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            assertTrue("The app was left", activity.state.isAtLeast(Lifecycle.State.STARTED))
            // The home screen stays empty until its lists are read.
            runCatching { compose.waitUntil("the home screen", 2_000) { shows("Today's registers") } }
        }
    }

    /** One of the tabs at the bottom, which are drawn last. */
    private fun tab(name: String) {
        see(name)
        compose.onAllNodesWithText(name).onLast().performClick()
        compose.waitForIdle()
    }

    /** The PIN is typed on keys of the app's own. */
    private fun pin(digits: String, then: String) {
        digits.forEach { press(it.toString()) }
        press(then)
    }

    private fun openSync() {
        tab("More")
        press("Sync with the hub")
        see("Last contact")
    }

    // --- The loop ---

    @Test
    fun fromTheClassListToATickedOffPackAndACorrection() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val expected = ExpectedPack(assets.open("full-loop-expected.csv").bufferedReader().use { it.readText() })
        val checked = mutableSetOf<String>()
        fun checkPack(stage: String) {
            expected.check(stage, "$today", lab.ask("pack", "date" to today), lab.ask("excel", "date" to today))
            checked += stage
        }

        // Import and print: the hub was set up with testdata/made-up-learners.xlsx.
        assertEquals("30", lab.ask("info").text("learners"))
        printed = lab.ask("cards").rows("cards").associate { it.text("learner") to it.text("code") }
        assertEquals(30, printed.size)

        // Pair with what the hub's page shows, and choose a PIN.
        see("Pair this phone")
        val invite = lab.ask("invite", "person" to "Teacher Amber")
        press("Type it in instead")
        type("Hub address", invite.text("url"))
        type("Fingerprint", invite.text("pin"))
        type("Pairing code", invite.text("code"))
        press("Pair")
        see("Choose a PIN")
        pin("4826", "Next")
        see("The same PIN again")
        pin("4826", "Save")

        // Download.
        await("the class list") {
            phone.db.school().groups().any { it.name == "8A" } && !app.engine.running.value
        }
        learners = runBlocking { phone.db.school().learners() }.associateBy { it.sasamsNumber }
        assertEquals(30, learners.size)
        see("Teacher Amber")

        // Out of reach of the hub: the roll call of 8A by the printed cards, and by hand.
        lab.ask("proxy", "mode" to "offline")
        val a = session("8A")
        openRegister("8A")
        count("To do", 15)
        listOf("00101", "00102", "00104", "00108", "00110", "00112", "00115").forEach { scan(a, it) }
        lateSwitch(on = true)
        scan(a, "00103", AttendanceStatus.LATE)
        lateSwitch(on = false)
        byHand(a, "00105", AttendanceStatus.ABSENT, "Clinic visit")
        byHand(a, "00106", AttendanceStatus.EXCUSED, "Sports day")
        byHand(a, "00111", AttendanceStatus.EXCUSED)
        byHand(a, "00114", AttendanceStatus.LATE)
        listOf("Present" to 7, "Late" to 2, "Absent" to 1, "Excused" to 2, "To do" to 3).forEach { (kind, n) -> count(kind, n) }
        backHome()

        // 8B is started and never submitted.
        val b = session("8B")
        openRegister("8B")
        count("To do", 15)
        scan(b, "00116")
        scan(b, "00117")
        byHand(b, "00118", AttendanceStatus.ABSENT, "Phoned in")
        byHand(b, "00119", AttendanceStatus.EXCUSED)
        backHome()

        openRegister("8A")
        press("Submit register")
        see("3 without a mark will be recorded as absent")
        press("Submit")
        await("8A to be submitted") { register(a).submitted }
        awaitStatus(a, "00109", AttendanceStatus.ABSENT)
        // One arrives after all, and one has gone.
        lateSwitch(on = true)
        scan(a, "00109", AttendanceStatus.LATE)
        byHand(a, "00110", AttendanceStatus.ABSENT, "Left with parent")
        backHome()

        // Trying to send fails, loses nothing, and the hub knows of no register. The 19 records are
        // 12 marks in 8A, 4 in 8B, 1 submitted register and 2 corrections.
        assertEquals(19, waiting())
        openSync()
        press("Sync now")
        await("the sync to fail") {
            !app.engine.running.value && phone.db.settings().get(SyncSettings.MESSAGE) != null
        }
        assertEquals(19, waiting())
        see("19 records safe on this phone")
        backHome()
        assertEquals("0", lab.ask("info").text("phoneEvents"))
        checkPack("offline")

        // Back in reach.
        lab.ask("proxy", "mode" to "pass")
        sync()
        assertEquals("19", lab.ask("info").text("phoneEvents"))
        assertHubHoldsWhatThePhoneRecorded()
        checkPack("synced")

        // The clerk types the pack into SA-SAMS and ticks it off.
        listOf("00105", "00106", "00107", "00110", "00111", "00113").forEach { lab.ask("tick", "date" to today, "number" to it) }
        checkPack("ticked")

        // The teacher corrects two marks after that: one that was typed in, and one that was not.
        openRegister("8A")
        lateSwitch(on = true)
        scan(a, "00107", AttendanceStatus.LATE)
        byHand(a, "00112", AttendanceStatus.ABSENT)
        backHome()
        sync()
        assertEquals("21", lab.ask("info").text("phoneEvents"))
        assertHubHoldsWhatThePhoneRecorded()
        checkPack("corrected")

        lab.ask("fixed", "date" to today, "number" to "00107")
        checkPack("fixed")
        assertEquals("A stage of the expected file was not checked", expected.stageNames, checked)
    }

    private fun sync() {
        openSync()
        press("Sync now")
        await("everything to be sent") { !app.engine.running.value && waiting() == 0 }
        assertEquals(emptyList<Any>(), runBlocking { phone.db.events().refused() })
        see("Everything has been sent")
        backHome()
    }

    /** The same events with the same content on both sides, so nothing was lost, doubled or changed on the way. */
    private fun assertHubHoldsWhatThePhoneRecorded() {
        val person = runBlocking { phone.db.hubLink().get()!! }.personId
        val recorded = runBlocking { phone.db.events().ofDate(person, today.toString()) }.map { it.timed().event }
        assertTrue(recorded.any { it.payload is Payload.Submitted })
        val stored = lab.ask("events").getValue("events").jsonObject.values
            .map { KenaJson.decodeFromString<Event>(it.jsonPrimitive.content) }
            .filter { !it.device.value.startsWith("hub-") }
        assertEquals(recorded.associateBy { it.id }, stored.associateBy { it.id })
    }

    private companion object {
        const val WAIT = 20_000L
    }
}
