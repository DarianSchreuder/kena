package org.kena.hub.api

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.discard
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import org.kena.core.KenaJson
import org.kena.core.LAST_SEQUENCE_HEADER
import org.kena.core.LearnerId
import org.kena.core.MAX_BODY_BYTES
import org.kena.core.MAX_EVENTS_PER_UPLOAD
import org.kena.core.PairRequest
import org.kena.core.UploadRequest
import org.kena.hub.data.Caller
import org.kena.hub.data.HubDataException
import org.kena.hub.data.HubStore
import org.kena.hub.data.PairOutcome
import org.kena.hub.data.Photos

private const val MAX_PHOTO_BYTES = 1024 * 1024

/** The endpoints in docs/sync-protocol.md, other than `/v1/status`. The person always comes from the token. */
fun Route.phoneApi(store: HubStore) {
    post("/v1/pair") {
        call.guarded {
            val request = readJson<PairRequest>() ?: return@guarded
            when (val outcome = io { store.pair(request) }) {
                is PairOutcome.Paired -> reply(KenaJson.encodeToString(outcome.reply))
                PairOutcome.WrongCode -> respond(HttpStatusCode.Forbidden)
                PairOutcome.Blocked -> respond(HttpStatusCode.TooManyRequests)
                PairOutcome.SendFirst -> respond(HttpStatusCode.Conflict)
            }
        }
    }
    post("/v1/events") {
        call.guarded {
            val caller = caller(store) ?: return@guarded
            val request = readJson<UploadRequest>() ?: return@guarded
            if (request.events.size > MAX_EVENTS_PER_UPLOAD) return@guarded respond(HttpStatusCode.PayloadTooLarge)
            val result = io { store.upload(caller, request) }
            reply(KenaJson.encodeToString(result))
        }
    }
    get("/v1/changes") {
        call.guarded {
            val caller = caller(store) ?: return@guarded
            val since = request.queryParameters["since"].let { if (it == null) 0 else it.toLongOrNull() }
            if (since == null || since < 0) return@guarded respond(HttpStatusCode.BadRequest)
            val page = io { store.changes(caller.device, since) }
            response.header(LAST_SEQUENCE_HEADER, page.lastSequence.toString())
            reply(KenaJson.encodeToString(page.reply))
        }
    }
    get("/v1/photos/{learner}") {
        call.guarded {
            caller(store) ?: return@guarded
            val learner = LearnerId(parameters["learner"].orEmpty())
            val photo = io { store.photo(learner) } ?: return@guarded respond(HttpStatusCode.NotFound)
            respondBytes(photo, ContentType.Image.JPEG)
        }
    }
    put("/v1/photos/{learner}") {
        call.guarded {
            caller(store) ?: return@guarded
            val learner = LearnerId(parameters["learner"].orEmpty())
            val upload = readBody(MAX_PHOTO_BYTES) ?: return@guarded
            if (!Photos.isJpeg(upload)) return@guarded respond(HttpStatusCode.UnsupportedMediaType)
            if (!io { store.hasLearner(learner) }) return@guarded respond(HttpStatusCode.NotFound)
            val version = try {
                io { store.savePhoto(learner, upload) }
            } catch (e: HubDataException) {
                return@guarded respond(HttpStatusCode.UnsupportedMediaType)
            }
            respondText(version)
        }
    }
}

private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

/** A failure gives a bare 500, so the phone keeps what it has. Only the type is logged: no learner data. */
private suspend fun ApplicationCall.guarded(block: suspend ApplicationCall.() -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        System.err.println("A phone request failed: ${e.javaClass.simpleName}")
        respond(HttpStatusCode.InternalServerError)
    }
}

private suspend fun ApplicationCall.caller(store: HubStore): Caller? {
    val header = request.headers[HttpHeaders.Authorization].orEmpty()
    val token = header.removePrefix("Bearer ").takeIf { it != header && it.isNotBlank() }
    return token?.let { io { store.authenticate(it) } }
        ?: null.also { respond(HttpStatusCode.Unauthorized) }
}

private suspend fun ApplicationCall.reply(json: String) = respondText(json, ContentType.Application.Json)

private suspend inline fun <reified T> ApplicationCall.readJson(): T? {
    val body = readBody(MAX_BODY_BYTES) ?: return null
    return try {
        KenaJson.decodeFromString<T>(body.decodeToString(throwOnInvalidSequence = true))
    } catch (e: Exception) {
        respond(HttpStatusCode.BadRequest)
        null
    } catch (e: StackOverflowError) { // Absurdly deep nesting.
        respond(HttpStatusCode.BadRequest)
        null
    }
}

/** Null, after answering 413, if the body is too big. Counted while reading: a length header may be missing. */
private suspend fun ApplicationCall.readBody(limit: Int): ByteArray? {
    val channel: ByteReadChannel = receiveChannel()
    val body = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (body.size() <= limit) {
        val count = channel.readAvailable(buffer, 0, buffer.size)
        if (count == -1) return body.toByteArray()
        body.write(buffer, 0, count)
    }
    // Take in a bit more, so that the phone gets the answer instead of a broken connection.
    channel.discard(2L * limit)
    respond(HttpStatusCode.PayloadTooLarge)
    return null
}
