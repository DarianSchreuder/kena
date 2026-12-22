package org.kena.hub.web

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.kena.hub.data.ColumnMapping
import org.kena.hub.data.HubLogin

private const val MINUTE = 60_000L
internal const val SESSION_IDLE_MILLIS = 30 * MINUTE
internal const val SESSION_TOTAL_MILLIS = 10 * 60 * MINUTE
private const val MAX_ANONYMOUS_SESSIONS = 50
private const val MAX_UPLOADS_HELD = 3

private val random = SecureRandom()

/** 256 random bits, safe in a cookie, a form field or an ID. */
internal fun randomToken(): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

/** Compares in the same time wherever the first difference is. */
internal fun sameSecret(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

/** A spreadsheet waiting between the import steps. [id] ties the confirmation to the preview that was shown. */
internal class Upload(val file: ByteArray) {
    val id = randomToken()
    var columns: ColumnMapping? = null
}

/** [login] is null until someone signs in; such a session only carries the form token. */
internal class Session(val login: HubLogin?, val createdAt: Long) {
    val id = randomToken()
    val csrf = randomToken()
    var lastUsed = createdAt
    var upload: Upload? = null

    /** Shown once on the next page. */
    var message: String? = null

    fun expired(now: Long) = now - lastUsed >= SESSION_IDLE_MILLIS || now - createdAt >= SESSION_TOTAL_MILLIS
}

/** Kept in memory only, so restarting the hub signs everyone out. */
internal class Sessions {
    private val sessions = LinkedHashMap<String, Session>()

    @Synchronized
    fun find(id: String, now: Long): Session? {
        sessions.values.removeIf { it.expired(now) }
        return sessions[id]?.also { it.lastUsed = now }
    }

    @Synchronized
    fun create(login: HubLogin?, now: Long): Session {
        sessions.values.removeIf { it.expired(now) }
        val anonymous = sessions.values.filter { it.login == null }
        anonymous.take(anonymous.size - MAX_ANONYMOUS_SESSIONS + 1).forEach { sessions.remove(it.id) }
        return Session(login, now).also { sessions[it.id] = it }
    }

    @Synchronized
    fun end(id: String) {
        sessions.remove(id)
    }

    /** For when a login is changed or removed. */
    @Synchronized
    fun endAllFor(username: String) {
        sessions.values.removeIf { it.login?.username.equals(username, ignoreCase = true) }
    }

    /** Spreadsheets are large, so only a few are held at once; the oldest is dropped. */
    @Synchronized
    fun hold(session: Session, upload: Upload) {
        session.upload = null
        val holding = sessions.values.filter { it.upload != null }
        holding.take(holding.size - MAX_UPLOADS_HELD + 1).forEach { it.upload = null }
        session.upload = upload
    }
}

/**
 * Slows down password guessing: a few failures for one name, or many overall, block further tries for a while.
 * An attempt is counted before the password is checked, so that parallel requests cannot slip past.
 */
internal class LoginThrottle(private val clock: () -> Long) {
    private val failures = ArrayDeque<Pair<Long, String>>()

    @Synchronized
    fun tryAttempt(username: String): Boolean {
        val now = clock()
        while (failures.isNotEmpty() && now - failures.first().first >= WINDOW_MILLIS) failures.removeFirst()
        val name = key(username)
        if (failures.size >= MAX_OVERALL || failures.count { it.second == name } >= MAX_PER_NAME) return false
        failures.add(now to name)
        return true
    }

    @Synchronized
    fun succeeded(username: String) {
        val name = key(username)
        failures.removeAll { it.second == name }
    }

    private fun key(username: String) = username.trim().lowercase()

    companion object {
        const val WINDOW_MILLIS = 5 * MINUTE
        const val MAX_PER_NAME = 5
        const val MAX_OVERALL = 30
    }
}

internal fun isLoopbackAddress(address: String) =
    address.startsWith("127.") || address == "::1" || address == "0:0:0:0:0:0:0:1"

/** Only the names of this PC, so a web site that points its own name at 127.0.0.1 gets nowhere. */
internal fun isLocalHost(host: String?, port: Int): Boolean {
    val name = host?.lowercase() ?: return false
    val names = listOf("localhost", "127.0.0.1")
    return names.any { name == "$it:$port" || port == 80 && name == it }
}

/**
 * Browsers name the page a form was sent from. With `Referrer-Policy: no-referrer` they send `null` there,
 * and then `Sec-Fetch-Site` says whether it was one of the hub's own pages.
 */
internal fun isOwnOrigin(origin: String?, fetchSite: String?, host: String): Boolean {
    if (fetchSite != null && fetchSite != "same-origin" && fetchSite != "none") return false
    return when (origin) {
        null -> true
        "null" -> fetchSite == "same-origin"
        else -> origin.equals("http://$host", ignoreCase = true)
    }
}
