package com.phoshdroid.app

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.ChipGroup
import com.phoshdroid.app.home.AppSource
import com.phoshdroid.app.home.DesktopEntry
import com.phoshdroid.app.home.GuestAppAction
import com.phoshdroid.app.home.GuestLaunchInbox
import com.phoshdroid.app.home.HomeApp
import com.phoshdroid.app.home.HomeAppList
import com.phoshdroid.app.home.HomeFilter
import com.phoshdroid.app.home.LinuxAppCatalog
import com.phoshdroid.app.launch.GuestRuntimeAccess
import com.phoshdroid.app.proot.ProotService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.max

/**
 * Omnihome's Android home screen (category HOME): one grid for the phone's Android apps and the
 * Omarchy guest's Linux apps.
 *
 * Android apps start through [LauncherApps], work profile included. A Linux app is queued in the
 * guest's launch inbox ([GuestLaunchInbox]) and the desktop is brought up through
 * [LauncherActivity], which starts the session when none is running; the guest starts the app as
 * soon as its Hyprland is up. Long-press manages either kind: favorites, hiding, app info and
 * uninstall for Android, package removal (confirmed in a guest terminal) for Linux.
 */
class HomeActivity : AppCompatActivity() {
    private class Entry(
        val app: HomeApp,
        val icon: Drawable,
        val android: LauncherActivityInfo? = null,
        val linux: DesktopEntry? = null,
    )

    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val launcherApps by lazy { getSystemService(LauncherApps::class.java) }
    private var entries: Map<String, Entry> = emptyMap()
    private var linuxCount = 0
    private var filter = HomeFilter.ALL
    private var query = ""
    private var showHidden = false
    private var loadJob: Job? = null
    private val adapter = Adapter()

