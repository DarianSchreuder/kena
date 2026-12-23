package org.kena.hub.web

import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.html.FORM
import kotlinx.html.FlowContent
import kotlinx.html.button
import kotlinx.html.hiddenInput
import kotlinx.html.p
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.Role
import org.kena.hub.data.HubData
import org.kena.hub.data.HubLogin

/** Who may use a route. A route that does not say is open to nobody. */
internal enum class Access {
    NOBODY,

    /** Anyone on this PC: the style sheet and the login page. */
    PUBLIC,

    /** Only until the first login exists. */
    SETUP,

    /** Anyone signed in, so that they can sign out. */
    SIGNED_IN,

    /** Anyone with something to do here: an admin, or office staff. Teachers use the phone app. */
    HOME,

    ADMIN,

    /** The clerk, principal and designated person. */
    OFFICE,

    /** The principal and designated person, who alone decide on level 5 misconduct. */
    REVIEWER,
}

/** [role] comes from the school records at each request, so a change takes effect at once. */
internal class User(val login: HubLogin, val person: Person?) {
    private val role: Role? get() = person?.role
    val isAdmin get() = login.isAdmin
    val isOffice get() = role != null && role != Role.TEACHER
    val isReviewer get() = role?.mayConfirmLevel5 == true

    fun may(access: Access) = when (access) {
        Access.NOBODY, Access.SETUP -> false
        Access.PUBLIC, Access.SIGNED_IN -> true
        Access.HOME -> isAdmin || isOffice
        Access.ADMIN -> isAdmin
        Access.OFFICE -> isOffice
        Access.REVIEWER -> isReviewer
    }
}

internal sealed interface Reply {
    /** [bare] leaves out the menu, for sheets that are only printed. */
    class Page(
        val title: String,
        val status: HttpStatusCode = HttpStatusCode.OK,
        val bare: Boolean = false,
        val body: FlowContent.() -> Unit,
    ) : Reply

    /** [path] is made by the hub. It never comes from the request. */
    class Redirect(val path: String) : Reply

    class Download(val type: ContentType, val bytes: ByteArray, val fileName: String? = null) : Reply
}

/** An entry in the route table. [upload] allows files and a bigger body. */
internal class Route(
    val method: HttpMethod,
    val path: String,
    val access: Access = Access.NOBODY,
    val upload: Boolean = false,
    val handle: Context.() -> Reply,
)

internal fun get(path: String, access: Access, handle: Context.() -> Reply) =
    Route(HttpMethod.Get, path, access, handle = handle)

internal fun post(path: String, access: Access, upload: Boolean = false, handle: Context.() -> Reply) =
    Route(HttpMethod.Post, path, access, upload, handle)

/** Ends a request with a message for the person at the screen. */
internal class Refused(message: String, val status: HttpStatusCode) : Exception(message)

internal fun refuse(message: String, status: HttpStatusCode = HttpStatusCode.BadRequest): Nothing =
    throw Refused(message, status)

internal const val NO_PERSON =
    "Your login is not linked to a person at the school, so it cannot do this. " +
        "An administrator can link it under People and logins."

/** Everything one request may use. */
internal class Context(
    val data: HubData,
    val sessions: Sessions,
    val throttle: LoginThrottle,
    val clock: () -> Long,
    var session: Session?,
    val user: User?,
    val form: Form,
    private val pathParameters: Parameters,
    private val query: Parameters,
) {
    /** A form that carries the session's token. The session must exist before the page is drawn. */
    fun FlowContent.post(action: String, files: Boolean = false, classes: String? = null, block: FORM.() -> Unit) =
        postForm(checkNotNull(session).csrf, action, files, classes, block)

    /** A button that posts some fixed values. */
    fun FlowContent.action(path: String, label: String, vararg values: Pair<String, String>, style: String? = null) =
        post(path, classes = "inline") {
            values.forEach { (name, value) -> hiddenInput(name = name) { this.value = value } }
            button(classes = style) { +label }
        }

    /** As [action], for what cannot easily be undone: it first says what will happen. */
    fun FlowContent.careful(
        id: String, path: String, label: String, question: String, what: String, vararg values: Pair<String, String>,
    ) = popup(id, label, question, "danger") {
        p { +what }
        action(path, label, *values, style = "main danger")
    }

    fun path(name: String): String = pathParameters[name].orEmpty()
    fun query(name: String): String = query[name].orEmpty()

    /** The person to record an action as. */
    fun me(): PersonId = user?.person?.id ?: refuse(NO_PERSON, HttpStatusCode.Forbidden)

    /** A session for the form token, made when first needed. */
    fun session(): Session = session ?: sessions.create(null, clock()).also { session = it }

    fun redirect(path: String, message: String? = null): Reply {
        session?.message = message
        return Reply.Redirect(path)
    }

    val now: Instant get() = Instant.ofEpochMilli(clock())
    val today: LocalDate get() = now.atZone(data.zone).toLocalDate()

    fun date(text: String, or: LocalDate = today): LocalDate {
        if (text.isEmpty()) return or
        val date = try {
            LocalDate.parse(text)
        } catch (e: DateTimeParseException) {
            refuse("That is not a date. Write it like 2027-01-20.")
        }
        if (date.year !in 2000..2999) refuse("That date is out of range.")
        return date
    }

    /** Only the hour if it was on [date] itself. */
    fun timeOn(date: LocalDate, millis: Long): String {
        val at = Instant.ofEpochMilli(millis).atZone(data.zone)
        return if (at.toLocalDate() == date) HOUR.format(at) else time(millis)
    }

    fun time(millis: Long): String = TIME.format(Instant.ofEpochMilli(millis).atZone(data.zone))
}

private val TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.UK)
private val HOUR = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)
private val DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)

internal fun LocalDate.words(): String = DATE.format(this)
