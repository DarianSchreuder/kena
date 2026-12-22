package org.kena.hub.web

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.jsoup.nodes.Element
import org.junit.jupiter.api.Test
import org.kena.core.AttendanceStatus
import org.kena.core.DeviceId
import org.kena.core.KenaJson
import org.kena.core.LearnerId
import org.kena.core.MadeUpSchool
import org.kena.core.PairingInvite
import org.kena.core.Payload
import org.kena.core.PersonId
import org.kena.core.QrCard
import org.kena.core.SessionKey
import org.kena.core.buildRegister
import org.kena.hub.data.Phone

private val DATE = LocalDate.parse("2027-01-20")

/** Reads a QR code back from the drawing in the page. */
internal fun decode(svg: Element): String {
    val size = svg.attr("viewBox").split(' ')[2].toInt()
    val scale = 4
    val pixels = IntArray(size * scale * size * scale) { 0xFFFFFF }
    for (match in Regex("""M(\d+) (\d+)h1""").findAll(svg.selectFirst("path")!!.attr("d"))) {
        val (x, y) = match.destructured
        for (dy in 0 until scale) for (dx in 0 until scale) {
            pixels[(y.toInt() * scale + dy) * size * scale + x.toInt() * scale + dx] = 0
        }
    }
    val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size * scale, size * scale, pixels)))
    return QRCodeReader().decode(image, mapOf(DecodeHintType.PURE_BARCODE to true, DecodeHintType.CHARACTER_SET to "UTF-8")).text
}

/** The white border, in modules, on the left of the code. */
private fun quietZone(svg: Element) =
    Regex("""M(\d+) """).findAll(svg.selectFirst("path")!!.attr("d")).minOf { it.groupValues[1].toInt() }

private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

class PageTest : WebTest() {
    private val first = MadeUpSchool.learners[0]
    private val classA = MadeUpSchool.registerClasses[0]
    private val teacher = MadeUpSchool.teachers[0].id
    private val other = MadeUpSchool.teachers[1].id
    private val clerkId = MadeUpSchool.clerk.id
    private val rollCall = SessionKey(classA.id, DATE)

    private fun mark(by: PersonId, status: AttendanceStatus, at: String = "2027-01-20T07:50", learner: LearnerId = first.id) =
        hub.upload(by, Payload.Attendance(rollCall, learner, status), atMillis = hub.at(at))

    private fun entry() =
        buildRegister(rollCall, classA.members, hub.registerEvents(DATE, DATE)).learners.getValue(first.id)

    private fun Browser.settle(status: AttendanceStatus): Answer {
        refresh("/conflicts")
        return post(
            "/conflicts/settle",
            "group" to classA.id.value, "date" to "$DATE", "period" to "", "learner" to first.id.value,
            "status" to status.name, "reason" to "Checked the class",
        )
    }

    @Test
    fun `learners can be found by several words`() {
        val clerk = signedIn("clerk")
        val rows = clerk.get("/learners?q=${encode("Acacia Amber")}").page.select("tbody tr")
        assertEquals(listOf("Acacia, Amber"), rows.map { it.selectFirst("a")!!.text() })
        assertEquals(200, clerk.get("/learners?q=zzzz").code)
    }

    @Test
    fun `a photo can be uploaded and is served only as a picture`() {
        val clerk = signedIn("clerk")
        val path = "/learners/${first.id.value}"
        val photo = byteArrayOf(-1, -40, 13, 10, 45, 45, 0, 127, -128, 13, 10)
        clerk.refresh(path)
        assertEquals(400, clerk.upload("$path/photo", "photo", "not a photo".toByteArray()).code)
        assertEquals(path, clerk.upload("$path/photo", "photo", photo).location)
        val served = clerk.get("$path/photo")
        assertEquals("image/jpeg", served.headers["Content-Type"])
        assertTrue(photo.contentEquals(served.bytes), "Every byte arrives unchanged")
        assertNotNull(clerk.get(path).page.selectFirst("img.photo"))
        assertEquals(404, clerk.get("/learners/learner-002/photo").code)
    }

