package org.percin.p2ps

import android.app.Application
import android.content.Context
import android.net.wifi.WifiManager

/**
 * Paylaşılan modülün Android tarafı, uygulama modülündeki (:androidApp) Application sınıfına
 * doğrudan bağlanamaz (AGP 9'da kütüphane → uygulama bağımlılığı yok). Application burada
 * [init] ile kendini kaydeder; ağ/dosya/servis kodu [instance] üzerinden Context'e ulaşır.
 */
object AppContext {
    private var app: Application? = null

    val instance: Application
        get() = app ?: error("AppContext.init(application) çağrılmadı — Application.onCreate'te çağırın")

    fun init(application: Application) {
        app = application
        acquireMulticastLock()
    }

    /**
     * Android Wi-Fi sürücüsü broadcast/multicast paketlerini varsayılan olarak düşürür.
     * MulticastLock edinilmeden UDP keşfi çalışmaz.
     */
    private var multicastLock: WifiManager.MulticastLock? = null

    @Synchronized
    fun acquireMulticastLock() {
        val ctx = app ?: return
        if (multicastLock?.isHeld == true) return
        val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifi.createMulticastLock("p2ps_discovery").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    @Synchronized
    fun releaseMulticastLock() {
        multicastLock?.takeIf { it.isHeld }?.release()
        multicastLock = null
    }
}
