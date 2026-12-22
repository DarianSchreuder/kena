package org.kena.core

import java.security.cert.CertificateException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CertificatePinTest {
    private val hex = "0123456789abcdef".repeat(4)

    @Test
    fun `colons, spaces and upper case are accepted`() {
        val written = hex.uppercase().chunked(2).joinToString(":") + " "
        assertEquals(CertificatePin.parse(hex), CertificatePin.parse(written))
    }

    @Test
    fun `short or non-hex values are rejected`() {
        assertFailsWith<IllegalArgumentException> { CertificatePin.parse(hex.dropLast(1)) }
        assertFailsWith<IllegalArgumentException> { CertificatePin.parse("g" + hex.drop(1)) }
        assertFailsWith<IllegalArgumentException> { CertificatePin.parse("") }
    }

    @Test
    fun `a missing certificate is never trusted`() {
        val trust = PinnedTrustManager(CertificatePin.parse(hex))
        assertFailsWith<CertificateException> { trust.checkServerTrusted(emptyArray(), "RSA") }
        assertFailsWith<CertificateException> { trust.checkServerTrusted(null, "RSA") }
    }
}
