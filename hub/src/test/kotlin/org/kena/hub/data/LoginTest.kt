package org.kena.hub.data

import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.kena.core.MadeUpSchool
import org.kena.hub.TestHub

class LoginTest {
    @TempDir
    lateinit var folder: Path
    private lateinit var hub: TestHub
    private val store get() = hub.store
    private val admin = HubLogin("admin", null, isAdmin = true)
    private val clerk = HubLogin("Clerk", MadeUpSchool.clerk.id, isAdmin = false)

    @BeforeTest
    fun open() {
        hub = TestHub(folder)
    }

    @AfterTest
    fun close() = hub.close()

    @Test
    fun `the right name and password log in, whatever the case of the name`() {
        assertFalse(store.hasLogins())
        store.saveLogin(admin, "correct horse")
        store.saveLogin(clerk, "battery staple")
        assertTrue(store.hasLogins())
        assertEquals(clerk, store.checkLogin("clerk", "battery staple"))
        assertNull(store.checkLogin("clerk", "correct horse"))
        assertNull(store.checkLogin("nobody", "battery staple"))
    }

    @Test
    fun `passwords are salted and hashed`() {
        store.saveLogin(admin, "correct horse")
        store.saveLogin(clerk, "correct horse")
        val hashes = hub.sql("SELECT group_concat(password_hash, ' ') FROM hub_login") { it.getString(1) }.split(' ')
        assertNotEquals(hashes[0], hashes[1])
        assertTrue(hashes.all { it.startsWith("pbkdf2-sha256$1000$") && "horse" !in it })
    }

    @Test
    fun `a short password and a hub without an admin are refused`() {
        assertFailsWith<HubDataException> { store.saveLogin(admin, "short") }
        assertFailsWith<HubDataException> { store.saveLogin(clerk, "battery staple") }
        assertFalse(store.hasLogins())
        val principal = HubLogin("head", MadeUpSchool.principal.id, isAdmin = true)
        store.saveLogin(principal, "correct horse")
        assertFailsWith<HubDataException> { store.deleteLogin("head") }
        assertFailsWith<HubDataException> { store.saveLogin(principal.copy(isAdmin = false), "correct horse") }
        assertFailsWith<HubDataException> { store.savePerson(MadeUpSchool.principal.copy(active = false)) }
        assertEquals(listOf(principal), store.logins())
        assertTrue(store.people().single { it.id == principal.person }.active)
    }

    @Test
    fun `someone who has left cannot log in`() {
        store.saveLogin(admin, "correct horse")
        store.saveLogin(clerk, "battery staple")
        store.savePerson(MadeUpSchool.clerk.copy(active = false))
        assertNull(store.checkLogin("Clerk", "battery staple"))
    }

    @Test
    fun `tick-offs are kept once`() {
        store.addCaptured("a", MadeUpSchool.clerk.id)
        store.addCaptured("a", MadeUpSchool.principal.id)
        assertEquals(MadeUpSchool.clerk.id, store.captured().single().by)
        store.removeCaptured("a")
        assertTrue(store.captured().isEmpty())
    }
}
