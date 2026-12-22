package org.kena.hub

import java.nio.file.Path
import java.security.SecureRandom
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.io.TempDir
import org.kena.core.CertificatePin
import org.kena.core.HUB_SERVICE_NAME
import org.kena.core.HubStatus
import org.kena.core.PinnedTrustManager

class PinnedConnectionTest {
    @TempDir
    lateinit var folder: Path

    @Test
    fun `the paired hub is accepted and any other certificate is refused`() {
        val hub = HubIdentity.loadOrCreate(folder.resolve("hub"))
        val impostor = HubIdentity.loadOrCreate(folder.resolve("impostor"))
        assertNotEquals(hub.pin, impostor.pin)

        withServer(hub) { port ->
            assertEquals(HUB_SERVICE_NAME, status(port, hub.pin).service)
            assertFailsWith<SSLException> { status(port, impostor.pin) }
        }
        withServer(impostor) { port ->
            assertFailsWith<SSLException> { status(port, hub.pin) }
        }
    }

    @Test
    fun `the certificate survives a restart`() {
        val first = HubIdentity.loadOrCreate(folder)
        val second = HubIdentity.loadOrCreate(folder)
        assertEquals(first.pin, second.pin)
        withServer(second) { port -> assertEquals(HUB_SERVICE_NAME, status(port, first.pin).service) }
    }

    private fun withServer(identity: HubIdentity, block: (Int) -> Unit) {
        val server = hubServer(identity, port = 0, host = "127.0.0.1").start()
        try {
            block(runBlocking { server.engine.resolvedConnectors().single().port })
        } finally {
            server.stop(0, 1000)
        }
    }

    private fun status(port: Int, pin: CertificatePin): HubStatus {
        val trust = PinnedTrustManager(pin)
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        // The pin identifies the hub, so its changing network address is not compared with the certificate.
        val client = OkHttpClient.Builder()
            .sslSocketFactory(tls.socketFactory, trust)
            .hostnameVerifier { _, _ -> true }
            .build()
        return client.newCall(Request.Builder().url("https://127.0.0.1:$port/v1/status").build())
            .execute().use { Json.decodeFromString(it.body.string()) }
    }
}
