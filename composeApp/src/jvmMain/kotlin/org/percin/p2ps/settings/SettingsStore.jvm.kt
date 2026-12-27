package org.percin.p2ps.settings

import java.util.prefs.Preferences

/**
 * java.util.prefs değer sınırı 8192 karakterdir; daha uzun değerler parçalara bölünür. Önce kullanılmayan
 * takım (0/1) yazılır, "head" en son çevrilir; yazarken uygulama kapanırsa önceki kayıt geçerli kalır.
 */
class PreferencesStore(private val prefs: Preferences) : SettingsStore {

    override fun get(key: String): String? {
        val (set, count) = head(key) ?: return prefs.get(key, null)
        return (0 until count).joinToString("") { prefs.get("$key.$set.$it", "") }
    }

    override fun put(key: String, value: String) {
        val head = head(key)
        if (head == null && value.length <= Preferences.MAX_VALUE_LENGTH) {
            prefs.put(key, value)
            return
        }
        val set = if (head?.first == 0) 1 else 0
        val parts = value.chunked(Preferences.MAX_VALUE_LENGTH)
        parts.forEachIndexed { i, part -> prefs.put("$key.$set.$i", part) }
        prefs.put("$key.head", "$set:${parts.size}")
        prefs.remove(key)
        // Aynı takımda daha uzun bir kayıttan kalan parçalar
        var i = parts.size
        while (prefs.get("$key.$set.$i", null) != null) prefs.remove("$key.$set.${i++}")
    }

    /** Bölünmüş değerin geçerli takımı ve parça sayısı; değer bölünmemişse null. */
    private fun head(key: String): Pair<Int, Int>? {
        val parts = prefs.get("$key.head", null)?.split(":") ?: return null
        return (parts[0].toIntOrNull() ?: return null) to (parts.getOrNull(1)?.toIntOrNull() ?: return null)
    }
}

actual fun createSettingsStore(): SettingsStore =
    PreferencesStore(Preferences.userRoot().node("org.percin.p2ps.settings"))
