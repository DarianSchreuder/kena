package org.kena.app.sync

import java.io.IOException
import org.kena.core.CertificatePin
import org.kena.core.Clock
import org.kena.core.HUB_SERVICE_NAME
import org.kena.core.PROTOCOL_VERSION

/** The hub, found at [url]. [offsetMillis] is hub time minus phone time. */
class Reached(val url: String, val client: HubClient, val offsetMillis: Long)

/**
 * Finds the hub: first at the last address, then wherever network discovery says a Kena hub is. Only the
 * status page, which needs no login, is asked while looking, and only our hub's certificate is accepted.
 */
class HubFinder(
    private val discover: suspend () -> List<String>,
    private val client: (url: String, pin: CertificatePin) -> HubClient,
    private val now: () -> Long,
) {
    suspend fun find(url: String, pin: CertificatePin): Reached {
        val first = try {
            return reach(url, pin)
        } catch (e: IOException) {
            e
        }
        for (candidate in discover()) {
            if (candidate == url) continue
            try {
                return reach(candidate, pin)
            } catch (e: IOException) {
                // Some other hub, or one that is gone.
            }
        }
        throw first
    }

    private suspend fun reach(url: String, pin: CertificatePin): Reached {
        val hub = client(url, pin)
        val before = now()
        val status = hub.status()
        val after = now()
        if (status.service != HUB_SERVICE_NAME) throw IOException("Not a Kena hub")
        if (status.protocolVersion != PROTOCOL_VERSION) throw WrongVersion()
        return Reached(url, hub, Clock.offset(status.timeMillis, before + (after - before) / 2))
    }
}

class WrongVersion : IOException("The hub and this app are different versions")
