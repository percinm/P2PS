package org.percin.p2ps.settings

import platform.Foundation.NSUserDefaults

actual fun createSettingsStore(): SettingsStore = object : SettingsStore {
    private val defaults = NSUserDefaults.standardUserDefaults

    override fun get(key: String): String? = defaults.stringForKey(key)
    override fun put(key: String, value: String) = defaults.setObject(value, key)
}
