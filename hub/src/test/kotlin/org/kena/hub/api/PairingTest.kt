package org.kena.hub.api

import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.kena.core.DeviceId
import org.kena.core.MadeUpSchool
import org.kena.core.PreviousPairing
import org.kena.hub.ADDRESS
import org.kena.hub.MINUTE
import org.kena.hub.TestHub
import org.kena.hub.data.HubDataException
import org.kena.hub.withServer

class PairingTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub
    private val teacher = MadeUpSchool.teachers[0].id
    private val other = MadeUpSchool.teachers[1].id

    @BeforeTest
    fun open() {
        hub = TestHub(folder)
    }

    @AfterTest
    fun close() = hub.close()

    @Test
    fun `an invite holds the address, fingerprint and a one-time code, of which only a hash is kept`() = withServer(hub) { phone ->
        val invite = hub.store.invite(teacher)
        assertEquals(ADDRESS, invite.url)
        assertEquals(hub.identity.pin.hex, invite.pin)
        assertTrue(invite.code.length >= 12)
        assertNotEquals(invite.code, hub.sql("SELECT code_hash FROM pairing_code") { it.getString(1) })

        val p = phone()
        assertEquals(200, p.tryPair(invite.code.lowercase(), name = "  " + "x".repeat(100)).code)
        assertEquals(60, hub.store.phones().single().name.length)
        assertNotEquals(p.token, hub.sql("SELECT token_hash FROM device") { it.getString(1) })
        assertEquals(403, phone().tryPair(invite.code).code, "used")
    }

    @Test
    fun `a code expires after ten minutes and a new invite cancels the old one`() = withServer(hub) { phone ->
        val old = hub.store.invite(teacher).code
        val new = hub.store.invite(teacher).code
        assertEquals(403, phone().tryPair(old).code)
        hub.clock.advance(10 * MINUTE)
        assertEquals(403, phone().tryPair(new).code)
    }

    @Test
    fun `five wrong codes block pairing for a minute`() = withServer(hub) { phone ->
        val code = hub.store.invite(teacher).code
        repeat(5) { assertEquals(403, phone().tryPair("WRONG$it").code) }
        assertEquals(429, phone().tryPair(code).code)
        hub.clock.advance(MINUTE)
        assertEquals(200, phone().tryPair(code).code)
    }

    @Test
    fun `two phones using one code at once get one pairing`() = withServer(hub) { phone ->
        val code = hub.store.invite(teacher).code
        val barrier = CyclicBarrier(2)
        val answers = IntArray(2)
        List(2) { i ->
            val p = phone()
            thread {
                barrier.await()
                answers[i] = p.tryPair(code).code
            }
        }.forEach { it.join() }
        assertEquals(listOf(200, 403), answers.sorted())
        assertEquals(1, hub.store.phones().size)
    }

    @Test
    fun `a revoked phone and an inactive person get 401`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val q = phone().pair(other)
        assertEquals(200, p.send("GET", "/v1/changes").code)
        hub.clock.advance(MINUTE)
        p.send("GET", "/v1/changes")
        assertEquals(hub.clock.millis, hub.store.phones().single { it.id == p.device }.lastSeenMillis)

        hub.store.revokePhone(p.device)
        assertEquals(401, p.send("GET", "/v1/changes").code)
        assertEquals(401, p.post("/v1/events", "{}").code)
        hub.store.savePerson(MadeUpSchool.teachers[1].copy(active = false))
        assertEquals(401, q.send("GET", "/v1/changes").code)
        assertEquals(401, phone().send("GET", "/v1/changes").code)
        assertEquals(401, phone().send("GET", "/v1/changes", bearer = "made-up").code)
        assertEquals(401, phone().send("GET", "/v1/photos/x").code)
        assertFailsWith<HubDataException> { hub.store.invite(other) }
    }

    @Test
    fun `the same person keeps the device ID, with a new token and the revocation lifted`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val device = p.device
        val oldToken = p.token!!
        hub.store.revokePhone(device)
        p.pair(teacher, PreviousPairing(device, teacher, unsent = 3))
        assertEquals(device, p.device)
        assertFalse(hub.store.phones().single().revoked)
        assertEquals(200, p.send("GET", "/v1/changes").code)
        assertEquals(401, p.send("GET", "/v1/changes", bearer = oldToken).code)
    }

    @Test
    fun `an unknown device ID is adopted only if it looks like one`() = withServer(hub) { phone ->
        val lost = DeviceId(UUID.randomUUID().toString())
        assertEquals(lost, phone().pair(teacher, PreviousPairing(lost, teacher, 2)).device)
        val odd = DeviceId("anything")
        assertNotEquals(odd, phone().pair(teacher, PreviousPairing(odd, teacher, 2)).device)
    }

    @Test
    fun `another person's phone must send first, and then gets a new ID`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val device = p.device
        val code = hub.store.invite(other).code
        assertEquals(409, p.tryPair(code, PreviousPairing(device, teacher, unsent = 1)).code)
        assertEquals(200, p.tryPair(code, PreviousPairing(device, teacher, unsent = 0)).code, "code stayed usable")
        assertNotEquals(device, p.device)
        assertEquals(other, p.person)
    }

    @Test
    fun `an ID of another person or of the hub is never reused`() = withServer(hub) { phone ->
        val theirs = phone().pair(other).device
        assertNotEquals(theirs, phone().pair(teacher, PreviousPairing(theirs, teacher, 1)).device)
        hub.store.record(MadeUpSchool.clerk.id, org.kena.core.Payload.CardBlocked(org.kena.core.QrCard.random()))
        val own = DeviceId("hub-${MadeUpSchool.clerk.id.value}")
        val clerk = MadeUpSchool.clerk.id
        assertNotEquals(own, phone().pair(clerk, PreviousPairing(own, clerk, 1)).device)
    }
}