    @Test
    fun `card sheets hold ten cards with the token and nothing else in the code`() {
        val clerk = signedIn("clerk")
        val page = clerk.get("/cards/print?group=${classA.id.value}").page
        assertEquals(listOf(10, 10, 5), page.select(".sheet").map { it.select(".card").size })
        val cards = page.select(".card")
        val tokens = hub.cards().filter { it.active }.associate { it.learner to (it.card as? QrCard)?.token }
        cards.forEach { card ->
            val name = card.selectFirst(".name")!!.text()
            val learner = hub.learners().single { "${it.firstNames} ${it.surname}" == name }
            val svg = card.selectFirst("svg")!!
            val token = hub.cards().first { it.learner == learner.id && it.card is QrCard }.card as QrCard
            assertEquals(token.token, decode(svg))
            assertEquals(4, quietZone(svg))
            assertEquals("8A", card.selectFirst(".class")!!.text())
        }
        assertTrue(tokens.isNotEmpty())
        assertFalse("TEST000" in clerk.get("/cards/print?group=${classA.id.value}").text)
        val surnames = cards.map { it.selectFirst(".name")!!.text().substringAfter(' ') }
        assertEquals(surnames.sorted(), surnames)
    }

    @Test
    fun `a card can be blocked and replaced`() {
        val clerk = signedIn("clerk")
        fun qr() = hub.cards().filter { it.learner == first.id && it.card is QrCard }
        val old = qr().single().card
        clerk.refresh("/learners/${first.id.value}")
        clerk.post("/cards/reissue", "learner" to first.id.value)
        assertEquals(listOf(false, true), qr().map { it.active })
        assertNotEquals(old, qr().last().card)
        clerk.post("/cards/block", "learner" to first.id.value, "card" to qr().last().card.text)
        assertTrue(qr().none { it.active })
        assertEquals(400, clerk.get("/cards/print?learner=${first.id.value}").code)
        clerk.post("/cards/issue", "learner" to first.id.value)
        assertEquals(1, qr().count { it.active })
        // Blocking and issuing were recorded as the clerk's own events.
        assertTrue(hub.events.all { it.event.person == clerkId })
    }

    @Test
    fun `the pairing code holds the invite`() {
        val admin = signedIn("admin")
        admin.refresh("/phones")
        val page = admin.post("/phones/invite", "person" to teacher.value).page
        val svg = page.selectFirst(".invite svg")!!
        val invite = KenaJson.decodeFromString<PairingInvite>(decode(svg))
        assertEquals("https://192.168.1.10:8443", invite.url)
        assertTrue(invite.code.startsWith("INVITE-"))
        assertEquals(4, quietZone(svg))

        assertEquals(400, admin.post("/phones/address", "url" to "javascript:alert(1)").code)
        admin.post("/phones/address", "url" to "https://10.1.1.5:8443/")
        assertEquals("https://10.1.1.5:8443", hub.hubAddresses().first())

        hub.phoneList.add(Phone(DeviceId("phone-1"), teacher, "Made-up phone", hub.now, null, false))
        admin.post("/phones/revoke", "device" to "phone-1")
        assertTrue(hub.phones().single().revoked)
    }

    @Test
    fun `settling a conflict between two teachers really settles it`() {
        mark(teacher, AttendanceStatus.PRESENT)
        mark(other, AttendanceStatus.ABSENT, "2027-01-20T07:55")
        assertTrue(entry().conflict)
        val clerk = signedIn("clerk")
        assertTrue("Acacia, Amber" in clerk.get("/conflicts").text)

        assertEquals("/conflicts", clerk.settle(AttendanceStatus.PRESENT).location)

        assertEquals(false to AttendanceStatus.PRESENT, entry().conflict to entry().status)
        assertTrue("No conflicts." in clerk.get("/conflicts").text)
        assertEquals(400, clerk.settle(AttendanceStatus.ABSENT).code)
        assertEquals(3, hub.events.size)
    }

