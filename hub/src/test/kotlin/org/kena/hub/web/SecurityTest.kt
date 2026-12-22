package org.kena.hub.web

import io.ktor.http.HttpMethod
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.hub.data.HubLogin

private const val MINUTE = 60_000L

private fun Route.url() = path.replace("{id}", "learner-001")
private fun Route.name() = "${method.value} $path"

class SecurityTest : WebTest() {
    private val office = setOf("clerk", "head", "deputy")
    private val admins = setOf("admin", "head")
    private val reviewers = setOf("head", "deputy")
    private val everyone = setOf("admin", "clerk", "head", "deputy", "teacher")

    /** Written out from the build plan. A new route fails the test until it is listed here. */
    private val allowed: Map<String, Set<String>> = buildMap {
        fun allow(who: Set<String>, vararg routes: String) = routes.forEach { put(it, who) }
        allow(everyone, "GET /kena.css", "GET /login", "POST /login", "POST /logout")
        allow(emptySet(), "GET /setup", "POST /setup")
        allow(admins + office, "GET /")
        allow(
            office,
            "GET /learners", "GET /learners/{id}", "GET /learners/{id}/photo", "POST /learners/{id}/photo",
            "GET /groups", "POST /groups/active",
            "GET /cards", "POST /cards/issue", "POST /cards/block", "POST /cards/reissue", "GET /cards/print",
            "GET /registers", "GET /conflicts", "POST /conflicts/settle",
            "GET /problems", "POST /problems/resolve", "POST /refused/resolve",
            "POST /failed/retry", "POST /failed/resolve",
            "GET /packs/attendance", "GET /packs/attendance.xlsx", "GET /packs/incidents", "GET /packs/incidents.xlsx",
            "GET /packs/fixes", "POST /packs/tick", "POST /packs/untick",
        )
        allow(reviewers, "GET /reviews", "POST /reviews/decide")
        allow(
            admins,
            "GET /people", "POST /people/save", "POST /logins/save", "POST /logins/delete",
            "GET /phones", "POST /phones/invite", "POST /phones/revoke", "POST /phones/address", "POST /phones/confirm",
            "GET /carried", "POST /carried/match", "POST /carried/accept",
            "GET /codes", "POST /codes/save",
            "GET /import", "POST /import/upload", "GET /import/columns", "POST /import/preview",
            "POST /import/apply", "POST /import/cancel",
            "GET /backup", "POST /backup/setup", "POST /backup/run",
        )
    }

    private val open = setOf("GET /kena.css", "GET /login")

    @Test
    fun `every route is listed, and no route is left without a rule`() {
        assertEquals(allowed.keys, routes.map { it.name() }.toSet())
        assertEquals(routes.size, routes.map { it.name() }.toSet().size)
        assertTrue(routes.none { it.access == Access.NOBODY })
    }

    @Test
    fun `nobody gets in without signing in`() {
        for (route in routes) {
            if (route.name() in open) continue
            val visitor = browser()
            visitor.get("/login")
            val answer = if (route.method == HttpMethod.Get) {
                visitor.get(route.url())
            } else {
                visitor.post(route.url())
            }
            if (route.method == HttpMethod.Get) {
                assertEquals(303 to "/login", answer.code to answer.location, route.name())
            } else if (route.path == "/login") {
                assertEquals(401, answer.code, route.name()) // It is the way in, but gives nothing for nothing.
            } else {
                assertEquals(403, answer.code, route.name())
            }
        }
    }

    @Test
    fun `each role reaches only its own pages`() {
        for (who in everyone) {
            for (route in routes) {
                if (route.access == Access.PUBLIC || route.access == Access.SETUP) continue
                val browser = signedIn(who)
                val answer =
                    if (route.method == HttpMethod.Get) browser.get(route.url()) else browser.post(route.url())
                val what = "$who ${route.name()}: ${answer.code}"
                if (who in allowed.getValue(route.name())) {
                    assertNotEquals(403, answer.code, what)
                    assertTrue(answer.code < 500, what)
                } else {
                    assertEquals(403, answer.code, what)
                }
            }
        }
        assertEquals(303, signedIn("admin").get("/setup").code) // Closed once a login exists.
    }

    @Test
    fun `an admin without a person is told why`() {
        val admin = signedIn("admin")
        assertTrue("not linked to a person" in admin.get("/").text)
        val refused = admin.get("/packs/attendance")
        assertEquals(403, refused.code)
        assertTrue("not linked to a person" in refused.text)
        assertEquals(200, admin.get("/people").code)
    }

