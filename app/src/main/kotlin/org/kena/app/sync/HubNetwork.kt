package org.kena.app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import org.kena.core.HUB_MDNS_TYPE

/**
 * School Wi-Fi often has no internet. Android then leaves mobile data as the default network, so the hub
 * has to be reached over Wi-Fi or a cable on purpose. Null means use the default network.
 */
@Suppress("DEPRECATION") // allNetworks: the replacement only reports changes, and one look is enough here.
fun schoolRoute(context: Context): Route? {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    return manager.allNetworks.firstOrNull { network ->
        val capabilities = manager.getNetworkCapabilities(network) ?: return@firstOrNull false
        !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }?.let(Route::of)
}

/** Addresses of the hubs announcing themselves. School routers may block this, so it often finds nothing. */
@Suppress("DEPRECATION") // resolveService and host: the replacements need Android 14.
suspend fun discoverHubs(context: Context, waitMillis: Long = 4000): List<String> = withContext(Dispatchers.IO) {
    val manager = context.getSystemService(NsdManager::class.java) ?: return@withContext emptyList()
    val found = LinkedBlockingQueue<NsdServiceInfo>()
    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(service: NsdServiceInfo) {
            found.add(service)
        }

        override fun onServiceLost(service: NsdServiceInfo) = Unit
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
        override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
    }
    try {
        manager.discoverServices(HUB_MDNS_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    } catch (e: RuntimeException) {
        return@withContext emptyList()
    }
    val addresses = mutableListOf<String>()
    try {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis)
        while (true) {
            val service = found.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS) ?: break
            // Android resolves one service at a time.
            val resolved = LinkedBlockingQueue<List<String>>()
            manager.resolveService(
                service,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                        resolved.add(emptyList())
                    }

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        resolved.add(listOfNotNull(hubUrl(info)))
                    }
                },
            )
            addresses += resolved.poll(2, TimeUnit.SECONDS) ?: emptyList()
        }
    } finally {
        runCatching { manager.stopServiceDiscovery(listener) }
    }
    addresses.distinct()
}

@Suppress("DEPRECATION")
private fun hubUrl(info: NsdServiceInfo): String? {
    val host = info.host ?: return null
    // An IPv6 address tied to one interface cannot be written in a web address.
    if (host !is Inet4Address && host.isLinkLocalAddress) return null
    val address = host.hostAddress?.substringBefore('%') ?: return null
    return HttpUrl.Builder().scheme("https").host(address).port(info.port).build().toString()
}
