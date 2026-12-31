package org.percin.p2ps.settings

import org.percin.p2ps.direct.HotspotLogin
import org.percin.p2ps.discovery.getDownloadsDirectory

/** Platformun kalıcı anahtar-değer deposu. */
interface SettingsStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
}

expect fun createSettingsStore(): SettingsStore

/** Kullanıcı ayarları. Boş kaydedilmiş değer, hiç kaydedilmemiş sayılır. */
class SettingsManager(private val store: SettingsStore = createSettingsStore()) {
    private fun read(key: String): String? = store.get(key)?.takeIf { it.isNotBlank() }

    /** Seçilen kayıt klasörü; seçilmediyse platformun varsayılanı. */
    fun getDownloadDirectory(): String = read("download_dir") ?: getDownloadsDirectory()
    fun setDownloadDirectory(path: String) = store.put("download_dir", path)

    fun getPreferredNetwork(): String? = read("preferred_network")
    fun setPreferredNetwork(name: String) = store.put("preferred_network", name)

    /** İsteğe bağlı eşleştirme kodu. İki cihazda aynıysa transfer isteği doğrulanır. */
    fun getPairingCode(): String? = read("pairing_code")
    fun setPairingCode(code: String) = store.put("pairing_code", code)

    /** Görünüm seçimi (ThemeMode adı); hiç seçilmediyse null. */
    fun getThemeMode(): String? = read("theme_mode")
    fun setThemeMode(mode: String) = store.put("theme_mode", mode)

    /** Yarım kalan giden transferlerin JSON listesi (bkz. PendingTransferStore). */
    fun getPendingTransfersJson(): String? = read("pending_transfers")
    fun setPendingTransfersJson(json: String) = store.put("pending_transfers", json)

    /** Yarım kalanların giden baytları; sık değiştiği için uzun listeden ayrı tutulur. */
    fun getPendingSentJson(): String? = read("pending_sent")
    fun setPendingSentJson(json: String) = store.put("pending_sent", json)

    /** Açıksa dosyalar yalnızca şifreli gönderilir ve şifresiz istekler reddedilir. */
    fun getAlwaysEncrypt(): Boolean = read("always_encrypt") == "1"
    fun setAlwaysEncrypt(on: Boolean) = store.put("always_encrypt", if (on) "1" else "")

    /** Büyük dosyalarda geçici, hızlı bir Wi-Fi kurulur (bkz. direct paketi). */
    fun getDirectWifi(): Boolean = read("direct_wifi") == "1"
    fun setDirectWifi(on: Boolean) = store.put("direct_wifi", if (on) "1" else "")

    /** Kullanıcının kendi açtığı erişim noktası (bkz. ManualHotspot); yalnızca bu cihazda durur. */
    fun getHotspot() = HotspotLogin(read("hotspot_name").orEmpty(), read("hotspot_pass").orEmpty())
    fun setHotspot(login: HotspotLogin) {
        store.put("hotspot_name", login.name)
        store.put("hotspot_pass", login.passphrase)
    }

    /** Bu cihazın kalıcı anahtarı ve doğrulanmış cihazlar (bkz. TrustStore). */
    fun getIdentityKey(): String? = read("identity_key")
    fun setIdentityKey(value: String) = store.put("identity_key", value)
    fun getTrustedPeersJson(): String? = read("trusted_peers")
    fun setTrustedPeersJson(json: String) = store.put("trusted_peers", json)
}
