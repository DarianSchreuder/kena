package org.kena.core

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/** SHA-256 fingerprint of the hub's certificate, as shown in the pairing QR code. */
@JvmInline
value class CertificatePin private constructor(val hex: String) {
    fun matches(certificate: X509Certificate): Boolean = of(certificate) == this

    override fun toString(): String = hex

    companion object {
        fun of(certificate: X509Certificate): CertificatePin {
            val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            return CertificatePin(digest.joinToString("") { "%02x".format(it) })
        }

        /** Accepts upper or lower case, with or without colons. Throws if it is not a SHA-256 value. */
        fun parse(text: String): CertificatePin {
            val hex = text.filterNot { it == ':' || it.isWhitespace() }.lowercase()
            require(hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' }) {
                "Not a SHA-256 certificate fingerprint"
            }
            return CertificatePin(hex)
        }
    }
}

/**
 * Trusts exactly one server certificate and no certificate authority.
 * Expiry is deliberately not checked: phone clocks can be wrong, and the pin already names one certificate.
 */
class PinnedTrustManager(private val pin: CertificatePin) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val server = chain?.firstOrNull() ?: throw CertificateException("Hub sent no certificate")
        if (!pin.matches(server)) throw CertificateException("Hub certificate does not match the paired hub")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
        throw CertificateException("Client certificates are not used")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