    @Test
    fun `a change of role applies to a session that is already open`() {
        val clerk = signedIn("clerk")
        hub.savePerson(MadeUpSchool.clerk.copy(role = org.kena.core.Role.TEACHER))
        assertEquals(403, clerk.get("/learners").code)
    }

    @Test
    fun `every POST needs the right token`() {
        val other = signedIn("head")
        for (route in routes.filter { it.method == HttpMethod.Post && it.access != Access.SETUP }) {
            val head = signedIn("head")
            for (token in listOf(null, "", "wrong", other.token)) {
                val answer = head.post(route.url(), csrf = token)
                assertEquals(403, answer.code, "${route.name()} with token $token")
            }
            assertEquals(200, head.get("/people").code, "Still signed in after ${route.name()}")
        }
        val head = signedIn("head")
        assertEquals(403, head.upload("/import/upload", "file", "Number,".toByteArray(), csrf = null).code)
        assertEquals(403, head.upload("/learners/learner-001/photo", "photo", byteArrayOf(-1, -40), csrf = "x").code)
        assertNull(hub.photo(MadeUpSchool.learners[0].id))
    }

    @Test
    fun `a request without a token changes nothing`() {
        val head = signedIn("head")
        head.post("/logins/delete", "username" to "clerk", csrf = "wrong")
        head.post("/cards/issue", "learner" to "learner-001", csrf = null)
        assertTrue(hub.logins().any { it.username == "clerk" })
        assertTrue(hub.events.isEmpty())
    }

    @Test
    fun `a POST from another site is refused`() {
        val head = signedIn("head")
        fun send(vararg headers: Pair<String, String>) = head.send(
            "/packs/untick",
            okhttp3.FormBody.Builder().add("csrf", head.token).add("item", "none").build(),
            headers.toMap(),
        ).code
        val own = "http://127.0.0.1:$port"
        assertEquals(403, send("Origin" to "http://evil.example"))
        assertEquals(403, send("Origin" to "http://127.0.0.1:1"))
        assertEquals(403, send("Origin" to "null"))
        assertEquals(403, send("Origin" to "null", "Sec-Fetch-Site" to "cross-site"))
        assertEquals(403, send("Origin" to own, "Sec-Fetch-Site" to "same-site"))
        // These get as far as the page, which says the line was not ticked.
        assertEquals(400, send("Origin" to own))
        assertEquals(400, send("Origin" to "null", "Sec-Fetch-Site" to "same-origin"))
    }

    @Test
    fun `only the hub PC's own names are answered`() {
        val head = signedIn("head")
        val hosts = listOf("evil.example:$port", "localhost.evil.example:$port", "127.0.0.1:1", "127.0.0.1", "[::1]:$port")
        for (host in hosts) {
            for (path in listOf("/", "/login", "/kena.css", "/learners", "/no-such-page")) {
                assertEquals(403, head.send(path, headers = mapOf("Host" to host)).code, "$host $path")
            }
        }
        assertEquals(200, head.send("/learners", headers = mapOf("Host" to "localhost:$port")).code)
        assertEquals(404, head.get("/no-such-page").code)
    }

