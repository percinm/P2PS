package org.percin.p2ps

import android.app.Application

class P2PSApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Paylaşılan modülün Context'e ve MulticastLock'a erişimi buradan başlar.
        AppContext.init(this)
    }
}
