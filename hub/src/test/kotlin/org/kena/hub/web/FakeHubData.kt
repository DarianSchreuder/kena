package org.kena.hub.web

import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.encodeToJsonElement
import org.kena.core.*
import org.kena.hub.data.*

/** MadeUpSchool in memory, behaving as the KDoc of [HubData] says. Event times come from [now]. */
class FakeHubData : HubData {
    override val zone: ZoneId = ZoneId.of("Africa/Johannesburg")
    var now: Long = at("2027-01-20T07:45")

    fun at(local: String): Long = LocalDateTime.parse(local).atZone(ZoneId.of("Africa/Johannesburg")).toInstant().toEpochMilli()

    private val loginList = mutableListOf<Pair<HubLogin, String>>()
    val peopleList = MadeUpSchool.people.toMutableList()
    val learnerList = MadeUpSchool.learners.toMutableList()
    val groupList = (MadeUpSchool.registerClasses + MadeUpSchool.subjectGroups).toMutableList()
    val cardList = MadeUpSchool.cards.toMutableList()
    val codeList = MadeUpSchool.codes.toMutableList()
    val events = mutableListOf<TimedEvent>()
    val problemList = mutableListOf<Problem>()
    val refusedList = mutableListOf<RefusedUpload>()
    private val capturedList = mutableListOf<CapturedItem>()
    val phoneList = mutableListOf<Phone>()
    private val photos = mutableMapOf<LearnerId, ByteArray>()
    private var address: String? = null
    var backup = BackupStatus(null, null, null, null)
    var lastPassphraseLength = 0
    var applied: Pair<ColumnMapping, Boolean>? = null
    private var sequence = 0L

    @Synchronized override fun hasLogins() = loginList.isNotEmpty()
    @Synchronized override fun logins() = loginList.map { it.first }

    @Synchronized override fun checkLogin(username: String, password: String): HubLogin? {
        val (login, expected) = loginList.firstOrNull { it.first.username.equals(username, true) } ?: return null
        val active = login.person == null || peopleList.any { it.id == login.person && it.active }
        return login.takeIf { expected == password && active }
    }

    @Synchronized override fun saveLogin(login: HubLogin, password: String) {
        val rest = loginList.filter { !it.first.username.equals(login.username, true) }
        if (!login.isAdmin && rest.none { it.first.isAdmin }) throw HubDataException("The hub needs an administrator.")
        loginList.clear()
        loginList.addAll(rest)
        loginList.add(login to password)
    }

    @Synchronized override fun deleteLogin(username: String) {
        loginList.removeAll { it.first.username == username }
    }

    @Synchronized override fun people() = peopleList.toList()

    @Synchronized override fun savePerson(person: Person) {
        peopleList.removeAll { it.id == person.id }
        peopleList.add(person)
    }

    @Synchronized override fun learners() = learnerList.toList()
    @Synchronized override fun groups() = groupList.toList()

    @Synchronized override fun setGroupActive(group: GroupId, active: Boolean) {
        val i = groupList.indexOfFirst { it.id == group }
        if (groupList[i].kind != GroupKind.SUBJECT) throw HubDataException("Register classes come from the import.")
        groupList[i] = groupList[i].copy(active = active)
    }

    @Synchronized override fun cards() = cardList.toList()
    @Synchronized override fun codes() = codeList.toList()

    @Synchronized override fun saveCode(code: IncidentCode) {
        codeList.removeAll { it.code == code.code }
        codeList.add(code)
    }

    @Synchronized override fun photo(learner: LearnerId) = photos[learner]

    @Synchronized override fun savePhoto(learner: LearnerId, jpeg: ByteArray): String {
        if (jpeg.size < 2 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) {
            throw HubDataException("That is not a JPEG photo.")
        }
        photos[learner] = jpeg
        val version = UUID.randomUUID().toString()
        val i = learnerList.indexOfFirst { it.id == learner }
        learnerList[i] = learnerList[i].copy(photoVersion = version)
        return version
    }

    @Synchronized override fun issueQrCards(learners: List<LearnerId>, by: PersonId): List<LinkedCard> = learners
        .filter { learner -> cardList.none { it.learner == learner && it.active && it.card is QrCard } }
        .map { learner ->
            val card = QrCard.random()
            record(by, Payload.CardLinked(learner, listOf(card)))
            LinkedCard(card, learner)
        }

    private fun schoolLevel(code: String) = codeList.firstOrNull { it.code == code }?.level

