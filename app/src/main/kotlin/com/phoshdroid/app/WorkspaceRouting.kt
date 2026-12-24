package com.phoshdroid.app

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.core.app.NotificationCompat
import com.phoshdroid.app.launch.DockActivation
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.phoshdroid.app.launch.DisplayLaunch
import com.phoshdroid.app.launch.DockStatus
import com.phoshdroid.app.launch.DockStatusReader
import com.phoshdroid.app.launch.UiMode
import com.phoshdroid.app.launch.WorkspacePolicy
import com.phoshdroid.app.proot.ProotService
import com.termux.x11.MainActivity
import java.lang.ref.WeakReference

class WorkspaceEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = if (WorkspaceRouting.phone(this)) TensorFoldActivity::class.java else LauncherActivity::class.java
        startActivity(Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}

/** Runs on the main thread. A target is consumed once per physical attachment.
 * Visibility and keyguard checks apply to starts and moves, never to hiding. */
internal object WorkspaceRouting : Application.ActivityLifecycleCallbacks {
    private val handler = Handler(Looper.getMainLooper())
    private var foreground = WeakReference<Activity>(null)
    private val activation = DockActivation()
    private const val OFFER = 81
    private var requestedMode: String? = null
    private var sequence = 0
    private var widthDp = 0
    private val fold get() = WorkspacePolicy.fold(Build.MODEL)
    fun phone(context: Context) = WorkspacePolicy.phoneFirst(fold, context.applicationContext.resources.configuration.smallestScreenWidthDp)
    private fun prefs(context: Context) = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    fun auto(context: Context) = prefs(context).getBoolean("auto", true)
    fun setAuto(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("auto", value).apply()
        context.getSystemService(NotificationManager::class.java)?.cancel(OFFER)
        evaluate(context, DockStatusReader.read(context))
    }

    fun mode(context: Context, status: DockStatus): String? {
        if (!phone(context)) return null
        return when {
            !builtIn && status.launchDisplayId != null -> UiMode.DESKTOP
            requestedMode != null -> requestedMode
            WorkspacePolicy.target(status, fold, widthDp) != null -> UiMode.DESKTOP
            else -> UiMode.MOBILE
        }
    }

    private var builtIn = false
    fun destination(context: Context): DockStatus {
        val status = DockStatusReader.read(context)
        return if (!builtIn) status else WorkspacePolicy.onDisplay(status, 0)
    }

    fun open(activity: Activity, touch: Boolean = false, here: Boolean = false) {
        builtIn = here
        val status = destination(activity)
        explicitDesktop(activity)
        requestedMode = if (touch) UiMode.MOBILE else UiMode.DESKTOP
        launch(activity, status)
    }

    private fun launch(activity: Activity, status: DockStatus) {
        if (LauncherActivity.bootstrapInProgressForMonitor()) return
        val live = ProotService.isDesktopRunning()
        val info = ActivityManager.MemoryInfo()
        if (!live) activity.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
        if (WorkspacePolicy.deferDesktop(live, ProotService.phoneRunning(), info.lowMemory, info.availMem, info.threshold)) {
            explicitDesktop(activity)
            Toast.makeText(activity, "Low memory. Free some RAM before opening Desktop.", Toast.LENGTH_LONG).show()
            return
        }
        val intent = Intent(activity, if (live) MainActivity::class.java else LauncherActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            val display = status.launchDisplayId
            activity.startActivity(intent, DisplayLaunch.options(display ?: 0))
            if (live) verify(activity, display ?: 0)
        } catch (e: RuntimeException) {
            refused(activity)
        }
    }

    fun evaluate(context: Context, status: DockStatus) {
        if (!phone(context)) return
        val current = foreground.get()
        if (current is TensorFoldActivity || current is WorkspaceTerminalActivity ||
            (current is MainActivity && current.display?.displayId == 0)) {
            widthDp = current.resources.configuration.screenWidthDp
        }
        val target = WorkspacePolicy.target(status, fold, widthDp)
        val canOpen = current != null && !current.isFinishing &&
            (current is TensorFoldActivity || current is WorkspaceTerminalActivity || current is MainActivity)
        val unlocked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (target == null || canOpen || !unlocked) notifications?.cancel(OFFER)
        val visibleDesktop = (current as? MainActivity)?.display?.displayId
        when (activation.decide(target, auto(context), canOpen, unlocked, visibleDesktop)) {
            DockActivation.Action.HIDE -> {
                requestedMode = null
                sequence++
                MainActivity.getInstance()?.moveTaskToBack(true)
            }
            DockActivation.Action.OPEN -> {
                requestedMode = null
                builtIn = false
                if (current !is MainActivity || current.display?.displayId != target) {
                    launch(checkNotNull(current), status)
                }
            }
            DockActivation.Action.OFFER -> {
                if (notifications?.areNotificationsEnabled() != true) return
                // The router re-reads the hardware on tap. A stale action cannot start X.
                val tap = PendingIntent.getActivity(context, OFFER, Intent(context, WorkspaceEntryActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE)
                val notification = NotificationCompat.Builder(context, PhoshdroidApp.CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_menu_manage)
                    .setContentTitle("Open Omarchy Desktop").setContentText("Dock connected")
                    .setContentIntent(tap).setAutoCancel(true).build()
                runCatching { notifications.notify(OFFER, notification) }
            }
            DockActivation.Action.KEEP -> Unit
        }
    }

    fun allowHandover(context: Context, status: DockStatus): Boolean {
        if (!phone(context)) return true
        val target = WorkspacePolicy.target(status, fold, widthDp)
        val unlocked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
        return activation.allowHandover(target, auto(context), unlocked)
    }

    fun refused(context: Context) {
        activation.manual(WorkspacePolicy.target(DockStatusReader.read(context), fold, widthDp))
        Toast.makeText(context, "Display unavailable. Use the menu to open on this screen.", Toast.LENGTH_LONG).show()
    }

    fun verify(context: Context, target: Int) {
        val ticket = ++sequence
        val app = context.applicationContext
        fun checkWindow(retries: Int) {
            if (ticket != sequence) return
            val x = MainActivity.getInstance()
            val surface = x?.lorieView
            if (x?.display?.displayId == target && surface != null && surface.width > 0 &&
                surface.height > 0 && surface.connected() && surface.hasLiveSurface()) {
                Log.i("OmdroidDock", "Connected display=$target surface=${surface.width}x${surface.height}")
                ProotService.displayChanged(target)
                if (phone(app)) {
                    val status = WorkspacePolicy.onDisplay(DockStatusReader.read(app), target)
                    (app as PhoshdroidApp).dockMonitor.applyLayout(status)
                }
            } else if (retries > 0) {
                handler.postDelayed({ checkWindow(retries - 1) }, 200)
            } else {
                Log.w("OmdroidDock", "Requested $target, actual ${x?.display?.displayId}")
                if (activation.isAutomatic && x?.display?.displayId != target) x?.moveTaskToBack(true)
                refused(app)
            }
        }
        handler.postDelayed({ checkWindow(30) }, 200)
    }

    fun explicitDesktop(context: Context) {
        activation.manual(WorkspacePolicy.target(DockStatusReader.read(context), fold, widthDp))
    }

    override fun onActivityResumed(activity: Activity) {
        foreground = WeakReference(activity)
        if (activity is TensorFoldActivity || activity is WorkspaceTerminalActivity || activity is MainActivity) {
            handler.postDelayed({
                if (foreground.get() === activity) evaluate(activity, DockStatusReader.read(activity))
            }, 420)
        }
    }
    override fun onActivityPaused(activity: Activity) {
        if (foreground.get() === activity) foreground.clear()
    }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
