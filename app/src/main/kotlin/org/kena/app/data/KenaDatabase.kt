package org.kena.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/** Small local settings. The learner and event tables follow in M1. */
@Entity(tableName = "setting")
data class Setting(@PrimaryKey val name: String, val value: String)

@Dao
interface SettingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(setting: Setting)

    @Query("SELECT value FROM setting WHERE name = :name")
    suspend fun get(name: String): String?
}

@Database(entities = [Setting::class], version = 1)
abstract class KenaDatabase : RoomDatabase() {
    abstract fun settings(): SettingDao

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
