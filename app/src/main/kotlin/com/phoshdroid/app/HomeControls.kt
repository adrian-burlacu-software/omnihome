package com.phoshdroid.app

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Commands, appearance overrides and Android pickers. All app targets resolve via the live catalog. */
@SuppressLint("SetTextI18n")
internal class HomeControls(private val host: HomeActivity) {
    private val settings = host.settings
    private val Int.dp get() = (this * host.resources.displayMetrics.density).roundToInt()
    private val resolver = host.contentResolver
    private var indexJob: Job? = null
    private var files = emptyList<HomeFile>()
    var pack: HomeIcons? = null
        private set
    private val actions = linkedMapOf(
        "Home settings" to { host.options() },
        "Grid and dock" to { gridOptions() },
        "Gestures and shortcuts" to { gestures() },
        "Android widgets" to { host.pickWidget() },
        "Android settings" to { host.startActivity(Intent(Settings.ACTION_SETTINGS)) },
        "Wi-Fi settings" to { host.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) },
        "Bluetooth settings" to { host.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
        "Choose search folder" to { chooseTree.launch(null) },
        "Layout backup" to { backup() },
    )
    private val commands get() = actions.keys.map { HomeItem("@command/$it", it, "Command") }

    private val chooseTree = host.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (tree != uri) forgetTree()
            settings.edit { putString("searchTree", uri.toString()) }
            indexFiles()
        }.onFailure { host.note("Could not keep read access to that folder.") }
    }
    private val tree get() = settings.getString("searchTree", null)?.let(Uri::parse)
    private fun forgetTree() {
        indexJob?.cancel()
        tree?.let { runCatching { resolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        settings.edit { remove("searchTree") }
        files = emptyList()
        host.filter()
    }

    fun indexFiles() {
        val uri = tree ?: return
        indexJob?.cancel()
        indexJob = host.lifecycleScope.launch {
            files = runCatching { withContext(Dispatchers.IO) { indexHomeFiles(resolver, uri) } }
                .getOrElse {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    host.note("Folder unavailable. Choose it again in Home settings.")
                    emptyList()
                }
            host.filter()
        }
    }

    fun results(query: String): List<HomeItem> {
        val words = query.trim().removePrefix(">").trim().split(Regex("\\s+"))
        val matches = commands.filter { item -> words.all { item.name.contains(it, true) } }
        if (query.trimStart().startsWith('>')) return matches
        val documents = files.withIndex().asSequence().filter { (_, file) -> words.all { file.title.contains(it, true) } }
            .take(32).map { (index, file) -> HomeItem("@file/$index", file.title, "File") }
        return matches + documents
    }

    fun run(item: HomeItem) {
        if (item.key.startsWith("@file/")) {
            val file = files.getOrNull(item.key.substringAfter('/').toInt()) ?: return
            if (file.title != item.name) return
            host.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, file.type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } else {
            host.closeDrawer()
            actions[item.name]?.invoke()
        }
    }

    private val export = host.registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) host.lifecycleScope.launch {
            runCatching {
                val values = settings.all
                withContext(Dispatchers.IO) {
                    val bytes = HomeBackup.encode(values)
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }
            }.onSuccess { host.note("Layout saved") }.onFailure { host.note("Could not write backup") }
        }
    }
    private val restore = host.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) host.lifecycleScope.launch {
            val layouts = HomeProfiles.read(settings.all)
            val values = runCatching {
                withContext(Dispatchers.IO) {
                    val data = checkNotNull(resolver.openInputStream(uri)).use { stream ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= HomeBackup.MAX_BYTES)
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    HomeBackup.decode(data, layouts)
                }
            }.getOrElse {
                host.note("Invalid backup or insufficient room for your widgets.")
                return@launch
            }
            host.confirm("Restore Home layout?", "Replace pages, folders, dock, gestures, aliases, hidden apps and icons. Keep this device’s Android widgets and appearance.") {
                if (HomeProfiles.read(settings.all) != layouts) {
                    host.note("Layout changed. Please choose the backup again.")
                } else {
                    settings.edit {
                        settings.all.keys.filter(HomeBackup::managed).forEach { remove(it) }
                        values.forEach { (key, value) ->
                            if (value is Boolean) putBoolean(key, value) else putString(key, value as String)
                        }
                        HomeProfiles.keys.forEach { putInt(HomeProfiles.page(it), 0) }
                    }
                    host.recreate()
                }
            }
        }
    }

    private fun backup() = host.menu("Layout backup", listOf(
        "Save layout to file" to { export.launch("omdroid-home.layout") },
        "Restore layout from file" to { restore.launch(arrayOf("*/*")) },
    ))

    fun options() {
        val granted = host.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(host, HomeBadges::class.java))
        val hidden = settings.all.filter { it.key.startsWith("hidden/") && it.value == true }.keys
        val entries = mutableListOf<Pair<String, () -> Unit>>()
        entries += "Grid, dock and fold layouts" to ::gridOptions
        entries += "Gestures and shortcuts" to ::gestures
        entries += "Icon pack" to ::packs
        entries += "Hidden apps  ·  ${hidden.size}" to {
            if (hidden.isEmpty()) host.note("Hold an app and choose Hide from drawer.")
            else host.menu("Show in drawer", hidden.map { preference ->
                val key = preference.removePrefix("hidden/")
                (item(key)?.name ?: key) to { settings.edit { remove(preference) }; host.filter() }
            })
        }
        entries += "Notification dots  ·  ${if (granted) "On" else "Off"}" to {
            host.confirm("Notification access", "Android grants access to notifications. Home uses package names for dots in memory. Enable or disable Omdroid Home in Android settings.") {
                host.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        entries += "Search files  ·  ${if (tree == null) "Off" else files.size}" to {
            val choices = mutableListOf<Pair<String, () -> Unit>>("Choose search folder" to { chooseTree.launch(null) })
            if (tree != null) {
                choices += "Refresh file names" to ::indexFiles
                choices += "Forget folder" to ::forgetTree
            }
            host.menu("File search", choices)
        }
        entries += "Layout backup" to ::backup
        host.menu("Launcher", entries)
    }

    fun gridOptions() {
        val state = host.layout ?: return
        val split = settings.getBoolean(HomeProfiles.SPLIT, false)
        val entries = mutableListOf<Pair<String, () -> Unit>>()
        fun change(w: Int, h: Int) {
            val next = state.regrid(w, h)
            if (next == null) host.note("That grid cannot fit your widgets and apps.")
            else { host.save(next); gridOptions() }
        }
        entries += "Columns  ·  ${state.columns}" to {
            host.menu("Columns", (3..8).map { n -> "$n columns" to { change(n, state.rows) } })
        }
        entries += "Rows  ·  ${state.rows}" to {
            host.menu("Rows", (4..8).map { n -> "$n rows" to { change(state.columns, n) } })
        }
        if (state.dock.isNotEmpty()) {
            entries += (if (state.dockVisible) "Hide dock" else "Show dock") to {
                host.save(state.copy(dockVisible = !state.dockVisible))
            }
            entries += "Edit dock" to {
                host.menu("Edit dock", state.dock.map { key -> (item(key)?.name ?: "Unavailable") to { dockOptions(key) } })
            }
        }
        if (state.dock.size < HomeLayout.MAX_DOCK) entries += "Add to dock" to { host.chooseApp("Move to dock", state.dock) {
            state.pinDock(it.key)?.let { next -> host.save(next) }
        } }
        entries += (if (split) "Use cover layout on both" else "Separate cover and wide layouts") to {
            settings.edit {
                if (!split && !settings.contains(HomeProfiles.WIDE)) {
                    putString(HomeProfiles.WIDE, state.encode())
                    putInt(HomeProfiles.page(HomeProfiles.WIDE), settings.getInt("currentPage", 0))
                }
                putBoolean(HomeProfiles.SPLIT, !split)
            }
            host.recreate()
        }
        host.menu(if (!split) "Shared layout" else if (host.wide) "Wide layout" else "Cover layout", entries)
    }

    private fun item(key: String) = host.items.firstOrNull { it.key == key }
    fun dockOptions(key: String) {
        val state = host.layout ?: return
        val index = state.dock.indexOf(key)
        if (index < 0) return
        val entries = mutableListOf<Pair<String, () -> Unit>>()
        fun move(to: Int) {
            val keys = state.dock.toMutableList()
            keys.add(to, keys.removeAt(index))
            host.save(state.copy(dock = keys))
        }
        if (index > 0) entries += "Move left" to { move(index - 1) }
        if (index < state.dock.lastIndex) entries += "Move right" to { move(index + 1) }
        entries += "Move to page" to { host.extract(key) }
        entries += "Remove from dock" to { host.save(state.remove(key)) }
        item(key)?.let { entries.addAll(host.launchActions(it)) }
        host.menu(item(key)?.name ?: "Unavailable", entries)
    }

    private val gestureActions = linkedMapOf(
        "none" to "Do nothing", "drawer" to "All apps", "search" to "Search", "options" to "Home settings",
        "add" to "Add to Home", "commands" to "Commands",
    )
    fun gesture(gesture: HomeGesture): String {
        val fallback = if (gesture == HomeGesture.UP && host.appearance.swipeSearch) "search" else gesture.defaultAction
        return settings.getString("gesture/${gesture.name}", null) ?: fallback
    }
    fun gestures() {
        val entries = HomeGesture.entries.map { gesture ->
            val id = gesture(gesture)
            val label = gestureActions[id] ?: item(id)?.name ?: "Unavailable"
            "${gesture.label}  ·  $label" to {
                fun select(action: String) {
                    settings.edit { putString("gesture/${gesture.name}", action) }
                    gestures()
                }
                host.menu(gesture.label, gestureActions.map { (key, name) -> name to { select(key) } } +
                    ("Open an app" to { host.chooseApp("Open an app") { select(it.key) } }))
            }
        }
        host.menu("Gestures", entries + ("Keyboard shortcuts" to {
            host.menu("Keyboard shortcuts", listOf(
                "Ctrl + K   ·   Search" to { host.perform("search") },
                "Ctrl + /   ·   Commands" to { host.perform("commands") },
                "Ctrl + ,   ·   Home settings" to host::options,
                "Ctrl + ← / →   ·   Change page" to { host.note("Use Ctrl with the left or right arrow") },
            ))
        }))
    }

    fun edit(item: HomeItem): List<Pair<String, () -> Unit>> = buildList {
        val key = item.key
        add("Rename" to {
            host.prompt("App name", item.name, "Leave blank to reset") { value ->
                settings.edit { if (value.isBlank()) remove("alias/$key") else putString("alias/$key", value) }
                host.reload(false)
            }
        })
        add("Change icon" to { overrideIcon(item) })
        val hidden = settings.getBoolean("hidden/$key", false)
        add((if (hidden) "Show in drawer" else "Hide from drawer") to {
            settings.edit { if (hidden) remove("hidden/$key") else putBoolean("hidden/$key", true) }
            host.filter()
            if (!hidden) host.note("Hidden from drawer and search. Home pins stay visible.")
        })
    }

    fun loadPack(): HomeIcons? = settings.getString("iconPack", null)?.let { HomeIcons.read(host, it) }
    fun updatePack(icons: HomeIcons?) { pack = icons }

    private fun packs() {
        host.lifecycleScope.launch {
            val available = withContext(Dispatchers.IO) { HomeIcons.available(host) }
            val choices = mutableListOf<Pair<String, () -> Unit>>()
            choices += "Original app icons" to {
                settings.edit { remove("iconPack") }
                host.reload(true)
            }
            for ((pkg, title) in available) choices += title to {
                host.lifecycleScope.launch {
                    val selected = withContext(Dispatchers.IO) { HomeIcons.read(host, pkg) }
                    if (selected == null) host.note("No supported appfilter in this pack.")
                    else {
                        settings.edit { putString("iconPack", pkg) }
                        host.reload(true)
                    }
                }
            }
            if (available.isEmpty()) host.note("No compatible ADW or Nova icon packs installed.")
            host.menu("Icon pack", choices)
        }
    }

    private fun overrideIcon(item: HomeItem) {
        fun set(name: String?) {
            settings.edit { putString("icon/${item.key}", name) }
            host.refreshTiles()
        }
        val entries = mutableListOf<Pair<String, () -> Unit>>("Use default icon" to { set(null) })
        for ((key, title) in glyphs) entries += title to { set("glyph.$key") }
        pack?.let { icons -> entries.add(1, "Choose from icon pack" to { chooseIcon(icons) { set(it) } }) }
        host.menu("Change icon", entries)
    }

    private fun chooseIcon(icons: HomeIcons, select: (String) -> Unit) {
        val box = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        val text = EditText(host).apply {
            homeField(host.palette)
            hint = "Filter icon names"
            isSingleLine = true
        }
        box.setPadding(16.dp, 0, 16.dp, 0)
        val grid = GridView(host).apply {
            numColumns = 4
            horizontalSpacing = 6.dp
            verticalSpacing = 6.dp
        }
        var shown = icons.names
        val previewPx = 60.dp.coerceAtLeast(96)
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup) =
                android.widget.FrameLayout(host).apply {
                    val name = getItem(position)
                    val preview = icons.tileIcon("", name, host.resources, previewPx)
                    contentDescription = name
                    layoutParams = android.widget.AbsListView.LayoutParams(-1, 66.dp)
                    addView(ImageView(host).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        if (preview?.fullBleed == true) {
                            setPadding(0, 0, 0, 0)
                            setImageDrawable(preview.drawable)
                        } else {
                            background = host.homeGlass(host.palette, HomeGlassTier.TILE)
                            setPadding(6.dp, 6.dp, 6.dp, 6.dp)
                            setImageDrawable(preview?.drawable)
                        }
                    }, android.widget.FrameLayout.LayoutParams(60.dp, 60.dp, Gravity.CENTER))
                }
        }
        grid.adapter = adapter
        text.doAfterTextChanged { query ->
            shown = icons.names.filter { it.contains(query.toString(), true) }
            adapter.notifyDataSetChanged()
        }
        box.addView(text)
        box.addView(grid, -1, 360.dp)
        val dialog = AlertDialog.Builder(host).setView(box).setNegativeButton("Cancel", null)
            .showHome("Change icon", host.palette)
        grid.setOnItemClickListener { _, _, i, _ -> select(shown[i]); dialog.dismiss() }
        host.dialog = dialog
    }

    companion object {
        val glyphs = mapOf("desktop" to "Monitor", "terminal" to "Terminal", "agent" to "Agent",
            "games" to "Controller", "app_play" to "Play")
    }
}
