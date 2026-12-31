package org.percin.p2ps.server

/**
 * İstek bir web sayfasından mı geliyor? Kötü niyetli bir site kendi adını bu cihazın yerel adresine yönlendirip
 * (DNS rebinding) tarayıcı üzerinden sunucuya ulaşabilir; o zaman `Host` başlığında sitenin adı yazar. P2PS
 * cihazları birbirine IP adresiyle (elle girilmişse yerel ağ adıyla) bağlanır ve `Origin` başlığı göndermez.
 */
internal fun isFromWebPage(host: String?, origin: String?): Boolean {
    if (origin != null) return true
    val value = host?.trim()?.lowercase() ?: return false
    if (value.startsWith("[")) return false   // IPv6 adresi
    val name = value.substringBefore(':').removeSuffix(".")
    val isAddress = name.all { it in '0'..'9' || it == '.' }
    return !isAddress && '.' in name && !name.endsWith(".local")
}
