package org.kena.hub

import java.nio.file.Path

const val DEFAULT_PORT = 8443

fun main() {
    val directory = Path.of(System.getenv("KENA_HUB_DATA") ?: "hub-data")
    val identity = HubIdentity.loadOrCreate(directory)
    println("Certificate fingerprint: ${identity.pin}")
    hubServer(
        identity,
        port = System.getenv("KENA_HUB_PORT")?.toInt() ?: DEFAULT_PORT,
        host = System.getenv("KENA_HUB_HOST") ?: "0.0.0.0",
    ).start(wait = true)
}