    private val packageCallback =
        object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String, user: UserHandle) = reload()

            override fun onPackageAdded(packageName: String, user: UserHandle) = reload()

            override fun onPackageChanged(packageName: String, user: UserHandle) = reload()

            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload()

            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_home)
        val root = findViewById<View>(R.id.home_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left + dp(12), bars.top, bars.right + dp(12), bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        val grid = findViewById<RecyclerView>(R.id.home_apps)
        val columns = max(4, (resources.configuration.screenWidthDp / 88))
        grid.layoutManager = GridLayoutManager(this, columns)
        grid.adapter = adapter

        findViewById<View>(R.id.desktop_card).setOnClickListener { openDesktop() }
        findViewById<View>(R.id.home_menu).setOnClickListener { showHomeMenu(it) }
        findViewById<TextView>(R.id.home_search).doAfterTextChanged {
            query = it?.toString().orEmpty()
            render()
        }
        findViewById<ChipGroup>(R.id.home_filter).setOnCheckedStateChangeListener { _, ids ->
            filter =
                when (ids.firstOrNull()) {
                    R.id.filter_favorites -> HomeFilter.FAVORITES
                    R.id.filter_android -> HomeFilter.ANDROID
                    R.id.filter_linux -> HomeFilter.LINUX
                    else -> HomeFilter.ALL
                }
            render()
        }
        // This is the home screen: Back has nowhere to go.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    findViewById<TextView>(R.id.home_search).text = null
                    grid.scrollToPosition(0)
                }
            },
        )
        launcherApps.registerCallback(packageCallback)
    }

    override fun onResume() {
        super.onResume()
        // Linux apps can change from inside the guest at any time; re-read them on every return.
        reload()
    }

    override fun onDestroy() {
        launcherApps.unregisterCallback(packageCallback)
        super.onDestroy()
    }

    // ---- loading --------------------------------------------------------------------------------

    private fun guestRoot(): File? =
        runCatching { GuestRuntimeAccess.selectedRoot(this) }
            .getOrNull()
            ?.takeIf { File(it, ".extraction_complete").isFile }

    private fun reload() {
        loadJob?.cancel()
        loadJob =
            lifecycleScope.launch {
                val (loaded, linux) = withContext(Dispatchers.IO) { loadAll() }
                entries = loaded
                linuxCount = linux
                render()
            }
    }

    private fun loadAll(): Pair<Map<String, Entry>, Int> {
        val out = LinkedHashMap<String, Entry>()
        val users = getSystemService(UserManager::class.java)
        val iconSize = dp(52)
        for (user in launcherApps.profiles) {
            val serial = users.getSerialNumberForUser(user)
            for (info in launcherApps.getActivityList(null, user)) {
                val component = info.componentName
                if (component.packageName == packageName && component.className == HomeActivity::class.java.name) continue
                val key = HomeApp.androidKey(component.packageName, component.className, serial)
                val label = info.label?.toString().orEmpty().ifEmpty { component.packageName }
                val icon = runCatching { info.getBadgedIcon(resources.displayMetrics.densityDpi) }.getOrNull() ?: letterIcon(label, iconSize)
                out[key] = Entry(HomeApp(key, label, AppSource.ANDROID, listOf(component.packageName)), icon, android = info)
            }
        }
        var linux = 0
        val root = guestRoot()
        if (root != null) {
            val catalog = LinuxAppCatalog(root)
            for (desktop in runCatching { catalog.load(Locale.getDefault().toLanguageTag()) }.getOrDefault(emptyList())) {
                if (!GuestLaunchInbox.isValidId(desktop.id)) continue
                val key = HomeApp.linuxKey(desktop.id)
                val icon =
                    catalog.iconFile(desktop.icon)?.let { decodeIcon(it, iconSize) }
                        ?: letterIcon(desktop.name, iconSize)
                val terms = listOfNotNull(desktop.comment) + desktop.keywords + desktop.categories + desktop.id
                out[key] = Entry(HomeApp(key, desktop.name, AppSource.LINUX, terms), icon, linux = desktop)
                linux++
            }
        }
        return out to linux
    }

    private fun decodeIcon(
        file: File,
        size: Int,
    ): Drawable? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= size) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        return BitmapDrawable(resources, bitmap)
    }

    /** A round tile with the app's initial, for apps without a raster icon (SVG-only themes). */
    private fun letterIcon(
        label: String,
        size: Int,
    ): Drawable {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (label.hashCode() and 0x7fffffff) % 360
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.45f, 0.55f)) }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = android.graphics.Color.WHITE
        paint.textSize = size * 0.45f
        paint.textAlign = Paint.Align.CENTER
        val letter = label.trim().take(1).uppercase().ifEmpty { "?" }
        val box = Rect()
        paint.getTextBounds(letter, 0, letter.length, box)
        canvas.drawText(letter, size / 2f, size / 2f + box.height() / 2f, paint)
        return BitmapDrawable(resources, bitmap)
    }

    // ---- rendering ------------------------------------------------------------------------------

    private fun favorites(): Set<String> = prefs.getStringSet(KEY_FAVORITES, emptySet()).orEmpty()

    private fun hidden(): Set<String> = prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty()

    private fun render() {
        val visible =
            HomeAppList.visible(entries.values.map { it.app }, filter, query, favorites(), hidden(), showHidden)
        adapter.submit(visible.mapNotNull { entries[it.key] })
        val status = findViewById<TextView>(R.id.desktop_status)
        status.text =
            when {
                ProotService.hasLiveProcesses() -> getString(R.string.home_desktop_running)
                guestRoot() == null -> getString(R.string.home_desktop_not_installed)
                else -> getString(R.string.home_desktop_stopped, linuxCount)
            }
    }

    // ---- actions --------------------------------------------------------------------------------

    private fun openDesktop() {
        startActivity(Intent(this, LauncherActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun launch(
        entry: Entry,
        from: View,
    ) {
        val bounds = Rect().also { from.getGlobalVisibleRect(it) }
        entry.android?.let { info ->
            try {
                launcherApps.startMainActivity(info.componentName, info.user, bounds, null)
            } catch (e: Exception) {
                Toast.makeText(this, getString(R.string.home_launch_failed, entry.app.label), Toast.LENGTH_SHORT).show()
            }
            return
        }
        val desktop = entry.linux ?: return
        try {
            GuestLaunchInbox.send(File(filesDir, "usr"), GuestAppAction.LAUNCH, desktop.id)
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.home_launch_failed, entry.app.label), Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, getString(R.string.home_opening_linux, entry.app.label), Toast.LENGTH_SHORT).show()
        openDesktop()
    }

    private fun toggle(
        key: String,
        set: String,
    ) {
        val current = prefs.getStringSet(set, emptySet()).orEmpty().toMutableSet()
        if (!current.add(key)) current.remove(key)
        prefs.edit().putStringSet(set, current).apply()
        render()
    }

    private fun showAppMenu(
        entry: Entry,
        anchor: View,
    ) {
        val key = entry.app.key
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, if (key in favorites()) R.string.home_action_unfavorite else R.string.home_action_favorite)
        menu.menu.add(0, 2, 1, if (key in hidden()) R.string.home_action_unhide else R.string.home_action_hide)
        if (entry.android != null) {
            menu.menu.add(0, 3, 2, R.string.home_action_app_info)
            menu.menu.add(0, 4, 3, R.string.home_action_uninstall)
        } else {
            menu.menu.add(0, 5, 2, R.string.home_action_remove_linux)
        }
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> toggle(key, KEY_FAVORITES)
                2 -> toggle(key, KEY_HIDDEN)
                3 -> entry.android?.let { launcherApps.startAppDetailsActivity(it.componentName, it.user, null, null) }
                4 ->
                    entry.android?.let {
                        // Work-profile apps are managed in their own profile's settings.
                        if (it.user == Process.myUserHandle()) {
                            startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${it.componentName.packageName}")))
                        } else {
                            launcherApps.startAppDetailsActivity(it.componentName, it.user, null, null)
                        }
                    }
                5 ->
                    entry.linux?.let {
                        GuestLaunchInbox.send(File(filesDir, "usr"), GuestAppAction.REMOVE, it.id)
                        Toast.makeText(this, getString(R.string.home_remove_linux_note, entry.app.label), Toast.LENGTH_LONG).show()
                        openDesktop()
                    }
            }
            true
        }
        menu.show()
    }

    private fun showHomeMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, if (showHidden) R.string.home_menu_hide_hidden else R.string.home_menu_show_hidden)
        menu.menu.add(0, 2, 1, R.string.home_menu_settings)
        menu.menu.add(0, 3, 2, R.string.home_menu_android_settings)
        menu.menu.add(0, 5, 4, R.string.home_menu_check_updates)
        val roles = getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_HOME) && !roles.isRoleHeld(RoleManager.ROLE_HOME)) {
            menu.menu.add(0, 4, 3, R.string.home_menu_default_home)
        }
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    showHidden = !showHidden
                    render()
                }
                2 ->
                    startActivity(
                        Intent(this, LauncherActivity::class.java)
                            .setAction(LauncherActivity.ACTION_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                3 -> startActivity(Intent(Settings.ACTION_SETTINGS))
                5 -> checkForUpdates()
                4 ->
                    try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), 0)
                    } catch (_: ActivityNotFoundException) {
                        startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                    }
            }
            true
        }
        menu.show()
    }

    /** The same updater `omarchy update` drives, for when no desktop session is running. */
    private fun checkForUpdates() {
        val updater =
            com.phoshdroid.app.update.AppUpdater(applicationContext) { _, message ->
                runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
            }
        lifecycleScope.launch(Dispatchers.IO) {
            if (updater.check()) updater.install()
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    // ---- grid -----------------------------------------------------------------------------------

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        private var items: List<Entry> = emptyList()

        fun submit(next: List<Entry>) {
            items = next
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ) = Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_home_app, parent, false))

        override fun onBindViewHolder(
            holder: Holder,
            position: Int,
        ) {
            val entry = items[position]
            holder.label.text = entry.app.label
            holder.icon.setImageDrawable(entry.icon)
            holder.icon.alpha = if (entry.app.key in hidden()) 0.4f else 1f
            holder.badge.visibility = if (entry.app.source == AppSource.LINUX) View.VISIBLE else View.GONE
            holder.itemView.contentDescription =
                if (entry.app.source == AppSource.LINUX) "${entry.app.label}, Linux" else entry.app.label
            holder.itemView.setOnClickListener { launch(entry, it) }
            holder.itemView.setOnLongClickListener {
                showAppMenu(entry, it)
                true
            }
        }
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.app_icon)
        val label: TextView = view.findViewById(R.id.app_label)
        val badge: TextView = view.findViewById(R.id.app_badge)
    }

    companion object {
        private const val PREFS = "omnihome_home"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_HIDDEN = "hidden"
    }
}
