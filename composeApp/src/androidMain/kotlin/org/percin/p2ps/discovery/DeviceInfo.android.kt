package org.percin.p2ps.discovery

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import org.percin.p2ps.AppContext
import java.util.UUID

private const val PREFS = "p2ps_prefs"
private const val KEY_DEVICE_ID = "device_id"

actual suspend fun generateDeviceId(): String {
    val prefs = AppContext.instance.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    prefs.getString(KEY_DEVICE_ID, null)?.let { return it }
    val newId = UUID.randomUUID().toString()
    prefs.edit().putString(KEY_DEVICE_ID, newId).apply()
    return newId
}

actual fun getDeviceName(): String =
    Build.MODEL.ifBlank { "Android Device" }

actual fun getPlatformLabel(): String =
    "Android ${Build.VERSION.RELEASE}"

@Suppress("DEPRECATION")
actual fun getLocalIpAddress(preferredInterface: String?): String = runCatching {
    preferred(preferredInterface)?.ipv4() ?: ipToString(wifiManager().connectionInfo.ipAddress)
}.getOrDefault("?")

@Suppress("DEPRECATION")
actual fun getSubnetBroadcastAddress(preferredInterface: String?): String = runCatching {
    preferred(preferredInterface)?.ipv4Broadcast() ?: run {
        val dhcp = wifiManager().dhcpInfo
        ipToString((dhcp.ipAddress and dhcp.netmask) or dhcp.netmask.inv())
    }
}.getOrDefault("255.255.255.255")

private fun preferred(name: String?) = if (name == null) null else activeInterfaces().firstOrNull { it.name == name }

private fun wifiManager() = AppContext.instance.getSystemService(Context.WIFI_SERVICE) as WifiManager

/** Android adresi int olarak, en düşük baytı başta (little-endian) verir. */
private fun ipToString(ip: Int): String = (0..3).joinToString(".") { "${(ip shr (8 * it)) and 0xFF}" }

/**
 * Tüm dosyalara erişim (veya eski Android'de depolama izni) varsa herkese açık Download/P2PS,
 * yoksa uygulamaya özel harici klasör (izin gerektirmez, her cihazda yazılabilir).
 */
actual fun getDownloadsDirectory(): String {
    val app = AppContext.instance
    val canUsePublic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        android.os.Environment.isExternalStorageManager()
    } else {
        app.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val base = if (canUsePublic) {
        android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
    } else {
        app.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: app.filesDir
    }
    val dir = java.io.File(base, "P2PS")
    if (!dir.exists()) dir.mkdirs()
    return dir.absolutePath
}

actual fun getAppDataDirectory(): String = AppContext.instance.filesDir.path
