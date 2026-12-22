package org.kena.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.PinCheck
import org.kena.app.data.PinStore
import org.kena.app.sync.SyncSchedule
import org.kena.app.sync.SyncWorker
import org.kena.app.ui.Kena

@RunWith(AndroidJUnit4::class)
class PinAndWorkerTest {
    private lateinit var phone: TestPhone

    @Before
    fun open() {
        phone = TestPhone()
        Kena.install(phone.app)
    }

    @After
    fun close() {
        Kena.install(null)
        phone.close()
    }

    @Test
    fun thePinIsStoredOnlyAsAHash() = runBlocking {
        phone.app.pins.set("4826")

        assertFalse("4826" in phone.db.settings().get(PinStore.HASH)!!)
        assertEquals(PinCheck.Right, phone.app.pins.check("4826"))
        assertEquals(PinCheck.Wrong(0), phone.app.pins.check("4827"))
    }

    @Test
    fun wrongTriesMakeTheWaitGrowAndARestartDoesNotShortenIt() = runBlocking {
        val pins = phone.app.pins
        pins.set("4826")
        repeat(4) { assertEquals(PinCheck.Wrong(0), pins.check("0000")) }
        assertEquals(PinCheck.Wrong(30_000), pins.check("0000"))
        // Not looked at, even though it is right.
        assertTrue(pins.check("4826") is PinCheck.Wait)

        // A restart starts the wait again in full, and the phone's clock plays no part.
        val restarted = phone.newContainer().pins
        phone.clockAheadMillis = 24 * 60 * 60_000
        assertTrue(restarted.waitRemaining() > 25_000)

        phone.waitedMillis += 31_000
        assertEquals(PinCheck.Wrong(60_000), restarted.check("0000"))
        phone.waitedMillis += 61_000
        assertEquals(PinCheck.Right, restarted.check("4826"))
        assertEquals(PinCheck.Wrong(0), restarted.check("0000"))
    }

    @Test
    fun theWorkerRetriesWhenTheHubCannotBeReachedAndSucceedsWhenItCan() = runBlocking {
        val worker = { TestListenableWorkerBuilder<SyncWorker>(phone.context).build() }
        FakeHub().use { hub ->
            phone.link(hub)
            assertEquals(ListenableWorker.Result.success(), worker().doWork())
            hub.revoked = true
            assertEquals(ListenableWorker.Result.success(), worker().doWork())
        }
        assertEquals(ListenableWorker.Result.retry(), worker().doWork())
    }

    @Test
    fun syncIsScheduledOnceAndWithoutANetworkCondition() {
        val configuration = Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(phone.context, configuration)

        repeat(3) { SyncSchedule.soon(phone.context) }
        repeat(2) { SyncSchedule.periodic(phone.context) }

        val manager = WorkManager.getInstance(phone.context)
        for (name in listOf(SyncSchedule.SOON, SyncSchedule.PERIODIC)) {
            val work = manager.getWorkInfosForUniqueWork(name).get().single()
            assertEquals(name, NetworkType.NOT_REQUIRED, work.constraints.requiredNetworkType)
        }
    }
}
