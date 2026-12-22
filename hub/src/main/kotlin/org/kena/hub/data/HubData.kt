package org.kena.hub.data

import java.nio.file.Path
import java.time.LocalDate
import java.time.ZoneId
import org.kena.core.CarriedKind
import org.kena.core.DeviceId
import org.kena.core.Event
import org.kena.core.EventId
import org.kena.core.Group
import org.kena.core.GroupId
import org.kena.core.IncidentCode
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.LinkedCard
import org.kena.core.MarkKey
import org.kena.core.PairingInvite
import org.kena.core.Payload
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.RefusalReason
import org.kena.core.TimedEvent

/**
 * Everything the web pages and capture packs may ask of the hub. Package A implements it on the database;
 * package B uses only this. Safe to call from several threads.
 *
 * It does not check who is asking. The web pages must do that. The exception is [record], which applies the
 * same rules as an upload from a phone.
 */
interface HubData {
    val zone: ZoneId

    // --- Logins for the web pages ---
    /** False on a new hub: show first-time setup. */
    fun hasLogins(): Boolean
    fun logins(): List<HubLogin>

    /** Null if the name or password is wrong, or the linked person is no longer active. Takes the same time either way. */
    fun checkLogin(username: String, password: String): HubLogin?

    /** Adds or replaces. Throws [HubDataException] if this would leave the hub without an admin. */
    fun saveLogin(login: HubLogin, password: String)
    fun deleteLogin(username: String)

    // --- School records. Lists include inactive records; check `active`. ---
    fun people(): List<Person>
    fun savePerson(person: Person)
    fun learners(): List<Learner>
    fun groups(): List<Group>

    /** Only subject groups; register classes come from the import. */
    fun setGroupActive(group: GroupId, active: Boolean)
    fun cards(): List<LinkedCard>
    fun codes(): List<IncidentCode>
    fun saveCode(code: IncidentCode)
    fun photo(learner: LearnerId): ByteArray?

    /** Checks, shrinks and saves a JPEG, and returns its version. Throws [HubDataException] if it is not a usable photo. */
    fun savePhoto(learner: LearnerId, jpeg: ByteArray): String

    /** Makes a QR card for each learner without an active one, recorded as events by [by]. Returns the new cards. */
    fun issueQrCards(learners: List<LearnerId>, by: PersonId): List<LinkedCard>

    // --- Events ---
    /**
     * Records something done on the hub's own pages, such as a correction, incident review, card or group
     * change. Throws [HubDataException] if the rules do not allow it. Stored and applied exactly like an upload.
     */
    fun record(by: PersonId, payload: Payload, replaces: EventId? = null): Event

    /**
     * Every attendance mark and submission whose session date is in the range, and every event that corrects
     * or withdraws one of them, directly or through other corrections. Safe to pass to `buildRegister`.
     * With [learner], other learners' marks are left out, so only that learner's entry can be relied on.
     */
    fun registerEvents(from: LocalDate, to: LocalDate, learner: LearnerId? = null): List<TimedEvent>

    /**
     * Dates on which different people marked the same learner in the same session. Only these can hold a
     * conflict, but not all of them do: `buildRegister` decides. It saves reading a whole year of events.
     */
    fun datesMarkedByDifferentPeople(): List<LocalDate>

    /**
     * Every incident recorded in the range (by hub time in [zone]), with all its corrections, withdrawals and
     * reviews whenever they were made. A correction made later than [to] is therefore included, and an incident
     * corrected in the range but first recorded before it is not. Safe to pass to `buildIncidents`.
     */
    fun incidentEvents(from: LocalDate, to: LocalDate): List<TimedEvent>

    /** Things for the clerk to look at, oldest first. */
    fun problems(includeResolved: Boolean = false): List<Problem>
    fun resolveProblem(id: Long, by: PersonId)
    fun refusedUploads(includeResolved: Boolean = false): List<RefusedUpload>
    fun resolveRefused(id: Long, by: PersonId)

    /** Events the hub could not store although it was working, oldest first. */
    fun failedEvents(includeResolved: Boolean = false): List<FailedEvent>
    fun resolveFailed(id: Long, by: PersonId)

    /** Tries one again, or all with null. Returns how many are now stored. */
    fun retryFailed(id: Long? = null): Int

    /**
     * Marks for sessions in the range that the hub received but could not store or refused, and that nobody has
     * dealt with yet. Those learners' registers cannot be relied on.
     */
    fun unsettledMarks(from: LocalDate, to: LocalDate): Set<MarkKey>

    // --- What the clerk has already typed into SA-SAMS ---
    fun captured(): List<CapturedItem>

    /** Does nothing if the item is already there. */
    fun addCaptured(item: String, by: PersonId)
    fun removeCaptured(item: String)

    // --- Phones ---
    /** Phones only, not the hub's own devices. */
    fun phones(): List<Phone>

    /** [carryOver] lets the phone hand over what it recorded for a hub that is lost. See [carriedRecords]. */
    fun invite(person: PersonId, carryOver: Boolean = false): PairingInvite

    /** Address phones should use, such as `https://192.168.1.10:8443`. Null uses a guess from the PC's own addresses. */
    fun setHubAddress(url: String?)
    fun hubAddresses(): List<String>
    fun revokePhone(device: DeviceId)

    /** Lets a phone in again after a restore. */
    fun confirmPhone(device: DeviceId)

    // --- Records from a lost hub ---
    /** What phones handed over. None of it counts until accepted. */
    fun carriedRecords(): List<CarriedPhone>

