package org.kena.hub

import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import org.kena.core.AttendanceStatus
import org.kena.core.KenaJson
import org.kena.core.MadeUpSchool
import org.kena.core.PairingInvite
import org.kena.core.Payload
import org.kena.core.SessionKey
import org.kena.hub.data.HubLogin
import org.kena.hub.web.Browser
import org.kena.hub.web.decode
import org.kena.hub.web.webServer

/** The pages, the database and the phone API together. The pages' own tests use a stand-in for the database. */
class JoinedHubTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub

    @BeforeTest
    fun open() {
        hub = TestHub(folder)
    }

    @AfterTest
    fun close() = hub.close()

    private fun withPages(block: (Browser) -> Unit) {
        val pages = webServer(hub.store, port = 0, clock = { hub.clock.millis }).start()
        try {
            block(Browser(runBlocking { pages.engine.resolvedConnectors().single().port }))
        } finally {
            pages.stop(0, 1000)
        }
    }

    private fun Browser.ok(path: String, vararg fields: Pair<String, String>) {
        val answer = post(path, *fields)
        assertEquals(303, answer.code, "$path: ${answer.page.select(".warning").text()}")
    }

    @Test
    fun `from first start to a ticked-off absence`() = withPages { browser ->
        browser.get("/setup")
        browser.ok(
            "/setup", "username" to "head", "password" to PASSWORD, "again" to PASSWORD,
            "name" to "Head Example", "role" to "PRINCIPAL",
        )
        browser.signIn("head", PASSWORD)
        browser.get("/import")

        val location = browser.upload("/import/upload", "file", workbook(schoolRows(50))).location!!
        val columns = browser.get(location).page
        val held = columns.select("input[name=upload]").attr("value")
        val chosen = columns.select("form[action=/import/preview] select").map { select ->
            select.attr("name") to select.select("option[selected]").attr("value")
        }
        val preview = browser.post("/import/preview", "upload" to held, "sheet" to "0", *chosen.toTypedArray())
        assertTrue("50 new, 0 changed" in preview.text, preview.text)
        assertEquals(200, browser.post("/import/apply", "upload" to held).code)
        assertEquals(50, hub.store.learners().size)

        val classA = hub.store.groups().single { it.name == "8A" }
        browser.ok("/cards/issue", "group" to classA.id.value)
        val sheet = browser.get("/cards/print?group=${classA.id.value}").page
        assertEquals(
            hub.store.cards().map { it.card.text.removePrefix("QR:") }.toSet(),
            sheet.select("svg.qr").map(::decode).toSet(),
        )

        browser.refresh()
        val teacher = MadeUpSchool.teachers[0]
        val paired = browser.post("/phones/invite", "person" to teacher.id.value).page
        val invite = KenaJson.decodeFromString<PairingInvite>(decode(paired.selectFirst("svg.qr")!!))
        assertEquals(hub.identity.pin.hex, invite.pin)

        withServer(hub) { newPhone ->
            val phone = newPhone()
            assertEquals(200, phone.tryPair(invite.code).code)
            assertEquals(teacher.id, phone.person)
            assertEquals(25, phone.changes().first.cards.size)

            val session = SessionKey(classA.id, TODAY)
            val pack = "/packs/attendance?date=$TODAY"
            val absent = hub.store.learners().first { it.id in classA.members }
            val marks = classA.members.filter { it != absent.id }
                .map { phone.event(Payload.Attendance(session, it, AttendanceStatus.PRESENT)) }
            assertTrue(phone.upload(*marks.toTypedArray()).refused.isEmpty())
            assertFalse(absent.sasamsNumber in browser.get(pack).text, "Absent before the register was submitted")

            phone.upload(phone.event(Payload.Submitted(session, classA.members)))
            val line = browser.get(pack).page.select("tr:contains(${absent.sasamsNumber})").single()
            browser.ok("/packs/tick", "item" to line.select("input[name=item]").attr("value"), "view" to "attendance", "date" to "$TODAY")
            assertTrue("Undo" in browser.get(pack).text)
        }
    }

    @Test
    fun `a correction after the tick asks the clerk to fix it, and a conflict is settled`() {
        val learners = hub.importSchool(25)
        val classA = hub.store.groups().single { it.name == "8A" }
        val session = SessionKey(classA.id, TODAY)
        val clerk = MadeUpSchool.clerk.id
        hub.store.saveLogin(HubLogin("clerk", clerk, true), PASSWORD)
        withPages { browser ->
            browser.signIn("clerk", PASSWORD)
            withServer(hub) { newPhone ->
                val first = newPhone().pair(MadeUpSchool.teachers[0].id)
                val second = newPhone().pair(MadeUpSchool.teachers[1].id)
                val marks = learners.drop(1).map { first.event(Payload.Attendance(session, it.id, AttendanceStatus.PRESENT)) }
                first.upload(*marks.toTypedArray(), first.event(Payload.Submitted(session, classA.members)))
                val pack = "/packs/attendance?date=$TODAY"
                val row = "tr:contains(${learners[0].sasamsNumber})"
                val item = browser.get(pack).page.select(row).single().select("input[name=item]").attr("value")
                browser.ok("/packs/tick", "item" to item, "view" to "fixes")

                hub.clock.advance(MINUTE)
                first.upload(first.event(Payload.Attendance(session, learners[0].id, AttendanceStatus.LATE)))
                assertTrue("Present. Remove the absence" in browser.get("/packs/fixes").text)
                browser.ok("/packs/untick", "item" to item, "view" to "fixes")
                assertTrue("Nothing to fix" in browser.get("/packs/fixes").text)

                second.upload(second.event(Payload.Attendance(session, learners[1].id, AttendanceStatus.ABSENT)))
                assertEquals(listOf(TODAY), hub.store.datesMarkedByDifferentPeople())
                val history = hub.store.registerEvents(TODAY, TODAY, learners[1].id).map { it.event.payload }
                assertEquals(2, history.count { it is Payload.Attendance })
                assertEquals(1, history.count { it is Payload.Submitted })
                assertTrue(learners[1].surname in browser.get("/conflicts").text)
                browser.ok(
                    "/conflicts/settle", "group" to classA.id.value, "date" to "$TODAY", "period" to "",
                    "learner" to learners[1].id.value, "status" to "ABSENT", "reason" to "",
                )
                assertTrue("No conflicts" in browser.get("/conflicts").text)
                assertEquals(1, browser.get(pack).page.select("tr:contains(${learners[1].sasamsNumber})").size)
            }
        }
    }

    private companion object {
        const val PASSWORD = "made-up-password"
    }
}
