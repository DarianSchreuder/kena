package org.kena.app

import androidx.test.platform.app.InstrumentationRegistry
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.kena.core.KenaJson

/**
 * The admin's side of a test on the emulator: a real hub on this PC, driven through the hub lab (`:hub:lab`, see
 * HubLab.kt for the commands). [hub] names the hub, so that a test can have several. Needs the argument `labPort`;
 * tools/m3-check.sh gives it. Fails, rather than skips, without it.
 */
class HubLabClient(private val hub: String) : Closeable {
    private val socket = Socket().apply {
        val port = checkNotNull(InstrumentationRegistry.getArguments().getString("labPort")) {
            "Needs the hub lab: run tools/m3-check.sh, or :hub:lab and pass -PlabPort=..."
        }
        connect(InetSocketAddress("10.0.2.2", port.toInt()), 10_000)
        soTimeout = 120_000 // Setting up a hub takes a while.
    }
    private val replies = socket.getInputStream().bufferedReader()

    /** Strings, numbers, booleans and ready-made JSON. Throws if the lab answers with an error. */
    fun ask(what: String, vararg fields: Pair<String, Any>): JsonObject {
        val command = JsonObject(
            (listOf("do" to what, "hub" to hub) + fields).associate { (name, value) ->
                name to when (value) {
                    is JsonElement -> value
                    is Boolean -> JsonPrimitive(value)
                    is Number -> JsonPrimitive(value)
                    else -> JsonPrimitive(value.toString())
                }
            },
        )
        socket.getOutputStream().run {
            write("$command\n".toByteArray())
            flush()
        }
        val answer = KenaJson.parseToJsonElement(checkNotNull(replies.readLine()) { "The hub lab went away" }).jsonObject
        check(answer.getValue("ok").jsonPrimitive.boolean) { "$what: ${answer["error"]}" }
        return answer
    }

    override fun close() = socket.close()
}

fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

fun JsonObject.rows(name: String): List<JsonObject> = getValue(name).jsonArray.map { it.jsonObject }
