package org.kena.hub.web

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLQueryComponent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.discard
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray

internal const val MAX_FORM_BYTES = 1L * 1024 * 1024
internal const val MAX_UPLOAD_BYTES = 12L * 1024 * 1024
private const val MAX_DISCARDED_BYTES = 64L * 1024 * 1024

/** What a POST carried. */
internal class Form(
    private val fields: Map<String, List<String>> = emptyMap(),
    private val files: Map<String, ByteArray> = emptyMap(),
) {
    operator fun get(name: String): String = fields[name]?.firstOrNull().orEmpty()

    /** Every value of a field that is there more than once. */
    fun all(name: String): List<String> = fields[name].orEmpty()

    fun file(name: String): ByteArray = files[name]?.takeIf { it.isNotEmpty() } ?: refuse("Choose a file first.")
}

/** Reads the whole body, but never more than the limit. Files are accepted only where [upload] says so. */
internal suspend fun ApplicationCall.readForm(upload: Boolean): Form {
    val limit = if (upload) MAX_UPLOAD_BYTES else MAX_FORM_BYTES
    val channel = receiveChannel()
    val bytes = channel.readBuffer(limit + 1).readByteArray()
    if (bytes.size > limit) {
        channel.discard(MAX_DISCARDED_BYTES) // So that the browser gets the answer and not a broken connection.
        refuse("That is too big. The limit is ${limit / (1024 * 1024)} MB.", HttpStatusCode.PayloadTooLarge)
    }
    val type = request.header(HttpHeaders.ContentType).orEmpty()
    if (!type.startsWith(ContentType.MultiPart.FormData.toString())) {
        return parseUrlEncoded(bytes.decodeToString())
    }
    if (!upload) refuse("Files cannot be sent to this page.")
    val boundary = ContentType.parse(type).parameter("boundary") ?: refuse("That upload could not be read.")
    return parseMultipart(bytes, boundary)
}

private fun parseUrlEncoded(body: String): Form {
    fun decode(text: String) = try {
        text.decodeURLQueryComponent(plusIsSpace = true)
    } catch (e: URLDecodeException) {
        refuse("That form could not be read.")
    }
    val fields = body.split('&').filter { it.isNotEmpty() }
        .groupBy({ decode(it.substringBefore('=')) }, { decode(it.substringAfter('=', "")) })
    return Form(fields)
}

private val FIELD_NAME = Regex("""[;\s]name="([^"]*)\"""")
private val FILE_NAME = Regex("""[;\s]filename=""")

/**
 * What a browser sends for a form with a file, read from a body that is already within its limit.
 * ISO 8859-1 maps every byte to one character, so the file comes through unchanged.
 */
private fun parseMultipart(body: ByteArray, boundary: String): Form {
    val fields = mutableMapOf<String, List<String>>()
    val files = mutableMapOf<String, ByteArray>()
    val parts = "\r\n${String(body, Charsets.ISO_8859_1)}".split("\r\n--$boundary")
    for (part in parts.drop(1)) {
        if (part.startsWith("--")) break // The closing line.
        val headersEnd = part.indexOf("\r\n\r\n")
        if (headersEnd < 0) refuse("That upload could not be read.")
        val headers = part.substring(0, headersEnd)
        val name = FIELD_NAME.find(headers)?.groupValues?.get(1) ?: continue
        val content = part.substring(headersEnd + 4).toByteArray(Charsets.ISO_8859_1)
        if (FILE_NAME.containsMatchIn(headers)) {
            files[name] = content
        } else {
            fields[name] = fields[name].orEmpty() + content.decodeToString()
        }
    }
    return Form(fields, files)
}
