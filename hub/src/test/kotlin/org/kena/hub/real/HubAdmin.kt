package org.kena.hub.real

import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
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
        val ids = browser.get("/phones").page.select("select[name=person] option")
            .associate { it.text().substringBeforeLast(" (") to it.attr("value") }
        return people.map { it.copy(id = PersonId(ids.getValue(it.name))) }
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

    /** Makes a card for every learner who has none, class by class. */
    fun issueCards() {
        val classes = browser.get("/cards").page.select("form[action=/cards/issue] input[name=group]")
        classes.map { it.attr("value") }.forEach { ok("/cards/issue", "group" to it) }
    }

    /** Shows a pairing code and reads it off the QR code on the page. */
    fun invite(person: PersonId): PairingInvite {
        browser.refresh()
        val page = ok("/phones/invite", "person" to person.value).page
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

    fun page(path: String): String = browser.get(path).done(path).page.text()
}
