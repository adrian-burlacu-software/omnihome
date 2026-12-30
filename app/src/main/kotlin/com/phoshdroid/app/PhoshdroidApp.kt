package com.phoshdroid.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class PhoshdroidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        // Omnihome: Settings > Show display path (direct/DisplayPathBadge.kt).
        registerActivityLifecycleCallbacks(com.phoshdroid.app.direct.DisplayPathBadge())
        // Process-wide hook — fires once when the app foregrounds (cold
        // start, recents, notification-tap, fold/unfold) regardless of
        // which activity is on top, so a size change is seen from the desktop
        // screen too, where LauncherActivity's own onResume would never fire.
        DisplayShiftMonitor(this).register()
        // Dock edge (r7): a monitor appearing or disappearing writes the guest's
        // UI mode and re-launches the desktop screen on the monitor when a session
        // is already running.
        DockMonitor(this).register()
        Thread({
            com.phoshdroid.app.storage.LocalAiLeftovers.remove(filesDir) { android.util.Log.i("Omnihome", it) }
        }, "LocalAiLeftovers").start()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val sessionChannel =
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_description)
            }
        val downloadChannel =
            NotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.download_channel_description)
            }
        manager.createNotificationChannel(sessionChannel)
        manager.createNotificationChannel(downloadChannel)
        // The channel the removed local AI's model downloads shared with the base pack.
        manager.deleteNotificationChannel(OLD_DOWNLOAD_CHANNEL_ID)
    }

    companion object {
        const val CHANNEL_ID = "phoshdroid_service"
        const val DOWNLOAD_CHANNEL_ID = "omnihome_downloads"
        private const val OLD_DOWNLOAD_CHANNEL_ID = "tensorfold_downloads"
    }
}
