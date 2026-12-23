package org.kena.hub.web

import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.kena.hub.data.HubData
import org.kena.hub.data.HubDataException
import org.slf4j.LoggerFactory

internal const val SESSION_COOKIE = "kena_session"

private const val CONTENT_SECURITY_POLICY =
    "default-src 'none'; style-src 'self'; img-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"

private val log = LoggerFactory.getLogger("org.kena.hub.web")

/**
 * The hub's own pages, over plain HTTP and only for this PC. The phone API is a separate HTTPS listener,
 * because the pages must never be reachable from the network.
 */
fun webServer(
    data: HubData,
    port: Int = 8080,
    clock: () -> Long = System::currentTimeMillis,
): EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration> {
    val web = Web(data, clock)
    return embeddedServer(
        Netty,
        configure = {
            connector {
                this.port = port
                host = "127.0.0.1"
            }
        },
    ) {
        // Before anything else, including unknown addresses.
        intercept(ApplicationCallPipeline.Plugins) {
            call.response.header("Content-Security-Policy", CONTENT_SECURITY_POLICY)
            call.response.header("X-Content-Type-Options", "nosniff")
            call.response.header("Referrer-Policy", "no-referrer")
            call.response.header(HttpHeaders.CacheControl, "no-store")
            if (!isFromThisPc(call)) {
                call.respondText("Kena's pages open only on the hub PC, at http://localhost.", status = HttpStatusCode.Forbidden)
                finish()
            }
        }
        routing {
            for (entry in routes) {
                route(entry.path, entry.method) { handle { web.dispatch(entry, call) } }
            }
        }
    }
}

private fun isFromThisPc(call: ApplicationCall): Boolean {
    val connection = call.request.local
    val host = call.request.headers.getAll(HttpHeaders.Host)?.singleOrNull()
    return isLoopbackAddress(connection.remoteAddress) && isLocalHost(host, connection.localPort)
}

private const val SOMETHING_WRONG = "Something went wrong on the hub. Please try again."

/** Only where it happened: the message may hold learner details, passwords or codes. */
private fun logFailure(what: String, e: Exception) {
    log.error("{} failed: {}\n{}", what, e.javaClass.name, e.stackTrace.joinToString("\n"))
}

private class Web(val data: HubData, val clock: () -> Long) {
    private val sessions = Sessions()
    private val throttle = LoginThrottle(clock)

    /** The one way in: sign-in, permission, size and form token are all checked here, for every route. */
    suspend fun dispatch(route: Route, call: RoutingCall) {
        var session: Session? = null
        var user: User? = null
        val reply: Reply = try {
            withContext(Dispatchers.IO) {
                val cookie = call.request.cookies[SESSION_COOKIE]
                session = cookie?.let { sessions.find(it, clock()) }
                user = session?.let(::userOf)
                val stale = session?.takeIf { it.login != null && user == null }
                if (stale != null) {
                    sessions.end(stale.id)
                    session = null
                }
                denial(route, user) ?: run {
                    val form = if (route.method == HttpMethod.Post) checkedForm(route, call, session) else Form()
                    val context = Context(
                        data, sessions, throttle, clock, session, user, form,
                        call.pathParameters, call.request.queryParameters,
                    )
                    val reply = route.handle(context)
                    session = context.session
                    reply
                }
            }
        } catch (e: Refused) {
            errorPage(e.status, e.message.orEmpty())
        } catch (e: HubDataException) {
            errorPage(HttpStatusCode.BadRequest, e.message.orEmpty())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logFailure("${route.method.value} ${route.path}", e)
            errorPage(HttpStatusCode.InternalServerError, SOMETHING_WRONG)
        }
        // The handler may have signed in or out, so ask again who this is before drawing the menu.
        val current = session
        if (current != null && current.login != user?.login) user = userOf(current)
        send(call, reply, session, user)
    }

    private fun userOf(session: Session): User? {
        val login = session.login ?: return null
        if (login !in data.logins()) return null
        val person = login.person?.let { id -> data.people().firstOrNull { it.id == id } }
        if (login.person != null && person?.active != true) return null
        return User(login, person)
    }

    /** Null if the request may go on. */
    private fun denial(route: Route, user: User?): Reply? {
        val isGet = route.method == HttpMethod.Get
        return when {
            route.access == Access.PUBLIC -> null
            route.access == Access.SETUP -> when {
                !data.hasLogins() -> null
                isGet -> Reply.Redirect("/login")
                else -> refuse("The hub has already been set up.", HttpStatusCode.Forbidden)
            }
            user == null -> when {
                isGet -> Reply.Redirect(if (data.hasLogins()) "/login" else "/setup")
                else -> refuse("You are not signed in. Sign in and try again.", HttpStatusCode.Forbidden)
            }
            user.may(route.access) -> null
            user.person == null && route.access in setOf(Access.OFFICE, Access.REVIEWER) ->
                refuse(NO_PERSON, HttpStatusCode.Forbidden)
            else -> refuse("Your login may not use this page.", HttpStatusCode.Forbidden)
        }
    }

    private suspend fun checkedForm(route: Route, call: RoutingCall, session: Session?): Form {
        val host = call.request.header(HttpHeaders.Host).orEmpty()
        val origin = call.request.header(HttpHeaders.Origin)
        if (!isOwnOrigin(origin, call.request.header("Sec-Fetch-Site"), host)) {
            refuse("That did not come from one of the hub's own pages.", HttpStatusCode.Forbidden)
        }
        val form = call.readForm(route.upload)
        if (session == null || !sameSecret(session.csrf, form["csrf"])) {
            refuse("This page is out of date. Open it again and retry.", HttpStatusCode.Forbidden)
        }
        return form
    }

    private fun errorPage(status: HttpStatusCode, message: String) = Reply.Page("Not done", status) {
        errorBody(message)
    }

    private suspend fun send(call: RoutingCall, reply: Reply, session: Session?, user: User?) {
        val old = call.request.cookies[SESSION_COOKIE]
        if (session != null && session.id != old) {
            call.response.cookies.append(sessionCookie(session.id))
        } else if (session == null && old != null) {
            call.response.cookies.append(sessionCookie("", maxAge = 0))
        }
        when (reply) {
            is Reply.Page -> {
                val message = session?.message.also { session?.message = null }
                var status = reply.status
                val html = try {
                    renderPage(reply, user, session?.csrf, message, call.request.path())
                } catch (e: Exception) {
                    logFailure("Drawing a page", e)
                    status = HttpStatusCode.InternalServerError
                    renderPage(errorPage(status, SOMETHING_WRONG), user, session?.csrf, null, call.request.path())
                }
                call.respondText(html, ContentType.Text.Html.withParameter("charset", "utf-8"), status)
            }
            is Reply.Redirect -> {
                call.response.header(HttpHeaders.Location, reply.path)
                call.respondText("", status = HttpStatusCode.SeeOther)
            }
            is Reply.Download -> {
                if (reply.fileName != null) {
                    call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${reply.fileName}\"")
                }
                call.respondBytes(reply.bytes, reply.type)
            }
        }
    }

    private fun sessionCookie(value: String, maxAge: Int? = null) = Cookie(
        SESSION_COOKIE, value, path = "/", httpOnly = true, maxAge = maxAge, extensions = mapOf("SameSite" to "Strict"),
    )
}
