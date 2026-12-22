package org.kena.hub

import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import org.kena.core.HUB_SERVICE_NAME
import org.kena.core.HubStatus
import org.kena.core.PROTOCOL_VERSION
import org.kena.hub.api.phoneApi
import org.kena.hub.data.HubStore

/**
 * The listener for phones, HTTPS only. Port 0 picks a free port, for tests. Without a [store] it only answers
 * `/v1/status`.
 */
fun hubServer(
    identity: HubIdentity,
    port: Int,
    host: String = "0.0.0.0",
    store: HubStore? = null,
): EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration> =
    embeddedServer(
        Netty,
        configure = {
            sslConnector(
                keyStore = identity.keyStore,
                keyAlias = HubIdentity.ALIAS,
                keyStorePassword = { identity.password.copyOf() },
                privateKeyPassword = { identity.password.copyOf() },
            ) {
                this.port = port
                this.host = host
            }
        },
    ) {
        install(ContentNegotiation) { json() }
        routing {
            get("/v1/status") {
                val time = store?.now() ?: System.currentTimeMillis()
                call.respond(HubStatus(HUB_SERVICE_NAME, PROTOCOL_VERSION, time))
            }
            if (store != null) phoneApi(store)
        }
    }
