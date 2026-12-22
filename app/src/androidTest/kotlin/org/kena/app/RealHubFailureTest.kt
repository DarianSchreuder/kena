package org.kena.app

import android.Manifest
import android.os.Build
import android.util.Log
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import java.io.Closeable
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.EventRow
import org.kena.app.data.SyncState
import org.kena.app.data.event
import org.kena.app.sync.PairOutcome
import org.kena.app.sync.SyncOutcome
import org.kena.app.sync.SyncSettings
import org.kena.app.sync.typedInvite
import org.kena.app.ui.AppContainer
import org.kena.core.AttendanceStatus
import org.kena.core.Event
import org.kena.core.GroupId
import org.kena.core.KenaJson
import org.kena.core.LearnerId
import org.kena.core.Payload
import org.kena.core.PersonId
import org.kena.core.SessionKey
import org.kena.core.TimedEvent
import org.kena.core.buildRegister
import org.kena.core.learners
import org.kena.core.withIds

private const val TAG = "RealHubFailureTest"
private const val AMBER = "Teacher Amber"
private const val BASIL = "Teacher Basil"
private const val HOUR = 60 * 60 * 1000L

/** How far a time may be off: the network and rounding, and nothing like the hours a wrong clock makes. */
private const val CLOSE = 10_000L

/**
 * Every way a sync can fail, with the app's own database, recording, pairing and sync against a real hub, which the
 * test breaks through the hub lab. Nothing recorded may get lost, doubled or changed: each test ends by comparing
 * the hub's event log with the phone's database. The same with a simulated phone is SyncFailureTest in `:hub`.
 *
 * Needs the argument `labPort`; tools/m3-check.sh gives it. Every test has a hub of its own.
 */
