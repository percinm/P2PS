package org.percin.p2ps.platform

import java.io.File
import java.io.IOException

/** Tarayıcıların indirdiği dosyalara yazdığı işaretin aynısı. */
actual fun markAsReceived(path: String) {
    if (!isWindows()) return
    try {
        File("$path:Zone.Identifier").writeText("[ZoneTransfer]\r\nZoneId=3\r\n")
    } catch (_: IOException) {   // FAT32 / exFAT bellekte bu işaret tutulamaz
    }
}