    /** Checks an event as `POST /v1/events` would, then stores it. */
    @Synchronized fun upload(by: PersonId, payload: Payload, replaces: EventId? = null, atMillis: Long = now): Event {
        val person = peopleList.firstOrNull { it.id == by } ?: throw HubDataException("Unknown person.")
        val device = DeviceId("hub-${by.value}")
        val event = Event(EventId.random(), device, by, ++sequence, atMillis, 0, payload, replaces)
        val received = receive(0, KenaJson.encodeToJsonElement(event).jsonObject, device, person)
        if (received is Received.Refused) throw HubDataException("Not allowed: ${received.refusal.reason}")
        if (replaces != null) {
            val original = events.firstOrNull { it.event.id == replaces }?.event
                ?: throw HubDataException("The event to replace is not on the hub.")
            if (!mayReplace(original, event, person, ::schoolLevel)) throw HubDataException("Not allowed.")
        }
        events.add(TimedEvent(event, atMillis))
        when (payload) {
            is Payload.CardBlocked -> cardList.replaceAll { if (it.card == payload.card) it.copy(active = false) else it }
            is Payload.CardLinked -> payload.cards.forEach { cardList.add(LinkedCard(it, payload.learner)) }
            else -> Unit
        }
        return event
    }

    override fun record(by: PersonId, payload: Payload, replaces: EventId?): Event = upload(by, payload, replaces)

    /** [roots] and everything that corrects or withdraws them, directly or through other corrections. */
    private fun withCorrections(roots: List<TimedEvent>): List<TimedEvent> {
        val ids = roots.mapTo(mutableSetOf()) { it.event.id }
        do {
            val more = events.filter { it.event.replaces in ids && it.event.id !in ids }
            more.forEach { ids.add(it.event.id) }
        } while (more.isNotEmpty())
        return events.filter { it.event.id in ids }
    }

    @Synchronized override fun registerEvents(from: LocalDate, to: LocalDate, learner: LearnerId?) = withCorrections(
        events.filter {
            when (val p = it.event.payload) {
                is Payload.Attendance -> p.session.date in from..to && (learner == null || p.learner == learner)
                is Payload.Submitted -> p.session.date in from..to
                else -> false
            }
        },
    )

    @Synchronized override fun datesMarkedByDifferentPeople(): List<LocalDate> = events
        .mapNotNull { timed -> (timed.event.payload as? Payload.Attendance)?.let { it to timed.event.person } }
        .groupBy({ it.first.session to it.first.learner }, { it.second })
        .filterValues { it.distinct().size > 1 }.keys.map { it.first.date }.distinct().sorted()

    @Synchronized override fun incidentEvents(from: LocalDate, to: LocalDate): List<TimedEvent> {
        val first = events.filter {
            it.event.payload is Payload.Incident && it.event.replaces == null &&
                java.time.Instant.ofEpochMilli(it.hubTimeMillis).atZone(zone).toLocalDate() in from..to
        }
        val incidents = withCorrections(first)
        val ids = incidents.mapTo(mutableSetOf()) { it.event.id }
        val reviews = events.filter { (it.event.payload as? Payload.IncidentReview)?.incident in ids }
        return (incidents + withCorrections(reviews)).distinct()
    }

    @Synchronized override fun problems(includeResolved: Boolean) = problemList.filter { includeResolved || !it.resolved }
    @Synchronized override fun resolveProblem(id: Long, by: PersonId) {
        problemList.replaceAll { if (it.id == id) it.copy(resolved = true) else it }
    }
    @Synchronized override fun refusedUploads(includeResolved: Boolean) =
        refusedList.filter { includeResolved || !it.resolved }
    @Synchronized override fun resolveRefused(id: Long, by: PersonId) {
        refusedList.replaceAll { if (it.id == id) it.copy(resolved = true) else it }
    }

    val failedList = mutableListOf<FailedEvent>()
    val retried = mutableListOf<Long?>()
    var unsettled = emptySet<MarkKey>()
    @Synchronized override fun failedEvents(includeResolved: Boolean) = failedList.filter { includeResolved || !it.resolved }
    @Synchronized override fun resolveFailed(id: Long, by: PersonId) {
        failedList.replaceAll { if (it.id == id) it.copy(resolved = true) else it }
    }
    @Synchronized override fun retryFailed(id: Long?): Int {
        retried += id
        return 0
    }
    @Synchronized override fun unsettledMarks(from: LocalDate, to: LocalDate) =
        unsettled.filterTo(mutableSetOf()) { it.session.date in from..to }

