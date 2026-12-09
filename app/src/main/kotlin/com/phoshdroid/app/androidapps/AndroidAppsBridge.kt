package com.phoshdroid.app.androidapps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import com.phoshdroid.app.OmnihomeSettingsActivity
import com.phoshdroid.app.launch.DisplayLaunch
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors

/**
 * Puts the phone's Android apps into Omarchy's app launcher and opens them when the guest asks
 * (see [AndroidAppIndex] for the protocol). Runs for the length of a desktop session.
 *
 * Two entries are always exported, whatever the app list says, so the desktop can never become a
 * dead end: Android's own Settings, and Omnihome's settings (GPU, desktop options).
 */
class AndroidAppsBridge(
    private val context: Context,
    private val prefixDir: File,
    private val rootfs: File,
    private val displayId: Int?,
) {
    private sealed interface Target {
        data class App(val component: ComponentName, val user: UserHandle) : Target

        data class Fixed(val intent: Intent) : Target
    }

    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val userManager = context.getSystemService(UserManager::class.java)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "omnihome-android-apps").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private var observer: FileObserver? = null

    @Volatile private var targets: Map<String, Target> = emptyMap()

    private val callback =
        object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String?, user: UserHandle?) = refresh()

            override fun onPackageAdded(packageName: String?, user: UserHandle?) = refresh()

            override fun onPackageChanged(packageName: String?, user: UserHandle?) = refresh()

            override fun onPackagesAvailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = refresh()

            override fun onPackagesUnavailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = refresh()
        }

    fun start() {
        runCatching { launcherApps.registerCallback(callback, main) }
            .onFailure { Log.w(TAG, "no package callbacks; the list refreshes per session", it) }
        val dir = File(prefixDir, AndroidAppIndex.MAILBOX).apply { mkdirs() }
        val watcher =
            object : FileObserver(dir, MOVED_TO or CLOSE_WRITE) {
                override fun onEvent(event: Int, path: String?) {
                    if (path?.endsWith(AndroidAppIndex.SUFFIX) == true) worker.execute { drain() }
                }
            }
        try {
            watcher.startWatching()
            observer = watcher
        } catch (e: Exception) {
            Log.w(TAG, "could not watch the android-open mailbox", e)
        }
        refresh()
        worker.execute { drain() }
    }

    fun stop() {
        runCatching { launcherApps.unregisterCallback(callback) }
        observer?.stopWatching()
        observer = null
        worker.shutdown()
    }

    private fun refresh() {
        if (!worker.isShutdown) worker.execute { runCatching { export() }.onFailure { Log.w(TAG, "export failed", it) } }
    }

    // ---- export -----------------------------------------------------------------------------------

    private fun export() {
        val appsDir = guestDir(AndroidAppIndex.APPLICATIONS) ?: return
        val iconsDir = guestDir(AndroidAppIndex.ICONS) ?: return
        val next = LinkedHashMap<String, Target>()
        val density = context.resources.displayMetrics.densityDpi

        // The fixed entries first: they must exist even if listing apps fails below.
        fixedEntries().forEach { (app, intent, icon) ->
            val id = AndroidAppIndex.id(app)
            next[id] = Target.Fixed(intent)
            writeEntry(appsDir, iconsDir, app, id, icon)
        }

        runCatching {
            val mainUser = Process.myUserHandle()
            for (user in launcherApps.profiles) {
                val serial = userManager.getSerialNumberForUser(user)
                for (info in launcherApps.getActivityList(null, user)) {
                    val component = info.componentName
                    if (component.packageName == context.packageName) continue
                    val app =
                        AndroidApp(component.packageName, component.className, info.label.toString(), serial, user == mainUser)
                    val id = AndroidAppIndex.id(app)
                    if (id in next) continue
                    next[id] = Target.App(component, user)
                    writeEntry(appsDir, iconsDir, app, id, runCatching { info.getBadgedIcon(density) }.getOrNull())
                }
            }
        }.onFailure { Log.w(TAG, "could not list Android apps", it) }

        // Remove what we wrote before for apps that are gone (only our own prefixed files).
        appsDir.listFiles()?.forEach { file ->
            val id = AndroidAppIndex.idOfEntryFile(file.name) ?: return@forEach
            if (id !in next) file.delete()
        }
        iconsDir.listFiles()?.forEach { file ->
            if (file.name.removeSuffix(".png") !in next) file.delete()
        }
        targets = next
        Log.i(TAG, "exported ${next.size} Android apps to Omarchy")
    }

    private fun fixedEntries(): List<Triple<AndroidApp, Intent, Drawable?>> {
        val pm = context.packageManager
        val settings = Intent(Settings.ACTION_SETTINGS)
        val settingsIcon = runCatching { pm.getActivityIcon(settings) }.getOrNull()
        val own = Intent(context, OmnihomeSettingsActivity::class.java)
        val ownIcon = runCatching { pm.getApplicationIcon(context.packageName) }.getOrNull()
        return listOf(
            Triple(AndroidApp("android.settings", "settings", "Android Settings", 0, true), settings, settingsIcon),
            Triple(AndroidApp("omnihome.settings", "settings", "Omnihome Settings", 0, true), own, ownIcon),
        )
    }

    private fun writeEntry(
        appsDir: File,
        iconsDir: File,
        app: AndroidApp,
        id: String,
        icon: Drawable?,
    ) {
        val png = icon?.let { runCatching { png(it) }.getOrNull() }
        if (png != null) writeIfChanged(File(iconsDir, "$id.png"), png)
        writeIfChanged(
            File(appsDir, AndroidAppIndex.entryFileName(id)),
            AndroidAppIndex.desktopEntry(app, id, hasIcon = png != null).toByteArray(),
        )
    }

    private fun png(drawable: Drawable): ByteArray {
        val size = ICON_PX
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        // The Android badge: a green dot with a dark ring, bottom right, so an Android app is
        // recognisable at a glance among the Linux icons.
        val radius = size * 0.16f
        val cx = size - radius - size * 0.02f
        val cy = size - radius - size * 0.02f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = BADGE_RING
        canvas.drawCircle(cx, cy, radius, paint)
        paint.color = BADGE_GREEN
        canvas.drawCircle(cx, cy, radius * 0.72f, paint)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    /** Temp file plus rename: a link the guest put at the target is replaced, never followed. */
    private fun writeIfChanged(file: File, bytes: ByteArray) {
        if (!Files.isSymbolicLink(file.toPath()) && file.isFile && runCatching { file.readBytes() }.getOrNull()?.contentEquals(bytes) == true) {
            return
        }
        val temp = File(file.parentFile, ".${file.name}.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) temp.delete()
    }

    /** The guest owns this tree: refuse a path any of whose directories is a link. */
    private fun guestDir(relative: String): File? {
        var dir = rootfs
        for (part in relative.split('/')) {
            dir = File(dir, part)
            if (Files.isSymbolicLink(dir.toPath())) {
                Log.w(TAG, "refusing linked guest directory $dir")
                return null
            }
            if (!dir.isDirectory && !dir.mkdir()) return null
        }
        return dir
    }

    // ---- open -------------------------------------------------------------------------------------

    private fun drain() {
        val dir = File(prefixDir, AndroidAppIndex.MAILBOX)
        if (Files.isSymbolicLink(dir.toPath())) return
        val now = System.currentTimeMillis() / 1000
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(AndroidAppIndex.SUFFIX) }?.sortedBy { it.name } ?: return
        for (file in files) {
            val text = runCatching { file.readText().take(256) }.getOrNull()
            file.delete()
            val id = AndroidAppIndex.parseRequest(text, now) ?: continue
            val target = targets[id]
            if (target == null) {
                Log.w(TAG, "open request for unknown app $id")
                continue
            }
            main.post { open(id, target) }
        }
    }

    private fun open(id: String, target: Target) {
        try {
            when (target) {
                is Target.Fixed ->
                    DisplayLaunch.start(context, Intent(target.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), displayId)
                is Target.App -> {
                    val options = displayId?.let { runCatching { DisplayLaunch.options(it) }.getOrNull() }
                    try {
                        launcherApps.startMainActivity(target.component, target.user, null, options)
                    } catch (e: RuntimeException) {
                        if (options == null) throw e
                        launcherApps.startMainActivity(target.component, target.user, null, null)
                    }
                }
            }
            Log.i(TAG, "opened $id")
        } catch (e: Exception) {
            Log.w(TAG, "could not open $id", e)
        }
    }

    private companion object {
        const val TAG = "OmnihomeAndroidApps"
        const val ICON_PX = 192
        const val BADGE_GREEN = 0xFF3DDC84.toInt() // Android's green
        const val BADGE_RING = 0xFF1A1B26.toInt()
    }
}
