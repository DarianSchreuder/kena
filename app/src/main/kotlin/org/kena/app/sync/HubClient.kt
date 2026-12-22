package org.kena.app.sync

import java.io.IOException
import java.net.InetAddress
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.kena.core.CarriedRequest
import org.kena.core.CertificatePin
import org.kena.core.ChangesReply
import org.kena.core.HubStatus
import org.kena.core.KenaJson
import org.kena.core.LearnerId
import org.kena.core.PairReply
import org.kena.core.PairRequest
import org.kena.core.PinnedTrustManager
import org.kena.core.StoredReply
import org.kena.core.UploadReply
import org.kena.core.UploadRequest

/** The hub answered, but not with success. */
class HubError(val code: Int) : IOException("Hub answered $code")

/**
 * Whether another computer answered: it showed a certificate, and not the hub's. A hub that stops while the
 * connection is being made also gives an `SSLException`, but that one says nothing about who it was.
 */
fun IOException.isFromAnotherComputer(): Boolean =
    generateSequence<Throwable>(this) { it.cause }.any { it is CertificateException || it is SSLPeerUnverifiedException }

/** The network the hub is on. Sockets and name lookups both have to use it. */
data class Route(val sockets: SocketFactory, val dns: Dns) {
    companion object {
        fun of(network: android.net.Network) =
            Route(network.socketFactory) { host -> network.getAllByName(host).toList<InetAddress>() }
    }
}

/**
 * Talks only to the hub whose certificate matches [pin]. The certificate is checked while connecting, so a
 * token or pairing code is never sent anywhere else.
 */
class HubClient(
    baseUrl: String,
    private val pin: CertificatePin,
    route: Route? = null,
    timeoutMillis: Long = 30_000,
) {
    private val base: HttpUrl = baseUrl.toHttpUrl().also { require(it.isHttps) { "The hub address must use https" } }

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
            .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            .apply { route?.let { socketFactory(it.sockets).dns(it.dns) } }
            .build()
    }

    suspend fun status(): HubStatus = call(request("v1/status")) { KenaJson.decodeFromString(it.body.string()) }

    suspend fun pair(request: PairRequest): PairReply =
        call(request("v1/pair").post(json(KenaJson.encodeToString(request)))) {
            KenaJson.decodeFromString(it.body.string())
        }

    suspend fun upload(token: String, request: UploadRequest): UploadReply =
        call(request("v1/events", token).post(json(KenaJson.encodeToString(request)))) {
            KenaJson.decodeFromString(it.body.string())
        }

    suspend fun carry(token: String, request: CarriedRequest): UploadReply =
        call(request("v1/carried", token).post(json(KenaJson.encodeToString(request)))) {
            KenaJson.decodeFromString(it.body.string())
        }

    suspend fun stored(token: String): StoredReply =
        call(request("v1/stored", token)) { KenaJson.decodeFromString(it.body.string()) }

    suspend fun changes(token: String, since: Long): ChangesReply {
        val url = url("v1/changes").newBuilder().addQueryParameter("since", since.toString()).build()
        return call(Request.Builder().url(url).header("Authorization", "Bearer $token")) {
            KenaJson.decodeFromString(it.body.string())
        }
    }

    suspend fun photo(token: String, learner: LearnerId, version: String): ByteArray {
        val url = photoUrl(learner).newBuilder().addQueryParameter("version", version).build()
        return call(Request.Builder().url(url).header("Authorization", "Bearer $token")) { it.body.bytes() }
    }

    /** Returns the new version. */
    suspend fun putPhoto(token: String, learner: LearnerId, jpeg: ByteArray): String {
        val request = Request.Builder().url(photoUrl(learner)).header("Authorization", "Bearer $token")
            .put(jpeg.toRequestBody("image/jpeg".toMediaType()))
        return call(request) { response ->
            response.body.string().trim().also { if (it.isEmpty()) throw IOException("Hub sent no photo version") }
        }
    }

    private fun url(path: String) = base.newBuilder().addPathSegments(path).build()

    private fun photoUrl(learner: LearnerId) =
        base.newBuilder().addPathSegments("v1/photos").addPathSegment(learner.value).build()

    private fun request(path: String, token: String? = null) = Request.Builder().url(url(path))
        .apply { token?.let { header("Authorization", "Bearer $it") } }

    private fun json(text: String) = text.toRequestBody("application/json".toMediaType())

    private suspend fun <T> call(request: Request.Builder, read: (Response) -> T): T = withContext(Dispatchers.IO) {
        http.newCall(request.build()).execute().use { response ->
            if (!response.isSuccessful) throw HubError(response.code)
            read(response)
        }
    }
}
