package org.kena.hub.api

import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo
import kotlin.concurrent.thread
import org.kena.core.HUB_MDNS_TYPE
import org.kena.hub.data.localAddresses

/**
 * Lets phones find the hub on the school network (mDNS). Only a fixed name and the port are announced.
 * It is a convenience: if it cannot work, the hub runs without it.
 */
class HubAnnouncer(private val port: Int) : AutoCloseable {
    private val announced = mutableListOf<JmDNS>()
    private var starting: Thread? = null

    /** In the background, because announcing takes some seconds. */
    fun start() {
        starting = thread(name = "mdns", isDaemon = true) {
            for (address in localAddresses()) {
                runCatching {
                    val dns = JmDNS.create(address)
                    synchronized(announced) { announced += dns }
                    dns.registerService(ServiceInfo.create("$HUB_MDNS_TYPE.local.", "Kena hub", port, ""))
                }.onFailure { System.err.println("The hub could not announce itself on the network.") }
            }
        }
    }

    override fun close() {
        starting?.join(10_000)
        synchronized(announced) {
            announced.forEach { runCatching { it.close() } }
            announced.clear()
        }
    }
}
