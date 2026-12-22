package org.kena.hub.real

import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.kena.core.MadeUpSchool
import org.kena.core.SequenceRange
import org.kena.hub.TODAY

/** Every phone in a school of 500 syncing at once, against the real hub process over HTTPS. */
@Timeout(300, unit = TimeUnit.SECONDS)
class LoadTest {
    @TempDir
    lateinit var folder: Path

    @Test
    fun `25 phones send a full school day at the same moment`() = load("one day each", days = 1, limitSeconds = 60)

    @Test
    fun `25 phones arrive with a week of backlog`() = load("a week of backlog each", days = 5, limitSeconds = 120)

    private fun load(name: String, days: Int, limitSeconds: Int) = Rig(folder, 500, 25).use { rig ->
        val hub = rig.hub
        val scout = rig.paired(0)
        val classes = rig.classes(scout)
        assertEquals(20, classes.size)

        // Every fifth phone goes through its own proxy, which loses the reply to its first upload.
        val lossy = (0 until 25 step 5).associateWith { FaultProxy(hub.port) }
        try {
            val phones = List(25) { i -> rig.paired(i, lossy[i]?.port ?: hub.port) }
            phones.forEachIndexed { i, phone ->
                repeat(days) { day -> recordDay(phone, classes, i, TODAY.minusDays((days - 1 - day).toLong())) }
            }
            lossy.forEach { (i, proxy) ->
                val device = phones[i].device.value
                proxy.mode = FaultProxy.Mode.DropReply { hub.count("event", "device_id = '$device'") > 0 }
            }
            rig.timings.clear()

            val times = LongArray(25)
            val ready = CountDownLatch(25)
            val go = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(25)
            val syncs = phones.mapIndexed { i, phone ->
                pool.submit {
                    ready.countDown()
                    go.await()
                    val start = System.nanoTime()
                    try {
                        phone.sync()
                        check(i !in lossy) { "The reply was not lost" }
                    } catch (e: IOException) {
                        if (i !in lossy || e is HubSaid) throw e
                        // First the very same events again, as a phone that did not ask what the hub holds would.
                        phone.uploadWaiting()
                        phone.sync()
                    }
                    times[i] = System.nanoTime() - start
                }
            }
            ready.await()
            val start = System.nanoTime()
            go.countDown()
            try {
                syncs.forEach { it.get(limitSeconds.toLong(), TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }
            val wall = System.nanoTime() - start

            lossy.values.forEach { assertEquals(1, it.drops.get(), "Replies lost") }
            assertHubHolds(hub, phones)
            phones.forEach {
                assertEquals(listOf(SequenceRange(1, it.recorded.size.toLong())), it.stored())
                assertDownloadComplete(rig, it)
            }
            assertEquals(0, hub.count("problem"), "Events listed for the clerk")
            val events = phones.sumOf { it.recorded.size }
            report(name, events, times, wall, rig.timings.toList())
            assertTrue(wall < TimeUnit.SECONDS.toNanos(limitSeconds.toLong()), "Too slow")
        } finally {
            lossy.values.forEach { it.close() }
        }
    }

    /** Against what was typed in and imported, not only against what the hub says it holds. */
    private fun assertDownloadComplete(rig: Rig, phone: SimPhone) {
        val learners = phone.learners.values.associateBy { it.id }
        assertEquals(
            rig.rows.map { it.map(Any?::toString).dropLast(1) }.toSet(),
            learners.values.map { listOf(it.sasamsNumber, it.surname, it.firstNames, "${it.grade}") }.toSet(),
        )
        assertEquals(
            rig.rows.groupBy({ it[4] as String }, { it[0] as String }).mapValues { it.value.toSet() },
            phone.groups.values.associate { g -> g.name to g.members.map { learners.getValue(it).sasamsNumber }.toSet() },
        )
        val cards = rig.hub.query("SELECT card, learner_id FROM card WHERE active = 1") { it.getString(1) to it.getString(2) }
        assertEquals(500, cards.size)
        assertEquals(cards.toSet(), phone.cards.values.filter { it.active }.map { it.card.text to it.learner.value }.toSet())
        assertEquals((rig.teachers.map { it.name } + "Head Example").toSet(), phone.people.values.map { it.name }.toSet())
        assertEquals(MadeUpSchool.codes.toSet(), phone.codes.values.toSet())
    }

    private fun report(name: String, events: Int, times: LongArray, wall: Long, requests: List<Timing>) {
        fun seconds(nanos: Long) = "%.2f s".format(nanos / 1e9)
        val slowest = requests.maxBy { it.nanos }
        val uploads = requests.filter { it.what == "POST /v1/events" }
        val text = buildString {
            appendLine("== 25 phones, $name: $events events ==")
            appendLine("total wall time: ${seconds(wall)}")
            appendLine("slowest phone: ${seconds(times.max())}, median phone: ${seconds(times.sorted()[times.size / 2])}")
            appendLine("slowest single request: ${seconds(slowest.nanos)} (${slowest.what}), ${requests.size} requests")
            appendLine("slowest upload: ${seconds(uploads.maxOf { it.nanos })}, ${uploads.size} uploads answered")
            appendLine("events per second: %.0f".format(events / (wall / 1e9)))
        }
        print(text)
        val file = File("build/reports/load-test.txt")
        file.parentFile.mkdirs()
        synchronized(lock) {
            // One file per run: the first case of this JVM starts it again.
            if (first) file.writeText("").also { first = false }
            file.appendText(text)
        }
    }

    private companion object {
        val lock = Any()
        var first = true
    }
}
