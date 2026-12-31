package org.percin.p2ps.direct

actual fun hotspotGuide(): HotspotGuide? =
    if ("mac" in System.getProperty("os.name").lowercase()) MacHotspotGuide else null

internal val MacHotspotGuide = HotspotGuide(
    whereToFind = "Sistem Ayarları > Genel > Paylaşım > İnternet Paylaşımı'nda ayrıntıları açın. Wi-Fi seçeneklerinde yazan adı ve şifreyi girin.",
    openSteps = listOf(
        "Sistem Ayarları > Genel > Paylaşım'ı açın.",
        "İnternet Paylaşımı'nda kaynağı kablolu bağlantı, paylaşılanı Wi-Fi seçin.",
        "İnternet Paylaşımı'nı açın."
    ),
    closeHint = "Sistem Ayarları > Genel > Paylaşım'dan İnternet Paylaşımı'nı kapatın.",
    address = "192.168.2.1", priority = 1, needsWire = true
)
