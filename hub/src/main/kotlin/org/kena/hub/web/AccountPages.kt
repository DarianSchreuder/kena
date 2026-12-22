package org.kena.hub.web

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import java.util.UUID
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.h2
import kotlinx.html.p
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.Role
import org.kena.hub.data.HubLogin

private val styleSheet: ByteArray =
    checkNotNull(Context::class.java.getResourceAsStream("/web/kena.css")).use { it.readBytes() }

private val setupLock = Any()

internal const val MIN_PASSWORD_LENGTH = 8

internal fun checkNewLogin(username: String, password: String) {
    if (username.isBlank() || username.length > 60) refuse("Give a user name of at most 60 characters.")
    if (password.length !in MIN_PASSWORD_LENGTH..200) {
        refuse("The password needs at least $MIN_PASSWORD_LENGTH characters.")
    }
}

internal fun checkName(name: String): String = name.trim().also {
    if (it.isEmpty() || it.length > 100) refuse("Give a name of at most 100 characters.")
}

internal val accountRoutes = listOf(
    get("/kena.css", Access.PUBLIC) { Reply.Download(ContentType.Text.CSS, styleSheet) },

    get("/setup", Access.SETUP) {
        session()
        Reply.Page("Set up the hub") { setupForm(this) }
    },

    post("/setup", Access.SETUP) {
        val username = form["username"].trim()
        val password = form["password"]
        checkNewLogin(username, password)
        if (password != form["again"]) refuse("The two passwords are not the same.")
        val name = form["name"].trim()
        val role = Role.entries.firstOrNull { it.name == form["role"] && it != Role.TEACHER }
        // Two people, or a double click, must not both create a first administrator.
        synchronized(setupLock) {
            if (data.hasLogins()) refuse("The hub has already been set up.", HttpStatusCode.Forbidden)
            val person = if (name.isEmpty()) {
                null
            } else {
                Person(PersonId(UUID.randomUUID().toString()), checkName(name), role ?: refuse("Choose a role."))
                    .also(data::savePerson)
            }
            data.saveLogin(HubLogin(username, person?.id, isAdmin = true), password)
        }
        redirect("/login", "The hub is set up. Sign in to continue.")
    },

    get("/login", Access.PUBLIC) {
        if (!data.hasLogins()) {
            redirect("/setup")
        } else {
            session()
            Reply.Page("Sign in") { loginForm(this) }
        }
    },

    post("/login", Access.PUBLIC) {
        val username = form["username"].trim()
        if (!throttle.tryAttempt(username)) {
            refuse("Too many wrong passwords. Wait five minutes and try again.", HttpStatusCode.TooManyRequests)
        }
        val login = data.checkLogin(username, form["password"])
        if (login == null) {
            Reply.Page("Sign in", HttpStatusCode.Unauthorized) {
                warning("The user name or password is not right.")
                loginForm(this)
            }
        } else {
            throttle.succeeded(username)
            // Always a new session, so that an ID someone else knows is never signed in.
            session?.let { sessions.end(it.id) }
            session = sessions.create(login, clock())
            redirect("/")
        }
    },

    post("/logout", Access.SIGNED_IN) {
        session?.let { sessions.end(it.id) }
        session = null
        Reply.Redirect("/login")
    },
)

private fun Context.loginForm(on: FlowContent) = with(on) {
    post("/login", classes = "stack") {
        field("username", "User name")
        field("password", "Password", type = InputType.password)
        button { +"Sign in" }
    }
}

private fun Context.setupForm(on: FlowContent) = with(on) {
    p { +"Create the first administrator. This page closes as soon as that is done." }
    post("/setup", classes = "stack") {
        field("username", "User name")
        field("password", "Password (at least $MIN_PASSWORD_LENGTH characters)", type = InputType.password)
        field("again", "Password again", type = InputType.password)
        h2 { +"Your place at the school (optional)" }
        p("quiet") {
            +"Needed to work with learners, cards and packs. Leave the name empty for an account that only manages the hub."
        }
        field("name", "Your name", required = false)
        choice(
            "role", "Your role",
            listOf(Role.CLERK.name to "Clerk", Role.PRINCIPAL.name to "Principal", Role.DESIGNATED.name to "Designated person"),
        )
        button { +"Set up" }
    }
}
