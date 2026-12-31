package org.percin.p2ps.direct

actual fun hotspotGuide(): HotspotGuide? = HotspotGuide(
    whereToFind = "Ayarlar > Kişisel Erişim Noktası'nda yazan Wi-Fi şifresini girin. Ağın adı, Ayarlar > Genel > Hakkında'daki addır.",
    openSteps = listOf(
        "Ayarlar > Kişisel Erişim Noktası'nı açın.",
        "\"Başkalarının Katılmasına İzin Ver\"i açın, \"Uyumluluğu En Üst Düzeye Çıkar\"ı kapalı tutun.",
        "Birkaç saniye bekleyip P2PS'ye dönün."
    ),
    closeHint = "Ayarlar > Kişisel Erişim Noktası'ndan \"Başkalarının Katılmasına İzin Ver\"i kapatın.",
    address = "172.20.10.1", priority = 2
)
