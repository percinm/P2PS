package org.percin.p2ps.settings

import android.content.Context
import org.percin.p2ps.AppContext

actual fun createSettingsStore(): SettingsStore = object : SettingsStore {
    private val prefs = AppContext.instance.getSharedPreferences("p2ps_settings", Context.MODE_PRIVATE)

    override fun get(key: String): String? = prefs.getString(key, null)
    override fun put(key: String, value: String) = prefs.edit().putString(key, value).apply()
}