    @Test
    fun `it listens on the loopback address only`() {
        val others = NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress } + InetAddress.getByName("127.0.0.2")
        for (address in others) {
            val failure = runCatching { Socket().use { it.connect(InetSocketAddress(address, port), 1000) } }
            assertTrue(failure.exceptionOrNull() is ConnectException, "Reachable on $address: $failure")
        }
    }

    @Test
    fun `only loopback callers and local names count`() {
        assertTrue(listOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1").all(::isLoopbackAddress))
        assertFalse(listOf("192.168.1.10", "10.0.2.2", "0.0.0.0", "fe80::1").any(::isLoopbackAddress))
        assertTrue(isLocalHost("LOCALHOST:8080", 8080))
        assertTrue(isLocalHost("localhost", 80))
        assertFalse(isLocalHost("localhost", 8080))
        assertFalse(isLocalHost(null, 80))
    }

    @Test
    fun `security headers are sent with every answer`() {
        val head = signedIn("head")
        for (answer in listOf(head.get("/learners"), browser().get("/login"), head.get("/no-such-page"), head.get("/reviews"))) {
            val policy = answer.headers["Content-Security-Policy"].orEmpty()
            assertTrue("default-src 'none'" in policy && "frame-ancestors 'none'" in policy && "script" !in policy)
            assertEquals("nosniff", answer.headers["X-Content-Type-Options"])
            assertEquals("no-referrer", answer.headers["Referrer-Policy"])
            assertEquals("no-store", answer.headers["Cache-Control"])
        }
    }

    @Test
    fun `the cookie is protected and signing in starts a new session`() {
        val browser = browser()
        browser.cookie = "planted-by-someone-else"
        browser.get("/login")
        val before = browser.cookie
        assertNotEquals("planted-by-someone-else", before)
        val answer = browser.post("/login", "username" to "clerk", "password" to PASSWORD)
        val set = answer.headers.values("Set-Cookie").single()
        assertTrue("HttpOnly" in set && "SameSite=Strict" in set && "Path=/" in set, set)
        assertNotEquals(before, browser.cookie)
        assertTrue(browser.cookie!!.length >= 43, "256 bits")
        // The ID from before signing in is dead.
        assertEquals(303, browser().apply { cookie = before }.get("/learners").code)
    }

    @Test
    fun `a session ends when it is idle too long`() {
        val clerk = signedIn("clerk")
        hub.now += 29 * MINUTE
        assertEquals(200, clerk.get("/learners").code)
        hub.now += 30 * MINUTE
        assertEquals("/login", clerk.get("/learners").location)
    }

    @Test
    fun `a session ends after ten hours even when in use`() {
        val clerk = signedIn("clerk")
        repeat(29) {
            hub.now += 20 * MINUTE
            assertEquals(200, clerk.get("/learners").code)
        }
        hub.now += 20 * MINUTE
        assertEquals("/login", clerk.get("/learners").location)
    }

    @Test
    fun `signing out destroys the session`() {
        val clerk = signedIn("clerk")
        val old = clerk.cookie
        assertEquals("/login", clerk.post("/logout").location)
        assertNull(clerk.cookie)
        assertEquals("/login", browser().apply { cookie = old }.get("/learners").location)
    }

    @Test
    fun `changing or deleting a login ends its sessions`() {
        val admin = signedIn("admin")
        val clerk = signedIn("clerk")
        val clerkPerson = MadeUpSchool.clerk.id.value
        admin.refresh("/people")
        admin.post("/logins/save", "username" to "clerk", "password" to "another-password", "person" to clerkPerson)
        assertEquals("/login", clerk.get("/learners").location)

        val again = browser().apply { signIn("clerk", "another-password") }
        assertEquals(200, again.get("/learners").code)
        admin.post("/logins/delete", "username" to "clerk")
        assertEquals("/login", again.get("/learners").location)

        val deputy = signedIn("deputy")
        hub.savePerson(MadeUpSchool.deputy.copy(active = false))
        assertEquals("/login", deputy.get("/learners").location)
    }

    @Test
    fun `wrong passwords are slowed down, per name and overall`() {
        val browser = browser()
        repeat(5) { assertEquals(401, browser.signIn("clerk", "wrong").code) }
        assertEquals(429, browser.signIn("clerk").code)
        assertEquals(429, browser.signIn("CLERK ").code)
        assertEquals(303, browser().signIn("head").code)
        hub.now += 5 * MINUTE
        assertEquals(303, browser.signIn("clerk").code)

        repeat(LoginThrottle.MAX_OVERALL) { assertEquals(401, browser().signIn("guess$it", "wrong").code) }
        assertEquals(429, browser().signIn("head").code)
        hub.now += 5 * MINUTE
        assertEquals(303, browser().signIn("head").code)
    }

    @Test
    fun `bodies that are too big are refused`() {
        val head = signedIn("head")
        assertEquals(413, head.post("/people/save", "name" to "x".repeat(1_100_000)).code)
        head.refresh("/import")
        assertEquals(413, head.upload("/import/upload", "file", ByteArray(12 * 1024 * 1024 + 1)).code)
        // Files go only where files are expected.
        assertEquals(400, head.upload("/codes/save", "file", byteArrayOf(1)).code)
    }

    @Test
    fun `an unexpected failure shows no detail`() {
        val admin = signedIn("admin")
        hub.backup = hub.backup.copy(folder = java.nio.file.Path.of("/nowhere"), lastError = null)
        hub.failBackup = true
        admin.refresh("/backup")
        val answer = admin.post("/backup/run")
        assertEquals(500, answer.code)
        assertFalse("secret detail" in answer.text || "Exception" in answer.text || "org.kena" in answer.text)
    }

    @Test
    fun `text from people and phones is always escaped`() {
        val bad = "<script>alert(1)</script>"
        val learner = hub.learnerList[0]
        hub.learnerList[0] = learner.copy(surname = bad, firstNames = "\"><script>x</script>")
        hub.peopleList[0] = hub.peopleList[0].copy(name = bad)
        val teacher = hub.peopleList[0].id
        val session = org.kena.core.SessionKey(MadeUpSchool.registerClasses[0].id, java.time.LocalDate.parse("2027-01-20"))
        hub.upload(teacher, Payload.Attendance(session, learner.id, org.kena.core.AttendanceStatus.ABSENT, bad))
        hub.upload(MadeUpSchool.clerk.id, Payload.Attendance(session, learner.id, org.kena.core.AttendanceStatus.PRESENT))
        val incident = hub.upload(teacher, Payload.Incident(learner.id, "D501", 5, 50, bad, bad))
        hub.problemList.add(
            org.kena.hub.data.Problem(
                1, hub.events.first { it.event.id == incident.id }, org.kena.hub.data.ProblemKind.UNKNOWN_CODE, bad, false,
            ),
        )
        hub.refusedList.add(
            org.kena.hub.data.RefusedUpload(
                1, org.kena.core.DeviceId("phone"), org.kena.core.RefusalReason.UNREADABLE, hub.now, "{\"a\":\"$bad\"}", false,
            ),
        )
        val phone = org.kena.core.DeviceId("phone")
        hub.failedList.add(org.kena.hub.data.FailedEvent(1, phone, bad, hub.now, hub.now, 1, "{\"a\":\"$bad\"}", false))
        hub.phoneList.add(org.kena.hub.data.Phone(phone, teacher, bad, hub.now, null, revoked = false, held = true))
        hub.carriedList.add(
            org.kena.hub.data.CarriedPhone(
                phone, teacher,
                listOf(org.kena.hub.data.CarriedRecords(org.kena.core.PersonId(bad), bad, 2, 0, hub.now, hub.now, mapOf(bad to 1))),
                listOf(org.kena.hub.data.CarriedMatch(org.kena.core.CarriedKind.LEARNER, bad, bad, bad, null, false)),
            ),
        )
        val head = signedIn("head")
        val pages = listOf(
            "/", "/learners", "/learners/learner-001", "/groups", "/conflicts", "/problems", "/reviews", "/people",
            "/registers", "/packs/attendance", "/packs/incidents", "/phones", "/carried",
        )
        for (path in pages) {
            val answer = head.get(path)
            assertEquals(200, answer.code, path)
            assertFalse("<script" in answer.text, path)
        }
        assertTrue("&lt;script&gt;" in head.get("/problems").text)
        assertTrue("&lt;script&gt;" in head.get("/conflicts").text)

        head.refresh("/import")
        head.upload("/import/upload", "file", "Number,$bad,Names,Grade,Class\n$bad,$bad,b,8,8A".toByteArray())
        val columns = head.get("/import/columns?sheet=0")
        assertTrue("&lt;script&gt;" in columns.text)
        assertFalse("<script" in columns.text)
    }
}

