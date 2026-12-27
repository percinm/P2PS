package org.percin.p2ps

import android.os.Build

class AndroidPlatform : Platform {
    override val name: String = "Android ${Build.VERSION.SDK_INT}"
}

actual fun getPlatform(): Platform = AndroidPlatform()
actual fun generateUUID(): String = java.util.UUID.randomUUID().toString()
