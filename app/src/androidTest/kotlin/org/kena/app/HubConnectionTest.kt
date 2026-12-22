package org.kena.app

import android.Manifest
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import javax.net.ssl.SSLException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.sync.HubClient
import org.kena.core.CertificatePin
import org.kena.core.HUB_SERVICE_NAME

/** Needs a running hub, given with -PhubUrl and -PhubPin. Fails, rather than skips, without one. */
@RunWith(AndroidJUnit4::class)
class HubConnectionTest {
    @get:Rule
    val localNetwork: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 37) GrantPermissionRule.grant(Manifest.permission.ACCESS_LOCAL_NETWORK)
        else GrantPermissionRule.grant()

    private val url = argument("hubUrl")
    private val pin = CertificatePin.parse(argument("hubPin"))

    @Test
    fun thePairedHubIsAccepted() = runBlocking {
        assertEquals(HUB_SERVICE_NAME, HubClient(url, pin).status().service)
    }

    @Test
    fun aHubWithAnotherCertificateIsRefused() {
        val lastDigit = if (pin.hex.last() == '0') '1' else '0'
        val other = CertificatePin.parse(pin.hex.dropLast(1) + lastDigit)
        assertThrows(SSLException::class.java) { runBlocking { HubClient(url, other).status() } }
    }

    private fun argument(name: String): String =
        checkNotNull(InstrumentationRegistry.getArguments().getString(name)) { "Run a hub and pass -P$name=..." }
}