    @Test
    fun `the clerk can settle a conflict that includes their own mark`() {
        mark(clerkId, AttendanceStatus.ABSENT)
        mark(teacher, AttendanceStatus.PRESENT, "2027-01-20T07:55")
        assertTrue(entry().conflict)

        // Choosing what the clerk had said before must settle it too.
        signedIn("clerk").settle(AttendanceStatus.ABSENT)

        assertEquals(false to AttendanceStatus.ABSENT, entry().conflict to entry().status)
    }

    @Test
    fun `marks from a phone with a fast clock are settled as well`() {
        mark(teacher, AttendanceStatus.PRESENT, "2027-01-21T07:00")
        mark(other, AttendanceStatus.ABSENT, "2027-01-21T08:00")

        signedIn("clerk").settle(AttendanceStatus.LATE)

        assertEquals(false to AttendanceStatus.LATE, entry().conflict to entry().status)
    }

    @Test
    fun `only the principal's side decides level 5`() {
        val incident = hub.upload(teacher, Payload.Incident(first.id, "D501", 5, 50))
        val deputy = signedIn("deputy")
        deputy.refresh("/reviews")
        deputy.post("/reviews/decide", "incident" to incident.id.value, "accepted" to "false")
        assertTrue("Rejected" in deputy.get("/reviews").text)
        deputy.post("/reviews/decide", "incident" to incident.id.value, "accepted" to "true")
        assertEquals(listOf(false, true), hub.events.mapNotNull { (it.event.payload as? Payload.IncidentReview)?.accepted })
        assertEquals(400, deputy.post("/reviews/decide", "incident" to "other", "accepted" to "true").code)
    }

    private fun submitWithAbsentee() {
        classA.members.drop(1).forEach { mark(teacher, AttendanceStatus.PRESENT, learner = it) }
        hub.upload(teacher, Payload.Submitted(rollCall, classA.members))
    }

    @Test
    fun `ticking off, correcting and fixing on the pack pages`() {
        submitWithAbsentee()
        val clerk = signedIn("clerk")
        val path = "/packs/attendance?date=$DATE"
        val item = clerk.get(path).page.selectFirst("input[name=item]")!!.attr("value")
        val ticked = clerk.post("/packs/tick", "item" to item, "view" to "attendance", "date" to "$DATE")
        assertEquals(path, ticked.location)
        assertTrue("Captured" in clerk.get(path).text)
        assertEquals(listOf(item), hub.captured().map { it.item })

        // Weeks later the learner turns out to have been there.
        hub.now = hub.at("2027-03-01T09:00")
        mark(clerkId, AttendanceStatus.PRESENT, "2027-03-01T09:00")
        val later = signedIn("clerk")
        assertTrue("lines to fix in SA-SAMS" in later.get("/").text)
        for (page in listOf("/packs/fixes", "/packs/attendance", "/packs/incidents")) {
            assertTrue("Remove the absence" in later.get(page).text, page)
        }
        later.refresh("/packs/fixes")
        assertEquals("/packs/fixes", later.post("/packs/untick", "item" to item, "view" to "fixes").location)
        assertTrue("Nothing to fix." in later.get("/packs/fixes").text)
    }

    @Test
    fun `ticks are checked and never lead somewhere else`() {
        val clerk = signedIn("clerk")
        assertEquals(400, clerk.post("/packs/tick", "item" to "nonsense").code)
        val item = "absence|$DATE|${first.id.value}|ABSENT||${classA.id.value}"
        val answer = clerk.post("/packs/tick", "item" to item, "view" to "https://evil.example", "date" to "x")
        assertEquals("/packs/fixes", answer.location)
        assertEquals(400, clerk.post("/packs/tick", "item" to item, "view" to "attendance", "date" to "//evil").code)
    }

