package org.percin.p2ps.discovery

import java.net.Inet4Address
import java.net.NetworkInterface

internal fun activeInterfaces(): List<NetworkInterface> =
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { !it.isLoopback && it.isUp }

internal fun NetworkInterface.ipv4(): String? =
    inetAddresses.toList().firstOrNull { it is Inet4Address }?.hostAddress

internal fun NetworkInterface.ipv4Broadcast(): String? =
    interfaceAddresses.firstOrNull { it.address is Inet4Address && it.broadcast != null }?.broadcast?.hostAddress

actual fun getAvailableNetworkInterfaces(): List<NetworkInterfaceInfo> = runCatching {
    activeInterfaces().flatMap { iface ->
        iface.interfaceAddresses.filter { it.address is Inet4Address }.map {
            NetworkInterfaceInfo(iface.name, iface.displayName, it.address.hostAddress ?: "")
        }
    }
}.getOrDefault(emptyList())
