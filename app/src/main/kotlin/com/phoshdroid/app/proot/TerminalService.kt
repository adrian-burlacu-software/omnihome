package com.phoshdroid.app.proot

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.phoshdroid.app.PhoshdroidApp
import com.phoshdroid.app.WorkspaceTerminalActivity
import com.phoshdroid.app.launch.GuestRuntimeAccess
import com.phoshdroid.app.launch.PhoneGuest
import com.phoshdroid.app.launch.SessionPrep
import com.phoshdroid.app.settings.PhoshdroidPreferences
import com.phoshdroid.app.storage.ShareRule
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.ref.WeakReference

/** The PTY and emulator outlive the Android window that happens to display them. */
class TerminalService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    private val client = object : TermuxTerminalSessionClientBase() {
        override fun onTextChanged(changedSession: TerminalSession) {
            if (session.value === changedSession) view.get()?.onScreenUpdated()
        }

        override fun onSessionFinished(finishedSession: TerminalSession) {
            if (session.value !== finishedSession) return
            view.get()?.onScreenUpdated()
            message.value = "Shell exited. Tap to start a new session."
            session.value = null
            stopSelf()
        }

        override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
            if (view.get()?.hasWindowFocus() == true) {
                getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Terminal", text))
            }
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            if (view.get()?.hasWindowFocus() != true) return
            val text = getSystemService(android.content.ClipboardManager::class.java)
                ?.primaryClip?.getItemAt(0)?.coerceToText(this@TerminalService) ?: return
            session?.emulator?.paste(text.toString())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val open = PendingIntent.getActivity(this, 5, Intent(this, WorkspaceTerminalActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        startForeground(5, NotificationCompat.Builder(this, PhoshdroidApp.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_manage).setContentTitle("Omdroid · Terminal")
            .setContentText("Return to the running Linux shell").setContentIntent(open).setOngoing(true).build())
        if (session.value != null) return START_NOT_STICKY
        try {
            val root = checkNotNull(GuestRuntimeAccess.availableRoot(this))
            val prefix = File(filesDir, "usr")
            val builder = ProotCommandBuilder(applicationInfo.nativeLibraryDir, prefix.path, root.name,
                runtimeName = RUNTIME)
            val share = ShareRule.resolve(PhoshdroidPreferences(this).bindSdcardMode,
                android.os.Environment.isExternalStorageManager())
            WorkspaceResources.attach(this, this, builder, share, eager = false)
            val args = builder.buildLoginCommand("/etc/phoshdroid/complete/workspace-shell.sh", share)
            val env = builder.buildHeadlessEnvironment(share).map { (key, value) -> "$key=$value" }
            val terminal = TerminalSession(args.first(), prefix.path, args.toTypedArray(), env.toTypedArray(), 5000, client)
            terminal.updateSize(80, 24, 10, 20)
            session.value = terminal
            message.value = ""
        } catch (e: Exception) {
            Log.e("OmdroidTerminal", "Terminal launch failed", e)
            message.value = "Could not start shell. Tap to retry."
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val old = session.value
        session.value = null
        if (old != null && old.pid > 0) {
            ProcTree.descendants(old.pid).forEach { android.os.Process.sendSignal(it, 15) }
            old.finishIfRunning()
        }
        WorkspaceResources.detach(this, this)
        running = false
        super.onDestroy()
    }

    companion object {
        private const val RUNTIME = "omdroid-terminal"
        internal val session = MutableStateFlow<TerminalSession?>(null)
        internal val message = MutableStateFlow("")
        internal var view = WeakReference<TerminalView>(null)
        @Volatile var running = false
            private set

        suspend fun open(context: Context) = WorkspaceResources.preparation.withLock {
            if (running) return@withLock
            message.value = "Preparing Linux… First launch extracts the full workspace."
            withContext(Dispatchers.IO) {
                check(!WorkspaceResources.draining) { "Previous workspace is stopping" }
                PhoneGuest.prepare(context)
                SessionPrep(File(context.filesDir, "usr/tmp"), RUNTIME)
                    .prepare(keepXServer = true, sharedLive = ProotService.hasLiveProcesses())
            }
            running = true
            try {
                context.startForegroundService(Intent(context, TerminalService::class.java))
            } catch (e: Exception) {
                running = false
                throw e
            }
        }

        fun stop(context: Context) {
            if (running) context.stopService(Intent(context, TerminalService::class.java))
        }
    }
}
