package org.kena.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.HubLinkRow
import org.kena.app.data.KenaDatabase
import org.kena.core.AttendanceStatus
import org.kena.core.Event
import org.kena.core.KenaJson
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.Refusal
import org.kena.core.RefusalReason
import org.kena.core.SessionKey
import org.kena.core.UploadReply

@RunWith(AndroidJUnit4::class)
class EventStoreTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "event-test"
    private lateinit var db: KenaDatabase
    private val session = SessionKey(MadeUpSchool.registerClasses[0].id, LocalDate.of(2027, 1, 20))

    private fun mark(n: Int) = Payload.Attendance(session, MadeUpSchool.learners[n].id, AttendanceStatus.PRESENT)

    @Before
    fun open() = runBlocking {
        remove()
        db = KenaDatabase.open(context, name)
    }

    @After
    fun close() {
        db.close()
        remove()
    }

    private fun remove() {
        context.deleteDatabase("$name.db")
        File(context.noBackupFilesDir, "$name.key").delete()
    }

    private suspend fun pair() = db.hubLink().save(
        HubLinkRow(url = "https://hub", pin = "", token = "t", deviceId = "d1", personId = "teacher-01", clockOffsetMillis = 7),
    )

    @Test
    fun nothingIsRecordedBeforePairing() {
        assertThrows(IllegalStateException::class.java) { runBlocking { db.events().record(mark(0), 1) } }
    }

    @Test
    fun simultaneousScansGetUnbrokenSequenceNumbers() = runBlocking {
        pair()
        (0 until 40).map { async(Dispatchers.IO) { db.events().record(mark(it), 1000L + it) } }.awaitAll()
        assertEquals((1L..40L).toList(), db.events().waiting(100).map { it.sequence })
    }

    @Test
    fun storedJsonIsTheSameEvent() = runBlocking {
        pair()
        val event = db.events().record(mark(3), 5000)
        val row = db.events().waiting(1).single()
        assertEquals(event, KenaJson.decodeFromString<Event>(row.json))
        assertEquals("2027-01-20", row.sessionDate)
        assertEquals(7L, event.clockOffsetMillis)
    }

    @Test
    fun onlyConfirmedEventsStopWaitingAndRefusedOnesAreKept() = runBlocking {
        pair()
        val events = (0..2).map { db.events().record(mark(it), 1) }
        val reply = UploadReply(listOf(events[0].id), listOf(Refusal(1, null, RefusalReason.INVALID)), 0)
        db.events().applyReply(events.map { it.id.value }, reply)

        assertEquals(listOf(events[2].id.value), db.events().waiting(10).map { it.id })
        assertEquals("INVALID", db.events().refused().single().refusal)
        db.close()
        db = KenaDatabase.open(context, name)
        assertEquals(1, db.events().waitingCount())
        assertTrue(db.events().refused().single().json.contains(events[1].id.value))
    }
}
