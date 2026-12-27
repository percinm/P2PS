package org.percin.p2ps.discovery

import java.net.InetAddress
import java.util.UUID
import java.util.prefs.Preferences

private val prefs: Preferences = Preferences.userRoot().node("org/percin/p2ps")
private const val KEY_DEVICE_ID = "device_id"

actual suspend fun generateDeviceId(): String {
    val stored = prefs.get(KEY_DEVICE_ID, "")
    if (stored.isNotEmpty()) return stored

    val newId = UUID.randomUUID().toString()
    prefs.put(KEY_DEVICE_ID, newId)
    prefs.flush()   // Diske yaz
    return newId
}

actual fun getDeviceName(): String =
    runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("Desktop")

actual fun getPlatformLabel(): String =
    "JVM ${System.getProperty("java.version")} (${System.getProperty("os.name")})"

actual fun getLocalIpAddress(preferredInterface: String?): String = runCatching {
    val interfaces = activeInterfaces()
    (interfaces.firstOrNull { it.name == preferredInterface } ?: interfaces.firstOrNull())?.ipv4()
}.getOrNull() ?: "?"

actual fun getSubnetBroadcastAddress(preferredInterface: String?): String = runCatching {
    val interfaces = activeInterfaces()
    interfaces.filter { it.name == preferredInterface }.ifEmpty { interfaces }.firstNotNullOfOrNull { it.ipv4Broadcast() }
}.getOrNull() ?: "255.255.255.255"

actual fun getDownloadsDirectory(): String =
    System.getProperty("user.home") + "/Downloads"

actual fun getAppDataDirectory(): String {
    val os = System.getProperty("os.name").lowercase()
    val home = System.getProperty("user.home")
    return when {
        "windows" in os -> (System.getenv("LOCALAPPDATA") ?: "$home/AppData/Local") + "/P2PS"
        "mac" in os -> "$home/Library/Application Support/P2PS"
        else -> (System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share") + "/p2ps"
    }
}
