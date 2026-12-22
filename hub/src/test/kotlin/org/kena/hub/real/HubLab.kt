package org.kena.hub.real

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.io.path.absolutePathString
import kotlin.io.path.readBytes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.kena.core.DeviceId
import org.kena.core.KenaJson
import org.kena.core.MadeUpSchool
import org.kena.core.PairingInvite
import org.kena.hub.web.decode

private const val PASSPHRASE = "made up words only"
private const val MAIN = "main"

/** Made up of what the lab understands: strings, numbers, booleans, lists, maps and nothing. */
private fun json(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Map<*, *> -> JsonObject(value.entries.associate { it.key.toString() to json(it.value) })
    is Iterable<*> -> JsonArray(value.map(::json))
    else -> error("Cannot write ${value::class}")
}

/** The class list with other surnames or numbers for some learners. Both maps go from the number in the file. */
private fun changed(workbook: ByteArray, surnames: Map<String, String>, numbers: Map<String, String>): ByteArray {
    val open = (surnames.keys + numbers.keys).toMutableSet()
    val out = ByteArrayOutputStream()
    WorkbookFactory.create(ByteArrayInputStream(workbook)).use { book ->
        for (row in book.getSheetAt(0)) {
            val number = row.getCell(0)?.let(DataFormatter()::formatCellValue) ?: continue
            if (!open.remove(number)) continue
            surnames[number]?.let { row.getCell(1).setCellValue(it) }
            numbers[number]?.let { row.getCell(0).setCellValue(it) }
        }
        book.write(out)
    }
    require(open.isEmpty()) { "Not in the class list: $open" }
    return out.toByteArray()
}

/** One school's hub: the real process, its admin at the pages, and the proxy that phones go through. */
private class LabHub(private val folder: Path, workbook: ByteArray) : AutoCloseable {
    val hub: HubProcess = startOnFreePorts()
    val admin = HubAdmin(hub)
    val proxy = FaultProxy(hub.port)
    private val drive = folder.resolve("drive")
    private var lastBackup: Path? = null
    private var restores = 0

    /** Where the emulator finds this hub. */
    val url = "https://10.0.2.2:${proxy.port}"
    val learners: Int

