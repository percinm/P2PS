package org.percin.p2ps.discovery

data class NetworkInterfaceInfo(val name: String, val displayName: String, val address: String)

expect suspend fun generateDeviceId(): String
expect fun getDeviceName(): String
expect fun getPlatformLabel(): String

expect fun getAvailableNetworkInterfaces(): List<NetworkInterfaceInfo>
expect fun getLocalIpAddress(preferredInterface: String? = null): String

/** Platform'a özgü subnet broadcast adresi (örn. "192.168.1.255") */
expect fun getSubnetBroadcastAddress(preferredInterface: String? = null): String

expect fun getDownloadsDirectory(): String

/** Uygulamanın kendi kayıtlarını tuttuğu, kullanıcıya gösterilmeyen klasör (henüz var olmayabilir). */
expect fun getAppDataDirectory(): String
