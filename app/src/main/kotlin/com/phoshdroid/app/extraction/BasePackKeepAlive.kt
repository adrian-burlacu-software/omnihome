package com.phoshdroid.app.extraction

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.phoshdroid.app.LauncherActivity
import com.phoshdroid.app.PhoshdroidApp
import com.phoshdroid.app.R

/**
 * Omnihome: keeps the first-start base pack download going with the screen off.
 *
 * The download itself runs in [LauncherActivity]; with the screen off Android dozes the app,
 * which stops its network and its CPU. This foreground `dataSync` service holds a partial wake
 * lock and a Wi-Fi lock for as long as the download runs, and shows its progress in a
 * notification. [start] before the download, [progress] as it goes, [stop] when it ends.
 */
class BasePackKeepAlive : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            release()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification(this, 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        acquire()
        // Not sticky: a restarted service has no download to keep alive.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15's daily dataSync budget ran out: the download continues while the app is
        // in front and resumes on the next start otherwise.
        release()
        stopSelf()
    }

    @SuppressLint("WakelockTimeout")
    private fun acquire() {
        try {
            if (wakeLock?.isHeld != true) {
                wakeLock = getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:base_pack")
                    ?.apply { setReferenceCounted(false); acquire() }
            }
            if (wifiLock?.isHeld != true) {
                @Suppress("DEPRECATION") // the non-deprecated low-latency mode is for real-time use
                wifiLock = getSystemService(WifiManager::class.java)
                    ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "$packageName:base_pack")
                    ?.apply { setReferenceCounted(false); acquire() }
            }
        } catch (e: Exception) {
            android.util.Log.w("Phoshdroid", "base-pack: could not take the wake or Wi-Fi lock", e)
        }
    }

    private fun release() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            android.util.Log.w("Phoshdroid", "base-pack: could not release the locks", e)
        } finally {
            wakeLock = null
            wifiLock = null
        }
    }

    companion object {
        private const val NOTIFICATION_ID = 4
        private const val ACTION_STOP = "com.phoshdroid.app.extraction.BASE_PACK_STOP"

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, BasePackKeepAlive::class.java))
            } catch (e: Exception) {
                // Not allowed from the background: the download still runs while the app is in front.
                android.util.Log.w("Phoshdroid", "base-pack: could not start the keep-alive service", e)
            }
        }

        fun progress(context: Context, done: Long, total: Long) {
            try {
                context.getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIFICATION_ID, notification(context, done, total))
            } catch (e: Exception) {
                android.util.Log.w("Phoshdroid", "base-pack: could not update the notification", e)
            }
        }

        fun stop(context: Context) {
            try {
                context.startService(Intent(context, BasePackKeepAlive::class.java).setAction(ACTION_STOP))
            } catch (e: Exception) {
                android.util.Log.w("Phoshdroid", "base-pack: could not stop the keep-alive service", e)
            }
        }

        private fun notification(context: Context, done: Long, total: Long): Notification {
            val open = PendingIntent.getActivity(
                context,
                0,
                Intent(context, LauncherActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val mb = 1024L * 1024L
            return NotificationCompat.Builder(context, PhoshdroidApp.DOWNLOAD_CHANNEL_ID)
                .setContentTitle(context.getString(R.string.base_pack_notification_title))
                .setContentText(if (total > 0) "${done / mb} MB of ${total / mb} MB" else null)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(1000, if (total > 0) (done * 1000 / total).toInt() else 0, total <= 0)
                .build()
        }
    }
}