    init {
        try {
            admin.setUp()
            learners = admin.importFile(workbook)
            admin.addPeople(MadeUpSchool.teachers.take(3) + MadeUpSchool.clerk)
            admin.addCodes(MadeUpSchool.codes)
            admin.issueCards()
            admin.setAddress(url)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** Another program may take a port between finding it free and using it. */
    private fun startOnFreePorts(): HubProcess {
        repeat(3) { attempt ->
            val made = HubProcess(folder.resolve("data"), folder.resolve("hub.log"))
            try {
                return made.start()
            } catch (e: IllegalStateException) {
                made.close()
                if (attempt == 2 || "Address already in use" !in made.logText()) throw e
            }
        }
        error("Not reached")
    }

    fun start() {
        hub.start()
        admin.signIn()
    }

    fun setUpBackup() = admin.setUpBackup(drive, PASSPHRASE)

    fun backUpNow(): Path = admin.backUpNow(drive).also { lastBackup = it }

    /** Loses what the hub has now and starts it again from the backup. Phones are then held. */
    fun restore(file: Path?) {
        val backup = checkNotNull(file ?: lastBackup) { "There is no backup yet" }
        if (hub.alive) hub.kill()
        hub.restore(backup, PASSPHRASE, folder.resolve("restored-${++restores}"))
        start()
    }

    fun invite(person: String, carryOver: Boolean): PairingInvite {
        val people = admin.people()
        return admin.invite(checkNotNull(people[person]) { "Nobody is called $person, only ${people.keys}" }, carryOver)
    }

    // --- What the pages show ---

    private fun Element.cells(): List<String> = select("> td").map { it.text() }

    private fun Document.rows(vararg headings: String): List<Element> = select("table")
        .filter { table -> table.select("th").map { it.text() } == headings.toList() }
        .flatMap { it.select("tbody tr") }

    /** The Phones page. A revoked phone has no button, so its ID is not on the page. */
    fun phones(): List<Map<String, Any?>> =
        admin.open("/phones").rows("Person", "Phone", "Paired", "Last seen", "State", "").map { row ->
            val c = row.cells()
            mapOf(
                "person" to c[0], "name" to c[1], "paired" to c[2], "lastSeen" to c[3], "state" to c[4],
                "device" to row.selectFirst("input[name=device]")?.attr("value"),
            )
        }

    /** The phone to act on: named by its ID, or the only one this person has in use. */
    fun device(id: String?, person: String?): DeviceId {
        if (id != null) return DeviceId(id)
        val theirs = phones().filter { it["person"] == person && it["device"] != null }
        check(theirs.size == 1) { "$person has ${theirs.size} phones in use" }
        return DeviceId(theirs.single()["device"] as String)
    }

    /** The cards as printed: what a camera reads from each QR code, and the name and class beside it. */
    fun cards(className: String?): List<Map<String, String>> {
        val sheets = admin.open("/cards").select("a[href^=/cards/print]")
            .filter { className == null || it.closest("tr")!!.cells()[0] == className }
        check(sheets.isNotEmpty()) { "No printed sheet for $className" }
        return sheets.flatMap { admin.open(it.attr("href")).select(".card") }.map { card ->
            mapOf(
                "learner" to card.select(".name").text(),
                "class" to card.select(".class").text(),
                "code" to decode(card.selectFirst("svg.qr")!!),
            )
        }
    }

    private fun packPage(date: String) = admin.open("/packs/attendance?date=$date")

    /** The tables of the pack page, each with the headings above it. */
    private fun tables(page: Document): List<Triple<String, String, Element>> {
        var part = ""
        var group = ""
        return page.select("main").single().children().mapNotNull {
            when (it.tagName()) {
                "h2" -> { part = it.text(); group = "" }
                "h3" -> group = it.text()
            }
            if (it.tagName() == "table") Triple(part, group, it) else null
        }
    }

    private fun rowsUnder(page: Document, part: String): List<Pair<String, Element>> =
        tables(page).filter { it.first == part }.flatMap { (_, group, table) -> table.select("tbody tr").map { group to it } }

    fun pack(date: String): Map<String, Any?> {
        val page = packPage(date)
        val known = setOf(FIX, NOT_READY, ABSENT, UNCHECKED)
        val unknown = tables(page).map { it.first }.toSet() - known
        check(unknown.isEmpty()) { "The lab does not know the lists $unknown" }
        return mapOf(
            "submitted" to page.select("main h3").map { it.text() },
            "notReady" to rowsUnder(page, NOT_READY).map { (_, row) ->
                row.cells().let { mapOf("class" to it[0], "learner" to it[1], "why" to it[2]) }
            },
            "absent" to rowsUnder(page, ABSENT).map { (group, row) ->
                val c = row.cells()
                mapOf(
                    "class" to group, "learner" to c[0], "number" to c[1], "mark" to c[2], "note" to c[3],
                    "captured" to (row.selectFirst("form[action=/packs/untick]") != null),
                )
            },
            "fixes" to rowsUnder(page, FIX).map { (_, row) ->
                val c = row.cells()
                mapOf("date" to c[0], "class" to c[1], "learner" to c[2], "typed" to c[3], "now" to c[4])
            },
            "unchecked" to rowsUnder(page, UNCHECKED).map { (_, row) ->
                row.cells().let { mapOf("class" to it[0], "learner" to it[1], "why" to it[2]) }
            },
        )
    }

    /** Presses the button on this learner's line. */
    fun tick(date: String, number: String, undo: Boolean) {
        val row = rowsUnder(packPage(date), ABSENT).map { it.second }.singleOrNull { it.cells()[1] == number }
        val action = if (undo) "/packs/untick" else "/packs/tick"
        admin.press(checkNotNull(row?.selectFirst("form[action=$action]")) { "No such button for $number on $date" })
    }

    /** Presses "Tick: fixed" on this learner's line under Fix in SA-SAMS. */
    fun fixed(date: String, number: String) {
        val row = rowsUnder(packPage(date), FIX).map { it.second }.singleOrNull { it.cells()[2].endsWith("($number)") }
        admin.press(checkNotNull(row?.selectFirst("form")) { "Nothing to fix for $number" })
    }

    /** The downloaded Excel file: sheet name to its rows, headings first. */
    fun excel(date: String): Map<String, List<List<String>>> {
        val format = DataFormatter()
        return WorkbookFactory.create(ByteArrayInputStream(admin.download("/packs/attendance.xlsx?date=$date"))).use { book ->
            book.associate { sheet ->
                val width = sheet.getRow(0).lastCellNum.toInt()
                sheet.sheetName to sheet.map { row -> List(width) { format.formatCellValue(row.getCell(it)) } }
            }
        }
    }

    fun registers(date: String): List<Map<String, String>> =
        admin.open("/registers?date=$date").rows("Class", "State", "By").map { row ->
            row.cells().let { mapOf("class" to it[0], "state" to it[1], "by" to it[2]) }
        }

    /** SIGKILL as soon as the hub holds [enough] phone events. */
    fun killAt(enough: Int) {
        val end = System.nanoTime() + 60_000_000_000
        while (phoneEvents() < enough) {
            check(System.nanoTime() < end) { "Only ${phoneEvents()} of $enough events came" }
            Thread.sleep(1)
        }
        hub.kill()
    }

    fun phoneEvents(): Int = hub.count("event", "device_id NOT LIKE 'hub-%'")

    override fun close() {
        proxy.close()
        hub.close()
    }

    private companion object {
        const val FIX = "Fix in SA-SAMS"
        const val NOT_READY = "Not ready: do not capture yet"
        const val ABSENT = "Absent learners"
        const val UNCHECKED = "Typed in already, but cannot be checked now"
    }
}

/**
 * Real hubs for tests that cannot start one themselves, above all those on the emulator. Every hub is the real
 * process with a [FaultProxy] in front, set up through the real pages with `testdata/made-up-learners.xlsx`.
 *
 * The control socket is plain TCP on 127.0.0.1:[port] (10.0.2.2 from the emulator). Send one JSON object on a line
 * and get one line back: `{"ok":true, …}` or `{"ok":false,"error":"…"}`. `do` names the command and `hub` the hub
 * (`main` if left out), so that there can be several at once.
 *
 * | do | also takes | answers |
 * |---|---|---|
 * | `fresh` | `surnames`, `numbers`: `00105=Other,…`, what differs from the file | a new, empty hub under that name, set up; answers as `info`. An older one of that name is gone |
 * | `info` | | `url` for the emulator, `pin`, `learners`, ports, `alive`, `now` (this PC's clock), `phoneEvents`, `refused`, `failed`, `cuts`, `drops`, `fromPhones` (bytes) |
 * | `invite` | `person` (name), `carryOver` | `url`, `pin`, `code`, from the QR code on the page |
 * | `start`, `stop`, `kill` | | as `info` |
 * | `killAt` | `events` | waits until the hub holds that many phone events and kills it at once; as `info` |
 * | `setUpBackup`; `backUpNow` | | ; `file` |
 * | `restore` | `file` (else the last one) | as `info`. What the hub had is lost and phones are held |
 * | `phones` | | `phones`: person, name, paired, lastSeen, state, device |
 * | `revoke`, `confirm` | `device`, or `person` with one phone in use | `device` |
 * | `proxy` | `mode`: `pass`, `offline`, `cut` (after `bytes` more from the phone), `dropReply` (once more phone events are stored than now; `then`: `pass` or `offline`) | as `info` |
 * | `events` | | `events`: ID to the JSON text exactly as stored |
 * | `rows` | | `rows` of phone events: id, device, person, sequence, hubTime, uncertain, json |
 * | `carried` | | `carried` from a lost hub: id, device, json, accepted, note |
 * | `cards` | `class`, `learner` (name) | `cards`: learner, class, code, read from the printed sheets |
 * | `pack` | `date` | `submitted` classes; the lists `notReady`, `absent`, `fixes`, `unchecked` as on the page |
 * | `tick`, `untick`, `fixed` | `date`, `number` | |
 * | `excel` | `date` | `sheets`: name to rows of cells, headings first |
 * | `registers` | `date` | `registers`: class, state, by |
 * | `page` | `path` | `text` and `html` of any page |
 * | `send` | `path`, `fields` | sends any form; `text` and `html` of the page after it |
 * | `quit` | | the lab stops |
 */
class HubLab(private val folder: Path, private val workbook: ByteArray) : AutoCloseable {
    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    val port: Int = server.localPort
    private val hubs = ConcurrentHashMap<String, LabHub>()
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private var made = 0
    private val finished = CountDownLatch(1)

    init {
        thread(isDaemon = true, name = "hub-lab") {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                clients += client
                thread(isDaemon = true) { serve(client) }
            }
        }
    }

    private fun serve(client: Socket) = try {
        client.use {
            val out = it.getOutputStream()
            it.getInputStream().bufferedReader().forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                out.write((answer(line).toString() + "\n").toByteArray())
                out.flush()
                if (finishing) finished.countDown()
            }
        }
    } catch (e: IOException) {
        // The test went away.
    } finally {
        clients -= client
    }

