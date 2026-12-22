package org.kena.hub.web

import io.ktor.server.engine.EmbeddedServer
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.kena.core.MadeUpSchool
import org.kena.hub.data.HubLogin

private val client = OkHttpClient.Builder().followRedirects(false).build()

class Answer(val code: Int, val headers: Headers, val bytes: ByteArray) {
    val text get() = bytes.decodeToString()
    val page: Document get() = Jsoup.parse(text)
    val location get() = headers["Location"]
}

/** Just enough of a browser: it keeps the session cookie and can send the token of the last page. */
class Browser(private val port: Int) {
    var cookie: String? = null
    var token: String = ""

    fun send(path: String, body: RequestBody? = null, headers: Map<String, String> = emptyMap()): Answer {
        val request = Request.Builder().url("http://127.0.0.1:$port$path")
        cookie?.let { request.header("Cookie", "$SESSION_COOKIE=$it") }
        headers.forEach { (name, value) -> request.header(name, value) }
        if (body != null) request.post(body)
        return client.newCall(request.build()).execute().use { response ->
            response.headers("Set-Cookie").firstOrNull { it.startsWith("$SESSION_COOKIE=") }?.let {
                cookie = it.substringAfter('=').substringBefore(';').ifEmpty { null }
            }
            Answer(response.code, response.headers, response.body.bytes()).also { answer ->
                if (response.header("Content-Type").orEmpty().startsWith("text/html")) {
                    answer.page.selectFirst("input[name=csrf]")?.let { token = it.attr("value") }
                }
            }
        }
    }

    fun get(path: String) = send(path)

    fun post(path: String, vararg fields: Pair<String, String>, csrf: String? = token): Answer {
        val form = FormBody.Builder()
        csrf?.let { form.add("csrf", it) }
        fields.forEach { (name, value) -> form.add(name, value) }
        return send(path, form.build())
    }

    fun upload(path: String, field: String, file: ByteArray, csrf: String? = token): Answer {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        csrf?.let { body.addFormDataPart("csrf", it) }
        body.addFormDataPart(field, "file.bin", file.toRequestBody("application/octet-stream".toMediaType()))
        return send(path, body.build())
    }

    /** Opens the login page for its token, then signs in. */
    fun signIn(username: String, password: String = PASSWORD): Answer {
        get("/login")
        val answer = post("/login", "username" to username, "password" to password)
        if (answer.code == 303) get("/kena.css")
        return answer
    }

    /** A token for posting, from any page with a form. Every signed-in page has one, for signing out. */
    fun refresh(path: String = "/") = get(path)
}

internal const val PASSWORD = "made-up-password"

/** A hub with made-up logins, served on a free port. */
abstract class WebTest {
    val hub = FakeHubData()
    private lateinit var server: EmbeddedServer<*, *>
    var port = 0

    /** Admin without a person; clerk; principal who is also admin; designated person; teacher. */
    open fun logins() = listOf(
        HubLogin("admin", null, true),
        HubLogin("clerk", MadeUpSchool.clerk.id, false),
        HubLogin("head", MadeUpSchool.principal.id, true),
        HubLogin("deputy", MadeUpSchool.deputy.id, false),
        HubLogin("teacher", MadeUpSchool.teachers[0].id, false),
    )

    @BeforeEach
    fun start() {
        logins().forEach { hub.saveLogin(it, PASSWORD) }
        server = webServer(hub, port = 0, clock = { hub.now }).start(wait = false)
        port = runBlocking { server.engine.resolvedConnectors().first().port }
    }

    @AfterEach
    fun stop() {
        server.stop(0, 0)
    }

    fun browser() = Browser(port)

    fun signedIn(username: String) = browser().apply {
        check(signIn(username).code == 303) { "Could not sign in as $username" }
        refresh()
    }
}
