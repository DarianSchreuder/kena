package org.kena.hub.api

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.junit.jupiter.api.io.TempDir
import org.kena.core.GroupId
import org.kena.core.MAX_BODY_BYTES
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.hub.TestHub
import org.kena.hub.data.HubDataException
import org.kena.hub.withServer

class ChangesAndLimitsTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub
    private val teacher = MadeUpSchool.teachers[0].id
    private val clerk = MadeUpSchool.clerk.id

    @BeforeTest
    fun open() {
        hub = TestHub(folder)
    }

    @AfterTest
    fun close() = hub.close()

    @Test
    fun `pages cover the whole school without gaps or repeats while things change`() = withServer(hub) { phone ->
        val learners = hub.importSchool(500)
        assertEquals(500, hub.store.issueQrCards(learners.map { it.id }, clerk).size)
        MadeUpSchool.subjectGroups.take(3).forEach { group ->
            hub.store.record(clerk, Payload.GroupSaved(group.id, group.name, learners.take(25).map { it.id }))
        }
        val p = phone().pair(teacher)

        val seen = mutableMapOf<String, Int>()
        var cursor = 0L
        var pages = 0
        do {
            val reply = p.changes(cursor).first
            val keys = reply.learners.map { "l:${it.id.value}" } + reply.groups.map { "g:${it.id.value}" } +
                reply.cards.map { "c:${it.card.text}" } + reply.people.map { "p:${it.id.value}" } +
                reply.codes.map { "k:${it.code}" }
            assertTrue(keys.size <= 500)
            keys.forEach { seen.merge(it, 1, Int::plus) }
            assertTrue(reply.cursor > cursor)
            cursor = reply.cursor
            // Changed between pages: a row already sent, so it must come again with its new content.
            if (pages++ == 0) hub.store.savePerson(MadeUpSchool.teachers[0].copy(name = "Renamed"))
        } while (reply.more)

        assertEquals(500, seen.keys.count { it.startsWith("l:") })
        assertEquals(500, seen.keys.count { it.startsWith("c:") })
        assertEquals(20 + 3, seen.keys.count { it.startsWith("g:") })
        assertEquals(MadeUpSchool.people.size, seen.keys.count { it.startsWith("p:") })
        assertEquals(MadeUpSchool.codes.size, seen.keys.count { it.startsWith("k:") })
        assertEquals(listOf("p:${teacher.value}"), seen.filterValues { it > 1 }.keys.toList())

        val none = p.changes(cursor).first
        assertEquals(cursor, none.cursor)
        assertTrue(!none.more && none.learners.isEmpty() && none.people.isEmpty())
        assertTrue(p.changes(cursor + 1).first.reset)
        assertEquals(400, p.send("GET", "/v1/changes?since=nonsense").code)
    }

    @Test
    fun `a group is sent whole and again when its members change`() = withServer(hub) { phone ->
        val learners = hub.importSchool()
        val p = phone().pair(teacher)
        val cursor = p.changes().first.cursor
        val id = GroupId("maths")
        hub.store.record(clerk, Payload.GroupSaved(id, "Maths", learners.take(2).map { it.id }))
        hub.store.setGroupActive(id, false)
        val group = p.changes(cursor).first.groups.single()
        assertEquals(2, group.members.size)
        assertEquals(false, group.active)
        assertFailsWith<HubDataException> { hub.store.setGroupActive(hub.store.groups().first { it.name == "8A" }.id, false) }
    }

    @Test
    fun `a body over 5 MB is refused, with or without a length`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        val big = ByteArray(MAX_BODY_BYTES + 1) { ' '.code.toByte() }
        val type = "application/json".toMediaType()
        assertEquals(413, p.send("POST", "/v1/events", big.toRequestBody(type)).code)
        val chunked = object : RequestBody() {
            override fun contentType() = type
            override fun writeTo(sink: BufferedSink) {
                sink.write(big)
            }
        }
        assertEquals(413, p.send("POST", "/v1/events", chunked).code)
        assertEquals(413, phone().send("POST", "/v1/pair", chunked).code)
    }

    @Test
    fun `bad JSON gets 400 without details, and too many events 413`() = withServer(hub) { phone ->
        val p = phone().pair(teacher)
        for (junk in listOf("", "{", "[1]", """{"sentAtMillis":1,"events":[5]}""", "[".repeat(100_000))) {
            val answer = p.post("/v1/events", junk)
            assertEquals(400, answer.code, junk.take(20))
            assertEquals("", answer.text)
        }
        val many = List(501) { "{}" }.joinToString(",", """{"sentAtMillis":1,"events":[""", "]}")
        assertEquals(413, p.post("/v1/events", many).code)
    }

    private fun jpeg(width: Int, height: Int): ByteArray {
        val output = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpeg", output)
        return output.toByteArray()
    }

    /** As a phone stores a picture taken upright: sideways, with a note in EXIF to turn it. */
    private fun turned(jpeg: ByteArray): ByteArray {
        val exif = ByteBuffer.allocate(36)
            .put(0xFF.toByte()).put(0xE1.toByte()).putShort(34)
            .put("Exif".toByteArray()).putShort(0)
            .put("MM".toByteArray()).putShort(42).putInt(8)
            .putShort(1).putShort(0x0112).putShort(3).putInt(1).putShort(6).putShort(0)
            .putInt(0)
        return jpeg.copyOf(2) + exif.array() + jpeg.copyOfRange(2, jpeg.size)
    }

    private fun size(jpeg: ByteArray) = ImageIO.read(ByteArrayInputStream(jpeg)).let { it.width to it.height }

    @Test
    fun `a photo is shrunk, turned upright, stripped and sent back`() = withServer(hub) { phone ->
        val learner = hub.importSchool()[0].id
        val p = phone().pair(teacher)
        val path = "/v1/photos/${learner.value}"
        assertEquals(404, p.send("GET", path).code)
        val cursor = p.changes().first.cursor

        val answer = p.send("PUT", path, turned(jpeg(1600, 1200)).toRequestBody("image/jpeg".toMediaType()))
        assertEquals(200, answer.code)
        assertEquals(16, answer.text.length)
        assertEquals(answer.text, p.changes(cursor).first.learners.single().photoVersion)
        val photo = p.send("GET", "$path?v=${answer.text}").body
        assertEquals(360 to 480, size(photo))
        assertTrue("Exif" !in photo.decodeToString())
    }

    @Test
    fun `things that are not usable photos are refused`() = withServer(hub) { phone ->
        val learner = hub.importSchool()[0].id
        val p = phone().pair(teacher)
        fun put(bytes: ByteArray, id: String = learner.value) =
            p.send("PUT", "/v1/photos/$id", bytes.toRequestBody("image/jpeg".toMediaType())).code

        assertEquals(415, put("GIF89a and more".toByteArray()))
        assertEquals(415, put(byteArrayOf(-1, -40, -1, 0, 1, 2, 3)))
        assertEquals(413, put(jpeg(8, 8) + ByteArray(1024 * 1024)))
        assertEquals(404, put(jpeg(8, 8), "nobody"))

        // A small file whose header claims 60000 x 60000 pixels.
        val bomb = jpeg(8, 8)
        val frame = (0 until bomb.size - 1).first { bomb[it] == 0xFF.toByte() && bomb[it + 1] == 0xC0.toByte() }
        ByteBuffer.wrap(bomb).putShort(frame + 5, 60000.toShort()).putShort(frame + 7, 60000.toShort())
        assertEquals(415, put(bomb))
        assertFailsWith<HubDataException> { hub.store.savePhoto(learner, bomb) }
        assertNull(hub.store.photo(learner))
    }
}
