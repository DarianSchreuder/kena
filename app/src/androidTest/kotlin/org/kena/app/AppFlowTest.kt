package org.kena.app

import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.Setting
import org.kena.app.data.timed
import org.kena.app.sync.SyncSettings
import org.kena.app.ui.Kena
import org.kena.app.ui.watchSchool
import org.kena.core.AttendanceStatus
import org.kena.core.CardId
import org.kena.core.LfCard
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.Register
import org.kena.core.SessionKey
import org.kena.core.buildRegister

/** The teacher's main jobs, on the real screens with a scanner held by the test. */
@RunWith(AndroidJUnit4::class)
class AppFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private lateinit var phone: TestPhone
    private lateinit var activity: ActivityScenario<MainActivity>
    private val scanner = FakeCardScanner()
    private val original = createScanner

    private val learners = MadeUpSchool.learners
    private val group = MadeUpSchool.registerClasses[0]
    private val session = SessionKey(group.id, LocalDate.now())
    private fun name(n: Int) = "${learners[n].firstNames} ${learners[n].surname}"

    /** The QR card of learner [n]. */
    private fun card(n: Int) = MadeUpSchool.cards[2 * n].card

    @Before
    fun open() = runBlocking {
        phone = TestPhone()
        // Nothing listens here: these tests are about working without the hub.
        FakeHub().use { phone.link(it) }
        phone.download()
        phone.app.pins.set("4826")
        phone.app.lock.unlock()
        Kena.install(phone.app)
        createScanner = { _, _ -> scanner }
        activity = ActivityScenario.launch(MainActivity::class.java)
        see("Take a register")
    }

    @After
    fun close() {
        activity.close()
        createScanner = original
        Kena.install(null)
        phone.close()
    }

    private fun see(text: String) = compose.waitUntil("$text to show", WAIT) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun await(what: String, check: suspend () -> Boolean) =
        compose.waitUntil(what, WAIT) { runBlocking { check() } }

    /** Buttons on scrolling screens may be below the edge. */
    private fun press(text: String) {
        see(text)
        val node = compose.onAllNodesWithText(text).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    private fun scrollList(text: String) =
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text, substring = true))

    /** The screen that reads cards may still be opening, and Compose draws only while the test waits this way. */
    private fun scan(card: CardId) {
        compose.waitUntil("a screen that reads cards", WAIT) { scanner.listening }
        scanner.scan(card)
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

    private fun count(kind: String, number: Int) = compose.waitUntil("$number $kind", WAIT) {
        compose.onAllNodes(isSelectable() and hasText(kind) and hasText("$number")).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openRegister() {
        tab("Register")
        see("Classes")
        press(group.name)
        count("To do", 25)
    }

    private fun register(): Register = runBlocking {
        val events = phone.db.events().ofDate("teacher-01", session.date.toString()).map { it.timed() }
        buildRegister(session, group.members, events)
    }

    private fun status(n: Int) = register().learners[learners[n].id]?.status

    private suspend fun payloads() = phone.db.events().waiting(100).map { it.timed().event.payload }

    @Test
    fun rollCallWithScansOverrideSubmitAndCorrection() {
        openRegister()

        scan(card(0))
        count("Present", 1)
        scan(card(0))
        see("Already marked present")
        assertEquals(1, runBlocking { phone.db.events().waitingCount() })

        compose.onNode(isToggleable() and hasText("Late")).performClick()
        scan(card(1))
        count("Late", 1)

        // Unmarked learners are not shown as absent.
        count("Absent", 0)
        count("Excused", 0)
        count("To do", 23)

        scrollList(name(2))
        compose.onNodeWithText(name(2)).performClick()
        see("Reason (if any)")
        // The buttons come after the counts, which have the same names.
        compose.onAllNodesWithText("Excused").onLast().performClick()
        await("excused") { status(2) == AttendanceStatus.EXCUSED }

        press("Submit register")
        see("22 without a mark will be recorded as absent")
        assertEquals(null, status(3))
        press("Submit")
        await("submitted") { register().submitted }
        assertEquals(AttendanceStatus.ABSENT, status(3))
        assertEquals(AttendanceStatus.PRESENT, status(0))

        // The learner arrives after all.
        scan(card(3))
        await("corrected") { status(3) == AttendanceStatus.LATE }

        activity.recreate()
        see("Submitted")
        see("Done")
        count("Late", 2)
        assertEquals(AttendanceStatus.LATE, status(3))
    }

    @Test
    fun aLearnerFromOutsideTheGroupIsAskedAbout() {
        openRegister()

        scan(card(25))
        see("Not in this group")
        assertEquals(0, runBlocking { phone.db.events().waitingCount() })
        press("Do not mark")
        assertEquals(0, runBlocking { phone.db.events().waitingCount() })

        scan(card(25))
        press("Mark anyway")
        await("marked") { status(25) == AttendanceStatus.PRESENT }
    }

    @Test
    fun aCardThatFitsTwoLearnersIsChosenByPhoto() {
        openRegister()

        scan(LfCard.of(1, 24))
        see("Which learner is this?")
        assertEquals(0, runBlocking { phone.db.events().waitingCount() })
        // The list behind the question shows the name too; the question is drawn last.
        compose.onAllNodesWithText(name(1)).onLast().performClick()

        await("marked") { status(1) == AttendanceStatus.PRESENT }
        assertEquals(null, status(0))
    }

    @Test
    fun recreationKeepsTheMarksAndTheOpenQuestion() {
        openRegister()
        scan(card(0))
        count("Present", 1)
        press("Submit register")

        activity.recreate()

        see("Submit register?")
        assertEquals(AttendanceStatus.PRESENT, status(0))
        press("Not yet")
        assertFalse(register().submitted)
    }

    @Test
    fun whileLockedScansAreIgnoredAndTypingSurvives() {
        press("My groups")
        press("New group")
        see("Add by name or class")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Chess club")

        phone.app.lock.lock()
        see("Kena is locked")
        compose.waitUntil("scanning to stop", WAIT) { !scanner.listening }
        compose.onNodeWithText("Chess club").assertDoesNotExist()

        pin("4826", "Unlock")
        see("Chess club")
        see("In this group: 0")
    }

    @Test
    fun aGroupIsMadeByScanning() {
        press("My groups")
        press("New group")
        see("Add by name or class")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Chess")

        scan(card(0))
        see("${name(0)} added")
        scan(card(0))
        see("already in the group")
        scan(card(1))
        see("In this group: 2")
        press("Save group (2)")

        await("saved") { payloads().filterIsInstance<Payload.GroupSaved>().size == 1 }
        val saved = runBlocking { payloads().single() as Payload.GroupSaved }
        assertEquals("Chess", saved.name)
        assertEquals(listOf(learners[0].id, learners[1].id), saved.members)
        see("Chess")
        see("2 learners")
    }

    @Test
    fun anIncidentIsLoggedCorrectedAndALevelFiveWaits() {
        press("Misconduct")
        see("Who is it about?")
        scan(card(0))
        press("What happened?")
        press("Serious misconduct")
        see("it waits for the principal")
        press("Save misconduct")
        see("Save this incident?")
        press("Save")

        await("saved") { payloads().isNotEmpty() }
        val incident = runBlocking { payloads().single() as Payload.Incident }
        assertEquals(learners[0].id, incident.learner)
        assertEquals(5, incident.level)
        assertEquals(50, incident.points)

        see("Who is it about?")
        tab("Learners")
        scan(card(0))
        press("Incidents (1)")
        see("Level 5: the principal decides")
        // A teacher may not withdraw it.
        see("Only the principal can withdraw")
        compose.onNodeWithText("Withdraw").assertDoesNotExist()
    }

    @Test
    fun aCardOfAnotherLearnerIsRefused() {
        tab("Learners")
        see("Name or number")
        compose.onNode(hasSetTextAction()).performTextInput(name(0))
        compose.waitUntil(WAIT) { compose.onAllNodesWithText(name(1)).fetchSemanticsNodes().isEmpty() }
        // The search box shows the name too; the learner's row comes after it.
        compose.onAllNodesWithText(name(0)).onLast().performClick()
        press("Link a card")
        see("Scan the cards to link")

        scan(card(1))
        see("Refused: this card belongs to ${name(1)}")

        val fresh = LfCard.of(0x0A00005555L, 40)
        scan(fresh)
        see("added.")
        press("Save")

        await("linked") { payloads().isNotEmpty() }
        assertEquals(listOf(fresh), runBlocking { (payloads().single() as Payload.CardLinked).cards })
        await("shown at once") { phone.db.watchSchool().first().cards.any { it.card == fresh } }
    }

    @Test
    fun aHeldPhoneSaysWhyItWaits() {
        runBlocking { phone.db.settings().put(Setting(SyncSettings.HELD, "true")) }
        see("someone there has to confirm this phone")
        see("Nothing is lost")
        see("Take a register")

        runBlocking { phone.db.settings().remove(SyncSettings.HELD) }
        gone("someone there has to confirm this phone")
    }

    @Test
    fun recordsSetAsideAreShownAndCanBeTriedAgain() = FakeHub().use { hub ->
        runBlocking {
            phone.link(hub)
            val event = phone.app.recorder.record(Payload.Incident(learners[0].id, "D101", 1, 1))
            phone.db.events().noteFailure(event.id.value, 4, System.currentTimeMillis(), setAside = true)
        }
        see("Needs attention")
        openSync()
        see("The hub has an error with these")
        see(learners[0].surname)

        press("Try again")

        gone("The hub has an error with these")
        await("the record to reach the hub") { hub.stored.size == 1 && phone.db.events().waitingCount() == 0 }
    }

    @Test
    fun recordsForAnotherHubAreExplained() {
        val link = runBlocking {
            phone.app.recorder.record(Payload.Incident(learners[0].id, "D101", 1, 1))
            phone.db.otherHubs().leave("a".repeat(64), "b".repeat(64))
            phone.db.hubLink().get()!!.copy(deviceId = "device-2").also { phone.db.hubLink().save(it) }
        }
        // The home screen may not say that everything has been sent.
        see("1 not sent")
        openSync()
        see("1 record is for another hub")
        see("1 record(s) were made for another hub and stay on this phone")

        runBlocking { phone.db.hubLink().save(link.copy(carryOver = true)) }
        see("1 record(s) from the lost hub waiting to be handed over")
    }

    private fun openSync() {
        tab("More")
        press("Sync with the hub")
        see("Last contact")
    }

    private fun gone(text: String) = compose.waitUntil("$text to go", WAIT) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty()
    }

    private companion object {
        const val WAIT = 10_000L
    }
}