    /** Says what an ID of the lost hub is here. Null takes the choice back. Throws if [newId] is not on the hub. */
    fun matchCarried(device: DeviceId, kind: CarriedKind, oldId: String, choice: CarriedChoice?)

    /**
     * Records what the phone's own person made on the lost hub, as that person, and returns how many. Records that
     * name someone or something without a match stay behind, each with the reason.
     */
    fun acceptCarried(device: DeviceId, oldPerson: PersonId, by: String): Int

    // --- Learner import from Excel ---
    /** Column headings and a guess at what each means. Throws [HubDataException] if the file cannot be read. */
    fun readSpreadsheet(file: ByteArray): SheetSummary

    /** Changes nothing. */
    fun previewImport(file: ByteArray, columns: ColumnMapping): ImportPreview

    /** Reads the file again and applies it in one transaction. Learners not in the file stay active unless asked. */
    fun applyImport(file: ByteArray, columns: ColumnMapping, deactivateMissing: Boolean): ImportPreview

    // --- Backup ---
    fun backupStatus(): BackupStatus

    /** The passphrase itself is not kept. Without it a backup cannot be opened. */
    fun setUpBackup(folder: Path, passphrase: String)
    fun backUpNow(): Path
}

/** The message is plain English and safe to show to the user. */
class HubDataException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** [person] is null for an admin who has no role in the school. */
data class HubLogin(val username: String, val person: PersonId?, val isAdmin: Boolean)

data class Phone(
    val id: DeviceId,
    val person: PersonId,
    val name: String,
    val pairedAtMillis: Long,
    val lastSeenMillis: Long?,
    val revoked: Boolean,
    /** The hub was restored and nobody has confirmed this phone since. */
    val held: Boolean = false,
    /** How many records for another hub the phone said it holds when it was paired. */
    val elsewhere: Int = 0,
    val mayCarry: Boolean = false,
)

/** [json] is untrusted text from a phone. [error] is only the kind of error. */
data class FailedEvent(
    val id: Long,
    val device: DeviceId,
    val error: String,
    val firstMillis: Long,
    val lastMillis: Long,
    val tries: Int,
    val json: String,
    val resolved: Boolean,
)

/** What one phone handed over. [person] is whom it belongs to here, and the only one its records can go to. */
data class CarriedPhone(
    val device: DeviceId,
    val person: PersonId,
    val records: List<CarriedRecords>,
    val names: List<CarriedMatch>,
)

/** What one person recorded on the phone for a lost hub. [oldName] is what the phone says that person is called. */
data class CarriedRecords(
    val oldPerson: PersonId,
    val oldName: String,
    val total: Int,
    val accepted: Int,
    /** When they were made, by the phone's idea of hub time. */
    val firstMillis: Long,
    val lastMillis: Long,
    /** Why records that somebody tried to accept stayed behind, with how many. */
    val notes: Map<String, Int>,
)

/** A learner or group of the lost hub. A null [newId] means nobody knows what it is here. */
data class CarriedMatch(
    val kind: CarriedKind,
    val oldId: String,
    val name: String,
    val number: String?,
    val newId: String?,
    /** Chosen by a person, and not found by the hub itself. */
    val chosen: Boolean,
)

sealed interface CarriedChoice {
    data class Is(val newId: String) : CarriedChoice

    /** It is not on this hub. The records are kept under the old ID and listed as problems. */
    data object NotHere : CarriedChoice
}

enum class ProblemKind { CARD_TAKEN, UNKNOWN_CARD, UNKNOWN_LEARNER, UNKNOWN_GROUP, UNKNOWN_CODE, GROUP_NOT_ALLOWED, TIME_UNCERTAIN }

/** [detail] is the ID, code or card concerned. */
data class Problem(val id: Long, val event: TimedEvent, val kind: ProblemKind, val detail: String, val resolved: Boolean)

/** [json] is untrusted text from a phone. */
data class RefusedUpload(
    val id: Long,
    val device: DeviceId,
    val reason: RefusalReason,
    val receivedMillis: Long,
    val json: String,
    val resolved: Boolean,
)

data class CapturedItem(val item: String, val by: PersonId, val atMillis: Long)

enum class LearnerField { SASAMS_NUMBER, SURNAME, FIRST_NAMES, GRADE, REGISTER_CLASS }

/** Which column holds each field. All five are needed. Sheets, rows and columns are counted from 0. */
data class ColumnMapping(val sheet: Int, val headerRow: Int, val columns: Map<LearnerField, Int>)

data class SheetSummary(val sheets: List<Sheet>, val guess: ColumnMapping?) {
    data class Sheet(val name: String, val headerRow: Int, val headings: List<String>, val sample: List<List<String>>)
}

data class ImportPreview(
    val added: List<Row>,
    val changed: List<Change>,
    val unchanged: Int,
    /** Active on the hub but not in this file. */
    val missing: List<Learner>,
    /** Rows that will be skipped, with the reason. */
    val problems: List<RowProblem>,
    val newClasses: List<String>,
) {
    data class Row(val sasamsNumber: String, val surname: String, val firstNames: String, val grade: Int, val registerClass: String)
    data class Change(val before: Learner, val classBefore: String?, val after: Row)

    /** [row] is the row number as Excel shows it. */
    data class RowProblem(val row: Int, val message: String)
}

data class BackupStatus(
    val folder: Path?,
    val lastSuccessMillis: Long?,
    val lastFile: Path?,
    /** Why the last attempt failed, if it did. */
    val lastError: String?,
)