    @Test
    fun `the packs download as Excel`() {
        submitWithAbsentee()
        hub.upload(teacher, Payload.Incident(first.id, "D101", 1, 1, "=HYPERLINK(\"x\")"))
        val clerk = signedIn("clerk")
        val attendance = clerk.get("/packs/attendance.xlsx?date=$DATE")
        assertTrue("attendance-$DATE.xlsx" in attendance.headers["Content-Disposition"].orEmpty())
        XSSFWorkbook(ByteArrayInputStream(attendance.bytes)).use { book ->
            assertEquals("TEST00001", book.getSheet("Absent").getRow(1).getCell(2).stringCellValue)
        }
        val incidents = clerk.get("/packs/incidents.xlsx?from=$DATE&to=$DATE")
        XSSFWorkbook(ByteArrayInputStream(incidents.bytes)).use { book ->
            assertEquals("'=HYPERLINK(\"x\")", book.getSheet("Incidents").getRow(1).getCell(10).stringCellValue)
        }
        assertEquals(400, clerk.get("/packs/incidents?from=2027-02-01&to=2027-01-01").code)
        assertEquals(400, clerk.get("/packs/attendance?date=tomorrow").code)
    }

    @Test
    fun `registers show what is missing`() {
        classA.members.take(2).forEach { mark(teacher, AttendanceStatus.PRESENT, learner = it) }
        val classB = MadeUpSchool.registerClasses[1]
        hub.upload(other, Payload.Submitted(SessionKey(classB.id, DATE), classB.members))
        val maths = MadeUpSchool.subjectGroups[0]
        hub.upload(teacher, Payload.Attendance(SessionKey(maths.id, DATE, 3), maths.members[0], AttendanceStatus.ABSENT))

        val rows = signedIn("clerk").get("/registers?date=$DATE").page.select("tbody tr").map { it.text() }

        assertTrue(rows.any { it.startsWith("8A Not submitted: 2 marks") }, "$rows")
        assertTrue(rows.any { it.startsWith("8B Submitted") })
        assertTrue(rows.any { it.startsWith("8C Not started") })
        assertTrue(rows.any { it.startsWith("${maths.name} 3 1") })
    }

    private val spreadsheet = "Number,Surname,Names,Grade,Class\nTEST00001,Acacia,Amber,8,8A\nTEST09999,Fig,New,8,8A\n"

    private fun Browser.preview(): Answer {
        refresh("/import")
        assertEquals("/import/columns?sheet=0", upload("/import/upload", "file", spreadsheet.toByteArray()).location)
        val upload = get("/import/columns?sheet=0").page.selectFirst("input[name=upload]")!!.attr("value")
        val columns = listOf("SASAMS_NUMBER", "SURNAME", "FIRST_NAMES", "GRADE", "REGISTER_CLASS")
            .mapIndexed { i, field -> field to "$i" }
        return post("/import/preview", "upload" to upload, "sheet" to "0", *columns.toTypedArray())
    }

    @Test
    fun `an import is previewed, confirmed and then forgotten`() {
        val admin = signedIn("admin")
        val preview = admin.preview()
        assertTrue("1 new, 0 changed, 1 unchanged, 499 not in the file" in preview.text, preview.text.take(2000))
        val box = preview.page.selectFirst("input[name=deactivate]")!!
        assertFalse(box.hasAttr("checked"))
        assertTrue("499 learners" in box.parent()!!.text())
        val upload = preview.page.selectFirst("form[action=/import/apply] input[name=upload]")!!.attr("value")
        assertEquals(400, admin.post("/import/apply", "upload" to "other").code)
        assertEquals(null, hub.applied)

        assertEquals(200, admin.post("/import/apply", "upload" to upload).code)
        assertEquals(false, hub.applied!!.second)
        assertEquals(400, admin.get("/import/columns?sheet=0").code)

        admin.preview()
        admin.post("/import/apply", "upload" to admin.get("/import/columns").page.selectFirst("input[name=upload]")!!.attr("value"), "deactivate" to "yes")
        assertEquals(true, hub.applied!!.second)
    }

