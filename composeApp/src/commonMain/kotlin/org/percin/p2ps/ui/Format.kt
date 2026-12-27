package org.percin.p2ps.ui

/** commonMain'de String.format yok; [decimals] basamaklı, virgüllü basit biçimlendirme. */
private fun fmt(v: Double, decimals: Int = 1): String {
    var m = 1L
    repeat(decimals) { m *= 10 }
    val r = kotlin.math.round(v * m).toLong()
    return "${r / m},${(r % m).toString().padStart(decimals, '0')}"
}

internal fun formatSize(bytes: Long): String = when {
    bytes < 1_024 -> "$bytes B"
    bytes < 1_048_576 -> "${fmt(bytes / 1_024.0)} KB"
    bytes < 1_073_741_824 -> "${fmt(bytes / 1_048_576.0)} MB"
    else -> "${fmt(bytes / 1_073_741_824.0, 2)} GB"
}

internal fun formatSpeed(bytesPerSec: Long): String = "${formatSize(bytesPerSec)}/s"

/** "JVM 21 (Windows 11)" gibi teknik etiketleri sade ada çevirir. */
internal fun platformName(raw: String): String = when {
    raw.contains("windows", ignoreCase = true) -> "Windows"
    raw.contains("mac os", ignoreCase = true) -> "macOS"
    raw.contains("linux", ignoreCase = true) -> "Linux"
    raw.contains("java", ignoreCase = true) || raw.contains("jvm", ignoreCase = true) -> "Bilgisayar"
    else -> raw
}

internal fun isPhone(platform: String): Boolean =
    listOf("android", "ios", "ipados").any { platform.contains(it, ignoreCase = true) }

/** Durum metinleri ✅/❌ ile başlar (durum denetimi buna bakar); ekranda simgesiz gösterilir. */
internal fun plainStatus(status: String): String = status.trimStart('✅', '❌', ' ')

/** Bitmeden 100 göstermez. */
internal fun percentOf(done: Long, total: Long): Int = when {
    total <= 0L -> 0
    done >= total -> 100
    else -> (done.toDouble() * 100 / total).toInt().coerceIn(0, 99)
}