@RunWith(AndroidJUnit4::class)
class RealHubFailureTest {
    @get:Rule
    val localNetwork: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 37) GrantPermissionRule.grant(Manifest.permission.ACCESS_LOCAL_NETWORK)
        else GrantPermissionRule.grant()

    /** Read once, so that a run over midnight stays on one school day. */
    private val today = LocalDate.now()
    private val open = mutableListOf<Closeable>()
    private lateinit var lab: HubLabClient

    @Before
    fun startHub() {
        lab = hub("failures")
        lab.ask("fresh")
    }

    @After
    fun close() = open.asReversed().forEach { it.close() }

    private fun hub(name: String) = HubLabClient(name).also { open += it }

    // --- The phone ---

    /** One teacher's phone. Its clock can be set, and nothing is sent until the test says so. */
    private inner class Phone(name: String) : Closeable {
        private val phone = TestPhone(name)
        val db = phone.db
        val app = AppContainer(
            phone.context, db, discover = { emptyList() }, now = { System.currentTimeMillis() + phone.clockAheadMillis },
            sendSoon = {}, pinIterations = 1000,
        )

        init {
            // Notes every time the hub confirms an event, so that sending again what was confirmed before shows.
            sql("CREATE TABLE test_confirmed (n INTEGER PRIMARY KEY, id TEXT NOT NULL)")
            sql(
                "CREATE TRIGGER test_note AFTER UPDATE OF syncState ON event WHEN new.syncState = 'STORED' " +
                    "BEGIN INSERT INTO test_confirmed (id) VALUES (new.id); END",
            )
        }

        fun sql(text: String) = db.openHelper.writableDatabase.execSQL(text)

        fun clockAhead(millis: Long) {
            phone.clockAheadMillis = millis
        }

        private fun strings(query: String): List<String> =
            db.query(query, null).use { rows -> List(rows.count) { rows.moveToNext(); rows.getString(0) } }

        /** IDs in the order the hub confirmed them, since the last [forgetConfirmed]. */
        fun confirmed(): List<String> = strings("SELECT id FROM test_confirmed ORDER BY n")

        fun forgetConfirmed() = sql("DELETE FROM test_confirmed")

        suspend fun rows(): List<EventRow> =
            strings("SELECT id FROM event").chunked(500).flatMap { db.events().byIds(it) }.sortedBy { it.sequence }

        /** What must never change, whatever happens: who made it, its number and its JSON. */
        suspend fun content() = rows().map { listOf(it.id, it.deviceId, it.personId, it.sequence, it.json) }

        suspend fun ids(state: SyncState) = rows().filter { it.syncState == state }.map { it.id }

        suspend fun link() = checkNotNull(db.hubLink().get())

        suspend fun setting(name: String) = db.settings().get(name)

        suspend fun pair(person: String, hub: HubLabClient = lab, carryOver: Boolean = false): PairOutcome {
            val invite = hub.ask("invite", "person" to person, "carryOver" to carryOver)
            return app.pairing.pair(typedInvite(invite.text("url"), invite.text("pin"), invite.text("code"))!!, false)
        }

        suspend fun sync(): SyncOutcome = app.engine.sync()

        suspend fun syncs() = assertEquals(SyncOutcome.Done, sync())

        suspend fun cannotSync() = sync().let { assertTrue("$it", it is SyncOutcome.Failed) }

        /** The learner's ID by SA-SAMS number, on the lists the phone has now. */
        suspend fun numbers(): Map<String, String> = db.school().learners().associate { it.sasamsNumber to it.id }

        suspend fun classes(): Map<String, String> = db.school().groups().associate { it.name to it.id }

        suspend fun session(className: String, period: Int? = null) =
            SessionKey(GroupId(classes().getValue(className)), today, period)

        suspend fun mark(
            number: String, status: AttendanceStatus, reason: String? = null, className: String = "8A", period: Int? = null,
        ): EventRow {
            app.registers.mark(session(className, period), LearnerId(numbers().getValue(number)), status, reason)
            return rows().last()
        }

        suspend fun submit(className: String, period: Int? = null) = session(className, period).let { session ->
            app.registers.submit(session, db.school().members(session.group.value).map(::LearnerId))
        }

        /** A register of 8A with a correction in it: 8 records. */
        suspend fun register(period: Int?) {
            (1..5).forEach { mark("0010$it", AttendanceStatus.PRESENT, period = period) }
            mark("00102", AttendanceStatus.LATE, period = period)
            mark("00106", AttendanceStatus.ABSENT, "Made-up reason", period = period)
            submit("8A", period)
        }

        /** [count] incidents, each about 400 bytes. */
        suspend fun incidents(count: Int): List<String> {
            val learners = db.school().learners().sortedBy { it.sasamsNumber }
            return db.withTransaction {
                List(count) {
                    val note = "Made-up note $it. ".repeat(6).trim()
                    app.recorder.write(Payload.Incident(LearnerId(learners[it % learners.size].id), "D101", 1, 1, note, "Hall"))
                        .id.value
                }
            }
        }

        override fun close() = phone.close()
    }

    /** A phone paired through the hub's page, with the lists downloaded. */
    private suspend fun paired(person: String = AMBER): Phone = Phone("failure-$person".replace(' ', '-')).also {
        open += it
        assertEquals(PairOutcome.Done, it.pair(person))
        it.syncs()
        assertEquals(30, it.numbers().size)
    }

    // --- The hub ---

    private fun HubLabClient.number(name: String): Long = ask("info").text(name).toLong()

    private fun phoneEvents() = lab.number("phoneEvents").toInt()

    private fun proxy(mode: String, vararg fields: Pair<String, Any>) = lab.ask("proxy", "mode" to mode, *fields)

    private fun hubRows(hub: HubLabClient = lab): List<JsonObject> = hub.ask("rows").rows("rows")

    private fun json(text: String): JsonObject = KenaJson.decodeFromString(text)

    /** How many bytes phones sent while [block] ran. */
    private suspend fun bytesSent(block: suspend () -> Unit): Long {
        val before = lab.number("fromPhones")
        block()
        return lab.number("fromPhones") - before
    }

    /** The hub's log and these phones' databases hold the same events with the same content, and the phones know it. */
    private suspend fun assertSame(vararg phones: Phone) {
        val recorded = phones.flatMap { it.rows() }.associateBy { it.id }
        val stored = hubRows()
        val ids = stored.map { it.text("id") }
        assertEquals("Doubled on the hub", ids.size, ids.toSet().size)
        assertEquals("Missing on the hub", emptySet<String>(), recorded.keys - ids.toSet())
        assertEquals("Nobody recorded these", emptySet<String>(), ids.toSet() - recorded.keys)
        for (row in stored) {
            val mine = recorded.getValue(row.text("id"))
            assertEquals(json(mine.json), json(row.text("json")))
            assertEquals(
                listOf(mine.deviceId, mine.personId, mine.sequence.toString()),
                listOf(row.text("device"), row.text("person"), row.text("sequence")),
            )
        }
        assertEquals(listOf(0L, 0L), listOf(lab.number("refused"), lab.number("failed")))
        phones.forEach { phone ->
            assertTrue(phone.rows().all { it.syncState == SyncState.STORED && it.refusal == null })
            assertEquals(0, phone.db.events().watchWaitingCount().first())
        }
    }

    // --- 1 and 2: lost connections ---

    @Test
    fun aConnectionCutInTheMiddleOfAnUpload() = runBlocking {
        val phone = paired()
        // What a sync sends before it comes to the events, so that the cut is in the upload and not earlier.
        val idle = bytesSent { phone.syncs() }
        phone.register(period = null)
        phone.incidents(200)
        val before = phone.content()
        proxy("cut", "bytes" to idle + 20_000)

        phone.cannotSync()

        val cuts = lab.number("cuts")
        Log.i(TAG, "Cut mid-upload: ${cuts - 1} more connections were tried by the phone itself")
        assertTrue(cuts >= 1)
        assertEquals("Half an upload was stored", 0, phoneEvents())
        assertEquals(before, phone.content())
        assertEquals(before.map { it[0] }, phone.ids(SyncState.WAITING))
        assertTrue(phone.setting(SyncSettings.MESSAGE) != null)

        proxy("pass")
        phone.syncs()
        assertEquals(before, phone.content())
        assertEquals(before.map { it[0] }, phone.confirmed())
        assertNull(phone.setting(SyncSettings.MESSAGE))
        assertSame(phone)
    }

    @Test
    fun theHubStoredEverythingButItsReplyIsLostAndThenItCannotBeReached() = runBlocking {
        val phone = paired()
        phone.register(period = null)
        phone.incidents(20)
        val before = phone.content()
        proxy("dropReply", "then" to "offline")

        phone.cannotSync()

        assertEquals(1, lab.number("drops"))
        assertEquals("The hub had committed", before.size, phoneEvents())
        assertEquals("The phone cannot know that", before.map { it[0] }, phone.ids(SyncState.WAITING))
        assertEquals(before, phone.content())
        assertEquals(emptyList<String>(), phone.confirmed())
        val stored = hubRows()

        proxy("pass")
        phone.syncs()
        assertEquals("The repeat changed the hub's rows", stored, hubRows())
        assertEquals(before.map { it[0] }, phone.confirmed())
        assertSame(phone)
    }

    /**
     * The connection drops once and works again at once, so OkHttp may send the upload a second time by itself. If it
     * does, the sync simply succeeds; if not, it fails and the next one settles it. Either way the hub has each once.
     */
    @Test
    fun aReplyIsLostOnceAndTheNetworkIsBackAtOnce() = runBlocking {
        val phone = paired()
        val idle = bytesSent { phone.syncs() }
        phone.register(period = null)
        phone.incidents(100)
        val rows = phone.rows()
        val size = rows.sumOf { it.json.length }
        proxy("dropReply")

        var outcome: SyncOutcome? = null
        val sent = bytesSent { outcome = phone.sync() }

        val repeated = sent > 2L * size
        Log.i(TAG, "Reply lost once: $outcome. $sent bytes sent for $size bytes of events and $idle for an idle sync")
        assertEquals(1, lab.number("drops"))
        assertEquals(rows.size, phoneEvents())
        if (outcome == SyncOutcome.Done) {
            assertTrue("Confirmed without a second upload", repeated)
        } else {
            assertTrue("$outcome", outcome is SyncOutcome.Failed)
            assertEquals(rows.map { it.id }, phone.ids(SyncState.WAITING))
            phone.syncs()
        }
        assertEquals(rows.map { it.id }, phone.confirmed())
        assertSame(phone)
    }

    // --- 3: repeats ---

    @Test
    fun theSameUploadAgainChangesNothing() = runBlocking {
        val phone = paired()
        phone.register(period = null)
        phone.register(period = 3)
        phone.incidents(40)
        phone.syncs()
        assertSame(phone)
        val stored = hubRows()
        val before = phone.rows()

        repeat(2) {
            phone.sql("UPDATE event SET syncState = 'WAITING'")
            phone.forgetConfirmed()
            val sent = bytesSent { phone.syncs() }
            assertTrue("They were not sent again", sent > before.sumOf { it.json.length })
            assertEquals(before.map { it.id }, phone.confirmed())
            assertEquals(stored, hubRows())
            assertEquals(before, phone.rows())
        }

        // Only some of them, together with something new.
        phone.sql("UPDATE event SET syncState = 'WAITING' WHERE sequence % 3 = 0")
        phone.incidents(2)
        phone.syncs()
        assertEquals(stored, hubRows().take(stored.size))
        assertSame(phone)
    }

    // --- 4: clocks ---

    @Test
    fun aPhoneClockThatIsHoursWrongAndIsChangedBeforeSending() = runBlocking {
        val phone = Phone("failure-clock").also { open += it }
        phone.clockAhead(5 * HOUR)
        assertEquals(PairOutcome.Done, phone.pair(AMBER))
        phone.syncs()
        val times = mutableMapOf<String, LongRange>()
        suspend fun mark(number: String, offBy: Long = 0): String {
            val start = lab.number("now")
            val id = phone.mark(number, AttendanceStatus.PRESENT).id
            times[id] = start + offBy - CLOSE..lab.number("now") + offBy + CLOSE
            return id
        }

        val steady = mark("00101")
        phone.syncs()
        val doubtful = mark("00102")
        phone.clockAhead(-3 * HOUR)
        // The phone has not heard from the hub since its clock was changed, so nobody can tell the right time any more.
        val blind = mark("00103", offBy = -8 * HOUR)
        phone.syncs()
        val later = mark("00104")
        phone.syncs()

        val rows = hubRows().associateBy { it.text("id") }
        times.forEach { (id, expected) ->
            val time = rows.getValue(id).text("hubTime").toLong()
            assertTrue("$time is not in $expected", time in expected)
        }
        assertEquals(
            mapOf(steady to "false", doubtful to "true", blind to "true", later to "false"),
            rows.mapValues { it.value.text("uncertain") },
        )
        assertTrue("clock was changed" in lab.ask("page", "path" to "/problems").text("text"))
        assertSame(phone)
    }

    // --- 5: a hub that dies or is away ---

    @Test
    fun aHubThatIsKilledBetweenSyncsOrCannotBeReached() = runBlocking {
        val phone = paired()
        phone.register(period = null)
        phone.syncs()
        val stored = phone.ids(SyncState.STORED)

        suspend fun assertKept(failing: String) {
            val before = phone.content()
            repeat(2) { phone.cannotSync() }
            assertEquals(failing, before, phone.content())
            assertEquals(failing, stored, phone.ids(SyncState.STORED))
            assertEquals(failing, stored, phone.confirmed())
            assertEquals(failing, 30, phone.numbers().size)
        }
        lab.ask("kill")
        phone.register(period = 1)
        assertKept("killed")
        // Recording goes on although sending failed.
        phone.mark("00107", AttendanceStatus.PRESENT, period = 1)
        assertKept("killed, more recorded")

        lab.ask("start")
        proxy("offline")
        phone.incidents(3)
        assertKept("offline")
        assertEquals(stored.size, phoneEvents())

        proxy("pass")
        phone.syncs()
        assertEquals(phone.rows().map { it.id }, phone.confirmed())
        assertSame(phone)

        lab.ask("kill")
        lab.ask("start")
        phone.syncs()
        assertEquals("Nothing had to be sent again", phone.rows().size, phone.confirmed().size)
        assertSame(phone)
    }

    @Test
    fun aHubThatIsKilledDuringSyncs() = runBlocking {
        val phone = paired()
        phone.register(period = null)
        // Three uploads, because at most 500 go at a time.
        phone.incidents(1300)
        val before = phone.content()
        val total = before.size

        repeat(2) { round ->
            val enough = phoneEvents() + 1
            val syncing = CoroutineScope(Dispatchers.IO).async { phone.sync() }
            lab.ask("killAt", "events" to enough)
            val outcome = syncing.await()

            val stored = hubRows().associate { it.text("id") to json(it.text("json")) }
            val confirmed = phone.rows().filter { it.syncState == SyncState.STORED }
            Log.i(TAG, "Kill ${round + 1}: $outcome, ${stored.size} of $total on the hub, ${confirmed.size} confirmed")
            confirmed.forEach { assertEquals("Confirmed but lost", json(it.json), stored[it.id]) }
            assertEquals(before, phone.content())
            assertEquals(total, confirmed.size + phone.ids(SyncState.WAITING).size)
            if (round == 0) {
                assertTrue("$outcome", outcome is SyncOutcome.Failed)
                assertTrue("The kill came after everything was stored", stored.size < total)
            }
            lab.ask("start")
        }

        phone.syncs()
        assertEquals("Each was confirmed once", before.map { it[0] }, phone.confirmed())
        assertSame(phone)
    }

    // --- 6: revoked ---

    @Test
    fun aRevokedPhoneKeepsEverythingAndSendsItOnceItIsPairedAgain() = runBlocking {
        val phone = paired()
        phone.register(period = null)
        phone.syncs()
        val stored = hubRows()
        val link = phone.link()
        lab.ask("revoke", "device" to link.deviceId)
        phone.mark("00101", AttendanceStatus.ABSENT, "Left early")
        phone.register(period = 2)
        val before = phone.content()

        repeat(2) { assertEquals(SyncOutcome.PairAgain, phone.sync()) }

        assertEquals("true", phone.setting(SyncSettings.PAIR_AGAIN))
        assertEquals(before, phone.content())
        assertEquals(stored.map { it.text("id") }, phone.ids(SyncState.STORED))
        assertEquals(30, phone.numbers().size)
        assertEquals(stored, hubRows())
        // Recording goes on.
        phone.mark("00108", AttendanceStatus.PRESENT)

        assertEquals(PairOutcome.Done, phone.pair(AMBER))
        assertEquals(link.deviceId, phone.link().deviceId)
        assertEquals(link.personId, phone.link().personId)
        assertNotEquals(link.token, phone.link().token)
        assertNull(phone.setting(SyncSettings.PAIR_AGAIN))
        phone.syncs()
        assertEquals(before, phone.content().take(before.size))
        assertSame(phone)
    }

    // --- 7: an older backup ---

    @Test
    fun anOlderBackupIsRestoredAndThePhoneSendsAgainExactlyWhatWasLost() = runBlocking {
        lab.ask("setUpBackup")
        val phone = paired()
        val revoked = paired(BASIL)
        phone.register(period = null)
        // One was set aside when the backup was made and stored after it: a gap below the highest number.
        val late = phone.incidents(1).single()
        phone.sql("UPDATE event SET syncState = 'SET_ASIDE', tries = 4, triedMillis = ${lab.number("now") - 60_000} WHERE id = '$late'")
        phone.incidents(100)
        phone.syncs()
        assertEquals(listOf(late), phone.ids(SyncState.SET_ASIDE))
        revoked.incidents(4)
        revoked.syncs()
        val saved = hubRows()
        lab.ask("backUpNow")

        // After the backup, so this is what gets lost.
        phone.db.events().wakeAll()
        val lost = listOf(late) + phone.mark("00107", AttendanceStatus.PRESENT).id + phone.incidents(5)
        phone.syncs()
        revoked.incidents(2)
        revoked.syncs()
        assertSame(phone, revoked)
        lab.ask("revoke", "device" to revoked.link().deviceId)
        assertEquals(SyncOutcome.PairAgain, revoked.sync())

        lab.ask("restore")
        assertEquals(saved, hubRows())
        assertEquals(SyncOutcome.Held, phone.sync())
        assertEquals("true", phone.setting(SyncSettings.HELD))
        // It goes on recording. The first corrects a mark that the hub has lost.
        val new = listOf(phone.mark("00107", AttendanceStatus.LATE).id) + phone.incidents(3)
        val before = phone.content()
        assertEquals(SyncOutcome.Held, phone.sync())
        assertEquals(before, phone.content())
        assertEquals(new, phone.ids(SyncState.WAITING))
        assertEquals(saved, hubRows())

        lab.ask("confirm", "device" to phone.link().deviceId)
        phone.forgetConfirmed()
        val sent = bytesSent { phone.syncs() }
        Log.i(TAG, "After the restore $sent bytes were sent")
        assertEquals("Exactly what was lost, then what is new", lost + new, phone.confirmed())
        assertEquals(before, phone.content())
        assertNull(phone.setting(SyncSettings.HELD))

        // The hub has forgotten that this one was revoked, but does not let it in either.
        revoked.incidents(1)
        val kept = revoked.content()
        repeat(2) { assertEquals(SyncOutcome.Held, revoked.sync()) }
        fun ofRevoked(rows: List<JsonObject>) = rows.filter { it.text("device") == kept[0][1] }
        assertEquals(ofRevoked(saved), ofRevoked(hubRows()))
        lab.ask("revoke", "device" to revoked.link().deviceId)
        assertEquals(SyncOutcome.PairAgain, revoked.sync())
        assertEquals(kept, revoked.content())
        assertEquals(ofRevoked(saved), ofRevoked(hubRows()))
        // Its owner turns up and pairs it again, so even what was lost comes back.
        assertEquals(PairOutcome.Done, revoked.pair(BASIL))
        assertEquals(kept[0][1], revoked.link().deviceId)
        revoked.syncs()
        assertEquals(kept, revoked.content())
        assertSame(phone, revoked)
    }

    // --- 8: a lost hub ---

    private fun form(hub: HubLabClient, path: String, vararg fields: Pair<String, String>): String =
        hub.ask("send", "path" to path, "fields" to JsonObject(fields.associate { (name, value) -> name to JsonPrimitive(value) }))
            .text("text")

    @Test
    fun anotherHubTakesOverFromALostOneOnlyWithPermissionAndOnlyWhatIsAccepted() = runBlocking {
        // On the lost hub one learner had another surname and one had another number.
        lab.ask("fresh", "surnames" to "00105=Renamed", "numbers" to "00118=90118")
        val phone = paired()
        phone.mark("00101", AttendanceStatus.PRESENT)
        phone.mark("00102", AttendanceStatus.LATE)
        phone.mark("00103", AttendanceStatus.ABSENT, "Clinic visit")
        phone.mark("00105", AttendanceStatus.EXCUSED, "Sports day")
        phone.submit("8A")
        phone.syncs()
        assertSame(phone)
        // The hub never gets these.
        phone.mark("00101", AttendanceStatus.ABSENT, "Left with parent")
        phone.mark("00104", AttendanceStatus.LATE)
        phone.mark("00116", AttendanceStatus.PRESENT, className = "8B")
        phone.mark("90118", AttendanceStatus.PRESENT, className = "8B")
        phone.submit("8B")
        phone.incidents(1)
        val oldLink = phone.link()
        val oldNumbers = phone.numbers()
        val oldClasses = phone.classes()
        val old = phone.rows()
        val content = phone.content()
        lab.ask("kill")
        phone.cannotSync()

        val new = hub("failures-new")
        new.ask("fresh")

        // Without the tick.
        val refused = phone.pair(AMBER, new)
        assertTrue("$refused", refused is PairOutcome.Failed && "lost hub" in refused.message && "6 record(s)" in refused.message)
        assertEquals(oldLink, phone.link())
        assertEquals(old, phone.rows())
        assertEquals(oldNumbers, phone.numbers())
        assertEquals(emptyList<Any>(), new.ask("carried").rows("carried"))

        // With it.
        assertEquals(PairOutcome.Done, phone.pair(AMBER, new, carryOver = true))
        val link = phone.link()
        assertNotEquals(oldLink.deviceId, link.deviceId)
        assertNotEquals(oldLink.personId, link.personId)
        assertEquals(old.map { it.id }, phone.ids(SyncState.WAITING))
        phone.syncs()
        val numbers = phone.numbers()
        val classes = phone.classes()
        assertTrue(numbers.values.intersect(oldNumbers.values.toSet()).isEmpty())
        assertEquals(content, phone.content())

        fun carried() = new.ask("carried").rows("carried")
        fun assertCarriedUnchanged() {
            val rows = carried()
            assertEquals(old.size, rows.size)
            assertEquals(old.associate { it.id to json(it.json) }, rows.associate { it.text("id") to json(it.text("json")) })
            assertEquals(setOf(link.deviceId), rows.map { it.text("device") }.toSet())
        }
        fun registers() = new.ask("registers", "date" to today).rows("registers").associateBy { it.text("class") }
        fun pack() = new.ask("pack", "date" to today)

        // All of it is there, and counts for nothing.
        assertCarriedUnchanged()
        assertEquals(old.map { it.id }, phone.ids(SyncState.STORED))
        assertEquals(emptyList<Any>(), hubRows(new))
        assertEquals(setOf("Not started"), registers().values.map { it.text("state") }.toSet())
        assertEquals(emptyList<Any>(), pack().rows("absent"))

        // The Lost hub page asks about the two it does not know.
        val renamed = oldNumbers.getValue("00105")
        val stranger = oldNumbers.getValue("90118")
        fun listed() = new.ask("page", "path" to "/carried").let { page ->
            assertTrue("Made by $AMBER" in page.text("text"))
            Regex("""<input[^>]*name="old"[^>]*value="([^"]*)"""").findAll(page.text("html").substringBefore("<h3>Recognised"))
                .map { it.groupValues[1] }.toSet()
        }
        assertEquals(setOf(renamed, stranger), listed())

        // What is on the hub now, with its own IDs, under the right person and the lost phone's own numbers.
        val matched = mutableMapOf<String, String>()
        oldNumbers.forEach { (number, id) -> if (id != renamed && id != stranger) matched[id] = numbers.getValue(number) }
        val groups = oldClasses.entries.associate { (name, id) -> id to classes.getValue(name) }
        fun assertAccepted(vararg behind: EventRow) {
            val expected = (old - behind.toSet()).associate { row ->
                val event = row.event()
                row.id to event.copy(
                    person = PersonId(link.personId),
                    payload = event.payload.withIds({ LearnerId(matched.getValue(it.value)) }, { GroupId(groups.getValue(it.value)) }),
                )
            }
            val rows = hubRows(new)
            assertEquals(expected.size, rows.size)
            assertEquals(expected, rows.associate { it.text("id") to KenaJson.decodeFromString<Event>(it.text("json")) })
            rows.forEach { assertEquals(listOf(oldLink.deviceId, link.personId), listOf(it.text("device"), it.text("person"))) }
            assertCarriedUnchanged()
            assertEquals(expected.keys, carried().filter { it.text("accepted") == "true" }.map { it.text("id") }.toSet())
        }
        fun accept() = form(new, "/carried/accept", "device" to link.deviceId, "person" to oldLink.personId)
        fun match(id: String, to: String) =
            form(new, "/carried/match", "device" to link.deviceId, "kind" to "LEARNER", "old" to id, "new" to to)

        fun about(id: String) = old.single { it.learnerId == id }
        fun submitted(className: String) = old.single { it.event().payload is Payload.Submitted && it.groupId == oldClasses[className] }
        val markOfRenamed = about(renamed)
        val markOfStranger = about(stranger)

        // Neither register may count as submitted while a mark in it is left behind.
        accept().let { assertTrue(it, "${old.size - 4} records accepted. 4 are still waiting" in it) }
        assertAccepted(markOfRenamed, markOfStranger, submitted("8A"), submitted("8B"))
        assertEquals("Not submitted: 4 marks", registers().getValue("8A").text("state"))
        assertEquals("Not submitted: 1 marks", registers().getValue("8B").text("state"))
        assertEquals(emptyList<Any>(), pack().rows("absent"))

        match(renamed, numbers.getValue("00105"))
        matched[renamed] = numbers.getValue("00105")
        assertEquals(setOf(stranger), listed())
        accept().let { assertTrue(it, "2 records accepted. 2 are still waiting" in it) }
        assertAccepted(markOfStranger, submitted("8B"))
        registers().getValue("8A").let {
            assertTrue("$it", it.text("state").startsWith("Submitted"))
            assertEquals(AMBER, it.text("by"))
        }
        val numberOf = numbers.entries.associate { (number, id) -> id to number }
        fun statuses(className: String): Map<String, AttendanceStatus?> {
            val events = hubRows(new).map {
                TimedEvent(KenaJson.decodeFromString(it.text("json")), it.text("hubTime").toLong(), it.text("uncertain") == "true")
            }
            val session = SessionKey(GroupId(classes.getValue(className)), today)
            val members = runBlocking { phone.db.school().members(session.group.value) }.map(::LearnerId)
            return buildRegister(session, members, events).learners.entries
                .associate { (learner, attendance) -> (numberOf[learner.value] ?: learner.value) to attendance.status }
        }
        val unmarked = (106..115).map { "00$it" }
        assertEquals(
            mapOf(
                "00101" to AttendanceStatus.ABSENT, "00102" to AttendanceStatus.LATE, "00103" to AttendanceStatus.ABSENT,
                "00104" to AttendanceStatus.LATE, "00105" to AttendanceStatus.EXCUSED,
            ) + unmarked.associateWith { AttendanceStatus.ABSENT },
            statuses("8A"),
        )
        val packed = pack().rows("absent").associate { it.text("number") to listOf(it.text("class"), it.text("mark"), it.text("note")) }
        assertEquals(
            setOf("00101", "00103", "00105") + unmarked, packed.keys,
        )
        assertEquals(listOf("8A", "Absent", "Left with parent"), packed["00101"])
        assertEquals(listOf("8A", "Absent", "Clinic visit"), packed["00103"])
        assertEquals(listOf("8A", "Excused", "Sports day"), packed["00105"])

        // Nothing is said about the one nobody has matched, nor about the learner here who may be the same.
        assertEquals("Not submitted: 1 marks", registers().getValue("8B").text("state"))
        assertTrue(hubRows(new).none { row ->
            KenaJson.decodeFromString<Event>(row.text("json")).payload.learners()
                .any { it.value == stranger || it.value == numbers["00118"] }
        })
        assertNull(statuses("8B")["00118"])
        assertEquals(setOf(stranger), listed())

        // The admin says that learner is not on this hub: the records come in, and the learner is listed as unknown.
        match(stranger, "not-here")
        matched[stranger] = stranger
        accept().let { assertTrue(it, "2 records accepted." in it) }
        assertAccepted()
        assertTrue("A learner the hub does not know" in new.ask("page", "path" to "/problems").text("text"))
        assertTrue(pack().rows("absent").none { it.text("number") == "00118" })
        assertTrue(pack().rows("notReady").any { "Rooibos, Rain" in it.text("learner") && "not on the register" in it.text("why") })

        // The phone hands nothing over twice, and what it records from now on is sent as usual.
        phone.forgetConfirmed()
        val own = phone.mark("00118", AttendanceStatus.PRESENT, className = "8B", period = 5)
        phone.syncs()
        phone.syncs()
        assertEquals(listOf(own.id), phone.confirmed())
        assertEquals(link.deviceId, own.deviceId)
        assertEquals(content, phone.content().dropLast(1))
        assertTrue(phone.rows().all { it.syncState == SyncState.STORED })
        assertCarriedUnchanged()
        val rows = hubRows(new)
        assertEquals(old.size + 1, rows.size)
        assertEquals(json(own.json), json(rows.single { it.text("id") == own.id }.text("json")))
        assertEquals(listOf(0L, 0L), listOf(new.number("refused"), new.number("failed")))
    }
}
