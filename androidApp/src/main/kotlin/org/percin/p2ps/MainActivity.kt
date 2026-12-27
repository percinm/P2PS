package org.percin.p2ps

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.net.toUri

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        requestAppPermissions()

        setContent { App() }
    }

    private fun requestAppPermissions() {
        val toRequest = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            toRequest.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Tüm dosyalara erişim yalnızca "Download/P2PS" klasörüne yazmak içindir ve isteğe bağlıdır:
            // verilmezse dosyalar uygulamaya özel klasöre kaydedilir. Ayarlar ekranını her açılışta
            // değil, yalnızca bir kez gösteriyoruz.
            val prefs = getSharedPreferences("p2ps_ui", Context.MODE_PRIVATE)
            if (!Environment.isExternalStorageManager() && !prefs.getBoolean("asked_all_files", false)) {
                prefs.edit().putBoolean("asked_all_files", true).apply()
                try {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                            .setData("package:$packageName".toUri())
                    )
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    } catch (_: Exception) { /* ayar ekranı yok */ }
                }
            }
        } else if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            toRequest.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

        if (toRequest.isNotEmpty()) requestPermissions(toRequest.toTypedArray(), 100)
    }

    override fun onResume() {
        super.onResume()
        AppContext.acquireMulticastLock()
    }

    override fun onPause() {
        super.onPause()
        AppContext.releaseMulticastLock()
    }
}
