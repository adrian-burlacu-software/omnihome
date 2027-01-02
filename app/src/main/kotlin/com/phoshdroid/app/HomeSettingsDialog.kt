package com.phoshdroid.app

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.WallpaperManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.phoshdroid.app.launch.DeviceHardware
import com.phoshdroid.app.launch.DockStatusReader
import com.phoshdroid.app.launch.DockSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** A local draft keeps wallpaper, palette and layout changes together until Apply. */
@SuppressLint("SetTextI18n")
internal class HomeSettingsDialog(
    private val host: AppCompatActivity,
    original: HomeAppearance,
    private val saved: Bundle?,
    private val pickCustomPhoto: () -> Unit,
    private val applySettings: (HomeAppearance, Boolean, WebLinkSettings, CustomPhotoAction) -> Unit,
    private val shortcuts: List<Pair<String, () -> Unit>>,
) : Dialog(host) {
    private val Int.dp get() = (this * context.resources.displayMetrics.density).roundToInt()
    private val wide get() = context.resources.configuration.screenWidthDp >= 600
    @Suppress("DEPRECATION")
    private var draft = saved?.let { state ->
        HomeAppearance.read(state.keySet().associateWith { state.get(it) })
    } ?: original
    private var lastOmarchyPaper = saved?.getString("lastOmarchyPaper")
        ?.takeIf { path -> HomeAppearance.papers.any { it.first == path } }
        ?: original.wallpaper.takeIf { it != HomeAppearance.CUSTOM_PHOTO }
        ?: original.theme.wallpaper
    private var draftPhotoStaged = saved?.getBoolean("draftPhotoStaged") ?: false
    private var removeCommittedPhoto = saved?.getBoolean("removeCommittedPhoto") ?: false
    private val systemNight = host.resources.configuration.isNightModeActive
    private val day get() = draft.isDay(systemNight)
    private val theme get() = draft.palette(systemNight)
    private val hasCustomPhoto: Boolean
        get() = HomeWallpapers.previewFile(host, preferDraft = draftPhotoStaged, ignoreCommitted = removeCommittedPhoto) != null
    private val activeWallpaperTab: Int
        get() = when {
            draft.systemWallpaper -> 2
            draft.wallpaper == HomeAppearance.CUSTOM_PHOTO -> 1
            else -> 0
        }
    private var resetPins = saved?.getBoolean("resetPins") ?: false
    private val initialAutoDock = WorkspaceRouting.auto(host)
    private var autoDock = saved?.getBoolean("autoDock") ?: initialAutoDock
    private var links = WebLinkSettings(
        saved?.getBoolean("toAndroid") ?: WebLinkSettings.sending(host),
        saved?.getBoolean("toOmarchy") ?: WebLinkSettings.receiving(host),
    )
    private val scroll = ScrollView(context)
    private val content = column()
    private val updates = mutableListOf<() -> Unit>()
    private val previews = mutableMapOf<String, MutableList<ImageView>>()
    private var customPhotoPreview: ImageView? = null
    private var decode: Job? = null
    private var photoDecode: Job? = null

    fun draftState() = bundleOf(*draft.values().map { it.toPair() }.toTypedArray()).apply {
        putString("lastOmarchyPaper", lastOmarchyPaper)
        putBoolean("draftPhotoStaged", draftPhotoStaged)
        putBoolean("removeCommittedPhoto", removeCommittedPhoto)
        putBoolean("resetPins", resetPins)
        putBoolean("autoDock", autoDock)
        putBoolean("toAndroid", links.toAndroid)
        putBoolean("toOmarchy", links.toOmarchy)
        putInt("scroll", scroll.scrollY)
    }

    fun onCustomPhotoImported() {
        draftPhotoStaged = true
        removeCommittedPhoto = false
        draft = draft.copy(systemWallpaper = false, wallpaper = HomeAppearance.CUSTOM_PHOTO)
        loadCustomPhotoPreview()
        updates.forEach { it() }
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun share(height: Int = -2) = LayoutParams(0, height, 1f)
    private fun text(value: String, size: Float) = TextView(context).apply {
        text = value
        textSize = size
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        updates += { setTextColor(theme.foreground) }
    }

    private fun View.button(name: String, focusBorder: Boolean = false, action: () -> Unit) {
        contentDescription = name
        isFocusable = true
        isClickable = true
        if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        val ripple = context.homeRipple(theme.selection)
        val focusFrame = if (focusBorder) HomeFocusFrameDrawable(context.resources.displayMetrics.density, theme.accent) else null
        foreground = if (focusFrame != null) android.graphics.drawable.LayerDrawable(arrayOf(ripple, focusFrame)) else ripple
        updates += {
            ripple.setColor(ColorStateList.valueOf(theme.selection))
            focusFrame?.setEdgeColor(theme.accent)
        }
        setOnClickListener { action(); updates.forEach { it() } }
    }

    private fun section(name: String) {
        content.addView(text(name, 13f).apply {
            typeface = context.resources.getFont(R.font.jetbrains_mono_bold)
            gravity = Gravity.START
            setPadding(0, 20.dp, 0, 10.dp)
            isAccessibilityHeading = true
            updates += { setTextColor(theme.accent) }
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setOnCancelListener { HomeWallpapers.clearDraft(host) }
        val hostBackdrop = if (HomeGlass.dialogLiveBlurEnabled(context)) null else host.findDialogBackdrop()
        val root = column().apply {
            setPadding(16.dp, 12.dp, 16.dp, 12.dp)
            updates += { window?.applyDialogGlass(context, theme, hostBackdrop) }
        }
        val header = row()
        header.addView(ImageView(context).apply {
            setImageResource(R.drawable.home_close)
            scaleType = ImageView.ScaleType.CENTER
            updates += { setColorFilter(theme.foreground) }
            button("Cancel changes", focusBorder = true) { cancel() }
        }, 48.dp, 48.dp)
        header.addView(text("Home settings", if (wide) 21f else 16f).apply {
            typeface = resources.getFont(R.font.jetbrains_mono_bold)
            isAccessibilityHeading = true
            gravity = Gravity.START
        }, share())
        header.addView(text("Apply", 14f).apply {
            typeface = resources.getFont(R.font.jetbrains_mono_bold)
            button("Apply") {
                if (draft.isCustomPhoto && !hasCustomPhoto) {
                    Toast.makeText(host, "Choose a photo first", Toast.LENGTH_SHORT).show()
                    return@button
                }
                val photoAction = when {
                    draftPhotoStaged && HomeWallpapers.hasDraft(host) -> CustomPhotoAction.COMMIT_DRAFT
                    removeCommittedPhoto -> CustomPhotoAction.REMOVE
                    else -> CustomPhotoAction.KEEP
                }
                if (autoDock != initialAutoDock) WorkspaceRouting.setAuto(host, autoDock)
                dismiss()
                applySettings(draft, resetPins, links, photoAction)
            }
            updates += {
                setTextColor(theme.background)
                background = context.homeAccentButton(theme)
            }
        }, 82.dp, 48.dp)
        root.addView(header, -1, -2)
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(content)
        root.addView(scroll, LayoutParams(-1, 0, 1f))
        section("Appearance")
        choices(HomeMode.entries.map { it.label }, { draft.mode.ordinal }) {
            draft = draft.copy(mode = HomeMode.entries[it])
        }
        papers()
        themes()
        section("Drawer icon size")
        choices(DrawerDensity.entries.map { it.label }, { draft.density.ordinal }) {
            draft = draft.copy(density = DrawerDensity.entries[it])
        }
        section("Clock & date")
        choices(HomeClock.entries.map { it.label }, { draft.clock.ordinal }) {
            draft = draft.copy(clock = HomeClock.entries[it])
        }
        section("Home & apps")
        toggle("Show labels on Home", { draft.labels }) { draft = draft.copy(labels = !draft.labels) }
        toggle("Swipe up to search", { draft.swipeSearch }) { draft = draft.copy(swipeSearch = !draft.swipeSearch) }
        toggle("Preload Linux libraries", { draft.prewarm }) { draft = draft.copy(prewarm = !draft.prewarm) }
        toggle("Reset Home apps on Apply", { resetPins }) { resetPins = !resetPins }
        content.addView(text("Hold a Home item to move it. Drag a corner to resize. Use + for widgets and pages. Reset keeps widgets.", 13f).apply {
            gravity = Gravity.START
            setPadding(8.dp, 10.dp, 8.dp, 0)
        })
        dockAndDex()
        hardwareCompatibility()
        section("Web links")
        toggle("Open Linux links in Android", { links.toAndroid }) {
            links = links.copy(toAndroid = !links.toAndroid)
        }
        toggle("Receive links in Omarchy", { links.toOmarchy }) {
            links = links.copy(toOmarchy = !links.toOmarchy)
        }
        content.addView(text("Reopen Linux apps or restart Desktop to send links to Android. " +
            "To send a web address the other way, choose Share → Open in Omarchy. " +
            "You’ll confirm before the desktop browser opens.", 13f).apply {
            gravity = Gravity.START
            setPadding(8.dp, 8.dp, 8.dp, 0)
        })
        section("System")
        shortcuts.forEach { (label, launch) ->
            content.addView(text(label, 15f).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                minimumHeight = 52.dp
                setPadding(12.dp, 8.dp, 12.dp, 8.dp)
                button(label) {
                    runCatching { launch() }.onFailure {
                        Toast.makeText(host, "Unavailable on this device", Toast.LENGTH_SHORT).show()
                    }
                }
                updates += { background = context.homeGlass(theme, HomeGlassTier.CONTROL) }
            }, LayoutParams(-1, -2).apply { bottomMargin = 6.dp })
        }
        setContentView(root)
        updates.forEach { it() }
        val bounds = host.windowManager.currentWindowMetrics.bounds
        window?.setLayout(minOf(600.dp, bounds.width() - 24.dp), minOf(800.dp, bounds.height() - 76.dp))
        scroll.post { scroll.scrollTo(0, saved?.getInt("scroll") ?: 0) }
        loadPreviews()
        if (hasCustomPhoto) loadCustomPhotoPreview()
    }

    private fun dockAndDex() {
        section("Dock & DeX")
        val dockStatus = runCatching { DockStatusReader.read(host) }.getOrNull()
        if (dockStatus != null) {
            val summaryBox = column().apply {
                setPadding(12.dp, 10.dp, 12.dp, 10.dp)
                updates += { background = context.homeGlass(theme, HomeGlassTier.CONTROL) }
            }
            summaryBox.addView(text(DockSummary.displayLine(dockStatus), 13f).apply {
                gravity = Gravity.START
            })
            summaryBox.addView(text(DockSummary.inputLine(dockStatus), 13f).apply {
                gravity = Gravity.START
                setPadding(0, 4.dp, 0, 0)
            })
            content.addView(summaryBox, LayoutParams(-1, -2).apply { bottomMargin = 6.dp })
        }
        toggle("Open automatically when docked", { autoDock }) { autoDock = !autoDock }
        fun launchAction(label: String, action: () -> Unit) {
            content.addView(text(label, 15f).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                minimumHeight = 48.dp
                setPadding(12.dp, 8.dp, 12.dp, 8.dp)
                button(label) {
                    cancel()
                    action()
                }
                updates += { background = context.homeGlass(theme, HomeGlassTier.CONTROL) }
            }, LayoutParams(-1, -2).apply { bottomMargin = 6.dp })
        }
        if (dockStatus?.launchDisplayId != null) {
            launchAction("Open Desktop on external display") {
                WorkspaceRouting.open(host, touch = false, here = false)
            }
        }
        launchAction("Full desktop here (this launch)") {
            WorkspaceRouting.open(host, touch = false, here = true)
        }
        launchAction("Touch desktop here (this launch)") {
            WorkspaceRouting.open(host, touch = true, here = true)
        }
        content.addView(text(
            "Local launches apply once. Normal Desktop launches follow your external USB-C/HDMI monitor, Android Desktop Mode, Ready For, or Samsung DeX when connected.",
            13f,
        ).apply {
            gravity = Gravity.START
            setPadding(8.dp, 6.dp, 8.dp, 0)
        })
    }

    private fun hardwareCompatibility() {
        section("Device & hardware")
        val card = column().apply {
            setPadding(12.dp, 10.dp, 12.dp, 10.dp)
            updates += { background = context.homeGlass(theme, HomeGlassTier.CONTROL) }
        }
        val tierLine = text("Checking device hardware…", 14f).apply {
            typeface = context.resources.getFont(R.font.jetbrains_mono_bold)
            gravity = Gravity.START
            updates += { setTextColor(theme.accent) }
        }
        val specLine = text("", 13f).apply {
            gravity = Gravity.START
            setPadding(0, 4.dp, 0, 0)
        }
        val noteLine = text("", 13f).apply {
            gravity = Gravity.START
            setPadding(0, 6.dp, 0, 0)
        }
        card.addView(tierLine)
        card.addView(specLine)
        card.addView(noteLine)
        content.addView(card, LayoutParams(-1, -2).apply { bottomMargin = 6.dp })
        host.lifecycleScope.launch(Dispatchers.IO) {
            val profile = runCatching { DeviceHardware.read(host.applicationContext) }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                if (!isShowing) return@withContext
                tierLine.text = profile.tier.title
                specLine.text = profile.summaryLine()
                noteLine.text =
                    "${profile.recommendation}\n\n" +
                        "Linux apps: ${profile.pillars.homeAndLinuxApps}\n" +
                        "Desktop: ${profile.pillars.desktop}\n" +
                        "Games: ${profile.pillars.steamGames}\n" +
                        "Local AI: ${profile.pillars.localAi}"
            }
        }
    }

    private fun preview(path: String) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        if (path.isNotEmpty()) previews.getOrPut(path) { mutableListOf() }.add(this)
        else updates += { setBackgroundColor(theme.background) }
    }

    private fun themes() {
        section("Omarchy themes (${HomeAppearance.themes.size})")
        toggle("Sync theme with Desktop", { draft.syncDesktopTheme }) {
            draft = draft.copy(syncDesktopTheme = !draft.syncDesktopTheme)
        }
        val columns = if (wide) 4 else 3
        for (group in HomeAppearance.themes.chunked(columns)) {
            val strip = row()
            for (palette in group) {
                val card = column().apply {
                    setPadding(5.dp, 5.dp, 5.dp, 8.dp)
                    button(palette.name) {
                        draft = draft.themed(palette)
                        if (!draft.systemWallpaper && !draft.isCustomPhoto) {
                            lastOmarchyPaper = draft.wallpaper
                        }
                    }
                    updates += {
                        val colors = palette.forDay(day)
                        isSelected = palette.id == theme.id
                        background = context.homeGlass(colors, if (isSelected) HomeGlassTier.ACTIVE_TAB else HomeGlassTier.CONTROL)
                    }
                }
                card.addView(preview(palette.wallpaper), -1, 50.dp)
                card.addView(text(palette.name, if (wide) 13f else 12f).apply {
                    setPadding(0, 4.dp, 0, 5.dp)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    updates += { setTextColor(palette.forDay(day).foreground) }
                })
                val colors = row().apply { gravity = Gravity.CENTER }
                palette.swatches.indices.forEach { index ->
                    colors.addView(View(context).apply {
                        updates += { setBackgroundColor(palette.forDay(day).swatches[index]) }
                    },
                        LayoutParams(if (wide) 18.dp else 14.dp, 6.dp).apply { marginStart = 2.dp; marginEnd = 2.dp })
                }
                card.addView(colors)
                strip.addView(card, share().apply { marginStart = 3.dp; marginEnd = 3.dp })
            }
            repeat(columns - group.size) {
                strip.addView(View(context), share().apply { marginStart = 3.dp; marginEnd = 3.dp })
            }
            content.addView(strip, LayoutParams(-1, -2).apply { bottomMargin = 6.dp })
        }
    }

    private fun papers() {
        section("Wallpaper")
        val manager = host.getSystemService(WallpaperManager::class.java)
        val supported = manager?.isWallpaperSupported == true
        val showSystemTab = supported || draft.systemWallpaper
        val tabLabels = if (showSystemTab) listOf("Omarchy", "Photo", "System") else listOf("Omarchy", "Photo")
        choices(tabLabels, { activeWallpaperTab.coerceAtMost(tabLabels.lastIndex) }) { index ->
            when (index) {
                0 -> draft = draft.copy(systemWallpaper = false, wallpaper = lastOmarchyPaper)
                1 -> {
                    draft = draft.copy(systemWallpaper = false, wallpaper = HomeAppearance.CUSTOM_PHOTO)
                    if (hasCustomPhoto) loadCustomPhotoPreview()
                }
                else -> draft = draft.copy(systemWallpaper = true)
            }
        }
        val strip = row()
        val horizontal = HorizontalScrollView(context)
        horizontal.isHorizontalScrollBarEnabled = false
        updates += { horizontal.isVisible = activeWallpaperTab == 0 }
        HomeAppearance.papers.forEach { (path, name) ->
            val card = column().apply {
                setPadding(5.dp, 5.dp, 5.dp, 6.dp)
                button(name) {
                    lastOmarchyPaper = path
                    draft = draft.copy(systemWallpaper = false, wallpaper = path)
                }
                updates += {
                    val selected = activeWallpaperTab == 0 && path == draft.wallpaper
                    val changed = isSelected != selected
                    isSelected = selected
                    background = context.homeGlass(theme, if (isSelected) HomeGlassTier.ACTIVE_TAB else HomeGlassTier.CONTROL)
                    if (changed && isSelected) post { horizontal.smoothScrollTo(left, 0) }
                }
            }
            card.addView(preview(path), -1, 70.dp)
            card.addView(text(name, 13f).apply { setPadding(0, 6.dp, 0, 0) })
            strip.addView(card, LayoutParams(118.dp, -2).apply { marginEnd = 6.dp })
        }
        horizontal.addView(strip)
        content.addView(horizontal, LayoutParams(-1, -2).apply { topMargin = 10.dp })

        val photoPanel = column().apply {
            setPadding(2.dp, 10.dp, 2.dp, 0)
            updates += { isVisible = activeWallpaperTab == 1 }
        }
        val photoPreview = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Custom photo preview"
            updates += { isVisible = hasCustomPhoto }
        }
        customPhotoPreview = photoPreview
        photoPanel.addView(photoPreview, LayoutParams(-1, 124.dp).apply { bottomMargin = 10.dp })
        photoPanel.addView(text("", 13f).apply {
            gravity = Gravity.START
            updates += {
                text = if (hasCustomPhoto) {
                    "Stored privately in Omdroid Home with full frosted glass blur across Home, Drawer, and Games."
                } else {
                    "Pick any photo from your device for full frosted glass blur behind Home bars, tiles, Drawer, and Games."
                }
            }
        }, LayoutParams(-1, -2).apply { bottomMargin = 10.dp })
        val choosePhotoBtn = text("Choose photo…", 14f).apply {
            typeface = resources.getFont(R.font.jetbrains_mono_bold)
            button("Choose custom photo") { pickCustomPhoto() }
            updates += {
                isVisible = !hasCustomPhoto
                setTextColor(theme.background)
                background = context.homeAccentButton(theme)
            }
        }
        photoPanel.addView(choosePhotoBtn, LayoutParams(-1, 48.dp))
        val managePhotoRow = row().apply {
            updates += { isVisible = hasCustomPhoto }
        }
        managePhotoRow.addView(text("Change photo…", 14f).apply {
            typeface = resources.getFont(R.font.jetbrains_mono_bold)
            button("Change custom photo") { pickCustomPhoto() }
            updates += {
                setTextColor(theme.foreground)
                background = context.homeGlass(theme, HomeGlassTier.CONTROL)
            }
        }, share(48.dp).apply { marginEnd = 6.dp })
        managePhotoRow.addView(text("Remove", 14f).apply {
            typeface = resources.getFont(R.font.jetbrains_mono_bold)
            button("Remove custom photo") {
                HomeWallpapers.clearDraft(host)
                draftPhotoStaged = false
                removeCommittedPhoto = true
                customPhotoPreview?.setImageDrawable(null)
                draft = draft.copy(wallpaper = lastOmarchyPaper)
            }
            updates += {
                setTextColor(theme.foreground)
                background = context.homeGlass(theme, HomeGlassTier.CONTROL)
            }
        }, LayoutParams(96.dp, 48.dp))
        photoPanel.addView(managePhotoRow, LayoutParams(-1, -2))
        content.addView(photoPanel)

        if (showSystemTab) {
            val system = column().apply {
                updates += { isVisible = activeWallpaperTab == 2 }
                setPadding(6.dp, 10.dp, 6.dp, 0)
            }
            val systemSummary = when {
                !supported -> "System wallpaper is unavailable. Home will show your last Omarchy wallpaper."
                HomeGlass.perViewLiveBlurEnabled(host) ->
                    "Follows your Android static or live wallpaper with live frosted blur across Home, Drawer, Games, and dialogs."
                HomeGlass.crossWindowBlurEnabled(host) ->
                    "Follows your Android static or live wallpaper. App Drawer, Games, and dialogs blur it live. For per-pane blur on Home, choose Photo."
                else ->
                    "Follows your Android static or live wallpaper. System blur is currently off on this device; choose Photo or Omarchy for frosted blur."
            }
            system.addView(text(systemSummary, 13f).apply {
                gravity = Gravity.START
            })
            if (supported && manager?.isSetWallpaperAllowed == true) {
                system.addView(text("Change Android wallpaper ↗", 15f).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    minimumHeight = 48.dp
                    updates += { setTextColor(theme.accent) }
                    button("Change Android wallpaper", focusBorder = true) {
                        runCatching { host.startActivity(Intent(Intent.ACTION_SET_WALLPAPER)) }.onFailure {
                            Toast.makeText(host, "Choose a wallpaper in Android settings.", Toast.LENGTH_SHORT).show()
                        }
                    }
                })
            }
            content.addView(system)
        }
    }

    private fun choices(labels: List<String>, selected: () -> Int, change: (Int) -> Unit) {
        val bar = row()
        labels.forEachIndexed { index, name ->
            bar.addView(text(name, 14f).apply {
                if (labels.size >= 3) typeface = resources.getFont(R.font.jetbrains_mono_bold)
                button(name) { change(index) }
                updates += {
                    isSelected = selected() == index
                    setTextColor(theme.foreground)
                    background = context.homeGlass(theme, if (isSelected) HomeGlassTier.ACTIVE_TAB else HomeGlassTier.CONTROL)
                }
            }, share(48.dp).apply { marginStart = 2.dp; marginEnd = 2.dp })
        }
        content.addView(bar, -1, -2)
    }

    private fun toggle(label: String, enabled: () -> Boolean, change: () -> Unit) {
        val line = row().apply {
            setPadding(12.dp, 6.dp, 8.dp, 6.dp)
            minimumHeight = 52.dp
            button(label, action = change)
        }
        line.addView(text(label, 15f).apply { gravity = Gravity.START }, share())
        line.addView(text("", 13f).apply {
            typeface = resources.getFont(R.font.jetbrains_mono_bold)
            updates += {
                line.background = context.homeGlass(theme, HomeGlassTier.CONTROL)
                text = if (enabled()) "On" else "Off"
                line.stateDescription = text
                setTextColor(if (enabled()) theme.background else theme.foreground)
                background = if (enabled()) context.homeAccentButton(theme) else context.homeGlass(theme, HomeGlassTier.PILL)
            }
        }, 54.dp, 34.dp)
        content.addView(line, LayoutParams(-1, -2).apply { bottomMargin = 6.dp })
    }

    // Decode each wallpaper once, off the main thread, shared between both pickers.
    private fun loadPreviews() {
        decode = host.lifecycleScope.launch {
            for ((path, images) in previews) {
                val bitmap = withContext(Dispatchers.IO) {
                    runCatching {
                        ImageDecoder.decodeBitmap(ImageDecoder.createSource(host.assets, path)) { decoder, info, _ ->
                            decoder.setTargetSampleSize((info.size.width / 480).coerceAtLeast(1))
                        }
                    }.getOrNull()
                }
                images.forEach { it.setImageBitmap(bitmap) }
            }
        }
    }

    private fun loadCustomPhotoPreview() {
        val target = customPhotoPreview ?: return
        val file = HomeWallpapers.previewFile(host, preferDraft = draftPhotoStaged, ignoreCommitted = removeCommittedPhoto)
        if (file == null) {
            target.setImageDrawable(null)
            return
        }
        photoDecode?.cancel()
        photoDecode = host.lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { HomeWallpapers.decodePreview(file) }
            if (bitmap != null) target.setImageBitmap(bitmap)
        }
    }

    override fun onStop() {
        decode?.cancel()
        photoDecode?.cancel()
        super.onStop()
    }
}
