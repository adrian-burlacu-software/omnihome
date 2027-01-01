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
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.phoshdroid.app.launch.DisplayLaunch
import com.phoshdroid.app.launch.DockState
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
        WorkspaceRouting.desktop(this)
        finish()
    }
}

/** Runs on the main thread. A target is consumed once per physical attachment.
 * Visibility and keyguard checks apply to starts and moves, never to hiding. */
internal object WorkspaceRouting : Application.ActivityLifecycleCallbacks {
    private val handler = Handler(Looper.getMainLooper())
    private var foreground = WeakReference<Activity>(null)
    fun linkSource(runtime: String, windowId: String?): Activity? {
        val activity = foreground.get() ?: return null
        if (!activity.hasWindowFocus() || activity.isFinishing || activity.isDestroyed ||
            activity.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return null
        return when {
            runtime == "omarchy-runtime" && activity is MainActivity -> activity
            runtime == "omdroid-terminal" && activity is WorkspaceTerminalActivity -> activity
            windowId != null && activity is HomeWindowActivity &&
                HomeWindowTasks.live.taskFor(windowId) == activity.taskId -> activity
            else -> null
        }
    }

    private val activation = DockActivation()
    private const val OFFER = 81
    const val GAMES = "com.phoshdroid.app.GAMES"

    const val HOME_TICKET = "com.phoshdroid.app.HOME_TICKET"

    fun playInDesktop(activity: Activity, appId: String, label: String) {
        val game = DirectGame(appId, label, GameGraphics.read(activity, appId))
        startSelection(activity, HomeLibrary.request(game))
    }

    fun desktopApp(activity: Activity, id: String) = startSelection(activity, HomeLibrary.request(id))

    fun startSession(activity: Activity, session: HomeLibrary.Session) =
        startSelection(activity, HomeLibrary.request(session))

    private fun startSelection(activity: Activity, ticket: String) {
        builtIn = false
        requestedMode = null
        activity.startActivity(Intent(activity, LauncherActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .putExtra(HOME_TICKET, ticket)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun desktop(activity: Activity, games: Boolean = false) {
        builtIn = false
        requestedMode = null
        activity.startActivity(Intent(activity, LauncherActivity::class.java)
            .setAction(if (games) GAMES else Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private var requestedMode: String? = null
    private var sequence = 0
    private var widthDp = 0
    fun phone(context: Context) = WorkspacePolicy.phoneLayout(
        DockStatusReader.foldable(context),
        context.applicationContext.resources.configuration.smallestScreenWidthDp,
    )

    private fun target(context: Context, status: DockStatus) =
        WorkspacePolicy.target(status, DockStatusReader.foldable(context), widthDp)

    private fun prefs(context: Context) = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    fun auto(context: Context) = prefs(context).getBoolean("auto", true)
    fun setAuto(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("auto", value).apply()
        context.getSystemService(NotificationManager::class.java)?.cancel(OFFER)
        evaluate(context, DockStatusReader.read(context))
    }

    fun mode(context: Context, status: DockStatus): String? {
        if (!phone(context)) return requestedMode
        return when {
            !builtIn && status.launchDisplayId != null -> UiMode.DESKTOP
            requestedMode != null -> requestedMode
            target(context, status) != null -> UiMode.DESKTOP
            else -> UiMode.MOBILE
        }
    }

    fun clearRequestedMode() {
        requestedMode = null
    }

    /** One-shot override for the current "here" launch; cleared once handover begins. */
    private var builtIn = false
    fun destination(context: Context): DockStatus {
        val status = DockStatusReader.read(context)
        return if (!builtIn) status else WorkspacePolicy.onDisplay(status, DockState.DEFAULT_DISPLAY)
    }

    fun onHandoverStarted() {
        builtIn = false
    }

    private fun isWorkspaceSurface(activity: Activity): Boolean =
        activity is HomeActivity || activity is TensorFoldActivity ||
            activity is WorkspaceTerminalActivity || activity is MainActivity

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
            builtIn = false
            explicitDesktop(activity)
            Toast.makeText(activity, "Low memory. Free some RAM before opening Desktop.", Toast.LENGTH_LONG).show()
            return
        }
        val intent = Intent(activity, if (live) MainActivity::class.java else LauncherActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            val display = status.launchDisplayId
            activity.startActivity(intent, DisplayLaunch.options(display ?: 0))
            if (live) {
                builtIn = false
                verify(activity, display ?: 0)
            }
        } catch (e: RuntimeException) {
            builtIn = false
            refused(activity)
        }
    }

    fun evaluate(context: Context, status: DockStatus) {
        if (!phone(context)) return
        val current = foreground.get()
        if (current != null && isWorkspaceSurface(current) &&
            (current.display?.displayId ?: DockState.DEFAULT_DISPLAY) == DockState.DEFAULT_DISPLAY) {
            widthDp = current.resources.configuration.screenWidthDp
        }
        val target = target(context, status)
        val canOpen = current != null && !current.isFinishing && !current.isDestroyed &&
            isWorkspaceSurface(current)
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
        val target = target(context, status)
        val unlocked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
        return activation.allowHandover(target, auto(context), unlocked)
    }

    fun refused(context: Context) {
        activation.manual(target(context, DockStatusReader.read(context)))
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
                val status = WorkspacePolicy.onDisplay(DockStatusReader.read(app), target)
                (app as? PhoshdroidApp)?.dockMonitor?.applyLayout(status, updateScale = true)
            } else if (retries > 0) {
                handler.postDelayed({ checkWindow(retries - 1) }, 200)
            } else {
                val actual = x?.display?.displayId ?: DockState.DEFAULT_DISPLAY
                Log.w("OmdroidDock", "Requested $target, actual $actual")
                if (activation.isAutomatic && actual != target) x?.moveTaskToBack(true)
                val fallback = WorkspacePolicy.onDisplay(DockStatusReader.read(app), actual)
                (app as? PhoshdroidApp)?.dockMonitor?.applyLayout(fallback, updateScale = true)
                refused(app)
            }
        }
        handler.postDelayed({ checkWindow(30) }, 200)
    }

    fun explicitDesktop(context: Context) {
        activation.manual(target(context, DockStatusReader.read(context)))
    }

    override fun onActivityResumed(activity: Activity) {
        foreground = WeakReference(activity)
        if (activity is MainActivity) DirectPlay.resume(activity)
        if (isWorkspaceSurface(activity)) {
            handler.postDelayed({
                if (foreground.get() === activity) evaluate(activity, DockStatusReader.read(activity))
            }, 420)
        }
    }
    override fun onActivityPaused(activity: Activity) {
        if (activity is MainActivity) DirectPlay.pause(activity)
        if (foreground.get() === activity) foreground.clear()
    }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityPostCreated(activity: Activity, state: Bundle?) {
        if (activity is MainActivity) DesktopController.install(activity)
    }
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