    val carriedList = mutableListOf<CarriedPhone>()
    val matched = mutableListOf<Pair<String, CarriedChoice?>>()
    val accepted = mutableListOf<Triple<DeviceId, PersonId, String>>()
    @Synchronized override fun carriedRecords() = carriedList.toList()
    @Synchronized override fun matchCarried(device: DeviceId, kind: CarriedKind, oldId: String, choice: CarriedChoice?) {
        matched += oldId to choice
    }
    @Synchronized override fun acceptCarried(device: DeviceId, oldPerson: PersonId, by: String): Int {
        accepted += Triple(device, oldPerson, by)
        return 1
    }

    @Synchronized override fun captured() = capturedList.toList()
    @Synchronized override fun addCaptured(item: String, by: PersonId) {
        if (capturedList.none { it.item == item }) capturedList.add(CapturedItem(item, by, now))
    }
    @Synchronized override fun removeCaptured(item: String) {
        capturedList.removeAll { it.item == item }
    }

    @Synchronized override fun phones() = phoneList.toList()
    val invites = mutableListOf<Pair<PersonId, Boolean>>()
    override fun invite(person: PersonId, carryOver: Boolean): PairingInvite {
        invites += person to carryOver
        return PairingInvite(hubAddresses().first(), "ab".repeat(32), "INVITE-${UUID.randomUUID()}")
    }
    @Synchronized override fun setHubAddress(url: String?) {
        address = url
    }
    @Synchronized override fun hubAddresses() = listOfNotNull(address, "https://192.168.1.10:8443")
    @Synchronized override fun revokePhone(device: DeviceId) {
        phoneList.replaceAll { if (it.id == device) it.copy(revoked = true) else it }
    }
    @Synchronized override fun confirmPhone(device: DeviceId) {
        phoneList.replaceAll { if (it.id == device) it.copy(held = false) else it }
    }

    /** A "spreadsheet" here is text: a line of headings, then comma-separated rows. */
    private fun lines(file: ByteArray): List<List<String>> {
        val text = file.decodeToString()
        if (!text.startsWith("Number,")) throw HubDataException("That file cannot be read as a spreadsheet.")
        return text.trim().lines().map { it.split(',') }
    }

    override fun readSpreadsheet(file: ByteArray): SheetSummary {
        val rows = lines(file)
        val guess = ColumnMapping(0, 0, LearnerField.entries.associateWith { it.ordinal })
        return SheetSummary(listOf(SheetSummary.Sheet("Learners", 0, rows.first(), rows.drop(1).take(5))), guess)
    }

    override fun previewImport(file: ByteArray, columns: ColumnMapping): ImportPreview {
        val rows = lines(file).drop(1).map { cells ->
            fun cell(field: LearnerField) = cells[columns.columns.getValue(field)]
            ImportPreview.Row(
                cell(LearnerField.SASAMS_NUMBER), cell(LearnerField.SURNAME), cell(LearnerField.FIRST_NAMES),
                cell(LearnerField.GRADE).toInt(), cell(LearnerField.REGISTER_CLASS),
            )
        }
        val known = learners().associateBy { it.sasamsNumber }
        val inFile = rows.mapTo(mutableSetOf()) { it.sasamsNumber }
        return ImportPreview(
            added = rows.filter { it.sasamsNumber !in known },
            changed = emptyList(),
            unchanged = rows.count { it.sasamsNumber in known },
            missing = learners().filter { it.active && it.sasamsNumber !in inFile },
            problems = emptyList(),
            newClasses = emptyList(),
        )
    }

    override fun applyImport(file: ByteArray, columns: ColumnMapping, deactivateMissing: Boolean): ImportPreview {
        applied = columns to deactivateMissing
        return previewImport(file, columns)
    }

    override fun backupStatus() = backup
    override fun setUpBackup(folder: Path, passphrase: String) {
        lastPassphraseLength = passphrase.length
        backup = BackupStatus(folder, null, null, null)
    }
    var failBackup = false

    override fun backUpNow(): Path {
        check(!failBackup) { "secret detail" }
        val folder = backup.folder ?: throw HubDataException("Set up backup first.")
        val file = folder.resolve("kena.backup")
        backup = backup.copy(lastSuccessMillis = now, lastFile = file)
        return file
    }
}
