package com.phoshdroid.app

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.WallpaperManager
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.phoshdroid.app.launch.GuestRuntimeAccess
import com.phoshdroid.app.launch.PhoneGuest
import com.phoshdroid.app.launch.ThemeSyncDecision
import com.phoshdroid.app.launch.ThemeSyncFile
import com.phoshdroid.app.launch.ThemeSyncPolicy
import com.phoshdroid.app.proot.ProotService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.function.Consumer
import kotlin.math.roundToInt

@SuppressLint("SetTextI18n")
class HomeActivity : AppCompatActivity() {
    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()
    private val compact get() = resources.configuration.screenHeightDp < 545
    internal val wide get() = resources.configuration.screenWidthDp >= 600
    private val margin get() = if (wide) 36.dp else 16.dp
    internal val settings by lazy { getSharedPreferences("home", MODE_PRIVATE) }
    private val apps by lazy { HomeCatalog(applicationContext) }
    private val workers = Dispatchers.IO.limitedParallelism(2)
    private val catalogWorker = Dispatchers.IO.limitedParallelism(1)
    private val launchers by lazy { getSystemService(LauncherApps::class.java) }
    private val ime by lazy { getSystemService(InputMethodManager::class.java) }
    internal val appearance by lazy { HomeAppearance.read(settings.all) }
    private val usingSystemWallpaper by lazy {
        appearance.systemWallpaper && runCatching {
            getSystemService(WallpaperManager::class.java)?.isWallpaperSupported == true
        }.getOrDefault(false)
    }
    private var liveCrossWindowBlur = false
    private var livePerViewBlur = false
    private val liveHomeBlur get() = usingSystemWallpaper && livePerViewBlur
    private val paneBackdrop get() = if (usingSystemWallpaper || appearance.wallpaper.isEmpty()) null else backdrop
    private var blurListener: Consumer<Boolean>? = null
    private var importingPhoto: Job? = null
    // Home is recreated on uiMode changes. Keep the override local to this activity
    // so the Linux windows, terminal and Agent can choose their own appearance.
    private val day by lazy { appearance.isDay(resources.configuration.isNightModeActive) }
    internal val palette by lazy { appearance.theme.forDay(day) }
    private val mono by lazy { resources.getFont(R.font.jetbrains_mono_regular) }
    private val bold by lazy { resources.getFont(R.font.jetbrains_mono_bold) }
    private val mint get() = palette.accent
    private val fog get() = palette.foreground
    private val ink get() = palette.background
    private fun tint(color: Int, alpha: Int) = (color and 0xffffff) or (alpha shl 24)
    private val wallpaper by lazy { ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP } }
    private val backdrop: HomeBackdrop by lazy { HomeBackdrop(drag) }
    private val sheetBackdrop: HomeBackdrop by lazy { HomeBackdrop(drag) }
    private val drawer by lazy { HomeDrawer(this, homeAlpha(mint, 152)) }
    private val home by lazy { column() }
    private val workspace by lazy { HomeWorkspace(this, palette) }
    private val drag: HomeDragLayer by lazy { HomeDragLayer(this, workspace, dock) }
    private val header by lazy { row() }
    private val editHeader by lazy { row() }
    private val selectionTitle by lazy { label("", 14f).apply { typeface = bold } }
    private val pages by lazy { row() }
    private val dock by lazy { row() }
    private val controls by lazy { HomeControls(this) }
    private val profile by lazy { HomeProfiles.active(wide, settings.getBoolean(HomeProfiles.SPLIT, false)) }
    private var dotsFor = emptySet<String>()
    private var revision = 0
    private var packLoaded = false
    private var catalogReady = false
    private val widgets by lazy { HomeWidgets(this, { workspace.model }, { id, spec ->
        addCell("@widget/$id", spec.width, spec.height)
    }, ::note) }
    private val widgetViews = mutableMapOf<Int, View>()
    internal var layout: HomeLayout? = null
    private var currentPage = 0
    private var adding = false
    private val addHint by lazy { label("", 14f, mint) }
    private val search by lazy { EditText(this) }
    private val tabs by lazy { row() }
    private val grid by lazy { GridView(this) }
    private val empty by lazy { label("No matches", 16f, fog) }
    private val adapter by lazy { AppsAdapter() }
    internal var items = HomeLibrary.dock + HomeLibrary.vectorRun + HomeGames.powder + HomeGames.library + HomeGames.store + HomeGames.client
    private var matches = emptyList<HomeItem>()
    private var resultRows = false
    private var resultIndex = 0
    private var running = emptySet<String>()
    private var shelf = Shelf.ALL
    private var refresh: Job? = null
    private val refreshGate = CatalogRefreshGate()
    private var pendingGame: Job? = null
    private var backgroundJob: Job? = null
    internal var dialog: Dialog? = null

    private val changes = object : LauncherApps.Callback() {
        override fun onPackageAdded(name: String, user: UserHandle) = reload(true)
        override fun onPackageChanged(name: String, user: UserHandle) = reload(true)
        override fun onPackageRemoved(name: String, user: UserHandle) {
            if (user == Process.myUserHandle() && pendingUninstall == name) finishUninstall(name)
            reload(true)
        }
        override fun onPackagesAvailable(names: Array<out String>, user: UserHandle, replacing: Boolean) = reload(true)
        override fun onPackagesUnavailable(names: Array<out String>, user: UserHandle, replacing: Boolean) = reload(true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        when {
            usingSystemWallpaper && day -> setTheme(R.style.Theme_OmdroidHome_Light_Wallpaper)
            usingSystemWallpaper -> setTheme(R.style.Theme_OmdroidHome_Wallpaper)
            day -> setTheme(R.style.Theme_OmdroidHome_Light)
        }
        super.onCreate(savedInstanceState)
        // Android can reuse the window on recreate(). Keep the surface translucent
        // from the first draw so switching from an opaque image clears its old pixels.
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setFormat(PixelFormat.TRANSLUCENT)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        liveCrossWindowBlur = HomeGlass.crossWindowBlurEnabled(this)
        livePerViewBlur = HomeGlass.perViewLiveBlurEnabled(this)
        pendingUninstall = savedInstanceState?.getString("pendingUninstall")
        val root = drag
        if (usingSystemWallpaper) {
            // Android draws its own static or live wallpaper. No file or media permission needed.
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            if (Build.VERSION.SDK_INT >= 34) {
                window.attributes = window.attributes.apply { setWallpaperTouchEventsEnabled(false) }
            }
            if (Build.VERSION.SDK_INT >= 31) {
                val listener = Consumer<Boolean> { enabled ->
                    val nextPerView = HomeGlass.perViewLiveBlurEnabled(this)
                    if (livePerViewBlur != nextPerView) {
                        liveCrossWindowBlur = enabled
                        livePerViewBlur = nextPerView
                        recreate()
                        return@Consumer
                    }
                    if (liveCrossWindowBlur != enabled) {
                        liveCrossWindowBlur = enabled
                        refreshDrawerGlass()
                        updateSystemWallpaperBlur(drawer.isVisible)
                    }
                }
                blurListener = listener
                runCatching { windowManager.addCrossWindowBlurEnabledListener(mainExecutor, listener) }
            }
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setSystemWallpaperBlur(0)
            root.setBackgroundColor(ink)
            root.addView(wallpaper, -1, -1)
            loadWallpaper()
        }
        val content = FrameLayout(this)
        root.addView(content)
        val layouts = HomeProfiles.read(settings.all)
        layout = layouts[profile] ?: layouts[HomeProfiles.BASE]
        currentPage = settings.getInt(HomeProfiles.page(profile), 0)
        widgets.reconcile(HomeProfiles.widgetIds(layouts.values))
        controls.indexFiles()
        buildHome()
        buildDrawer()
        content.addView(home)
        content.addView(drawer)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val area = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            content.setPadding(area.left, area.top, area.right, area.bottom)
            // Only the drawer has a drag handle immediately below the status bar.
            val gestures = insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
            val gap = drawerTopMargin(area.top, gestures.top)
            val params = drawer.layoutParams as FrameLayout.LayoutParams
            if (params.topMargin != gap) {
                params.topMargin = gap
                drawer.layoutParams = params
            }
            insets
        }
        setContentView(root)
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = day
            isAppearanceLightNavigationBars = day
        }
        onBackPressedDispatcher.addCallback(this) {
            when {
                drag.cancelDrag() -> Unit
                drawer.isVisible -> closeDrawer()
                workspace.selection != null -> workspace.select(null)
                workspace.page > 0 -> workspace.showPage(0)
                intent.hasCategory(Intent.CATEGORY_HOME) -> Unit
                else -> moveTaskToBack(true)
            }
        }
        if (savedInstanceState?.getBoolean("drawer") == true) {
            openDrawer(Shelf.entries.getOrElse(savedInstanceState.getInt("tab")) { Shelf.ALL },
                add = savedInstanceState.getBoolean("adding"))
            search.setText(savedInstanceState.getString("query"))
            search.setSelection(search.length())
        }
        savedInstanceState?.getBundle("homeOptions")?.let(::showOptions)
        launchers.registerCallback(changes)
        if (savedInstanceState == null) openGamesShortcut(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                HomeBadges.packages.collect { keys ->
                    if (keys != dotsFor) {
                        dotsFor = keys
                        refreshTiles()
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                HomeWindowTasks.live.running.collect { ids ->
                    if (ids != running) {
                        running = ids
                        drawLayout()
                        adapter.notifyDataSetChanged()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (usingSystemWallpaper) {
            val nextPerView = HomeGlass.perViewLiveBlurEnabled(this)
            if (nextPerView != livePerViewBlur) {
                livePerViewBlur = nextPerView
                recreate()
                return
            }
        }
        reload(false)
        if (appearance.prewarm) lifecycleScope.launch { PhoneGuest.prewarm(applicationContext) }
        if (appearance.syncDesktopTheme) syncThemeWithDesktopOnResume()
    }

    private fun pushThemeToDesktopAsync(selected: HomeAppearance) {
        val app = applicationContext
        themeSyncScope.launch {
            runCatching {
                val homePrefs = app.getSharedPreferences("home", MODE_PRIVATE)
                val rootfs = GuestRuntimeAccess.availableRoot(app)
                if (selected.syncDesktopTheme) {
                    if (rootfs == null) return@runCatching
                    val sync = ThemeSyncFile(rootfs)
                    sync.stageWallpaperIfAbsent(selected.theme.id, selected.theme.paper) {
                        app.assets.open(selected.theme.wallpaper)
                    }
                    if (sync.writeDesired(selected.theme.id)) {
                        homePrefs.edit { putString(LAST_SYNCED_THEME, selected.theme.id) }
                    }
                } else {
                    rootfs?.let { ThemeSyncFile(it).clear() }
                    homePrefs.edit { remove(LAST_SYNCED_THEME) }
                }
            }
        }
    }

    private fun syncThemeWithDesktopOnResume() {
        val app = applicationContext
        val currentAppearance = appearance
        lifecycleScope.launch {
            val decision = withContext(themeSyncDispatcher) {
                runCatching {
                    val homePrefs = app.getSharedPreferences("home", MODE_PRIVATE)
                    val recorded = homePrefs.getString(LAST_SYNCED_THEME, null)
                    val rootfs = GuestRuntimeAccess.availableRoot(app)
                        ?: return@runCatching ThemeSyncDecision.NoOp
                    val sync = ThemeSyncFile(rootfs)
                    val decision = ThemeSyncPolicy.decideOnHomeResume(
                        syncEnabled = currentAppearance.syncDesktopTheme,
                        homeSlug = currentAppearance.theme.id,
                        lastSyncedSlug = recorded,
                        guestCurrentSlug = sync.readGuestCurrentSlug(),
                        hasPendingHostRequest = sync.hasPendingHostRequest(),
                    )
                    if (decision is ThemeSyncDecision.PushToDesktop) {
                        sync.stageWallpaperIfAbsent(currentAppearance.theme.id, currentAppearance.theme.paper) {
                            app.assets.open(currentAppearance.theme.wallpaper)
                        }
                        if (sync.writeDesired(decision.slug)) {
                            homePrefs.edit { putString(LAST_SYNCED_THEME, decision.slug) }
                        }
                    } else if (decision == ThemeSyncDecision.NoOp && recorded == null) {
                        homePrefs.edit { putString(LAST_SYNCED_THEME, currentAppearance.theme.id) }
                    }
                    decision
                }.getOrDefault(ThemeSyncDecision.NoOp)
            }
            if (decision is ThemeSyncDecision.PullFromDesktop) {
                val targetTheme = HomeAppearance.themeById(decision.slug) ?: return@launch
                val updated = currentAppearance.themed(targetTheme)
                settings.edit {
                    putString("theme", updated.theme.id)
                    putString("homePaper", updated.wallpaper)
                    putString(LAST_SYNCED_THEME, targetTheme.id)
                }
                if (!isFinishing && !isDestroyed) recreate()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingGame?.cancel()
        setIntent(intent)
        drag.cancelDrag()
        dialog?.dismiss()
        workspace.select(null)
        closeDrawer()
        openGamesShortcut(intent)
    }

    private fun openGamesShortcut(request: Intent) {
        // Treat external intents as navigation only. Never forward extras to Steam.
        if (request.action == WorkspaceRouting.GAMES && !hidden("games")) {
            open(HomeLibrary.dock.first { it.route == HomeRoute.GAMES })
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (!widgets.handleResult(requestCode, resultCode)) super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pendingUninstall", pendingUninstall)
        outState.putBoolean("drawer", drawer.isVisible)
        outState.putBoolean("adding", adding)
        outState.putInt("tab", shelf.ordinal)
        outState.putString("query", search.text.toString())
        (dialog as? HomeSettingsDialog)?.takeIf { it.isShowing }?.let {
            outState.putBundle("homeOptions", it.draftState())
        }
    }

    override fun onPause() {
        pendingGame?.cancel()
        drag.cancelDrag()
        super.onPause()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 31) {
            blurListener?.let { listener ->
                runCatching { windowManager.removeCrossWindowBlurEnabledListener(listener) }
            }
            blurListener = null
        }
        importingPhoto?.cancel()
        launchers.unregisterCallback(changes)
        dialog?.dismiss()
        super.onDestroy()
    }

    internal fun reload(phone: Boolean) {
        val ticket = refreshGate.request(phone)
        if (phone) packLoaded = false
        refresh?.cancel()
        refresh = lifecycleScope.launch {
            if (!packLoaded) {
                controls.updatePack(withContext(catalogWorker) { controls.loadPack() })
                packLoaded = true
                revision++
            }
            val nextItems = withContext(catalogWorker) { apps.read(ticket.refreshAndroid) }.map { item ->
                settings.getString("alias/${item.key}", null)?.let { item.copy(name = it) } ?: item
            }
            refreshGate.complete(ticket)
            items = nextItems
            catalogReady = true
            val status = if (ProotService.isDesktopRunning()) {
                withContext(workers) { HomeGames.status(filesDir) }
            } else null
            gameStatus.text = if (SteamWindow.POWDER in running) "Running" else status ?: "Game window  ·  ${renderer().title}"
            if (layout == null) {
                val oldPins = settings.getString("pins", null)?.split('\n') ?: defaultPins()
                save(HomeLayout.initial(oldPins, appearance.clock != HomeClock.HIDDEN).promoteDock())
            } else drawLayout()
            filter()
        }
    }

    private fun loadWallpaper() {
        backgroundJob?.cancel()
        val source = HomeWallpapers.decodeSource(this, appearance) ?: return
        backgroundJob = lifecycleScope.launch {
            val bounds = windowManager.currentWindowMetrics.bounds
            val vw = bounds.width().takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val vh = bounds.height().takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            val density = resources.displayMetrics.density
            val triple = withContext(Dispatchers.IO) {
                runCatching {
                    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val scale = minOf(1.0, maxOf(vw.toDouble() / info.size.width,
                            vh.toDouble() / info.size.height), 4096.0 / info.size.width)
                        decoder.setTargetSize(
                            (info.size.width * scale).roundToInt().coerceAtLeast(1),
                            (info.size.height * scale).roundToInt().coerceAtLeast(1),
                        )
                    }
                    val chromeBlur = HomeGlass.blurViewport(bitmap, vw, vh, density, sigmaDp = 7.5f, vibrancy = 1.32f)
                    val sheetBlur = HomeGlass.blurViewport(bitmap, vw, vh, density, sigmaDp = 14.5f, vibrancy = 1.24f)
                    Triple(bitmap, chromeBlur, sheetBlur)
                }.getOrNull()
            }
            if (triple != null) {
                wallpaper.setImageBitmap(triple.first)
                backdrop.update(triple.second)
                sheetBackdrop.update(triple.third)
            }
        }
    }

    internal fun dialogBackdrop(): HomeBackdrop? =
        HomeGlass.captureBackdrop(
            window.decorView,
            resources.displayMetrics.density,
            sigmaDp = 12.5f,
            fallbackBaseColor = ink,
        ) ?: sheetBackdrop.takeIf { it.bitmap != null }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun flex() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun fill() = LinearLayout.LayoutParams(-1, 0, 1f)
    private fun View.action(description: String, focusBorder: Boolean = true, tap: () -> Unit) {
        contentDescription = description
        isFocusable = true
        if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        setHomeForeground(if (focusBorder) homeFocusForeground(tint(fog, 48), mint) else homeRipple(tint(fog, 48)))
        setOnClickListener { tap() }
    }

    private fun label(value: String, size: Float, color: Int = fog) = TextView(this).apply {
        text = value
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(color)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun iconButton(icon: Int, hint: String, tap: () -> Unit) = ImageView(this).apply {
        setImageResource(icon)
        setColorFilter(fog)
        scaleType = ImageView.ScaleType.CENTER
        minimumWidth = 48.dp
        minimumHeight = 48.dp
        action(hint, tap = tap)
    }

    private fun buildHome() {
        home.setPadding(margin, if (compact) 0 else 10.dp, margin, if (compact) 4.dp else 18.dp)
        home.gravity = Gravity.CENTER_HORIZONTAL
        home.setOnLongClickListener { pageOptions(); true }
        header.applyGlass(palette, HomeGlassTier.CHROME, paneBackdrop, liveBlur = liveHomeBlur)
        header.addView(row().apply {
            action("Home commands") { perform("commands") }
            tooltipText = "Commands  ·  Ctrl + /"
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_launcher_foreground)
                setColorFilter(mint)
            }, 48.dp, 48.dp)
            if (wide) addView(label("OMDROID", 13f).apply {
                typeface = bold
                letterSpacing = 0.14f
                setPadding(0, 0, 14.dp, 0)
            })
        })
        header.addView(View(this).apply { setBackgroundColor(palette.divider) }, 1.dp, 18.dp)
        // Keep full-size page buttons even on a narrow cover with all nine pages.
        header.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            pages.gravity = Gravity.CENTER
            addView(pages, -2, -1)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val tab = pages.getChildAt(workspace.page) ?: return@addOnLayoutChangeListener
                val maxScroll = (pages.width - width).coerceAtLeast(0)
                scrollTo(((tab.left + tab.right - width) / 2).coerceIn(0, maxScroll), 0)
            }
        }, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(label("+", 28f, mint).apply {
            action("Add to Home", tap = ::pageOptions)
        }, 48.dp, 48.dp)
        header.addView(View(this).apply { setBackgroundColor(palette.divider) }, 1.dp, 18.dp)
        header.addView(iconButton(R.drawable.home_settings, "Home settings", ::options).apply {
            setColorFilter(mint)
        }, 48.dp, 48.dp)
        editHeader.applyGlass(palette, HomeGlassTier.CHROME, paneBackdrop, liveBlur = liveHomeBlur)
        selectionTitle.apply {
            ellipsize = TextUtils.TruncateAt.MIDDLE
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(14.dp, 0, 0, 0)
        }
        editHeader.addView(selectionTitle, flex())
        editHeader.addView(label("Options", 14f, mint).apply {
            action("Item options") { workspace.selection?.let(::cellOptions) }
        }, 74.dp, 48.dp)
        editHeader.addView(label("Done", 14f, ink).apply {
            background = homeAccentButton(palette)
            action("Done", focusBorder = false) { workspace.select(null) }
        }, 66.dp, 48.dp)
        editHeader.isVisible = false
        home.addView(FrameLayout(this).apply {
            addView(header)
            addView(editHeader)
            addView(drag.bar)
        }, -1, 48.dp)
        drag.backdrop = paneBackdrop
        drag.liveBlur = liveHomeBlur
        drag.canUninstall = { apps.uninstallPackage(it) != null }
        drag.onStart = { item ->
            hideIme()
            drawer.resetDrag()
            drawer.visibility = View.INVISIBLE
            updateSystemWallpaperBlur(false)
            home.isVisible = true
            header.isVisible = false
            tile(item, false, docked = true)
        }
        drag.onFinish = { item, action, restoreDrawer ->
            header.isVisible = true
            if (restoreDrawer) {
                home.visibility = View.INVISIBLE
                drawer.isVisible = true
                updateSystemWallpaperBlur(true)
            } else {
                closeDrawer()
                when (action) {
                    HomeDragLayer.Action.REMOVE -> layout?.let { save(it.remove(item.key)) }
                    HomeDragLayer.Action.UNINSTALL -> requestUninstall(item.key)
                    else -> Unit
                }
            }
        }
        workspace.apply {
            onAppHeld = { key -> items.firstOrNull { it.key == key }?.let { drag.arm(it) } }
            limits = ::cellLimits
            onGesture = { perform(controls.gesture(it)) }
            onChange = { save(it, page) }
            onOptions = { cell -> if (cell != null) cellOptions(cell) else pageOptions() }
            onSelection = { cell ->
                header.isVisible = cell == null
                editHeader.isVisible = cell != null
                if (cell != null) selectionTitle.text = "${title(cell)} · ${cell.w}×${cell.h}"
            }
            onPage = { index ->
                if (!draggingApp && index < model.pages && currentPage != index) {
                    currentPage = index
                    settings.edit { putInt(HomeProfiles.page(profile), index) }
                }
                pageNumbers(index)
            }
        }
        home.addView(workspace, fill())
        val barWidth = minOf(520.dp, resources.configuration.screenWidthDp.dp - 2 * margin)
        dock.apply {
            gravity = Gravity.CENTER
            applyGlass(palette, HomeGlassTier.CHROME, paneBackdrop, liveBlur = liveHomeBlur)
            setPadding(4.dp, 0, 4.dp, 0)
            isVisible = false
        }
        home.addView(dock, barWidth, if (compact) 48.dp else 62.dp)
        val strip = row().apply {
            applyGlass(palette, HomeGlassTier.CHROME, paneBackdrop, liveBlur = liveHomeBlur)
            setPadding(4.dp, 0, 4.dp, 0)
        }
        val input = row()
        input.addView(ImageView(this).apply { setImageResource(R.drawable.home_search); setColorFilter(mint); scaleType = ImageView.ScaleType.CENTER }, 48.dp, 48.dp)
        input.addView(label(if (resources.configuration.screenWidthDp < 360) "Search Home" else "Apps, files and commands", 14f).apply {
            typeface = mono
            fitControlLabel()
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
        }, flex())
        input.action("Apps, files and commands") { openDrawer(keyboard = true) }
        input.tooltipText = "Search Home  ·  Ctrl + K"
        strip.addView(input, LinearLayout.LayoutParams(0, -1, 1f))
        strip.addView(View(this).apply { setBackgroundColor(palette.divider) }, 1.dp, 18.dp)
        strip.addView(iconButton(R.drawable.home_drawer, "All apps") { openDrawer() }, 50.dp, 48.dp)
        home.addView(strip, LinearLayout.LayoutParams(barWidth, if (compact) 48.dp else 52.dp).apply {
            topMargin = if (compact) 4.dp else 8.dp
        })
    }

    private fun TextView.fitControlLabel() {
        // Only static labels scale. Typed queries keep their full size and scroll with the caret.
        maxLines = 1
        setHorizontallyScrolling(false)
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            this, 10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
    }

    private fun pageNumbers(index: Int) {
        val count = maxOf(workspace.model.pages, index + 1)
        if (pages.childCount != count) {
            pages.removeAllViews()
            for (i in 0 until count) {
                pages.addView(label((i + 1).toString(), 14f).apply {
                    typeface = bold
                    includeFontPadding = false
                    action("Page ${i + 1} of $count") { workspace.showPage(i) }
                }, 48.dp, 48.dp)
            }
        }
        for (i in 0 until count) {
            val active = i == index
            (pages.getChildAt(i) as TextView).apply {
                isSelected = active
                setTextColor(if (active) ink else fog)
                background = if (active) android.graphics.drawable.InsetDrawable(homeAccentButton(palette), 8.dp) else null
            }
        }
        // Recenter after layout for a swipe, Ctrl + left/right, or a new page.
        pages.requestLayout()
    }

    private fun defaultPins() = HomeLibrary.pinned(items, null).map { it.key }

    internal fun save(next: HomeLayout, page: Int = currentPage) {
        layout = next
        currentPage = page.coerceIn(0, next.pages - 1)
        settings.edit {
            putString(profile, next.encode())
            putInt(HomeProfiles.page(profile), currentPage)
        }
        drawLayout()
    }

    private fun drawLayout() {
        // Badges and running windows can emit before the first catalog after a fold.
        if (!catalogReady) return
        val state = layout ?: return
        drag.cancelDrag()
        val catalog = items.associateBy { it.key }
        dock.removeAllViews()
        dock.isVisible = state.dockVisible && state.dock.isNotEmpty()
        if (dock.isVisible) for (key in state.dock) {
            val item = catalog[key]
            val view = item?.let { tile(it, false, docked = true, flatGlyph = true) } ?: label("?", 20f)
            view.action("${item?.name ?: "Unavailable"}, dock") {
                if (item != null) open(item) else controls.dockOptions(key)
            }
            view.setOnLongClickListener {
                if (item == null) controls.dockOptions(key) else drag.arm(item) { controls.dockOptions(key) }
                true
            }
            dock.addView(view, LinearLayout.LayoutParams(0, -1, 1f))
        }
        workspace.bind(state, currentPage) { cell ->
            val item = catalog[cell.key]
            val id = cell.widgetId
            when {
                cell.key == HomeLayout.CLOCK -> HomeTime(this, appearance.clock, cell, palette).apply {
                    action("Clock and date") { startActivityIfAvailable(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)) }
                }
                cell.key == HomeLayout.BATTERY -> FrameLayout(this).apply {
                    val pad = if (compact) 2.dp else 6.dp
                    setPadding(pad, pad, pad, pad)
                    addView(HomeBattery(context, palette).apply {
                        applyGlass(palette, HomeGlassTier.CHROME, paneBackdrop, liveBlur = liveHomeBlur)
                        action("Battery", focusBorder = false) { startActivityIfAvailable(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }
                    })
                }
                id != null -> widgetViews[id] ?: widgets.view(id)?.also { widgetViews[id] = it }
                    ?: missingCell(cell)
                cell.folder != null -> folderTile(cell, catalog)
                item != null -> tile(item, false, cell).apply {
                    action("${item.name}, ${caption(item)}") { open(item) }
                }
                else -> missingCell(cell)
            }
        }
    }

    private fun startActivityIfAvailable(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure { note("Unavailable on this device") }
    }

    private var pendingUninstall: String? = null
    private val uninstall = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val name = pendingUninstall ?: return@registerForActivityResult
        if (result.resultCode == RESULT_OK) {
            finishUninstall(name)
            reload(true)
        }
        pendingUninstall = null
    }

    private fun requestUninstall(key: String) {
        val name = apps.uninstallPackage(key) ?: return note("Uninstall unavailable for this app")
        pendingUninstall = name
        runCatching {
            uninstall.launch(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", name, null))
                .putExtra(Intent.EXTRA_RETURN_RESULT, true))
        }.onFailure {
            pendingUninstall = null
            note("Android could not open the uninstaller")
        }
    }

    private fun finishUninstall(name: String) {
        pendingUninstall = null
        val serial = getSystemService(UserManager::class.java).getSerialNumberForUser(Process.myUserHandle())
        if (serial < 0) return
        val profiles = HomeProfiles.read(settings.all)
        settings.edit {
            for ((key, state) in profiles) {
                val next = state.withoutPackage(serial, name)
                if (next != state) putString(key, next.encode())
            }
        }
        layout = layout?.withoutPackage(serial, name)
    }

    private fun missingCell(cell: HomeCell) = label("Unavailable", 12f, fog).apply {
        applyGlass(palette, HomeGlassTier.CHROME, paneBackdrop, liveBlur = liveHomeBlur)
        action("Unavailable · ${cell.key}", focusBorder = false) { cellOptions(cell) }
    }

    private fun addCell(key: String, w: Int = 1, h: Int = 1): Boolean {
        val state = layout ?: return false
        val next = state.add(key, currentPage, w, h)
        if (next == null) {
            note("No free space. Move or remove another item first.")
            return false
        }
        val cell = next.get(key) ?: return false
        if (drawer.isVisible) closeDrawer()
        save(next, cell.page)
        workspace.select(cell)
        return true
    }

    private fun spec(id: Int) = widgets.spec(id, workspace.cellWidthDp, workspace.cellHeightDp)

    private fun cellLimits(cell: HomeCell): HomeLimits {
        cell.widgetId?.let { id ->
            val info = spec(id) ?: return HomeLimits(cell.w, cell.h, cell.w, cell.h)
            return HomeLimits(info.minWidth, info.minHeight, info.maxWidth, info.maxHeight)
        }
        return when (cell.key) {
            HomeLayout.CLOCK -> HomeLimits(minW = 2, maxW = workspace.model.columns, maxH = 3)
            HomeLayout.BATTERY -> HomeLimits(maxH = 3)
            else -> HomeLimits(maxW = 2, maxH = 2)
        }
    }

    private fun title(cell: HomeCell): String = when (cell.key) {
        HomeLayout.CLOCK -> "Clock"
        HomeLayout.BATTERY -> "Battery"
        else -> cell.folder?.title ?: cell.widgetId?.let { spec(it)?.label } ?: items.firstOrNull { it.key == cell.key }?.name
            ?: "Unavailable"
    }

    private fun pageOptions() {
        val state = layout ?: return
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "Add an app" to { openDrawer(add = true) }
        actions += "Android widgets" to ::pickWidget
        actions += "Grid, dock and fold layouts" to controls::gridOptions
        actions += "Launcher settings" to controls::options
        if (state[HomeLayout.CLOCK] == null) actions += "Add clock and date" to {
            if (addCell(HomeLayout.CLOCK, minOf(4, state.columns), 2) && appearance.clock == HomeClock.HIDDEN) {
                settings.edit { putString("clock", HomeClock.SYSTEM.name) }
                recreate()
            }
        }
        if (state[HomeLayout.BATTERY] == null) actions += "Add battery widget" to {
            addCell(HomeLayout.BATTERY, 2, 1)
        }
        if (state.pages < HomeLayout.MAX_PAGES) actions += "Add page" to {
            save(state.copy(pages = state.pages + 1), state.pages)
        }
        state.removeEmptyPage(currentPage)?.let { next ->
            actions += "Remove empty page" to { save(next) }
        }
        val here = state.cells.filter { it.page == currentPage }
        if (here.isNotEmpty()) actions += "Edit items" to {
            menu("Edit items", here.map { cell ->
                title(cell) to { workspace.select(cell); cellOptions(cell) }
            })
        }
        actions += "Home settings" to ::options
        menu("Home  ·  Page ${currentPage + 1}", actions)
    }

    private fun cellOptions(cell: HomeCell) {
        val state = layout ?: return
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        val item = items.firstOrNull { it.key == cell.key }
        cell.folder?.let { folder ->
            actions += "Open folder" to { showFolder(cell) }
            actions += "Rename folder" to { renameFolder(cell, folder) }
        }
        if (item != null && cell.app) {
            val others = state.cells.filter { it != cell && it.app && (it.folder?.members?.size ?: 1) < 24 }
            if (others.isNotEmpty()) actions += "Group with…" to {
                menu("Group with", others.map { target -> title(target) to {
                    state.group(cell.key, target.key)?.let { save(it, target.page) }
                } })
            }
        }
        val limits = cellLimits(cell)
        if (!limits.fixed) actions += "Resize" to {
            val sizes = mutableListOf<Pair<String, () -> Unit>>()
            for (h in limits.minH..limits.maxH) for (w in limits.minW..limits.maxW) {
                if (w == cell.w && h == cell.h) continue
                val changed = cell.copy(w = w, h = h, x = minOf(cell.x, state.columns - w),
                    y = minOf(cell.y, state.rows - h))
                val next = state.place(changed) ?: continue
                sizes += "$w × $h" to { save(next); workspace.select(changed) }
            }
            if (sizes.isEmpty()) note("Move to a free space to resize.") else menu("Resize ${title(cell)}", sizes)
        }
        actions += "Move to page" to {
            val pages = mutableListOf<Pair<String, () -> Unit>>()
            for (p in 0..minOf(state.pages, HomeLayout.MAX_PAGES - 1)) {
                if (p == cell.page) continue
                val next = state.remove(cell.key).add(cell.key, p, cell.w, cell.h, cell.folder) ?: continue
                val moved = next[cell.key] ?: continue
                if (moved.page != p) continue
                pages += (if (p == state.pages) "New page" else "Page ${p + 1}") to {
                    save(next, p)
                    workspace.select(moved)
                }
            }
            if (pages.isEmpty()) note("No free space on another page.") else menu("Move ${title(cell)}", pages)
        }
        cell.widgetId?.let { id ->
            if (spec(id)?.reconfigurable == true) actions += "Widget settings" to { widgets.configure(id) }
        }
        actions += "Remove from Home" to {
            save(state.remove(cell.key))
            cell.widgetId?.let { id ->
                widgetViews.remove(id)
                if (id !in HomeProfiles.widgetIds(HomeProfiles.read(settings.all).values)) widgets.remove(id)
            }
        }
        if (item != null) actions.addAll(launchActions(item))
        menu("${title(cell)}  ·  ${cell.w} × ${cell.h}", actions)
    }

    private fun refreshDrawerGlass() {
        if (usingSystemWallpaper) {
            drawer.applyGlass(
                palette,
                HomeGlassTier.SHEET,
                backdrop = null,
                crossWindowBlur = liveCrossWindowBlur || livePerViewBlur,
                liveBlur = livePerViewBlur,
            )
        } else {
            drawer.applyGlass(
                palette,
                HomeGlassTier.SHEET,
                backdrop = if (appearance.wallpaper.isNotEmpty()) sheetBackdrop else null,
                crossWindowBlur = false,
                liveBlur = false,
            )
        }
    }

    private fun updateSystemWallpaperBlur(active: Boolean) {
        if (!usingSystemWallpaper) return
        // When per-view blur is active (Samsung One UI / Xiaomi HyperOS), the drawer blurs its own
        // surface cleanly as it slides, so window-level FLAG_BLUR_BEHIND stays off.
        val radius = if (active && liveCrossWindowBlur && !livePerViewBlur) {
            24.dp.coerceIn(1, HomeGlass.MAX_WINDOW_BLUR_PX)
        } else {
            0
        }
        window.setSystemWallpaperBlur(radius)
    }

    private fun buildDrawer() {
        drawer.canDismiss = { !grid.canScrollVertically(-1) }
        drawer.onDrag = { dragging ->
            if (dragging) hideIme()
            home.isVisible = dragging
        }
        drawer.onDismiss = ::closeDrawer
        drawer.visibility = View.GONE
        drawer.setPadding(margin, 16.dp, margin, 2.dp)
        refreshDrawerGlass()
        val input = row().apply { applyGlass(palette, HomeGlassTier.CONTROL, forcedFocus = false) }
        input.addView(iconButton(R.drawable.home_back, "Back to Home", ::closeDrawer))
        val shortcut = iconButton(R.drawable.home_terminal, "Home commands") {
            if (search.text.isEmpty()) perform("commands") else search.text.clear()
        }.apply { setColorFilter(mint) }
        search.apply {
            background = null
            hint = if (resources.configuration.screenWidthDp < 360) "Search Home" else "Apps, files and commands"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            homeField(palette)
            textSize = if (resources.configuration.screenWidthDp < 365) 12f else 14f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            doAfterTextChanged {
                val blank = it.isNullOrEmpty()
                shortcut.isVisible = !adding || !blank
                shortcut.setImageResource(if (blank) R.drawable.home_terminal else R.drawable.home_close)
                shortcut.contentDescription = if (blank) "Home commands" else "Clear search"
                filter()
            }
            setOnFocusChangeListener { _, focused ->
                input.applyGlass(palette, HomeGlassTier.CONTROL, forcedFocus = focused)
                filter()
            }
            setOnKeyListener { _, key, event ->
                if (!resultRows || matches.isEmpty() || event.isCtrlPressed ||
                    (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN)) {
                    return@setOnKeyListener false
                }
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val delta = if (key == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                    resultIndex = (resultIndex + delta).coerceIn(0, matches.lastIndex)
                    adapter.notifyDataSetChanged()
                    grid.smoothScrollToPosition(resultIndex)
                }
                true
            }
            setOnEditorActionListener { _, _, event ->
                if (event == null || event.action == KeyEvent.ACTION_DOWN) matches.getOrNull(resultIndex)?.let(::drawerItem)
                true
            }
        }
        input.addView(search, LinearLayout.LayoutParams(0, -1, 1f))
        input.addView(shortcut)
        drawer.addView(input, -1, 52.dp)
        Shelf.entries.forEach { category ->
            val tab = label(category.title, 13f).apply {
                typeface = bold
                fitControlLabel()
            }
            tab.action(category.title, focusBorder = false) {
                if (category == Shelf.GAMES && !adding && !hidden(HomeGames.library.key) && !hidden("games")) {
                    hideIme()
                    steamLibrary()
                    return@action
                }
                shelf = category
                if (search.text.isBlank()) { search.clearFocus(); hideIme() }
                filter()
            }
            tabs.addView(tab, LinearLayout.LayoutParams(0, HomeDrawerSpace.TAB_HEIGHT.dp, 1f).apply {
                if (category != Shelf.ALL) marginStart = 3.dp
            })
        }
        drawer.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = HomeDrawerSpace.TAB_GAP.dp
            bottomMargin = HomeDrawerSpace.TAB_GAP.dp
        })
        drawer.addView(addHint, -1, HomeDrawerSpace.HINT_HEIGHT.dp)
        // Measure after system insets. A landscape keyboard can leave less room
        // than screenHeightDp suggests. Keep a result tappable as the IME moves.
        drawer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            // Changing visibility during layout can leave the old space reserved.
            drawer.post {
                if (!drawer.isVisible) return@post
                val available = drawer.height - drawer.paddingTop - drawer.paddingBottom - input.height
                val space = HomeDrawerSpace((available / resources.displayMetrics.density).roundToInt(), adding)
                tabs.isVisible = space.tabs
                addHint.isVisible = space.hint
                shortcut.isVisible = !adding || search.text.isNotEmpty()
            }
        }
        grid.apply {
            numColumns = appearance.density.columns(resources.configuration.screenWidthDp)
            verticalSpacing = 8.dp
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            adapter = this@HomeActivity.adapter
            setOnItemClickListener { _, _, position, _ -> matches.getOrNull(position)?.let(::drawerItem) }
            setOnItemLongClickListener { _, _, position, _ -> matches.getOrNull(position)?.let(::holdDrawerItem); true }
            setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
                override fun onScroll(view: android.widget.AbsListView?, first: Int, visible: Int, total: Int) = Unit
                override fun onScrollStateChanged(view: android.widget.AbsListView?, state: Int) {
                    if (state == android.widget.AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) hideIme()
                }
            })
        }
        drawer.addView(empty, fill())
        grid.emptyView = empty
        drawer.addView(grid, fill())
    }

    private val gameStatus by lazy { label("", 14f, fog) }
    private fun renderer() = GameRenderer.saved(settings.getString(GameRenderer.PREFERENCE, null))

    private fun playPowder() {
        dialog?.dismiss()
        if (HomeWindowTasks.live.taskFor(SteamWindow.POWDER) != null) {
            HomeWindowActivity.play(this, HomeGames.powder)
            return
        }
        var choice = renderer()
        val explanation = column().apply {
            setPadding(20.dp, 8.dp, 20.dp, 8.dp)
        }
        fun paragraph(value: String, size: Float) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(fog)
            setPadding(0, 0, 0, 12.dp)
        }
        explanation.addView(paragraph("Play in a 720p game window. First use downloads about 22 MB for the developer’s Steam build and Box64. No Steam sign-in required.", 15f))
        explanation.addView(paragraph("Auto tries a compatible renderer and remembers a successful start. Choose another if the game looks wrong.", 14f))
        val options = row()
        fun updateChoice() {
            GameRenderer.entries.forEachIndexed { index, mode ->
                (options.getChildAt(index) as TextView).apply {
                    isSelected = mode == choice
                    setTextColor(fog)
                    applyGlass(palette, if (isSelected) HomeGlassTier.ACTIVE_TAB else HomeGlassTier.CONTROL)
                }
            }
        }
        for (mode in GameRenderer.entries) {
            val button = label(mode.title, 13f).apply {
                isSingleLine = false
                maxLines = 2
                action(mode.title, focusBorder = false) { choice = mode; updateChoice() }
            }
            options.addView(button, LinearLayout.LayoutParams(0, 52.dp, 1f).apply {
                marginStart = 2.dp
                marginEnd = 2.dp
            })
        }
        updateChoice()
        explanation.addView(options)
        dialog = AlertDialog.Builder(this)
            .setView(android.widget.ScrollView(this).apply { addView(explanation) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Play") { _, _ ->
                settings.edit { putString(GameRenderer.PREFERENCE, choice.id) }
                gameStatus.text = "Game window  ·  ${choice.title}"
                runCatching { HomeWindowActivity.play(this, HomeGames.powder) }
                    .onFailure { note("Could not open the game window.") }
            }
            .setNeutralButton("Open in Desktop") { _, _ ->
                settings.edit { putString(GameRenderer.PREFERENCE, choice.id) }
                gameStatus.text = "Desktop  ·  ${choice.title}"
                runCatching { WorkspaceRouting.desktopApp(this, choice.id) }
                    .onFailure { note("Could not start Desktop.") }
            }.showHome(HomeGames.powder.name, palette)
    }

    internal fun filter() {
        if (!drawer.isVisible) return
        empty.text = if (shelf == Shelf.GAMES && search.text.isBlank()) "No games found" else "No matches"
        val query = search.text.toString()
        resultIndex = 0
        val rows = query.isNotBlank()
        if (rows != resultRows) {
            resultRows = rows
            grid.numColumns = if (rows) 1 else appearance.density.columns(resources.configuration.screenWidthDp)
            grid.verticalSpacing = if (rows) 4.dp else 8.dp
        }
        val extras = if (adding || !rows) emptyList() else {
            val store = if (hidden(HomeGames.store.key)) null else SteamStore.suggestion(shelf, query)
            when {
                store != null -> listOf(store)
                shelf == Shelf.ALL -> controls.results(query)
                else -> emptyList()
            }
        }
        matches = HomeLibrary.filter(items, shelf, query).filterNot {
            hidden(it.key) || (adding && layout?.pinned(it.key) == true) ||
                (shelf == Shelf.GAMES && !adding && !hidden(HomeGames.library.key) && !hidden("games") &&
                    !HomeGames.otherGame(it))
        } + extras
        Shelf.entries.forEachIndexed { index, tab ->
            val selected = shelf == tab
            (tabs.getChildAt(index) as TextView).apply {
                isSelected = selected
                setTextColor(fog)
                applyGlass(palette, if (selected) HomeGlassTier.ACTIVE_TAB else HomeGlassTier.CONTROL)
            }
        }
        adapter.notifyDataSetChanged()
        grid.setSelection(0)
    }

    private inner class AppsAdapter : BaseAdapter() {
        override fun getCount() = matches.size
        override fun getItem(position: Int) = matches[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = getItem(position)
            val key = Triple(item, caption(item), revision) to resultRows
            val reuse = convertView?.takeIf { it.tag == key }
            if (!resultRows) return reuse ?: tile(item, true).apply { tag = key }
            val view = reuse ?: resultRow(item).apply { tag = key }
            val active = position == resultIndex && search.hasFocus()
            view.applyGlass(palette, if (active) HomeGlassTier.ACTIVE_TAB else HomeGlassTier.CONTROL, forcedFocus = active)
            return view
        }
    }

    // File and command names need more room than a single drawer column.
    private fun resultRow(item: HomeItem) = row().apply {
        val source = caption(item)
        contentDescription = "${item.name}, $source"
        setPadding(4.dp, 2.dp, 12.dp, 2.dp)
        addView(tile(item, false, docked = true, flatGlyph = true).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }, 50.dp, 50.dp)
        addView(column().apply {
            setPadding(8.dp, 0, 0, 0)
            val command = item.key.startsWith("@command/")
            addView(label(item.name, if (command) 14f else 16f).apply {
                if (command) typeface = bold
                gravity = Gravity.START
                if (item.key.startsWith("@file/")) ellipsize = TextUtils.TruncateAt.MIDDLE
            }, -1, -2)
            if (!command) addView(label(source, 12f, mint).apply {
                typeface = mono
                gravity = Gravity.START
            }, -1, -2)
        }, flex())
    }

    private fun caption(item: HomeItem) = when {
        SteamWindow.live(item, running) -> "Steam · Resume"
        item.steamId != null -> "Steam · Play"
        item.key == HomeGames.powder.key -> gameStatus.text.toString()
        item.source == "Steam" -> "Steam"
        item.route == HomeRoute.CONFIRM_DESKTOP -> "Desktop"
        item.route == HomeRoute.WINDOW && item.desktopId in running -> "Running"
        else -> item.source
    }

    private fun tile(
        item: HomeItem, detail: Boolean, placement: HomeCell? = null,
        docked: Boolean = false, thumbnail: Boolean = false, flatGlyph: Boolean = false,
    ): View {
        val large = placement != null && (placement.w > 1 || placement.h > 1)
        val cell = object : LinearLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                if (!detail) {
                    val width = MeasureSpec.getSize(widthMeasureSpec)
                    val height = MeasureSpec.getSize(heightMeasureSpec)
                    val caption = getChildAt(1)
                    val labelRoom = (caption as? TextView)?.let { it.lineHeight + 8.dp } ?: 0
                    val show = caption != null && height >= 40.dp + labelRoom
                    caption?.isVisible = show
                    val space = when {
                        large || workspace.selection?.key == item.key -> 21.dp
                        compact && placement != null -> 4.dp
                        else -> 8.dp
                    }
                    val side = if (thumbnail) (minOf(width, height) - 2.dp).coerceAtLeast(1)
                        else minOf(if (large) 102.dp else if (wide) 60.dp else 54.dp,
                            width - 12.dp, height - space - if (show) labelRoom else 0).coerceAtLeast(12.dp)
                    val face = getChildAt(0)
                    face.layoutParams.width = side
                    face.layoutParams.height = side
                    if (face is FrameLayout) {
                        face.getChildAt(0).layoutParams.width = side
                        face.getChildAt(0).layoutParams.height = side
                    }
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val vertical = if (detail) 6.dp else 2.dp
            if (!thumbnail) setPadding(2.dp, vertical, 2.dp, vertical)
            if (large) {
                applyGlass(palette, HomeGlassTier.CHROME, paneBackdrop, liveBlur = liveHomeBlur)
            }
            contentDescription = if (item.key == "desktop") item.launcherName else "${item.name}, ${caption(item)}"
        }
        val size = when {
            thumbnail -> 21
            compact && !detail -> 36
            detail -> (if (wide) 54 else 48) + appearance.density.offset
            else -> 54
        }
        val icon = ImageView(this)
        val override = settings.getString("icon/${item.key}", null)
        val pack = controls.pack
        val glyph = when (override?.takeIf { it.startsWith("glyph.") }?.removePrefix("glyph.") ?: item.key) {
            "desktop" -> R.drawable.home_desktop to mint
            "terminal" -> R.drawable.home_terminal to palette.green
            "agent" -> R.drawable.home_agent to palette.purple
            "games" -> R.drawable.home_games to palette.orange
            HomeGames.powder.key -> R.drawable.home_games to palette.yellow
            HomeGames.client.key -> R.drawable.home_games to mint
            HomeGames.library.key -> R.drawable.home_games to palette.purple
            HomeGames.store.key -> R.drawable.home_store to palette.green
            "app/vector-run", "app_play" -> R.drawable.home_play to palette.purple
            else -> when {
                item.key.startsWith("@steam/") -> R.drawable.home_store to palette.green
                item.steamId != null && item.key.startsWith("app/omdroid-steam-") -> R.drawable.home_play to palette.green
                item.key.startsWith("@command/") -> R.drawable.home_terminal to mint
                item.key.startsWith("@file/") -> R.drawable.home_search to palette.orange
                else -> null
            }
        }
        if (glyph != null && (override == null || override.startsWith("glyph.") || pack == null)) {
            // Built-in glyphs sit directly on the dock or result background.
            // Keep a tinted frosted glass tile on the wallpaper, in the drawer, in a drag and for custom icons.
            val flat = flatGlyph && override == null
            if (!flat) {
                val onHome = !detail && !docked && !thumbnail
                val liveBackdrop = if (onHome) paneBackdrop else null
                val useLive = onHome && liveHomeBlur
                icon.applyGlassSpec(
                    palette.tintedTileSpec(glyph.second, hasBackdrop = liveBackdrop != null || useLive),
                    liveBackdrop,
                    liveBlur = useLive,
                    tier = HomeGlassTier.TILE,
                )
            }
            icon.setImageResource(glyph.first)
            icon.setColorFilter(glyph.second)
            val pad = when {
                flat -> (size / 7).dp
                compact && placement != null && !large -> 3.dp
                else -> (size / 5).dp
            }
            icon.setPadding(pad, pad, pad, pad)
        } else {
            val onHome = !detail && !docked && !thumbnail
            val liveBackdrop = if (onHome) paneBackdrop else null
            val useLive = onHome && liveHomeBlur
            val tilePad = when {
                thumbnail -> 1.dp
                compact && placement != null && !large -> 2.dp
                else -> 6.dp
            }
            fun applyTileChrome(fullBleed: Boolean) {
                icon.scaleType = ImageView.ScaleType.FIT_CENTER
                if (fullBleed) {
                    HomeGlass.clearLiveViewBlur(icon)
                    icon.background = null
                    icon.setPadding(0, 0, 0, 0)
                } else {
                    icon.applyGlass(palette, HomeGlassTier.TILE, liveBackdrop, liveBlur = useLive)
                    icon.setPadding(tilePad, tilePad, tilePad, tilePad)
                }
            }
            val cached = if (pack == null && override == null) apps.cachedTileIcon(item.key) else null
            if (cached != null) {
                applyTileChrome(cached.fullBleed)
                icon.setImageDrawable(cached.drawable)
            } else {
                icon.setImageResource(R.drawable.ic_launcher_foreground)
                if (item.android) {
                    icon.background = homeGlass(palette, HomeGlassTier.TILE)
                    icon.setPadding(tilePad, tilePad, tilePad, tilePad)
                } else {
                    applyTileChrome(fullBleed = false)
                }
                lifecycleScope.launch {
                    val image = withContext(workers) {
                        pack?.tileIcon(item.key, override, resources) ?: apps.tileIcon(item.key)
                    }
                    if (image != null) {
                        applyTileChrome(image.fullBleed)
                        icon.setImageDrawable(image.drawable)
                    } else if (item.android) {
                        applyTileChrome(fullBleed = false)
                    }
                }
            }
        }
        val live = SteamWindow.live(item, running) || (item.route == HomeRoute.WINDOW && item.desktopId in running)
        val needsDesktop = (item.route == HomeRoute.CONFIRM_DESKTOP && item.steamId == null) ||
            item.route == HomeRoute.STEAM_CLIENT
        val amber = palette.yellow
        val notification = item.android && item.key.removePrefix("android/").substringBeforeLast('/') in dotsFor
        if (!thumbnail && (notification || live || (!detail && needsDesktop))) {
            val tile = FrameLayout(this)
            tile.addView(icon, size.dp, size.dp)
            val badge = if (live || notification) {
                View(this).apply { background = homeBox(if (notification) palette.orange else mint) }
            } else {
                ImageView(this).apply {
                    background = homeBox(amber)
                    setPadding(4.dp, 4.dp, 4.dp, 4.dp)
                    setImageResource(R.drawable.home_desktop)
                    setColorFilter(ink)
                }
            }
            val width = if (live || notification) 13.dp else 23.dp
            val gravity = if (notification) Gravity.TOP else Gravity.BOTTOM
            tile.addView(badge, FrameLayout.LayoutParams(width, width, Gravity.END or gravity))
            cell.addView(tile, size.dp, size.dp)
        } else cell.addView(icon, size.dp, size.dp)
        if (detail) {
            // Browser links already have a source line. Preserve custom aliases and
            // keep the full catalogue title in search results and accessibility.
            val title = if (item.route == HomeRoute.WEB && item.name == HomeWebApps.title(item.desktopId))
                item.name.removeSuffix(" (Web)") else item.name
            val name = label(title, 13f).apply {
                isSingleLine = false
                maxLines = 2
                includeFontPadding = false
                setShadowLayer(1.5f * resources.displayMetrics.density, 0f, resources.displayMetrics.density * 0.5f, ink)
            }
            val source = label(if (item.route == HomeRoute.GAMES) "Steam" else caption(item), 11f, when {
                needsDesktop -> amber
                item.android -> fog
                else -> mint
            }).apply {
                typeface = mono
                includeFontPadding = false
                setShadowLayer(1.5f * resources.displayMetrics.density, 0f, resources.displayMetrics.density * 0.5f, ink)
            }
            // GridView expects uniform row heights even when long names wrap.
            cell.addView(column().apply {
                setPadding(0, 6.dp, 0, 0)
                addView(name, -1, -2)
                addView(source, -1, -2)
            }, -1, 6.dp + 2 * name.lineHeight + source.lineHeight)
        } else if (appearance.labels && !docked && !thumbnail) cell.addCaption(item.name)
        if (large) {
            return FrameLayout(this).apply {
                setPadding(5.dp, 5.dp, 5.dp, 5.dp)
                contentDescription = cell.contentDescription
                addView(cell, -1, -1)
            }
        }
        return cell
    }

    // Subtle frosted caption tags stay legible over light, dark and moving wallpapers.
    private fun LinearLayout.addCaption(title: String) {
        addView(label(title, 12f).apply {
            includeFontPadding = false
            setPadding(6.dp, 2.dp, 6.dp, 2.dp)
            setShadowLayer(2f * resources.displayMetrics.density, 0f, resources.displayMetrics.density, ink)
            applyGlass(palette, HomeGlassTier.PILL, paneBackdrop, liveBlur = liveHomeBlur)
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 4.dp })
    }

    private fun hideIme() { ime.hideSoftInputFromWindow(search.windowToken, 0) }

    private fun drawerItem(item: HomeItem) {
        if (adding) addCell(item.key) else open(item)
    }

    private fun holdDrawerItem(item: HomeItem) {
        drag.arm(item, drawer = true) { itemOptions(item) }
    }

    private fun openDrawer(category: Shelf = Shelf.ALL, keyboard: Boolean = false, add: Boolean = false) {
        adding = add
        addHint.text = "Tap to add to page ${currentPage + 1} or hold and drag"
        addHint.isVisible = add
        workspace.select(null)
        drawer.resetDrag()
        shelf = category
        home.visibility = View.INVISIBLE
        drawer.isVisible = true
        updateSystemWallpaperBlur(true)
        filter()
        if (keyboard) {
            search.requestFocus()
            search.post { if (search.isShown) ime.showSoftInput(search, 0) }
        } else {
            search.clearFocus()
            grid.requestFocus()
        }
    }

    internal fun closeDrawer() {
        drawer.resetDrag()
        hideIme()
        drawer.isVisible = false
        updateSystemWallpaperBlur(false)
        adding = false
        search.text.clear()
        search.clearFocus()
        home.isVisible = true
    }

    private fun open(item: HomeItem) {
        hideIme()
        runCatching {
            when (item.route) {
                HomeRoute.RESULT -> if (item.key.startsWith("@steam/")) {
                    steam.launch(Intent(this, SteamActivity::class.java)
                        .putExtra(SteamActivity.QUERY, item.key.removePrefix("@steam/")))
                } else controls.run(item)
                HomeRoute.DESKTOP -> WorkspaceRouting.desktop(this)
                HomeRoute.STORE -> if (item.key == HomeGames.library.key) steamLibrary() else steam.launch(Intent(this, SteamActivity::class.java))
                HomeRoute.STEAM_CLIENT -> confirmSteamClient()
                HomeRoute.POWDER -> playPowder()
                HomeRoute.GAMES -> if (!hidden(HomeGames.library.key)) steamLibrary() else {
                    search.text.clear()
                    openDrawer(Shelf.GAMES)
                }
                HomeRoute.AGENT -> target(TensorFoldActivity::class.java)
                HomeRoute.TERMINAL -> target(WorkspaceTerminalActivity::class.java)
                HomeRoute.ANDROID -> apps.open(item.key, false)
                HomeRoute.WEB -> HomeWebActivity.open(this, item.desktopId)
                HomeRoute.WINDOW -> HomeWindowActivity.open(this, item.desktopId, item.name)
                HomeRoute.CONFIRM_DESKTOP -> selectGame(item.key, item.steamId)
            }
        }.onFailure { note("Could not open ${item.name}. Refreshing apps."); reload(true) }
    }

    private fun steamLibrary() {
        steam.launch(Intent(this, SteamActivity::class.java).putExtra(SteamActivity.LIBRARY, true))
    }

    private val steam = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        when (val key = data.getStringExtra(SteamActivity.ACTION)) {
            HomeGames.client.key -> if (!hidden(HomeGames.client.key)) confirmSteamClient()
            SteamActivity.OTHER_GAMES -> {
                search.text.clear()
                openDrawer(Shelf.GAMES)
            }
            "games" -> if (!hidden("games")) confirmLibrary()
            null -> Unit
            else -> selectGame(key, data.getStringExtra(SteamActivity.STEAM_ID),
                data.getBooleanExtra(SteamActivity.DESKTOP, false))
        }
    }

    // Both a Home tile and a result from SteamActivity must still identify the
    // same local game. Nothing from a Store page can supply a launch request.
    private fun selectGame(key: String, steamId: String?, desktop: Boolean = false) {
        pendingGame?.cancel()
        pendingGame = lifecycleScope.launch {
            val current = withContext(catalogWorker) { apps.read(false) }
            val game = SteamStore.selected(current, key, steamId)
            when {
                game == null || hidden(key) -> {
                    note("Game unavailable. Refresh Games → Library.")
                    reload(false)
                }
                game.route == HomeRoute.POWDER -> playPowder()
                desktop || game.steamId == null -> confirmDesktop(game.name) {
                    WorkspaceRouting.desktopApp(this@HomeActivity, game.desktopId)
                }
                else -> openSteamGame(game)
            }
        }
    }

    private suspend fun openSteamGame(game: HomeItem) {
        val id = requireNotNull(game.steamId)
        val key = SteamWindow.key(id)
        fun play() {
            runCatching { HomeWindowActivity.play(this, game) }
                .onFailure { note("Could not start the game. Try Open in Desktop.") }
        }
        if (HomeWindowTasks.live.taskFor(key) != null || !ProotService.isDesktopRunning()) return play()
        // A background download can leave Steam on Desktop. Ask before
        // switching displays and only target the exact client reviewed here.
        val instance = withContext(catalogWorker) { HomeLibrary.steamInstance(filesDir) } ?: return play()
        dialog?.dismiss()
        val checking = AlertDialog.Builder(this)
            .setMessage("Checking Steam for active downloads…")
            .setNegativeButton("Cancel") { _, _ -> pendingGame?.cancel() }
            .showHome(game.name, palette)
        checking.setOnCancelListener { pendingGame?.cancel() }
        dialog = checking
        // Pinned games can launch long after Android last viewed the library.
        val exit = try {
            withTimeoutOrNull(8_000L) {
                withContext(catalogWorker) {
                    if (!HomeLibrary.requestSteam(filesDir, titles = false)) return@withContext null
                    while (HomeLibrary.steamPending(filesDir)) delay(200)
                    val shelf = SteamShelf.parse(HomeLibrary.steamStatus(filesDir)) { null }
                    if (instance == HomeLibrary.steamInstance(filesDir)) SteamControl.exitForPlay(instance, shelf)
                    else null
                }
            }
        } finally {
            checking.dismiss()
        } ?: return play()
        dialog = AlertDialog.Builder(this)
            .setMessage("Steam is open in Desktop. Exit Steam to play ${game.name} in its own window. " +
                "Save any running games first. Desktop will stay open.")
            .setNeutralButton("Play in Desktop") { _, _ -> selectGame(game.key, id, desktop = true) }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Exit Steam and play") { _, _ ->
                pendingGame?.cancel()
                pendingGame = lifecycleScope.launch {
                    val progress = AlertDialog.Builder(this@HomeActivity)
                        .setMessage("Waiting for Steam to finish syncing and close…")
                        .setNegativeButton("Stop waiting") { _, _ -> pendingGame?.cancel() }
                        .showHome("Opening ${game.name}", palette)
                    progress.setOnCancelListener { pendingGame?.cancel() }
                    dialog = progress
                    val ready = try {
                        withTimeoutOrNull(25_000L) {
                            withContext(catalogWorker) {
                                if (!ProotService.isDesktopRunning() || instance != HomeLibrary.steamInstance(filesDir) ||
                                    !HomeLibrary.control(filesDir, exit))
                                    return@withContext false
                                var sent: Boolean? = null
                                while (sent == null) {
                                    delay(300)
                                    sent = exit.delivered(HomeLibrary.receipt(filesDir))
                                }
                                sent && SteamStore.selected(apps.read(false), game.key, id) != null
                            }
                        } == true
                    } finally {
                        progress.dismiss()
                    }
                    if (ready && !hidden(game.key)) play()
                    else note("Couldn’t switch Steam. Finish any game, prompt or download, then retry.")
                }
            }.showHome("Switch Steam to this game?", palette)
    }

    private fun confirmSteamClient() {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this)
            .setMessage("Open Valve’s ARM64 client in Omarchy Desktop on this device. " +
                "First setup downloads about 600 MB. Allow 4 GB free before games and Proton.\n\n" +
                "Sign in only in Steam. Other Linux apps share the guest and can access your Steam files.\n\n" +
                "For Windows games, check compatibility under Games → Manage. " +
                "Enable Steam Input under Games → Controller before starting Desktop to navigate Steam. " +
                "Launch games directly from Home for Xbox controls.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open in Desktop") { _, _ ->
                runCatching { WorkspaceRouting.desktopApp(this, HomeGames.STEAM_CLIENT_ID) }
                    .onFailure { note("Could not start Desktop.") }
            }.showHome("Steam Client  ·  Preview", palette)
    }

    private fun confirmLibrary() = confirmDesktop("The Linux game library") {
        WorkspaceRouting.desktop(this, games = true)
    }

    private fun confirmDesktop(name: String, launch: () -> Unit) {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this)
            .setMessage("$name uses the Linux desktop for this game session.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open Desktop") { _, _ ->
                runCatching(launch).onFailure { note("Could not open Desktop.") }
            }.showHome("Open Omarchy Desktop?", palette)
    }

    private fun target(activity: Class<*>) {
        startActivity(Intent(this, activity).setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    internal fun note(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    internal fun menu(title: String, actions: List<Pair<String, () -> Unit>>) {
        dialog?.dismiss()
        val sheet = Dialog(this)
        dialog = sheet
        sheet.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val panel = column().apply {
            setPadding(12.dp, 10.dp, 12.dp, 12.dp)
        }
        val top = row()
        top.addView(label(title, 17f, mint).apply {
            typeface = bold
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(14.dp, 0, 0, 0)
            isAccessibilityHeading = true
        }, flex())
        top.addView(iconButton(R.drawable.home_close, "Close menu") { sheet.dismiss() }, 48.dp, 48.dp)
        panel.addView(top, -1, 48.dp)
        val list = column()
        for ((name, run) in actions) {
            list.addView(label(name, 14f).apply {
                typeface = mono
                isSingleLine = false
                maxLines = 2
                minimumHeight = 52.dp
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                applyGlass(palette, HomeGlassTier.CONTROL)
                setPadding(16.dp, 0, 12.dp, 0)
                action(name, focusBorder = false) {
                    sheet.dismiss()
                    runCatching { run() }.onFailure { note("Unavailable on this device") }
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4.dp })
        }
        panel.addView(android.widget.ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(-1, -2, 1f))
        val menuGravity = if (wide) Gravity.CENTER else Gravity.BOTTOM
        val menuBackdrop = if (HomeGlass.dialogLiveBlurEnabled(this)) null else dialogBackdrop()
        sheet.setContentView(panel)
        sheet.window?.apply {
            applyDialogGlass(this@HomeActivity, palette, menuBackdrop, gravityHint = menuGravity)
            setGravity(menuGravity)
            if (!wide) attributes = attributes.also { it.y = 18.dp }
            setLayout(minOf(450.dp, windowManager.currentWindowMetrics.bounds.width() - 32.dp), -2)
        }
        sheet.show()
    }

    private val pickCustomPhoto = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        importingPhoto?.cancel()
        importingPhoto = lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { HomeWallpapers.importToDraft(applicationContext, uri) }
            if (ok) {
                (dialog as? HomeSettingsDialog)?.onCustomPhotoImported()
            } else {
                note("Could not load that image.")
            }
        }
    }

    internal fun options() = showOptions(null)

    private fun showOptions(saved: Bundle?) {
        dialog?.dismiss()
        if (saved == null) HomeWallpapers.clearDraft(this)
        val current = appearance.forLayout(layout)
        dialog = HomeSettingsDialog(
            this, current, saved,
            pickCustomPhoto = {
                runCatching { pickCustomPhoto.launch(arrayOf("image/*")) }
                    .onFailure { note("No photo picker available on this device.") }
            },
            applySettings = { selected, resetPins, links, photoAction ->
                var next = layout
                if (resetPins) next = next?.resetApps(defaultPins())
                if (selected.clock != current.clock) {
                    next = when {
                        selected.clock == HomeClock.HIDDEN -> next?.remove(HomeLayout.CLOCK)
                        next?.get(HomeLayout.CLOCK) != null -> next
                        else -> next?.add(HomeLayout.CLOCK, currentPage, minOf(4, next.columns), 2)
                    }
                }
                if (next == null) {
                    note("No space. Free a page before applying changes.")
                    return@HomeSettingsDialog
                }
                val finalSelection = when (photoAction) {
                    CustomPhotoAction.COMMIT_DRAFT -> {
                        if (HomeWallpapers.commitDraft(this)) {
                            selected
                        } else {
                            note("Could not save custom photo.")
                            if (selected.isCustomPhoto && !HomeWallpapers.hasCommitted(this)) {
                                selected.copy(wallpaper = selected.theme.wallpaper)
                            } else {
                                selected
                            }
                        }
                    }
                    CustomPhotoAction.REMOVE -> {
                        HomeWallpapers.removeCommitted(this)
                        if (selected.isCustomPhoto) selected.copy(wallpaper = selected.theme.wallpaper) else selected
                    }
                    CustomPhotoAction.KEEP -> {
                        HomeWallpapers.clearDraft(this)
                        selected
                    }
                }
                runCatching { links.save(this) }.onFailure { note("Could not change web link settings.") }
                settings.edit {
                    finalSelection.values().forEach { (key, value) ->
                        // Hiding a clock removes only this profile’s cell. Keep the shared time format.
                        if (key == "clock" && finalSelection.clock == HomeClock.HIDDEN) return@forEach
                        when (value) {
                            is Boolean -> putBoolean(key, value)
                            is String -> putString(key, value)
                        }
                    }
                    if (resetPins) remove("pins")
                    if (finalSelection.swipeSearch != appearance.swipeSearch) remove("gesture/UP")
                }
                if (finalSelection.theme.id != current.theme.id || finalSelection.syncDesktopTheme != current.syncDesktopTheme) {
                    pushThemeToDesktopAsync(finalSelection)
                }
                if (next != layout) save(next)
                if (finalSelection != current || photoAction != CustomPhotoAction.KEEP) recreate()
            },
            shortcuts = listOf(
                "Launcher settings" to controls::options,
                "Choose default home app" to { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) },
                "Desktop and controller settings" to { target(WorkspaceActivity::class.java) },
                "Android settings" to { startActivity(Intent(Settings.ACTION_SETTINGS)) },
            ),
        ).apply { show() }
    }

    private fun itemOptions(item: HomeItem) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (item.route == HomeRoute.RESULT) { open(item); return }
        val cell = layout?.get(item.key)
        if (cell != null) {
            actions += "Edit on page ${cell.page + 1}" to {
                closeDrawer()
                workspace.showPage(cell.page)
                workspace.select(cell)
            }
            actions += "Unpin from Home" to { layout?.let { save(it.remove(item.key)) }; closeDrawer() }
        } else if (layout?.pinned(item.key) == true) {
            actions += "Move to this page" to { extract(item.key) }
        } else {
            actions += "Pin to Home" to { addCell(item.key) }
        }
        actions.addAll(launchActions(item))
        menu("${item.name} · ${caption(item)}", actions)
    }

    internal fun launchActions(item: HomeItem): List<Pair<String, () -> Unit>> {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (item.route == HomeRoute.STORE) {
            actions += "Saved games" to { steam.launch(Intent(this, SteamActivity::class.java)
                .putExtra(SteamActivity.SAVED, true)) }
            if (item.key != HomeGames.library.key && !hidden(HomeGames.library.key)) actions += "Steam library" to ::steamLibrary
        }
        if (item.key == "games") {
            if (!hidden(HomeGames.store.key)) actions += "Steam Store" to { open(HomeGames.store) }
            if (!hidden(HomeGames.library.key)) actions += "Downloads" to {
                steam.launch(Intent(this, SteamActivity::class.java).putExtra(SteamActivity.DOWNLOADS, true))
            }
            actions += "Controller" to { startActivity(WorkspaceActivity.controller(this)) }
            actions += "Linux game library" to ::confirmLibrary
        }
        if (item.route == HomeRoute.WINDOW || item.route == HomeRoute.WEB) {
            actions += "Open in Omarchy Desktop" to { WorkspaceRouting.desktopApp(this, item.desktopFallbackId) }
        }
        if (item.android) {
            actions.addAll(apps.shortcuts(item.key))
            actions += "App info" to { apps.open(item.key, true) }
            if (apps.uninstallPackage(item.key) != null) actions += "Uninstall…" to { requestUninstall(item.key) }
        }
        layout?.let { state ->
            if (item.key !in state.dock && state.dock.size < HomeLayout.MAX_DOCK) {
                actions += "Move to dock" to {
                    state.pinDock(item.key)?.let { save(it); closeDrawer() }
                }
            }
        }
        actions.addAll(controls.edit(item))
        if (item.steamId != null) {
            actions += "Play" to { open(item) }
            actions += "Graphics…" to { dialog = GameGraphics.show(this, item, palette) }
            actions += "Open in Desktop…" to { selectGame(item.key, item.steamId, desktop = true) }
        } else {
            actions += (if (item.route == HomeRoute.CONFIRM_DESKTOP) "Open in Desktop…" else "Open") to { open(item) }
        }
        return actions
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (workspace.draggingApp && event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            drag.cancelDrag()
            return true
        }
        if (event.isCtrlPressed && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_K -> perform("search")
                KeyEvent.KEYCODE_SLASH -> perform("commands")
                KeyEvent.KEYCODE_COMMA -> options()
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    closeDrawer()
                    workspace.showPage(currentPage + if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
                }
                else -> return super.dispatchKeyEvent(event)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!drawer.isVisible && keyCode == KeyEvent.KEYCODE_ESCAPE && workspace.selection != null) {
            workspace.select(null)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && drawer.isVisible) {
            closeDrawer()
            return true
        }
        if (!search.hasFocus() && !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed &&
            event.isPrintingKey && event.unicodeChar > 32) {
            if (!drawer.isVisible) openDrawer()
            search.requestFocus()
            search.append(String(Character.toChars(event.unicodeChar)))
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    internal fun refreshTiles() {
        revision++
        drawLayout()
        adapter.notifyDataSetChanged()
    }

    private fun hidden(key: String) = settings.getBoolean("hidden/$key", false)

    internal fun pickWidget() = widgets.pick(workspace.cellWidthDp, workspace.cellHeightDp)

    internal fun perform(action: String) {
        when (action) {
            "none" -> Unit
            "drawer" -> openDrawer()
            "search", "commands" -> {
                openDrawer(keyboard = true)
                search.setText(if (action == "commands") ">" else "")
                search.setSelection(search.length())
            }
            "options" -> options()
            "add" -> pageOptions()
            else -> items.firstOrNull { it.key == action }?.let(::open) ?: note("App unavailable")
        }
    }

    internal fun confirm(title: String, message: String, proceed: () -> Unit) {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this).setMessage(message)
            .setNegativeButton("Cancel", null).setPositiveButton("Continue") { _, _ ->
                runCatching(proceed).onFailure { note("Unavailable on this device") }
            }.showHome(title, palette)
    }

    internal fun prompt(title: String, value: String, hint: String, commit: (String) -> Unit) {
        dialog?.dismiss()
        val field = EditText(this).apply {
            homeField(palette)
            isSingleLine = true
            filters = arrayOf(android.text.InputFilter.LengthFilter(48))
            setText(value)
            selectAll()
            this.hint = hint
        }
        val box = FrameLayout(this).apply { setPadding(24.dp, 8.dp, 24.dp, 8.dp); addView(field) }
        dialog = AlertDialog.Builder(this).setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val text = field.text.toString().trim()
                if (text.isEmpty() || homeLabel(text)) commit(text) else note("Invalid name")
            }.showHome(title, palette)
    }

    internal fun chooseApp(title: String, exclude: List<String> = emptyList(), choose: (HomeItem) -> Unit) {
        val choices = items.filterNot { hidden(it.key) || it.key in exclude }
            .sortedBy { it.name.lowercase() }
        if (choices.isEmpty()) return note("No available apps")
        menu(title, choices.map { item -> "${item.name}  ·  ${caption(item)}" to { choose(item) } })
    }

    internal fun extract(key: String) {
        val next = layout?.remove(key)?.add(key, currentPage)
        val cell = next?.get(key) ?: return note("No space on Home")
        closeDrawer()
        save(next, cell.page)
        workspace.select(cell)
    }

    private fun folderTile(cell: HomeCell, catalog: Map<String, HomeItem>): View {
        val folder = checkNotNull(cell.folder)
        val face = column().apply {
            applyGlass(palette, HomeGlassTier.CHROME, paneBackdrop, liveBlur = liveHomeBlur)
            setPadding(5.dp, 5.dp, 5.dp, 5.dp)
        }
        val rows = if (folder.members.size <= 2) 1 else 2
        repeat(rows) { y ->
            val line = row()
            repeat(2) { x ->
                val item = folder.members.getOrNull(y * 2 + x)?.let(catalog::get)
                val view = item?.let { tile(it, false, thumbnail = true) } ?: View(this)
                view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                line.addView(view, LinearLayout.LayoutParams(0, -1, 1f))
            }
            face.addView(line, fill())
        }
        return object : LinearLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = MeasureSpec.getSize(widthMeasureSpec)
                val h = MeasureSpec.getSize(heightMeasureSpec)
                val caption = getChildAt(1) as? TextView
                val labelHeight = (caption?.lineHeight ?: 0) + 6.dp
                val show = caption != null && h >= 38.dp + labelHeight
                caption?.isVisible = show
                val side = minOf(62.dp, w - 4.dp, h - 4.dp - if (show) labelHeight else 0).coerceAtLeast(1)
                face.layoutParams.width = side
                face.layoutParams.height = side
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(face, LinearLayout.LayoutParams(0, 0))
            if (appearance.labels) addCaption(folder.title)
            action("${folder.title}, folder, ${folder.members.size} apps") { showFolder(cell) }
        }
    }

    private fun renameFolder(cell: HomeCell, folder: HomeFolder) {
        prompt("Folder name", folder.title, "Folder") { text ->
            val state = layout ?: return@prompt
            save(state.copy(cells = state.cells.map {
                if (it == cell) cell.copy(folder = folder.copy(title = text.ifBlank { "Folder" })) else it
            }))
        }
    }

    private fun showFolder(cell: HomeCell) {
        val folder = cell.folder ?: return
        val state = layout ?: return
        dialog?.dismiss()
        val sheet = Dialog(this)
        dialog = sheet
        sheet.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = column().apply {
            setPadding(16.dp, 14.dp, 16.dp, 18.dp)
        }
        val bar = row()
        bar.addView(label(folder.title, 18f, mint).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            typeface = bold
            action("Rename folder") { renameFolder(cell, folder) }
        }, flex())
        if (folder.members.size < 24) bar.addView(label("+", 24f, mint).apply {
            action("Add to folder") {
                chooseApp("Move to folder", folder.members) { item ->
                    val next = state.remove(item.key)
                    val updated = cell.copy(folder = folder.copy(members = folder.members + item.key))
                    save(next.copy(cells = next.cells.map { if (it == cell) updated else it }))
                    showFolder(updated)
                }
            }
        }, 48.dp, 48.dp)
        bar.addView(iconButton(R.drawable.home_close, "Close folder") { sheet.dismiss() }, 48.dp, 48.dp)
        box.addView(bar)
        val content = column()
        for (group in folder.members.chunked(3)) {
            val line = row()
            for (key in group) {
                val item = items.firstOrNull { it.key == key }
                val view = if (item != null) tile(item, true) else label("Unavailable", 12f)
                fun edit() {
                    val actions = mutableListOf<Pair<String, () -> Unit>>()
                    actions += "Move to page" to { extract(key) }
                    actions += "Remove from folder" to { save(state.remove(key)) }
                    if (item != null) actions.addAll(launchActions(item))
                    menu(item?.name ?: "Unavailable", actions)
                }
                view.action(item?.let { "${it.name}, ${caption(it)}" } ?: "Unavailable") {
                    if (item == null) edit() else { sheet.dismiss(); open(item) }
                }
                view.setOnLongClickListener { edit(); true }
                line.addView(view, flex())
            }
            repeat(3 - group.size) { line.addView(View(this), flex()) }
            content.addView(line)
        }
        box.addView(android.widget.ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, -2, 1f))
        val folderBackdrop = if (HomeGlass.dialogLiveBlurEnabled(this)) null else dialogBackdrop()
        sheet.setContentView(box)
        sheet.window?.apply {
            applyDialogGlass(this@HomeActivity, palette, folderBackdrop)
            setLayout(minOf(430.dp, windowManager.currentWindowMetrics.bounds.width() - 28.dp), -2)
        }
        sheet.show()
    }

    companion object {
        internal const val LAST_SYNCED_THEME = "lastSyncedDesktopTheme"
        private val themeSyncDispatcher = Dispatchers.IO.limitedParallelism(1)
        private val themeSyncScope = CoroutineScope(SupervisorJob() + themeSyncDispatcher)
    }
}