/** A new hub with no logins at all. */
class SetupTest : WebTest() {
    override fun logins() = emptyList<HubLogin>()

    private fun Browser.setUp(username: String, name: String = "First Clerk") = post(
        "/setup",
        "username" to username, "password" to PASSWORD, "again" to PASSWORD, "name" to name, "role" to "CLERK",
    )

    @Test
    fun `setup makes the first administrator and then closes`() {
        val first = browser()
        val late = browser()
        assertEquals("/setup", first.get("/").location)
        assertEquals("/setup", first.get("/login").location)
        first.get("/setup")
        late.get("/setup")

        assertEquals("/login", first.setUp("boss").location)
        val login = hub.logins().single()
        assertTrue(login.isAdmin)
        val person = hub.people().single { it.id == login.person }
        assertEquals("First Clerk" to org.kena.core.Role.CLERK, person.name to person.role)

        assertEquals("/login", browser().get("/setup").location)
        assertEquals(403, late.setUp("intruder").code)
        assertEquals(listOf("boss"), hub.logins().map { it.username })
        assertEquals(303, browser().signIn("boss").code)
    }

    @Test
    fun `setup needs the token and a proper password`() {
        val browser = browser()
        browser.get("/setup")
        val token = browser.token
        browser.token = "wrong"
        assertEquals(403, browser.setUp("boss").code)
        browser.token = token
        assertEquals(400, browser.post("/setup", "username" to "boss", "password" to "short", "again" to "short").code)
        assertEquals(400, browser.post("/setup", "username" to "boss", "password" to PASSWORD, "again" to "different").code)
        assertFalse(hub.hasLogins())
    }

    @Test
    fun `two submissions at once make only one administrator`() {
        val browsers = List(8) { browser().apply { get("/setup") } }
        val pool = Executors.newFixedThreadPool(browsers.size)
        val codes = pool.invokeAll(browsers.mapIndexed { i, b -> Callable { b.setUp("boss$i").code } }).map { it.get() }
        pool.shutdown()
        assertEquals(1, codes.count { it == 303 }, "$codes")
        assertEquals(1, hub.logins().size)
    }
}
