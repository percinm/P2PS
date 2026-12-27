package org.percin.p2ps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat

/**
 * Foreground service that keeps file transfers alive even when the screen is off.
 *
 * - Starts itself with startForeground() so Android won't kill the process.
 * - Holds a PARTIAL_WAKE_LOCK so the CPU keeps running during transfers;
 *   every progress update renews it, so long transfers are covered and a stalled one lets go.
 * - Updates the system notification with transfer progress.
 */
class TransferForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockRenewedAt = 0L
    private val notificationManager by lazy { getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Transfer hazırlanıyor...", 0))

        // Ekran kapansa bile CPU'yu uyanık tut
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "P2PS::TransferForegroundService"
        ).apply { setReferenceCounted(false) }   // yeniden acquire süreyi baştan başlatır
        renewWakeLock()
    }

    /** Kilidin süresini uzatır; ilerleme çok sık geldiğinden en fazla dakikada bir yapılır. */
    private fun renewWakeLock() {
        val now = SystemClock.elapsedRealtime()
        if (wakeLock?.isHeld == true && now - wakeLockRenewedAt < WAKE_LOCK_RENEW_MS) return
        wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        wakeLockRenewedAt = now
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UPDATE_PROGRESS -> {
                renewWakeLock()
                val fileName    = intent.getStringExtra(EXTRA_FILE_NAME) ?: "Dosya"
                val progressPct = intent.getIntExtra(EXTRA_PROGRESS_PCT, 0)
                notificationManager.notify(NOTIFICATION_ID, buildNotification("$fileName — %$progressPct", progressPct))
            }
            ACTION_COMPLETE -> {
                val success = intent.getBooleanExtra(EXTRA_SUCCESS, true)
                val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: "Dosya"
                notificationManager.notify(NOTIFICATION_ID, buildNotification(
                    if (success) "✅ $fileName tamamlandı" else "❌ $fileName aktarım hatası",
                    if (success) 100 else 0
                ))
                // Kısa süre sonra servisi durdur
                stopSelf()
            }
        }
        return START_NOT_STICKY   // sistem öldürürse boş intent'le yeniden doğup bildirimi takılı bırakmasın
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun buildNotification(text: String, progressPct: Int): Notification {
        // MainActivity :androidApp modülünde; sınıfına doğrudan başvuramayız → launcher intent'i.
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val openAppIntent = launch?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("P2PS — Dosya Aktarımı")
            .setContentText(text)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setProgress(100, progressPct, progressPct == 0 && text.contains("hazırlanıyor"))
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Dosya Aktarımı",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "P2P dosya transferi devam ediyor" }
            notificationManager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID          = "p2ps_transfer"
        const val NOTIFICATION_ID     = 1001

        /** Bu süre boyunca hiç ilerleme olmazsa kilit kendiliğinden bırakılır. */
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L
        private const val WAKE_LOCK_RENEW_MS = 60_000L

        const val ACTION_UPDATE_PROGRESS = "org.percin.p2ps.UPDATE_PROGRESS"
        const val ACTION_COMPLETE        = "org.percin.p2ps.COMPLETE"
        const val EXTRA_FILE_NAME     = "file_name"
        const val EXTRA_PROGRESS_PCT  = "progress_pct"
        const val EXTRA_SUCCESS       = "success"

        /** Transfer başladığında çağırın */
        fun start(context: Context, fileName: String) {
            val intent = Intent(context, TransferForegroundService::class.java)
            intent.putExtra(EXTRA_FILE_NAME, fileName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** İlerleme güncellemesi */
        fun updateProgress(context: Context, fileName: String, progressPct: Int) {
            context.startService(
                Intent(context, TransferForegroundService::class.java).apply {
                    action = ACTION_UPDATE_PROGRESS
                    putExtra(EXTRA_FILE_NAME, fileName)
                    putExtra(EXTRA_PROGRESS_PCT, progressPct)
                }
            )
        }

        /** Transfer tamamlandığında veya hata aldığında çağırın */
        fun complete(context: Context, fileName: String, success: Boolean) {
            context.startService(
                Intent(context, TransferForegroundService::class.java).apply {
                    action = ACTION_COMPLETE
                    putExtra(EXTRA_FILE_NAME, fileName)
                    putExtra(EXTRA_SUCCESS, success)
                }
            )
        }
    }
}
