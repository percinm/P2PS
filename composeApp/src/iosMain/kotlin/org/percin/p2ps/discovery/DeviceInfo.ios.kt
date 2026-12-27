package org.percin.p2ps.discovery

import platform.Foundation.NSUUID
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIDevice
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSUserDomainMask

private const val KEY_DEVICE_ID = "p2ps_device_id"

actual suspend fun generateDeviceId(): String {
    val defaults = NSUserDefaults.standardUserDefaults

    // Daha önce kaydedilmiş ID varsa döndür
    defaults.stringForKey(KEY_DEVICE_ID)?.let { return it }

    // identifierForVendor öncelikli; null ise rastgele UUID
    val newId = UIDevice.currentDevice.identifierForVendor?.UUIDString
        ?: NSUUID().UUIDString

    defaults.setObject(newId, KEY_DEVICE_ID)
    defaults.synchronize()   // Anında diske yaz (iOS 12+ otomatik yapar ama explicit güvenli)
    return newId
}

actual fun getDeviceName(): String =
    UIDevice.currentDevice.name

actual fun getPlatformLabel(): String =
    "${UIDevice.currentDevice.systemName()} ${UIDevice.currentDevice.systemVersion}"

actual fun getLocalIpAddress(preferredInterface: String?): String = "?"

actual fun getAvailableNetworkInterfaces(): List<NetworkInterfaceInfo> = emptyList()

actual fun getSubnetBroadcastAddress(preferredInterface: String?): String = "255.255.255.255"

actual fun getDownloadsDirectory(): String {
    val paths = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true)
    return paths.first() as String
}

actual fun getAppDataDirectory(): String =
    NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String + "/P2PS"
