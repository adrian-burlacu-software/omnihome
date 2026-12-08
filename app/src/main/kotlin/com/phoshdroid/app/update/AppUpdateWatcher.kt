package com.phoshdroid.app.update

import android.content.Context
import android.os.FileObserver
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

/**
 * Watches the guest's app-update mailbox for the length of a desktop session and runs each request
 * on one background thread, so a 1 GB download never blocks the service and two requests never race.
 */
class AppUpdateWatcher(
    private val context: Context,
    private val prefixDir: File,
) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "omnihome-update").apply { isDaemon = true } }
    private var observer: FileObserver? = null
    private val updater = AppUpdater(context) { state, message -> AppUpdateMailbox.writeStatus(prefixDir, state, message) }

    fun start() {
        val dir = File(prefixDir, AppUpdateMailbox.DIR).apply { mkdirs() }
        val watcher =
            object : FileObserver(dir, MOVED_TO or CLOSE_WRITE) {
                override fun onEvent(
                    event: Int,
                    path: String?,
                ) {
                    if (path?.endsWith(AppUpdateMailbox.SUFFIX) == true) worker.execute { drain() }
                }
            }
        try {
            watcher.startWatching()
            observer = watcher
        } catch (e: Exception) {
            Log.w(TAG, "could not watch the app-update mailbox", e)
        }
        // A request written while no session was watching (the hook waits up to a few minutes).
        worker.execute { drain() }
    }

    fun stop() {
        observer?.stopWatching()
        observer = null
        worker.shutdown()
    }

    private fun drain() {
        for (action in AppUpdateMailbox.take(prefixDir)) {
            Log.i(TAG, "request: ${action.word}")
            try {
                when (action) {
                    AppUpdateMailbox.Action.CHECK -> updater.check()
                    AppUpdateMailbox.Action.INSTALL -> if (updater.check()) updater.install()
                }
            } catch (e: Exception) {
                Log.w(TAG, "update request failed", e)
                AppUpdateMailbox.writeStatus(prefixDir, "error", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private companion object {
        const val TAG = "OmnihomeUpdate"
    }
}
