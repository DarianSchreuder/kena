package org.kena.hub.real

import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.kena.core.DeviceId
import org.kena.core.IncidentCode
import org.kena.core.KenaJson
import org.kena.core.PairingInvite
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.hub.MAPPING
import org.kena.hub.web.Answer
import org.kena.hub.web.Browser
import org.kena.hub.web.PASSWORD
import org.kena.hub.web.decode
import org.kena.hub.workbook

/** What the school's admin does, only through the real pages. [hub] must be running. */
class HubAdmin(private val hub: HubProcess) {
    private var browser = Browser(hub.webPort)

    /** The first account: a principal who is also the administrator. */
    fun setUp() {
        browser.get("/setup")
        ok(
            "/setup", "username" to "head", "password" to PASSWORD, "again" to PASSWORD,
            "name" to "Head Example", "role" to "PRINCIPAL",
        )
        signIn()
    }

    /** Again after every restart of the hub, which forgets who was signed in. */
    fun signIn() {
        browser = Browser(hub.webPort)
        check(browser.signIn("head", PASSWORD).code == 303) { "Could not sign in" }
        browser.refresh()
    }

    private fun Answer.done(path: String) = also {
        check(code == 200 || code == 303) { "$path answered $code: ${page.select(".warning").text()}" }
    }

    private fun ok(path: String, vararg fields: Pair<String, String>) = browser.post(path, *fields).done(path)

    /** Adds the people under People and logins and returns them with the IDs the hub gave them. */
    fun addPeople(people: List<Person>): List<Person> {
        people.forEach { ok("/people/save", "id" to "", "name" to it.name, "role" to it.role.name, "active" to "yes") }
        val ids = people()
        return people.map { it.copy(id = ids.getValue(it.name)) }
    }

    fun addCodes(codes: List<IncidentCode>) = codes.forEach {
        ok(
            "/codes/save", "code" to it.code, "description" to it.description, "kind" to it.kind.name,
            "level" to it.level?.toString().orEmpty(), "points" to it.points.toString(), "active" to "yes",
        )
    }

    /** Imports rows in the columns of [org.kena.hub.HEADINGS]. */
    fun importLearners(rows: List<List<Any?>>) {
        browser.get("/import")
        val location = checkNotNull(browser.upload("/import/upload", "file", workbook(rows)).location)
        val held = browser.get(location).page.select("input[name=upload]").first()!!.attr("value")
        val columns = MAPPING.columns.map { (field, column) -> field.name to "$column" }
        val preview = ok("/import/preview", "upload" to held, "sheet" to "0", *columns.toTypedArray())
        check("${rows.size} new, 0 changed" in preview.text) { "Unexpected preview" }
        ok("/import/apply", "upload" to held)
    }

    /** Imports an Excel file with the columns the page itself suggests. Returns how many learners are new. */
    fun importFile(file: ByteArray): Int {
        browser.get("/import")
        val location = checkNotNull(browser.upload("/import/upload", "file", file).location) { "The file was not accepted" }
        val columns = browser.get(location).page.selectFirst("form[action=/import/preview]")!!
        val preview = press(columns).page
        val counts = preview.select("p").text()
        press(preview.selectFirst("form[action=/import/apply]")!!)
        return checkNotNull(Regex("""(\d+) new""").find(counts)) { "Unexpected preview: $counts" }.groupValues[1].toInt()
    }

    /** Makes a card for every learner who has none, class by class. */
    fun issueCards() {
        val classes = browser.get("/cards").page.select("form[action=/cards/issue] input[name=group]")
        classes.map { it.attr("value") }.forEach { ok("/cards/issue", "group" to it) }
    }

    /** Shows a pairing code and reads it off the QR code on the page. */
    fun invite(person: PersonId, carryOver: Boolean = false): PairingInvite {
        browser.refresh()
        val carry = if (carryOver) arrayOf("carry" to "yes") else emptyArray()
        val page = ok("/phones/invite", "person" to person.value, *carry).page
        return KenaJson.decodeFromString(decode(checkNotNull(page.selectFirst("svg.qr"))))
    }

    fun revoke(device: DeviceId) {
        browser.refresh()
        ok("/phones/revoke", "device" to device.value)
    }

    /** Lets a phone back in after a restore. */
    fun confirm(device: DeviceId) {
        browser.refresh()
        ok("/phones/confirm", "device" to device.value)
    }

    fun setUpBackup(folder: Path, passphrase: String) {
        browser.refresh()
        ok("/backup/setup", "folder" to folder.toAbsolutePath().toString(), "passphrase" to passphrase, "again" to passphrase)
    }

    /** Presses "Back up now" and returns the new file. */
    fun backUpNow(folder: Path): Path {
        val before = folder.takeIf { java.nio.file.Files.isDirectory(it) }?.listDirectoryEntries().orEmpty().toSet()
        browser.refresh()
        ok("/backup/run")
        return (folder.listDirectoryEntries().toSet() - before).single()
    }

    fun page(path: String): String = open(path).text()

    fun open(path: String): Document = browser.get(path).done(path).page

    fun download(path: String): ByteArray = browser.get(path).done(path).bytes

    /** Fills in and sends any form of the pages. Returns the page it leads to. */
    fun send(path: String, fields: Map<String, String>): Document {
        browser.refresh()
        val answer = ok(path, *fields.toList().toTypedArray())
        return answer.location?.let(::open) ?: answer.page
    }

    /** Presses the button of a form on the page, with what the form holds. */
    fun press(form: Element): Answer {
        val fields = form.select("input[name]").filter { it.attr("type") != "checkbox" }.map { it.attr("name") to it.attr("value") } +
            form.select("select").map { it.attr("name") to it.select("option[selected]").attr("value") }
        val path = form.attr("action")
        return browser.post(path, *fields.filter { it.first != "csrf" }.toTypedArray(), csrf = fields.toMap()["csrf"]).done(path)
    }

    /** Everyone who may be given a phone, by name. */
    fun people(): Map<String, PersonId> = open("/phones").select("select[name=person] option")
        .associate { it.text().substringBeforeLast(" (") to PersonId(it.attr("value")) }

    /** The address phones are told when they pair. */
    fun setAddress(url: String) {
        browser.refresh()
        ok("/phones/address", "url" to url)
    }
}
