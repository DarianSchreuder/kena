package org.kena.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase as PlainDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.KenaDatabase
import org.kena.app.data.Setting

@RunWith(AndroidJUnit4::class)
class EncryptedDatabaseTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "encryption-test"
    private val databaseFile get() = context.getDatabasePath("$name.db")
    private val keyFile get() = File(context.noBackupFilesDir, "$name.key")
    private val secret = "Made-up learner Thandi Example"

    @Before
    @After
    fun clean() {
        context.deleteDatabase("$name.db")
        keyFile.delete()
    }

    private fun writeSecret() = runBlocking {
        val database = KenaDatabase.open(context, name)
        database.settings().put(Setting("secret", secret))
        database.close()
    }

    @Test
    fun dataSurvivesReopening() = runBlocking {
        writeSecret()
        val database = KenaDatabase.open(context, name)
        assertEquals(secret, database.settings().get("secret"))
        database.close()
    }

    @Test
    fun nothingReadableIsOnDisk() {
        writeSecret()
        val files = databaseFile.parentFile!!.listFiles { file -> file.name.startsWith("$name.db") }!!
        assertTrue(databaseFile.length() > 0)
        files.forEach { file ->
            val text = file.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse("${file.name} contains the secret", secret in text)
            assertFalse("${file.name} is a plain SQLite file", text.startsWith("SQLite format 3"))
        }
    }

    @Test
    fun plainSqliteCannotReadIt() {
        writeSecret()
        // A copy, because Android's default handler deletes a file it believes is corrupt.
        val copy = File(context.cacheDir, "copy.db").also { databaseFile.copyTo(it, overwrite = true) }
        try {
            assertThrows(SQLiteException::class.java) {
                PlainDatabase.openDatabase(copy.path, null, PlainDatabase.OPEN_READONLY) { }.use {
                    it.rawQuery("SELECT count(*) FROM sqlite_master", null).use { rows -> rows.moveToFirst() }
                }
            }
        } finally {
            copy.delete()
        }
    }

    @Test
    fun aWrongKeyIsRefusedAndTheDataIsKept() {
        writeSecret()
        val wrong = Room.databaseBuilder(context, KenaDatabase::class.java, "$name.db")
            .openHelperFactory(SupportOpenHelperFactory(ByteArray(32) { 7 }))
            .build()
        assertThrows(Exception::class.java) { runBlocking { wrong.settings().get("secret") } }
        wrong.close()
        dataSurvivesAfterWrongKey()
    }

    private fun dataSurvivesAfterWrongKey() = runBlocking {
        val database = KenaDatabase.open(context, name)
        assertEquals(secret, database.settings().get("secret"))
        database.close()
    }

    @Test
    fun theStoredKeyIsItselfEncrypted() {
        writeSecret()
        val stored = keyFile.readBytes()
        val real = org.kena.app.data.DatabaseKey(context, name).loadOrCreate()
        assertEquals(12 + 32 + 16, stored.size)
        val hex = { bytes: ByteArray -> bytes.joinToString("") { "%02x".format(it) } }
        assertFalse(hex(real) in hex(stored))
    }
}
