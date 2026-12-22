package org.kena.hub.data

import java.net.Inet4Address
import java.net.NetworkInterface

/** The PC's own addresses on a local network, without those of virtual machines, containers and VPNs. */
fun localAddresses(): List<Inet4Address> = runCatching {
    val virtual = Regex("(docker|veth|br-|virbr|vbox|vmnet|vnet|tun|tap|wg|tailscale|zt).*")
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.isVirtual && !it.isPointToPoint }
        .filterNot { virtual.matches(it.name) || it.displayName.contains("virtual", ignoreCase = true) }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress }
}.getOrDefault(emptyList())
