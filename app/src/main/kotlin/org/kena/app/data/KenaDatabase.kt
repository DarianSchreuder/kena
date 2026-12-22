package org.kena.app.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/** Small local settings. */
@Entity(tableName = "setting")
data class Setting(@PrimaryKey val name: String, val value: String)

@Dao
interface SettingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(setting: Setting)

    @Query("SELECT value FROM setting WHERE name = :name")
    suspend fun get(name: String): String?

    @Query("SELECT value FROM setting WHERE name = :name")
    fun watch(name: String): Flow<String?>

    @Query("DELETE FROM setting WHERE name = :name")
    suspend fun remove(name: String)
}

@Dao
interface HubLinkDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(link: HubLinkRow)

    @Query("SELECT * FROM hub_link WHERE id = 1")
    suspend fun get(): HubLinkRow?

    @Query("SELECT * FROM hub_link WHERE id = 1")
    fun watch(): Flow<HubLinkRow?>

    @Query("UPDATE hub_link SET url = :url, clockOffsetMillis = :offsetMillis WHERE id = 1")
    suspend fun reached(url: String, offsetMillis: Long)

    @Query("UPDATE hub_link SET url = :url WHERE id = 1")
    suspend fun setUrl(url: String)

    @Query("UPDATE hub_link SET cursor = :cursor WHERE id = 1")
    suspend fun setCursor(cursor: Long)

    @Query("UPDATE hub_link SET carryOver = :allowed WHERE id = 1")
    suspend fun setCarryOver(allowed: Boolean)
}

@Database(
    entities = [
        Setting::class, HubLinkRow::class, EventRow::class, LearnerRow::class, GroupRow::class,
        GroupMemberRow::class, CardRow::class, PersonRow::class, IncidentCodeRow::class, PhotoRow::class,
        OtherHubDevice::class, OtherHubName::class,
    ],
    version = 2,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class KenaDatabase : RoomDatabase() {
    abstract fun settings(): SettingDao
    abstract fun hubLink(): HubLinkDao
    abstract fun events(): EventDao
    abstract fun school(): SchoolDao
    abstract fun otherHubs(): OtherHubDao

    companion object {
        /** Opens the encrypted database. Do not call on the main thread. */
        fun open(context: Context, name: String = "kena"): KenaDatabase {
            System.loadLibrary("sqlcipher")
            val key = DatabaseKey(context, name).loadOrCreate()
            return Room.databaseBuilder(context, KenaDatabase::class.java, "$name.db")
                .openHelperFactory(SupportOpenHelperFactory(key))
                .build()
        }
    }
}