    @Test
    fun `an unreadable file is refused and columns may not be used twice`() {
        val admin = signedIn("admin")
        admin.refresh("/import")
        assertEquals(400, admin.upload("/import/upload", "file", "junk".toByteArray()).code)
        admin.refresh("/import")
        admin.upload("/import/upload", "file", spreadsheet.toByteArray())
        val upload = admin.get("/import/columns").page.selectFirst("input[name=upload]")!!.attr("value")
        val same = listOf("SASAMS_NUMBER", "SURNAME", "FIRST_NAMES", "GRADE", "REGISTER_CLASS").map { it to "0" }
        assertEquals(400, admin.post("/import/preview", "upload" to upload, "sheet" to "0", *same.toTypedArray()).code)
        admin.post("/import/cancel")
        assertEquals(400, admin.get("/import/columns").code)
    }

    @Test
    fun `people and logins never lose the last administrator`() {
        val head = signedIn("head")
        head.refresh("/people")
        head.post("/logins/delete", "username" to "admin")
        assertEquals(400, head.post("/logins/delete", "username" to "head").code)
        val principal = MadeUpSchool.principal.id.value
        val left = head.post("/people/save", "id" to principal, "name" to "Principal Example", "role" to "PRINCIPAL")
        assertEquals(400, left.code)
        val demoted = head.post("/logins/save", "username" to "head", "password" to PASSWORD, "person" to principal)
        assertEquals(400, demoted.code)

        head.post("/people/save", "name" to "New Teacher", "role" to "TEACHER", "active" to "yes")
        assertTrue(hub.people().any { it.name == "New Teacher" && it.active })
        head.post("/logins/save", "username" to "second", "password" to PASSWORD, "person" to "", "admin" to "yes")
        assertTrue(hub.logins().any { it.username == "second" && it.isAdmin })
    }

    @Test
    fun `codes, groups, problems and backup can be managed`() {
        val head = signedIn("head")
        head.refresh("/codes")
        head.post("/codes/save", "code" to "D999", "description" to "Made up", "kind" to "DEMERIT", "level" to "2", "points" to "3", "active" to "yes")
        assertEquals(3, hub.codes().first { it.code == "D999" }.points)
        assertEquals(400, head.post("/codes/save", "code" to "M9", "description" to "x", "kind" to "MERIT", "level" to "2", "points" to "1").code)

        val subject = MadeUpSchool.subjectGroups[0].id
        head.refresh("/groups")
        head.post("/groups/active", "group" to subject.value, "active" to "false")
        assertFalse(hub.groups().first { it.id == subject }.active)
        assertEquals(400, head.post("/groups/active", "group" to classA.id.value, "active" to "false").code)

        hub.refusedList.add(
            org.kena.hub.data.RefusedUpload(7, DeviceId("p"), org.kena.core.RefusalReason.INVALID, hub.now, "{}", false),
        )
        head.refresh("/problems")
        head.post("/refused/resolve", "id" to "7")
        assertTrue(hub.refusedUploads().isEmpty())

        assertTrue("has not been set up" in head.get("/backup").text)
        head.post("/backup/setup", "folder" to "relative", "passphrase" to PASSWORD, "again" to PASSWORD)
        assertEquals(null, hub.backup.folder)
        head.post("/backup/setup", "folder" to "/tmp/made-up", "passphrase" to PASSWORD, "again" to PASSWORD)
        assertTrue("No backup has been made" in head.get("/backup").text)
        head.post("/backup/run")
        assertFalse("48 hours" in head.get("/backup").text)
        hub.now += 49 * 60 * 60 * 1000L
        assertTrue("48 hours" in signedIn("head").get("/backup").text)
    }
}
