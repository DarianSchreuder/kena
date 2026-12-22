package org.kena.app.sync

import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.kena.core.CertificatePin
import org.kena.core.HubStatus
import org.kena.core.PinnedTrustManager

/** Talks only to the hub whose certificate matches [pin]. */
class HubClient(baseUrl: String, private val pin: CertificatePin) {
    private val base = baseUrl.toHttpUrl().also { require(it.isHttps) { "The hub address must use https" } }
    private val json = Json { ignoreUnknownKeys = true }

    private val http: OkHttpClient = run {
        val trust = PinnedTrustManager(pin)
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        OkHttpClient.Builder()
            .sslSocketFactory(tls.socketFactory, trust)
            // The hub's address can change, so it is identified by its certificate instead of its host name.
            .hostnameVerifier { _, session ->
                (session.peerCertificates.firstOrNull() as? X509Certificate)?.let(pin::matches) == true
            }
            .followRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    suspend fun status(): HubStatus = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(base.newBuilder().addPathSegments("v1/status").build()).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Hub answered ${response.code}")
            json.decodeFromString(response.body.string())
        }
    }
}
