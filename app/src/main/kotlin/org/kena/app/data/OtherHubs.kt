package org.kena.app.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/** What this phone recorded for hubs it is no longer paired with. */
@Dao
abstract class OtherHubDao {
    /** Every device ID that is not yet known to be another hub's belongs to the hub being left. */
    @Query(
        "INSERT OR IGNORE INTO other_hub_device (deviceId, personId, hubPin) " +
            "SELECT DISTINCT deviceId, personId, :hubPin FROM event",
    )
    protected abstract suspend fun rememberDevices(hubPin: String)

    @Query(
        "INSERT OR REPLACE INTO other_hub_name (kind, id, name, number) " +
            "SELECT 'LEARNER', id, surname || ', ' || firstNames, sasamsNumber FROM learner",
    )
    protected abstract suspend fun rememberLearners()

    @Query(
        "INSERT OR REPLACE INTO other_hub_name (kind, id, name, number) " +
            "SELECT CASE kind WHEN 'REGISTER_CLASS' THEN kind ELSE 'SUBJECT_GROUP' END, id, name, NULL FROM learner_group",
    )
    protected abstract suspend fun rememberGroups()

    @Query("INSERT OR REPLACE INTO other_hub_name (kind, id, name, number) SELECT 'PERSON', id, name, NULL FROM person")
    protected abstract suspend fun rememberPeople()

    @Query("DELETE FROM other_hub_device WHERE hubPin = :hubPin")
    protected abstract suspend fun returnTo(hubPin: String)

    /** Call before the lists of the hub being left are cleared. */
    @Transaction
    open suspend fun leave(oldPin: String, newPin: String) {
        rememberDevices(oldPin)
        rememberLearners()
        rememberGroups()
        rememberPeople()
        returnTo(newPin)
    }

    /** The pairing this phone last had with that hub, if it recorded anything under it. */
    @Query(
        "SELECT d.* FROM other_hub_device d JOIN event e ON e.deviceId = d.deviceId WHERE d.hubPin = :hubPin " +
            "ORDER BY e.sequence DESC LIMIT 1",
    )
    abstract suspend fun lastWith(hubPin: String): OtherHubDevice?

    @Query("SELECT * FROM other_hub_name WHERE id IN (:ids)")
    abstract suspend fun names(ids: Collection<String>): List<OtherHubName>
}