    @Volatile
    private var finishing = false

    /** One command at a time: the admin has one browser. Never throws; what went wrong is in the answer. */
    @Synchronized
    fun answer(line: String): JsonObject = try {
        val command = KenaJson.parseToJsonElement(line).jsonObject
        JsonObject(mapOf<String, JsonElement>("ok" to JsonPrimitive(true)) + json(run(command)).jsonObject)
    } catch (e: Exception) {
        json(mapOf("ok" to false, "error" to "${e::class.simpleName}: ${e.message}")).jsonObject
    }

    private fun JsonObject.optional(name: String): String? = get(name)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.text(name: String): String = requireNotNull(optional(name)) { "'$name' is missing" }

    private fun run(command: JsonObject): Map<String, Any?> {
        val name = command.optional("hub") ?: MAIN
        val doing = command.text("do")
        if (doing == "quit") {
            finishing = true
            return emptyMap()
        }
        if (doing == "fresh") {
            require(name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '-' }) { "Not a name for a hub: $name" }
            hubs.remove(name)?.close()
            fun pairs(field: String) = command.optional(field)?.split(',').orEmpty()
                .associate { it.substringBefore('=') to it.substringAfter('=') }
            val learners = changed(workbook, pairs("surnames"), pairs("numbers"))
            hubs[name] = LabHub(Files.createDirectories(folder.resolve("$name-${++made}")), learners)
            return info(name)
        }
        val lab = hub(name)
        fun page(document: Document) = mapOf("text" to document.text(), "html" to document.outerHtml())
        return when (doing) {
            "info" -> info(name)
            "start" -> { lab.start(); info(name) }
            "stop" -> { lab.hub.stop(); info(name) }
            "kill" -> { lab.hub.kill(); info(name) }
            "killAt" -> { lab.killAt(command.text("events").toInt()); info(name) }
            "invite" -> {
                val invite = lab.invite(command.text("person"), command["carryOver"]?.jsonPrimitive?.boolean ?: false)
                mapOf("url" to invite.url, "pin" to invite.pin, "code" to invite.code)
            }
            "setUpBackup" -> { lab.setUpBackup(); emptyMap() }
            "backUpNow" -> mapOf("file" to lab.backUpNow().absolutePathString())
            "restore" -> { lab.restore(command.optional("file")?.let(Path::of)); info(name) }
            "phones" -> mapOf("phones" to lab.phones())
            "revoke", "confirm" -> {
                val device = lab.device(command.optional("device"), command.optional("person"))
                if (doing == "revoke") lab.admin.revoke(device) else lab.admin.confirm(device)
                mapOf("device" to device.value)
            }
            "proxy" -> {
                lab.proxy.mode = when (val mode = command.text("mode")) {
                    "pass" -> FaultProxy.Mode.Pass
                    "offline" -> FaultProxy.Mode.Offline
                    "cut" -> FaultProxy.Mode.CutUpload(requireNotNull(command["bytes"]) { "'bytes' is missing" }.jsonPrimitive.long)
                    "dropReply" -> {
                        val before = lab.phoneEvents()
                        val then = when (val next = command.optional("then") ?: "pass") {
                            "pass" -> FaultProxy.Mode.Pass
                            "offline" -> FaultProxy.Mode.Offline
                            else -> throw IllegalArgumentException("The proxy cannot go on as '$next'")
                        }
                        FaultProxy.Mode.DropReply(then) { lab.phoneEvents() > before }
                    }
                    else -> throw IllegalArgumentException("No proxy mode '$mode'")
                }
                info(name)
            }
            "events" -> mapOf("events" to lab.hub.eventJson())
            "rows" -> mapOf(
                "rows" to lab.hub.events().values.filter { !it.device.startsWith("hub-") }.let { rows ->
                    val json = lab.hub.eventJson()
                    rows.sortedBy { it.sequence }.map {
                        mapOf(
                            "id" to it.event.id.value, "device" to it.device, "person" to it.person, "sequence" to it.sequence,
                            "hubTime" to it.hubTimeMillis, "uncertain" to it.timeUncertain, "json" to json.getValue(it.event.id.value),
                        )
                    }
                },
            )
            "carried" -> mapOf(
                "carried" to lab.hub.carried().map {
                    mapOf("id" to it.id, "device" to it.device, "json" to it.json, "accepted" to it.accepted, "note" to it.note)
                },
            )
            "cards" -> {
                val learner = command.optional("learner")
                val cards = lab.cards(command.optional("class")).filter { learner == null || it["learner"] == learner }
                check(cards.isNotEmpty()) { "No printed card for $learner" }
                mapOf("cards" to cards)
            }
            "pack" -> lab.pack(command.text("date"))
            "tick", "untick" -> { lab.tick(command.text("date"), command.text("number"), undo = doing == "untick"); emptyMap() }
            "fixed" -> { lab.fixed(command.text("date"), command.text("number")); emptyMap() }
            "excel" -> mapOf("sheets" to lab.excel(command.text("date")))
            "registers" -> mapOf("registers" to lab.registers(command.text("date")))
            "page" -> page(lab.admin.open(command.text("path")))
            "send" -> page(
                lab.admin.send(command.text("path"), command.getValue("fields").jsonObject.mapValues { it.value.jsonPrimitive.content }),
            )
            else -> throw IllegalArgumentException("No command '$doing'")
        }
    }

    private fun hub(name: String) = checkNotNull(hubs[name]) { "There is no hub '$name' yet: do 'fresh' first" }

    private fun info(name: String): Map<String, Any?> = hub(name).let {
        mapOf(
            "hub" to name, "url" to it.url, "pin" to it.hub.pin.hex, "learners" to it.learners,
            "proxyPort" to it.proxy.port, "hubPort" to it.hub.port, "webPort" to it.hub.webPort,
            "alive" to it.hub.alive, "now" to System.currentTimeMillis(), "phoneEvents" to it.phoneEvents(),
            "refused" to it.hub.count("refused_event"), "failed" to it.hub.count("failed_event"),
            "cuts" to it.proxy.cuts.get(), "drops" to it.proxy.drops.get(), "fromPhones" to it.proxy.fromPhones.get(), "log" to it.hub.log.absolutePathString(),
        )
    }

    /** Until someone sends `quit`. */
    fun awaitQuit() = finished.await()

    override fun close() {
        server.close()
        clients.forEach { it.close() }
        hubs.values.forEach { it.close() }
        finished.countDown()
    }
}

/** The class list every lab hub starts with. */
internal fun testdata(name: String): Path = Path.of(System.getProperty("kena.testdata") ?: "../testdata").resolve(name)

/**
 * `:hub:lab` runs this. With a hub `main` ready, it prints one line, `HUB LAB READY {…}`, holding the `control`
 * port, this process's `pid` and what `info` says of that hub. It runs until `quit`, or until it is killed, and
 * takes its hubs with it either way.
 */
fun main(args: Array<String>) {
    val folder = args.firstOrNull()?.let { Files.createDirectories(Path.of(it)) } ?: Files.createTempDirectory("kena-lab")
    HubLab(folder, testdata("made-up-learners.xlsx").readBytes()).use { lab ->
        val ready = lab.answer("""{"do":"fresh"}""")
        check(ready["ok"]?.jsonPrimitive?.boolean == true) { "The hub could not be set up: $ready" }
        val ports = mapOf("control" to json(lab.port), "pid" to json(ProcessHandle.current().pid())) + ready
        println("HUB LAB READY ${JsonObject(ports)}")
        System.out.flush()
        lab.awaitQuit()
    }
    println("HUB LAB STOPPED")
}
