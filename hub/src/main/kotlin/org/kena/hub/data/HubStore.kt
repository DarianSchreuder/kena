package org.kena.hub.data

import java.nio.file.Path
import java.security.SecureRandom
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlin.io.path.createDirectories
import org.kena.core.CertificatePin
import org.kena.core.DeviceId
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.GroupId
import org.kena.core.IncidentCode
import org.kena.core.LearnerId
import org.kena.core.LinkedCard
import org.kena.core.PairRequest
import org.kena.core.Payload
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.QrCard
import org.kena.core.UploadReply
import org.kena.core.UploadRequest
import org.kena.hub.backup.Backups
import org.kena.hub.importer.Spreadsheet

/**
 * The hub's data in `hub.db` inside [folder]. [pin] and [port] go into pairing invites. Tests set [clock],
 * [random] and a cheaper [keyIterations].
 */
class HubStore(
    folder: Path,
    pin: CertificatePin,
    port: Int,
    override val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: Clock = Clock.systemUTC(),
    private val random: SecureRandom = SecureRandom(),
    keyIterations: Int = 600_000,
) : HubData, AutoCloseable {
    private val db = Db(HubDatabase.open(folder.createDirectories().resolve(Backups.DATABASE)))
    private val accounts = Accounts(db, Passwords(keyIterations, random))
    private val records = Records(db)
    private val events = EventLog(db, accounts, records, Effects(db, records), zone, ::now)
    private val devices = Devices(db, accounts, pin, port, random, ::now)
    private val changes = Changes(db, accounts, records, events, ::now)
    private val imports = LearnerImport(db, records)
    private val backups = Backups(db, folder, zone, random, keyIterations, ::now)

    fun now(): Long = clock.millis()

    override fun close() = db.close()

    // --- The phone API ---
    fun pair(request: PairRequest): PairOutcome = devices.pair(request)
    fun authenticate(token: String): Caller? = devices.authenticate(token)
    fun upload(caller: Caller, request: UploadRequest): UploadReply = events.upload(caller.device, caller.person, request)
    fun changes(device: DeviceId, since: Long): ChangesPage = changes.page(device, since)
    fun hasLearner(learner: LearnerId): Boolean = records.learnerExists(learner)

    // --- HubData ---
    override fun hasLogins() = accounts.hasLogins()
    override fun logins() = accounts.logins()
    override fun checkLogin(username: String, password: String) = accounts.checkLogin(username, password)
    override fun saveLogin(login: HubLogin, password: String) = accounts.saveLogin(login, password)
    override fun deleteLogin(username: String) = accounts.deleteLogin(username)

    override fun people() = accounts.people()
    override fun savePerson(person: Person) = accounts.savePerson(person)
    override fun learners() = records.learners()
    override fun groups() = records.groups()
    override fun setGroupActive(group: GroupId, active: Boolean) = records.setGroupActive(group, active)
    override fun cards() = records.cards()
    override fun codes() = records.codes()
    override fun saveCode(code: IncidentCode) = records.saveCode(code)
    override fun photo(learner: LearnerId) = records.photo(learner)
    override fun savePhoto(learner: LearnerId, jpeg: ByteArray) = records.savePhoto(learner, jpeg)

    override fun issueQrCards(learners: List<LearnerId>, by: PersonId): List<LinkedCard> = db.write {
        accounts.requireActivePerson(by)
        val without = records.learners().filter { it.active }.mapTo(mutableSetOf()) { it.id }
        without -= records.cards().filter { it.active && it.card is QrCard }.mapTo(mutableSetOf()) { it.learner }
        learners.distinct().filter { it in without }.map { learner ->
            val card = QrCard.random(random)
            events.record(by, Payload.CardLinked(learner, listOf(card)), null)
            LinkedCard(card, learner)
        }
    }

    override fun record(by: PersonId, payload: Payload, replaces: EventId?): Event = events.record(by, payload, replaces)
    override fun registerEvents(from: LocalDate, to: LocalDate, learner: LearnerId?) =
        events.registerEvents(from, to, learner)
    override fun datesMarkedByDifferentPeople() = events.datesMarkedByDifferentPeople()
    override fun incidentEvents(from: LocalDate, to: LocalDate) = events.incidentEvents(from, to)
    override fun problems(includeResolved: Boolean) = events.problems(includeResolved)
    override fun resolveProblem(id: Long, by: PersonId) {
        events.resolveProblem(id, by)
    }
    override fun refusedUploads(includeResolved: Boolean) = events.refusedUploads(includeResolved)
    override fun resolveRefused(id: Long, by: PersonId) {
        events.resolveRefused(id, by)
    }

    override fun captured() = records.captured()
    override fun addCaptured(item: String, by: PersonId) {
        accounts.requirePerson(by)
        records.addCaptured(item, by, now())
    }
    override fun removeCaptured(item: String) {
        records.removeCaptured(item)
    }

    override fun phones() = devices.phones()
    override fun invite(person: PersonId) = devices.invite(person)
    override fun setHubAddress(url: String?) = devices.setAddress(url)
    override fun hubAddresses() = devices.addresses()
    override fun revokePhone(device: DeviceId) {
        devices.revoke(device)
    }

    override fun readSpreadsheet(file: ByteArray) = Spreadsheet.summarise(file)
    override fun previewImport(file: ByteArray, columns: ColumnMapping) = imports.preview(file, columns)
    override fun applyImport(file: ByteArray, columns: ColumnMapping, deactivateMissing: Boolean) =
        imports.apply(file, columns, deactivateMissing)

    override fun backupStatus() = backups.status()
    override fun setUpBackup(folder: Path, passphrase: String) = backups.setUp(folder, passphrase)
    override fun backUpNow() = backups.backUpNow()
}
