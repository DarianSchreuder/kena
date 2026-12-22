package org.kena.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Copies of hub records. The hub is the owner; these can be cleared and downloaded again. */
@Entity(tableName = "learner", indices = [Index("surname", "firstNames")])
data class LearnerRow(
    @PrimaryKey val id: String,
    val sasamsNumber: String,
    val surname: String,
    val firstNames: String,
    val grade: Int,
    val photoVersion: String?,
    val active: Boolean,
)

@Entity(tableName = "learner_group")
data class GroupRow(@PrimaryKey val id: String, val name: String, val kind: String, val active: Boolean)

@Entity(tableName = "group_member", primaryKeys = ["groupId", "learnerId"], indices = [Index("learnerId")])
data class GroupMemberRow(val groupId: String, val learnerId: String)

@Entity(tableName = "card", primaryKeys = ["card", "learnerId"], indices = [Index("learnerId")])
data class CardRow(val card: String, val learnerId: String, val active: Boolean)

@Entity(tableName = "person")
data class PersonRow(@PrimaryKey val id: String, val name: String, val role: String, val active: Boolean)

@Entity(tableName = "incident_code")
data class IncidentCodeRow(
    @PrimaryKey val code: String,
    val description: String,
    val kind: String,
    val level: Int?,
    val points: Int,
    val active: Boolean,
)

enum class SyncState {
    /** Not yet confirmed by the hub. This phone may hold the only copy. */
    WAITING,
    STORED,

    /** The hub could not accept it. It is kept and shown to the teacher. */
    REFUSED,

    /**
     * The hub fails on it although it is working. It is kept, shown to the teacher and tried again now and then,
     * apart from the others so that it cannot hold them up.
     */
    SET_ASIDE,
}

/** In [EventRow.refusal] of an event that is set aside: the hub has a copy and shows it to the clerk. */
const val HUB_HAS_COPY = "HUB_HAS_COPY"

/** Events made on this phone. Never cleared by a download. [json] is what is sent; the rest is for searching. */
@Entity(
    tableName = "event",
    indices = [Index("sequence", unique = true), Index("syncState"), Index("sessionDate", "groupId"), Index("learnerId")],
)
data class EventRow(
    @PrimaryKey val id: String,
    /** Who and what made it. A phone can be paired again for someone else, so this is not always the current link. */
    val deviceId: String,
    val personId: String,
    val sequence: Long,
    val phoneTimeMillis: Long,
    val clockOffsetMillis: Long,
    val replaces: String?,
    val learnerId: String?,
    val groupId: String?,
    val sessionDate: String?,
    val period: Int?,
    val json: String,
    val syncState: SyncState = SyncState.WAITING,
    val refusal: String? = null,
    /** In how many syncs the hub failed on this event alone although it stored others. */
    @ColumnInfo(defaultValue = "0") val tries: Int = 0,
    /** Hub time when it last failed on this event, for whatever reason. */
    val triedMillis: Long? = null,
)

/** What sending needs to know about an event before its content is read. */
data class Unsent(
    val id: String,
    val replaces: String?,
    val learnerId: String?,
    val groupId: String?,
    val sessionDate: String?,
    val period: Int?,
    val syncState: SyncState,
    val refusal: String?,
    val tries: Int,
    val triedMillis: Long?,
)

/** A device ID this phone had with another hub than the one it is paired with now. Its events were made for that hub. */
@Entity(tableName = "other_hub_device")
data class OtherHubDevice(@PrimaryKey val deviceId: String, val personId: String, val hubPin: String)

/**
 * What an ID meant on another hub, saved before that hub's lists are cleared. If that hub is lost, this is the
 * only way to tell who the events are about.
 */
@Entity(tableName = "other_hub_name", primaryKeys = ["kind", "id"])
data class OtherHubName(val kind: String, val id: String, val name: String, val number: String?)

/**
 * A learner's photo, inside the encrypted database. [version] is null for a photo taken on this phone that
 * the hub does not have yet; such a photo is never cleared by a download.
 */
@Entity(tableName = "photo")
data class PhotoRow(@PrimaryKey val learnerId: String, val version: String?, val jpeg: ByteArray)

/** The hub this phone is paired with. One row at most. */
@Entity(tableName = "hub_link")
data class HubLinkRow(
    @PrimaryKey val id: Int = 1,
    val url: String,
    val pin: String,
    val token: String,
    val deviceId: String,
    val personId: String,
    val clockOffsetMillis: Long,
    val cursor: Long = 0,
    /** Someone at this hub allowed the phone to hand over what it recorded for another, lost hub. */
    @ColumnInfo(defaultValue = "0") val carryOver: Boolean = false,
)
