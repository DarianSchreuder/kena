package org.kena.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** The downloaded school records and the photos. Replacing is safe here: the hub owns these rows. */
@Dao
interface SchoolDao {
    @Query("SELECT * FROM learner ORDER BY surname, firstNames")
    fun watchLearners(): Flow<List<LearnerRow>>

    @Query("SELECT * FROM learner")
    suspend fun learners(): List<LearnerRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putLearners(rows: List<LearnerRow>)

    @Query("UPDATE learner SET photoVersion = :version WHERE id = :id")
    suspend fun setPhotoVersion(id: String, version: String)

    @Query("SELECT * FROM learner_group ORDER BY name")
    fun watchGroups(): Flow<List<GroupRow>>

    @Query("SELECT * FROM learner_group")
    suspend fun groups(): List<GroupRow>

    @Query("SELECT * FROM learner_group WHERE id = :id")
    suspend fun group(id: String): GroupRow?

    @Query("SELECT * FROM group_member")
    fun watchMembers(): Flow<List<GroupMemberRow>>

    @Query("SELECT learnerId FROM group_member WHERE groupId = :group")
    suspend fun members(group: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putGroup(row: GroupRow)

    @Query("DELETE FROM group_member WHERE groupId = :group")
    suspend fun clearMembers(group: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMembers(rows: List<GroupMemberRow>)

    @Query("SELECT * FROM card")
    fun watchCards(): Flow<List<CardRow>>

    @Query("SELECT * FROM card")
    suspend fun cards(): List<CardRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putCard(row: CardRow)

    @Query("DELETE FROM card WHERE card = :card AND learnerId != :learner AND active = 1")
    suspend fun removeOtherOwners(card: String, learner: String)

    @Query("UPDATE card SET active = 0 WHERE card = :card")
    suspend fun blockCard(card: String)

    @Query("SELECT * FROM person WHERE id = :id")
    suspend fun person(id: String): PersonRow?

    @Query("SELECT * FROM person WHERE id = :id")
    fun watchPerson(id: String): Flow<PersonRow?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPeople(rows: List<PersonRow>)

    @Query("SELECT * FROM incident_code ORDER BY level, code")
    fun watchCodes(): Flow<List<IncidentCodeRow>>

    @Query("SELECT * FROM incident_code")
    suspend fun codes(): List<IncidentCodeRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putCodes(rows: List<IncidentCodeRow>)

    @Query("SELECT * FROM photo WHERE learnerId = :learner")
    fun watchPhoto(learner: String): Flow<PhotoRow?>

    @Query("SELECT * FROM photo WHERE learnerId = :learner")
    suspend fun photo(learner: String): PhotoRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPhoto(row: PhotoRow)

    /** Taken on this phone and not yet on the hub. */
    @Query("SELECT learnerId FROM photo WHERE version IS NULL")
    suspend fun photosToUpload(): List<String>

    /** Does nothing if another photo was taken while this one was being sent. */
    @Query("UPDATE photo SET version = :version WHERE learnerId = :learner AND version IS NULL AND jpeg = :jpeg")
    suspend fun markUploaded(learner: String, jpeg: ByteArray, version: String): Int

    /** In no particular order, so that one photo the hub cannot give does not hold up the others. */
    @Query(
        "SELECT l.* FROM learner l LEFT JOIN photo p ON p.learnerId = l.id " +
            "WHERE l.active = 1 AND l.photoVersion IS NOT NULL " +
            "AND (p.learnerId IS NULL OR (p.version IS NOT NULL AND p.version != l.photoVersion)) " +
            "ORDER BY random() LIMIT :limit",
    )
    suspend fun photosToDownload(limit: Int): List<LearnerRow>

    @Query("DELETE FROM learner")
    suspend fun clearLearners()

    @Query("DELETE FROM learner_group")
    suspend fun clearGroups()

    @Query("DELETE FROM group_member")
    suspend fun clearAllMembers()

    @Query("DELETE FROM card")
    suspend fun clearCards()

    @Query("DELETE FROM person")
    suspend fun clearPeople()

    @Query("DELETE FROM incident_code")
    suspend fun clearCodes()

    @Query("DELETE FROM photo WHERE version IS NOT NULL")
    suspend fun clearDownloadedPhotos()
}
