package org.kena.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.DatabaseKey
import org.kena.app.data.EventRow
import org.kena.app.data.HubLinkRow
import org.kena.app.data.KenaDatabase
import org.kena.app.data.Setting
import org.kena.core.MadeUpSchool
import org.kena.core.Payload

@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "migration-test"

    @Before
    @After
    fun clean() {
        context.deleteDatabase("$name.db")
        File(context.noBackupFilesDir, "$name.key").delete()
    }

    private suspend fun <T> use(block: suspend (KenaDatabase) -> T): T {
        val db = KenaDatabase.open(context, name)
        return try {
            block(db)
        } finally {
            db.close()
        }
    }

    /** Takes out everything version 2 added, so that the file is as the first version of the app left it. */
    private fun backToVersion1() {
        val path = context.getDatabasePath("$name.db").path
        val key = DatabaseKey(context, name).loadOrCreate()
        val db = SQLiteDatabase.openDatabase(path, key, null, SQLiteDatabase.OPEN_READWRITE, null, null)
        try {
            db.execSQL("ALTER TABLE event DROP COLUMN tries")
            db.execSQL("ALTER TABLE event DROP COLUMN triedMillis")
            db.execSQL("ALTER TABLE hub_link DROP COLUMN carryOver")
            db.execSQL("DROP TABLE other_hub_device")
            db.execSQL("DROP TABLE other_hub_name")
            // From app/schemas/.../1.json.
            db.execSQL("UPDATE room_master_table SET identity_hash = '025fcde40975ab5b538351a59961d959'")
            db.execSQL("PRAGMA user_version = 1")
            assertEquals(1, db.version)
        } finally {
            db.close()
        }
    }

    @Test
    fun aPhoneWithTheFirstVersionKeepsItsWaitingEventsAndItsPairing() = runBlocking {
        val link = HubLinkRow(1, "https://localhost:8443", "ab".repeat(32), "token-1", "device-1", "teacher-01", 1234, 77)
        var before = emptyList<EventRow>()
        use { db ->
            db.hubLink().save(link)
            db.settings().put(Setting("made-up", "kept"))
            repeat(3) { db.events().record(Payload.Incident(MadeUpSchool.learners[it].id, "D101", 1, 1), 1_000L + it) }
            before = db.events().waiting(10)
        }
        backToVersion1()

        use { db ->
            assertEquals(3, before.size)
            assertEquals(before, db.events().waiting(10))
            assertEquals(link, db.hubLink().get())
            assertEquals("kept", db.settings().get("made-up"))
            assertEquals(3, db.events().unsent().size)
            // Numbering goes on where it stopped.
            assertEquals(4L, db.events().record(Payload.Incident(MadeUpSchool.learners[3].id, "D101", 1, 1), 2_000).sequence)
        }
    }
}
