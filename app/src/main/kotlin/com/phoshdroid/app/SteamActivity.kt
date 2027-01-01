package com.phoshdroid.app

import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputFilter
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
import android.widget.ProgressBar
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.edit
import androidx.core.graphics.drawable.toDrawable
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.phoshdroid.app.launch.GameRuntime
import com.phoshdroid.app.proot.ProotService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.function.Consumer
import kotlin.math.roundToInt

/** Private Home screen. Steam handles all account, ownership and payment flows. */
class SteamActivity : AppCompatActivity() {
    companion object {
        private val requests = SteamRequests()
        private var pendingControl: PendingControl? = null
        internal const val OTHER_GAMES = "steam.otherGames"
        internal const val ACTION = "steam.selection"
        internal const val STEAM_ID = "steam.localId"
        internal const val DESKTOP = "steam.desktop"
        internal const val QUERY = "steam.query"
        internal const val SAVED = "steam.saved"
        internal const val LIBRARY = "steam.library"
        internal const val DOWNLOADS = "steam.downloads"
    }

    private val prefs by lazy { getSharedPreferences("home", MODE_PRIVATE) }
    private val day by lazy { appearance.isDay(resources.configuration.isNightModeActive) }
    private val appearance by lazy { HomeAppearance.read(prefs.all) }
    private val usingSystemWallpaper by lazy {
        appearance.systemWallpaper && runCatching {
            getSystemService(WallpaperManager::class.java)?.isWallpaperSupported == true
        }.getOrDefault(false)
    }
    private var liveCrossWindowBlur = false
    private var livePerViewBlur = false
    private var blurListener: Consumer<Boolean>? = null
    private var systemBackdropLayer: View? = null
    private val colors by lazy { appearance.theme.forDay(day) }
    private val ink get() = colors.background
    private val accent get() = colors.accent
    private val paper get() = colors.foreground
    private val width get() = resources.configuration.screenWidthDp
    private val wide get() = width >= 680
    private val short get() = width >= 520 && resources.configuration.screenHeightDp <= 420
    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()
    private val mono by lazy { resources.getFont(R.font.jetbrains_mono_regular) }
    private val bold by lazy { resources.getFont(R.font.jetbrains_mono_bold) }
    private val region = SteamStore.country(Locale.getDefault().country)
    private val browser by lazy { column() }
    private val panel by lazy { column() }
    private val stage by lazy { FrameLayout(this).apply { setBackgroundColor(ink) } }
    private val gamesBackdrop by lazy { HomeBackdrop(stage) }
    private val tabs by lazy { row() }
    private val tools by lazy { column() }
    private val filters by lazy { row() }
    private val searchBar by lazy { row() }
    private val search by lazy { EditText(this) }
    private val notice by lazy { column() }
    private val grid by lazy { GridView(this) }
    private val library by lazy { column() }
    private val libraryScroll by lazy { ScrollView(this) }
    private val adapter = Listings()
    private val catalog by lazy { HomeCatalog(applicationContext) }
    private val catalogWorker = Dispatchers.IO.limitedParallelism(1)
    private data class PendingControl(val request: SteamControl, val start: Long)
    private val connection by lazy { ViewModelProvider(this)[SteamConnection::class.java] }
    private var waiting: AlertDialog? = null
    private var receiptJob: Job? = null
    private var controlNotice: String? = null
    private var noticeUntil = 0L
    private var synced = false
    private var libraryJob: Job? = null
    private val librarySearch by lazy { EditText(this) }
    private val libraryBar by lazy { row() }
    private var shelf = SteamShelf()
    private var games = emptyList<LibraryGame>()
    private var installedOnly = false
    private var loaded = false
    private var showCompatibility = false
    private var libraryPage = 0
    private var libraryY = 0
    private var restoreY: Int? = null
    private var page = 0
    private var managing: String? = null
    private var geRequestedAt: Long? = null
    private var foreground = false
    private var refreshing = false
    private var warning: String? = null
    private var local = emptyList<HomeItem>()
    private var saved = emptyList<SteamTitle>()
    private var results = emptyList<SteamTitle>()
    private var visible = emptyList<SteamTitle>()
    private var selection: SteamTitle? = null
    private var query = ""
    private var tab = GamesPage.STORE
    private var feed = SteamFeed.DEALS
    private var linux = false
    private var listJob: Job? = null
    private var detailJob: Job? = null
    private var menu: AlertDialog? = null
    private var detailStatus = ""
    private var initialPosition = 0

    private fun applySystemWallpaperBackdrop() {
        val layer = systemBackdropLayer ?: return
        val backend = if (livePerViewBlur) HomeGlass.liveViewBlurBackend(this) else LiveViewBlurBackend.NONE
        val flatScrim = homeAlpha(ink, if (day) 128 else 112)
        when {
            backend == LiveViewBlurBackend.SAMSUNG -> {
                stage.background = null
                window.setSystemWallpaperBlur(0)
                val radiusPx = HomeGlass.liveAmbientBlurRadiusPx(resources.displayMetrics.density, backend)
                if (!HomeGlass.applySamsungViewBlur(layer, radiusPx, flatScrim)) {
                    stage.setBackgroundColor(ink)
                    layer.setBackgroundColor(ink)
                }
            }
            backend == LiveViewBlurBackend.XIAOMI -> {
                stage.background = null
                window.setSystemWallpaperBlur(0)
                layer.setBackgroundColor(flatScrim)
                val radiusPx = HomeGlass.liveAmbientBlurRadiusPx(resources.displayMetrics.density, backend)
                HomeGlass.applyXiaomiViewBlur(layer, radiusPx)
            }
            liveCrossWindowBlur -> {
                HomeGlass.clearLiveViewBlur(layer)
                stage.background = null
                layer.setBackgroundColor(flatScrim)
                window.setSystemWallpaperBlur(22.dp.coerceIn(1, HomeGlass.MAX_WINDOW_BLUR_PX))
            }
            else -> {
                HomeGlass.clearLiveViewBlur(layer)
                stage.setBackgroundColor(ink)
                layer.setBackgroundColor(ink)
                window.setSystemWallpaperBlur(0)
            }
        }
    }

    override fun onCreate(state: Bundle?) {
        when {
            usingSystemWallpaper && day -> setTheme(R.style.Theme_OmdroidHome_Light_Wallpaper)
            usingSystemWallpaper -> setTheme(R.style.Theme_OmdroidHome_Wallpaper)
            day -> setTheme(R.style.Theme_OmdroidHome_Light)
        }
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val wallpaperSource = if (usingSystemWallpaper) null else HomeWallpapers.decodeSource(this, appearance)
        if (usingSystemWallpaper) {
            liveCrossWindowBlur = HomeGlass.crossWindowBlurEnabled(this)
            livePerViewBlur = HomeGlass.perViewLiveBlurEnabled(this)
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.setFormat(PixelFormat.TRANSLUCENT)
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            systemBackdropLayer = View(this).also { stage.addView(it, -1, -1) }
            applySystemWallpaperBackdrop()
            if (Build.VERSION.SDK_INT >= 31) {
                val listener = Consumer<Boolean> { enabled ->
                    val nextPerView = HomeGlass.perViewLiveBlurEnabled(this)
                    if (liveCrossWindowBlur != enabled || livePerViewBlur != nextPerView) {
                        liveCrossWindowBlur = enabled
                        livePerViewBlur = nextPerView
                        applySystemWallpaperBackdrop()
                    }
                }
                blurListener = listener
                runCatching { windowManager.addCrossWindowBlurEnabledListener(mainExecutor, listener) }
            }
        } else if (wallpaperSource != null) {
            window.setBackgroundDrawable(ink.toDrawable())
            val backdropImage = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            stage.addView(backdropImage, -1, -1)
            stage.addView(View(this).apply {
                setBackgroundColor(homeAlpha(ink, if (day) 128 else 112))
            }, -1, -1)
            lifecycleScope.launch {
                val bounds = windowManager.currentWindowMetrics.bounds
                val vw = bounds.width().takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val vh = bounds.height().takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                val density = resources.displayMetrics.density
                val pair = withContext(Dispatchers.IO) {
                    runCatching {
                        val raw = ImageDecoder.decodeBitmap(wallpaperSource) { decoder, info, _ ->
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            val scale = minOf(1.0, maxOf(vw.toDouble() / info.size.width,
                                vh.toDouble() / info.size.height), 2048.0 / info.size.width)
                            decoder.setTargetSize(
                                (info.size.width * scale).roundToInt().coerceAtLeast(1),
                                (info.size.height * scale).roundToInt().coerceAtLeast(1),
                            )
                        }
                        val ambient = HomeGlass.blurViewport(raw, vw, vh, density, sigmaDp = 4.5f, vibrancy = 1.16f)
                        val frosted = HomeGlass.blurViewport(raw, vw, vh, density, sigmaDp = 14.5f, vibrancy = 1.28f)
                        raw.recycle()
                        ambient to frosted
                    }.getOrNull()
                }
                if (pair != null) {
                    backdropImage.setImageBitmap(pair.first)
                    gamesBackdrop.update(pair.second)
                }
            }
        } else {
            window.setBackgroundDrawable(ink.toDrawable())
            stage.addView(View(this).apply {
                setBackgroundColor(ink)
            }, -1, -1)
        }
        val root = column()
        stage.addView(root, -1, -1)
        ViewCompat.setOnApplyWindowInsetsListener(stage) { _, insets ->
            val area = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            root.setPadding(area.left + 12.dp, area.top, area.right + 12.dp, area.bottom)
            insets
        }
        setContentView(stage)
        WindowCompat.getInsetsController(window, stage).apply {
            isAppearanceLightStatusBars = day
            isAppearanceLightNavigationBars = day
        }
        saved = SteamStore.restore(prefs.getString(SteamStore.SAVED, null))
        tab = GamesPage.entries.find { it.name == state?.getString("page") } ?: GamesPage.start(
            intent.getBooleanExtra(SAVED, false), intent.getBooleanExtra(LIBRARY, false),
            intent.getBooleanExtra(DOWNLOADS, false))
        feed = SteamFeed.entries.getOrElse(state?.getInt("feed") ?: 0) { SteamFeed.DEALS }
        query = state?.getString("query")
            ?: SteamStore.clean(intent.getStringExtra(QUERY).orEmpty(), SteamStore.MAX_QUERY)
        linux = state?.getBoolean("linux") == true
        initialPosition = state?.getInt("first") ?: 0
        root.addView(row().apply {
            addView(icon(R.drawable.home_back, "Back", ::back))
            if (short) addView(tabs, flex())
            else addView(label("GAMES", 18, accent, true).apply {
                isAccessibilityHeading = true
                letterSpacing = .08f
                setShadowLayer(2f * resources.displayMetrics.density, 0f, resources.displayMetrics.density, ink)
            }, flex())
            addView(icon(R.drawable.home_games, "Controller") {
                startActivity(WorkspaceActivity.controller(this@SteamActivity))
            })
            addView(icon(R.drawable.home_settings, "Games menu", ::gamesMenu))
        }, -1, 54.dp)
        root.addView(row().apply {
            addView(browser, LinearLayout.LayoutParams(0, -1, 1f))
            addView(panel, LinearLayout.LayoutParams(0, -1, 1f).apply {
                if (wide) marginStart = 12.dp
            })
        }, fill())
        if (!short) browser.addView(tabs, -1, -2)
        browser.addView(tools, -1, -2)
        tools.addView(searchBar.apply {
            applyGlass(colors, HomeGlassTier.CONTROL, gamesBackdrop, forcedFocus = false)
            search.apply {
                homeField(colors)
                background = null
                hint = "Search Steam"
                textSize = 14f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                isSingleLine = true
                filters = arrayOf(InputFilter.LengthFilter(SteamStore.MAX_QUERY))
                imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                setText(state?.getString("draft") ?: query)
                setSelection(length())
                setOnFocusChangeListener { _, focused ->
                    searchBar.applyGlass(colors, HomeGlassTier.CONTROL, gamesBackdrop, forcedFocus = focused)
                }
                setOnEditorActionListener { _, _, event ->
                    if (event == null || event.action == KeyEvent.ACTION_DOWN) submit()
                    true
                }
            }
            addView(icon(R.drawable.home_search, "Search Steam Store", ::submit))
            addView(search, flex())
            addView(icon(R.drawable.home_close, "Clear search") { search.text.clear(); submit() })
        }, LinearLayout.LayoutParams(-1, 50.dp).apply { topMargin = 8.dp })
        tools.addView(filters, -1, -2)
        browser.addView(notice, -1, -2)
        grid.apply {
            verticalSpacing = 7.dp
            horizontalSpacing = 8.dp
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            adapter = this@SteamActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> visible.getOrNull(pos)?.let(::show) }
            setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
                override fun onScroll(view: android.widget.AbsListView?, first: Int, visible: Int, total: Int) {
                    grid.invalidateGlassTree()
                }
                override fun onScrollStateChanged(view: android.widget.AbsListView?, scrollState: Int) = Unit
            })
            isVerticalScrollBarEnabled = false
        }
        browser.addView(grid, fill())
        installedOnly = state?.getBoolean("installed") == true
        showCompatibility = state?.getBoolean("compatibility") == true
        libraryPage = state?.getInt("priorPage") ?: 0
        libraryY = state?.getInt("priorScroll") ?: 0
        if (tab.shelf) restoreY = state?.getInt("scroll")
        page = state?.getInt("libraryPage") ?: 0
        managing = state?.getString("managing")?.takeIf(DirectGame::validAppId)
        libraryBar.apply {
            applyGlass(colors, HomeGlassTier.CONTROL, gamesBackdrop, forcedFocus = false)
            addView(icon(R.drawable.home_search, "Find in library") {
                librarySearch.requestFocus()
                getSystemService(InputMethodManager::class.java).showSoftInput(librarySearch, 0)
            })
            addView(librarySearch.apply {
                homeField(colors)
                background = null
                hint = "Find in library"
                textSize = 14f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                isSingleLine = true
                filters = arrayOf(InputFilter.LengthFilter(SteamStore.MAX_QUERY))
                imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                setText(state?.getString("librarySearch").orEmpty())
                setOnFocusChangeListener { _, focused ->
                    libraryBar.applyGlass(colors, HomeGlassTier.CONTROL, gamesBackdrop, forcedFocus = focused)
                }
                setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
                doAfterTextChanged {
                    page = 0
                    managing = null
                    libraryScroll.scrollTo(0, 0)
                    renderLibrary()
                }
            }, flex())
            addView(icon(R.drawable.home_close, "Clear library search") {
                librarySearch.text.clear()
                hideKeyboard()
            })
        }
        browser.addView(libraryBar, LinearLayout.LayoutParams(-1, 50.dp).apply { topMargin = 8.dp })
        libraryScroll.addView(library)
        libraryScroll.setOnScrollChangeListener { _, _, _, _, _ -> library.invalidateGlassTree() }
        browser.addView(libraryScroll, fill())
        onBackPressedDispatcher.addCallback(this) { back() }
        unselect()
        refresh()
        SteamStore.restore(state?.getString("selected")).firstOrNull()?.let(::show)
    }

    internal fun dialogBackdrop(): HomeBackdrop? =
        HomeGlass.captureBackdrop(
            window.decorView,
            resources.displayMetrics.density,
            sigmaDp = 12.5f,
            fallbackBaseColor = ink,
        ) ?: gamesBackdrop.takeIf { it.bitmap != null }

    override fun onResume() {
        super.onResume()
        if (usingSystemWallpaper) {
            val nextPerView = HomeGlass.perViewLiveBlurEnabled(this)
            if (nextPerView != livePerViewBlur) {
                livePerViewBlur = nextPerView
                applySystemWallpaperBackdrop()
            }
        }
        foreground = true
        synced = false
        controlNotice = null
        loadLibrary()
        watchReceipt()
    }

    override fun onPause() {
        foreground = false
        receiptJob?.cancel()
        libraryJob?.cancel()
        waiting?.dismiss()
        waiting = null
        super.onPause()
    }

    private suspend fun refreshLibrary(titles: Boolean): Boolean = withContext(catalogWorker) {
        (!titles || HomeLibrary.refreshGames(filesDir)) && HomeLibrary.requestSteam(filesDir, titles) &&
            withTimeoutOrNull(15_000L) {
                while (HomeLibrary.steamPending(filesDir) || HomeLibrary.refreshPending(filesDir)) delay(350)
                true
            } == true
    }

    /** Poll only in the foreground. Starting Steam requires an explicit tap. */
    private fun loadLibrary(rescan: Boolean = true) {
        if (!foreground) return
        libraryJob?.cancel()
        warning = null
        refreshing = false
        connection.current?.let { return waitForSteam(it) }
        libraryJob = lifecycleScope.launch {
            readShelf()
            var first = true
            while (foreground && (tab.shelf || selection != null) && ProotService.isDesktopRunning()) {
                if (first && rescan) {
                    refreshing = true
                    renderLibrary()
                }
                val oldDownloads = shelf.downloads.keys + shelf.setup.keys
                val completed = refreshLibrary(first && rescan)
                refreshing = false
                synced = completed
                val before = warning
                warning = if (completed) null else "Sync delayed. Open Steam to check the library."
                val expired = controlNotice != null && SystemClock.elapsedRealtime() >= noticeUntil
                if (expired) controlNotice = null
                readShelf(first || expired || warning != before || !ProotService.isDesktopRunning() ||
                    shelf.rate != null || shelf.downloads.values.any { it.growth != null })
                if (oldDownloads.any { it !in shelf.downloads && it !in shelf.setup }) {
                    // ACF updates do not always change the Steam directory timestamp.
                    withContext(catalogWorker) { HomeLibrary.refreshGames(filesDir) }
                    withTimeoutOrNull(12_000L) {
                        while (withContext(catalogWorker) { HomeLibrary.refreshPending(filesDir) }) delay(400)
                    }
                    readShelf()
                }
                first = false
                val busy = games.any { it.inQueue } || shelf.ge == ProtonSetup.INSTALLING || geRequestedAt != null
                delay(if (busy) 6_000L else 20_000L)
                if (!ProotService.isDesktopRunning()) renderLibrary()
            }
        }
    }

    private suspend fun readShelf(force: Boolean = true) {
        val snapshot = withContext(catalogWorker) {
            val all = SteamStore.local(catalog.read(false))
            val hiddenKeys = prefs.all.filter { it.key.startsWith("hidden/") && it.value == true }
                .keys.map { it.removePrefix("hidden/") }.toSet()
            val current = SteamShelf.read(filesDir, shelf)
            val pending = requests.pending(SystemClock.elapsedRealtime(), current, all)
            Triple(all.filterNot { it.key in hiddenKeys }, current, current.games(all, hiddenKeys, pending))
        }
        val waiting = geRequestedAt
        if (waiting != null && (snapshot.second.ge != shelf.ge || SystemClock.elapsedRealtime() - waiting >= 20_000L)) {
            geRequestedAt = null
            if (snapshot.second.ge == shelf.ge) {
                Toast.makeText(this, "Setup has not reported back. Check Desktop.", Toast.LENGTH_LONG).show()
            }
        }
        if (!force && waiting == geRequestedAt && shelf == snapshot.second && local == snapshot.first && games == snapshot.third) return
        local = snapshot.first
        shelf = snapshot.second
        games = snapshot.third
        loaded = true
        if (tab.shelf) renderLibrary() else adapter.notifyDataSetChanged()
        selection?.let { drawDetail(it, detailStatus) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", tab.name)
        outState.putBoolean("installed", installedOnly)
        outState.putBoolean("compatibility", showCompatibility)
        outState.putInt("scroll", libraryScroll.scrollY)
        outState.putInt("priorPage", libraryPage)
        outState.putInt("priorScroll", libraryY)
        outState.putInt("libraryPage", page)
        outState.putString("managing", managing)
        outState.putString("librarySearch", librarySearch.text.toString())
        outState.putInt("feed", feed.ordinal)
        outState.putInt("first", grid.firstVisiblePosition)
        outState.putBoolean("linux", linux)
        outState.putString("draft", search.text.toString())
        outState.putString("query", query)
        selection?.let { outState.putString("selected", SteamStore.encode(listOf(it))) }
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 31) {
            blurListener?.let { listener ->
                runCatching { windowManager.removeCrossWindowBlurEnabledListener(listener) }
            }
            blurListener = null
        }
        menu?.dismiss()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) { back(); return true }
            if (event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_K) {
                navigate(GamesPage.STORE)
                search.requestFocus()
                search.selectAll()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun back() {
        when {
            selection != null -> unselect()
            managing != null -> { managing = null; renderLibrary() }
            tab == GamesPage.SAVED -> navigate(GamesPage.STORE)
            tab == GamesPage.LIBRARY && librarySearch.text.isNotBlank() -> librarySearch.text.clear()
            tab == GamesPage.STORE && query.isNotEmpty() -> { search.text.clear(); submit() }
            else -> finish()
        }
    }

    private fun hideKeyboard() {
        librarySearch.clearFocus()
        search.clearFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(search.windowToken, 0)
    }

    private fun submit() {
        hideKeyboard()
        query = SteamStore.clean(search.text.toString(), SteamStore.MAX_QUERY)
        search.setText(query)
        search.setSelection(query.length)
        unselect()
        refresh(true)
    }

    private fun navigate(next: GamesPage) {
        hideKeyboard()
        unselect()
        if (tab == next) return
        if (tab == GamesPage.LIBRARY) {
            libraryPage = page
            libraryY = libraryScroll.scrollY
        }
        managing = null
        showCompatibility = false
        tab = next
        page = if (tab == GamesPage.LIBRARY) libraryPage else 0
        restoreY = if (tab == GamesPage.LIBRARY) libraryY else 0
        refresh()
    }

    private fun refresh(force: Boolean = false) {
        listJob?.cancel()
        tabs.removeAllViews()
        for (item in GamesPage.tabs) {
            val active = item == tab.selectedTab
            tabs.addView(button(item.label, false) { navigate(item) }.apply {
                isSelected = active
                setTextColor(paper)
                textSize = if (this@SteamActivity.width < 360) 12f else 14f
                setPadding(2.dp, 6.dp, 2.dp, 6.dp)
                applyGlass(colors, if (active) HomeGlassTier.ACTIVE_TAB else HomeGlassTier.CONTROL, gamesBackdrop)
            }, LinearLayout.LayoutParams(0, -2, if (item == GamesPage.DOWNLOADS) 1.25f else 1f).apply {
                if (item != GamesPage.LIBRARY) marginStart = 4.dp
            })
        }
        tools.isVisible = !tab.shelf
        searchBar.isVisible = tab == GamesPage.STORE
        grid.isVisible = !tab.shelf
        libraryScroll.isVisible = tab.shelf
        libraryBar.isVisible = tab == GamesPage.LIBRARY && games.isNotEmpty()
        loadLibrary()
        notice.removeAllViews()
        results = emptyList()
        visible = emptyList()
        adapter.notifyDataSetChanged()
        when (tab) {
            GamesPage.SAVED -> { renderFilters(); display() }
            GamesPage.LIBRARY, GamesPage.DOWNLOADS -> renderLibrary()
            GamesPage.STORE -> {
                renderFilters()
                notice.addView(note("Loading Steam…"))
                listJob = lifecycleScope.launch {
                    try {
                        results = SteamClient.browse(region, query, feed, force)
                        display()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        notice.removeAllViews()
                        notice.addView(note("Steam Store unavailable. Try again or view your saved games."))
                        notice.addView(button("Retry", true) { refresh(true) })
                        webSearch()
                    }
                }
            }
        }
    }

    private fun renderFilters() {
        filters.removeAllViews()
        fun choice(name: String, chosen: Boolean, weight: Float = 1f, action: () -> Unit) {
            filters.addView(button(name, action = action).apply {
                background = null
                foreground = homeFocusForeground(colors.selection, accent)
                isSelected = chosen
                setTextColor(if (chosen) accent else paper)
                setShadowLayer(2f * resources.displayMetrics.density, 0f, resources.displayMetrics.density, ink)
                setPadding(2.dp, 4.dp, 2.dp, 4.dp)
                textSize = if (this@SteamActivity.width < 360) 12f else 13f
                if (chosen) paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            }, LinearLayout.LayoutParams(0, -2, weight))
        }
        if (query.isEmpty() || tab == GamesPage.SAVED) {
            for (category in SteamFeed.entries) {
                val label = when (category) {
                    SteamFeed.TOP -> "Top"
                    SteamFeed.UPCOMING -> "Upcoming"
                    else -> category.label
                }
                choice(label, tab == GamesPage.STORE && category == feed,
                    if (category == SteamFeed.UPCOMING) 1.45f else 1f) {
                    hideKeyboard()
                    unselect()
                    feed = category
                    if (tab == GamesPage.SAVED) {
                        query = ""
                        search.text.clear()
                        navigate(GamesPage.STORE)
                    } else refresh()
                }
            }
        } else {
            choice("All results ↗", false, 2f) { link(SteamStore.searchPage(query)) }
        }
        choice("Saved", tab == GamesPage.SAVED) { navigate(GamesPage.SAVED) }
    }

    private fun display() {
        notice.removeAllViews()
        visible = if (tab == GamesPage.SAVED) saved else results.filter { !linux || "Linux" in it.platforms }
        if (tab == GamesPage.STORE && linux) {
            notice.addView(button("Linux only  ×") { linux = false; display() }, -1, -2)
        }
        if (tab == GamesPage.SAVED) {
            notice.addView(note(if (saved.isEmpty()) "Open a listing and choose Save to keep it here."
                else "Saved on this device  ·  ${saved.size}"))
        } else if (visible.isEmpty()) {
            notice.addView(note(if (linux) "No Linux titles in these results." else "No matches on Steam."))
            webSearch()
        }
        adapter.notifyDataSetChanged()
        grid.setSelection(initialPosition.coerceIn(0, visible.lastIndex.coerceAtLeast(0)))
        initialPosition = 0
    }

    private fun webSearch() {
        notice.addView(button("Open Steam ↗") {
            link(if (query.isEmpty()) SteamStore.BASE else SteamStore.searchPage(query))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6.dp })
    }

    private fun unselect() {
        detailJob?.cancel()
        panel.removeAllViews()
        panel.isVisible = false
        if (selection != null) managing = null
        selection = null
        browser.isVisible = true
        grid.numColumns = storeColumns(width, false, short)
        adapter.notifyDataSetChanged()
    }

    private fun show(item: SteamTitle) {
        hideKeyboard()
        detailJob?.cancel()
        managing = null
        showCompatibility = false
        selection = item
        panel.removeAllViews()
        loadLibrary()
        browser.isVisible = wide
        panel.isVisible = true
        grid.numColumns = storeColumns(width, wide, short)
        adapter.notifyDataSetChanged()
        drawDetail(item, "Loading details…")
        detailJob = lifecycleScope.launch {
            try {
                val full = SteamClient.details(region, item.id)
                selection = full
                drawDetail(full)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                drawDetail(item, "Details unavailable. Tap to retry.")
            }
        }
    }

    private fun drawDetail(item: SteamTitle, status: String = "") {
        detailStatus = status
        val previousY = panel.getChildAt(0)?.scrollY ?: 0
        panel.removeAllViews()
        val info = column().apply {
            applyGlass(colors, HomeGlassTier.CARD, gamesBackdrop)
            setPadding(12.dp, 12.dp, 12.dp, 12.dp)
        }
        panel.addView(ScrollView(this).apply {
            addView(info)
            setOnScrollChangeListener { _, _, _, _, _ -> info.invalidateGlassTree() }
            if (previousY > 0) post { scrollTo(0, previousY) }
        }, fill())
        info.addView(cover(item), -1, (if (wide) (width / 2 - 24) else width - 24).coerceIn(160, 530).times(.467f).roundToInt().dp)
        info.addView(label(item.name, 21, paper, true).padded())
        val localItem = SteamStore.match(item, local)
        val id = item.id.toString()
        val current = games.firstOrNull { it.id == id } ?: LibraryGame(id, item.name, localItem?.takeIf { it.steamId == id })
        val client = !hidden(HomeGames.client.key)
        val action = current.action(client, shelf, games)
        when (action) {
            GameAction.QUEUE -> {
                info.addView(label(current.transfer?.phase ?: current.setup!!.step.label, 14, colors.orange, true).padded())
                current.transfer?.progress?.let { info.addView(note("Saved · $it")) }
                info.addView(button("View downloads", true) { navigate(GamesPage.DOWNLOADS) }, -1, -2)
            }
            GameAction.PLAY -> {
                val game = checkNotNull(current.installed)
                info.addView(button(playLabel(game), true) { choose(game.key, game.steamId) }, -1, -2)
            }
            GameAction.DOWNLOAD -> info.addView(button("Download", true) { install(current) }, -1, -2)
            GameAction.REVIEW -> {
                info.addView(button("View on Steam ↗", true) { link(item.listing) }, -1, -2)
            }
            GameAction.NONE -> Unit
        }
        if ((client && action != GameAction.REVIEW) || current.installed != null) {
            info.addView(manageButton(current), LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6.dp })
            if (managing == id) info.addView(management(current), LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6.dp })
        }
        if (item.offer.isNotEmpty()) info.addView(label(item.offer, 18, colors.green, true).padded())
        val kept = saved.any { it.id == item.id }
        info.addView(row().apply {
            if (action != GameAction.REVIEW) {
                addView(button("View on Steam ↗") { link(item.listing) }, LinearLayout.LayoutParams(0, -2, 2f))
            } else {
                addView(button("Review install in Steam") { install(current) }, LinearLayout.LayoutParams(0, -2, 2f))
            }
            addView(button(if (kept) "Unsave" else "Save") {
                if (!kept && saved.size >= SteamStore.MAX_SAVED) {
                    Toast.makeText(this@SteamActivity, "Remove a saved game first", Toast.LENGTH_SHORT).show()
                    return@button
                }
                saved = if (kept) saved.filterNot { it.id == item.id } else listOf(item) + saved
                prefs.edit { putString(SteamStore.SAVED, SteamStore.encode(saved)) }
                if (tab == GamesPage.SAVED) display() else adapter.notifyDataSetChanged()
                drawDetail(item, status)
            }, flex().apply { marginStart = 6.dp })
        })
        if (status.isNotBlank()) info.addView(if (status.endsWith("retry.")) button(status) { show(item) } else note(status))
        if (item.platforms.isNotEmpty()) info.addView(label(item.platforms.joinToString("  /  "), 13, accent, true).padded())
        if (localItem != null && localItem.steamId == null && !current.inQueue) {
            val title = if (localItem.route == HomeRoute.POWDER) "Play standalone" else "Open local shortcut"
            info.addView(button(title) { choose(localItem.key) }, -1, -2)
        }
        val meta = listOf(item.studio, item.release, item.genres, item.controller).filter(String::isNotEmpty)
        if (meta.isNotEmpty()) info.addView(note(meta.joinToString("\n")))
        if (item.blurb.isNotEmpty()) info.addView(label(item.blurb, 15).apply {
            typeface = android.graphics.Typeface.DEFAULT
            setLineSpacing(2.dp.toFloat(), 1.1f)
        }.padded())
        info.addView(note("PC platforms are listed by Steam. Android compatibility varies. Check the final price on Steam."))
    }

    private fun playLabel(game: HomeItem) =
        if (SteamWindow.live(game, HomeWindowTasks.live.running.value)) "Resume" else "Play"

    private fun handoff(action: String) {
        if (!SteamAction.valid(action) || hidden(HomeGames.client.key)) return
        hideKeyboard()
        fun open() {
            runCatching {
                WorkspaceRouting.desktopApp(this, action)
                SteamAction.installId(action)?.let {
                    requests.record(it, SystemClock.elapsedRealtime())
                    managing = null
                }
            }.onFailure {
                Toast.makeText(this, "Could not open Steam in Omarchy.", Toast.LENGTH_LONG).show()
            }
        }
        if (shelf.managed || local.any { it.steamId != null }) {
            open()
        } else {
            menu = AlertDialog.Builder(this)
                .setMessage("First setup downloads about 600 MB. Allow 4 GB free before games. " +
                    "Sign in only inside Steam. Linux apps share your Omarchy files.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Continue") { _, _ -> open() }
                .showHome("Steam in Omarchy", colors)
        }
    }

    private fun renderLibrary(focusGame: String? = null) {
        if (!tab.shelf) return
        val queue = tab == GamesPage.DOWNLOADS
        val previousY = restoreY ?: libraryScroll.scrollY
        var focusRow: View? = null
        library.removeAllViews()
        if (!loaded) {
            library.addView(note("Reading library…"))
            return
        }
        restoreY = null
        val client = !hidden(HomeGames.client.key)
        val desktop = ProotService.isDesktopRunning()
        val live = desktop && synced && shelf.running && warning == null
        val setup = games.isEmpty() && shelf.profile == null
        libraryBar.isVisible = !queue && !setup
        val display = tab.rows(games, librarySearch.text.toString(), installedOnly)
        if (setup && client && !queue) {
            library.addView(steamBanner("Steam Library", "Connect Steam", colors) {
                handoff(SteamAction.LIBRARY)
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12.dp })
            library.addView(note("Sign in through Steam to see your games here. You can browse the Store without signing in."))
            library.addView(button("Browse Steam Store") { navigate(GamesPage.STORE) }, -1, -2)
            library.addView(button("Other games") { choose(OTHER_GAMES) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6.dp })
        } else if (queue) {
            library.addView(row().apply {
                addView(section(if (live) "Steam connected" else "Last known progress"), flex())
                if (client && shelf.managed) addView(syncButton())
            })
            if (client) library.addView(queueControls(live))
            if (!live && display.isNotEmpty()) library.addView(note("Connect Steam to check progress and control downloads."))
        } else {
            library.addView(row().apply {
                val count = games.count { it.installed != null }
                fun option(text: String, installed: Boolean) {
                    val active = installedOnly == installed
                    addView(button(text) {
                        installedOnly = installed
                        managing = null
                        page = 0
                        hideKeyboard()
                        libraryScroll.scrollTo(0, 0)
                        renderLibrary()
                    }.apply {
                        background = null
                        foreground = homeFocusForeground(colors.selection, accent)
                        isSelected = active
                        textSize = if (this@SteamActivity.width < 360) 12f else 13f
                        setTextColor(if (active) accent else paper)
                        setShadowLayer(2f * resources.displayMetrics.density, 0f, resources.displayMetrics.density, ink)
                        setPadding(4.dp, 2.dp, 4.dp, 2.dp)
                        if (active) paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                    }, LinearLayout.LayoutParams(-2, -2).apply { if (installed) marginStart = 12.dp })
                }
                option("All ${games.size}", false)
                option("Installed $count", true)
                addView(View(context), flex())
                if (client) addView(syncButton())
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6.dp })
        }
        warning?.let { library.addView(note(it)) }
        if (display.isEmpty() && !(client && setup && !queue)) {
            library.addView(note(when {
                queue -> "No downloads in the last update."
                librarySearch.text.isNotBlank() -> "No games match your search."
                installedOnly -> "No games installed on this device."
                !client -> "No games on this device."
                else -> "Sync your Steam library or sign in from the Games menu."
            }))
            if (queue) library.addView(button("View library") { navigate(GamesPage.LIBRARY) }, -1, -2)
            else if (installedOnly) library.addView(button("Show all games") {
                installedOnly = false
                renderLibrary()
            }, -1, -2)
        }
        val pages = display.lastIndex.coerceAtLeast(0) / 20
        page = page.coerceIn(0, pages)
        val span = if (wide) 2 else 1
        for (pair in display.drop(page * 20).take(20).chunked(span)) {
            library.addView(row().apply {
                gravity = Gravity.TOP
                if (pair.any { it.id == focusGame }) focusRow = this
                for ((index, item) in pair.withIndex()) addView(gameCard(item, client, live),
                    flex().apply { if (index > 0) marginStart = 10.dp })
                if (span > pair.size) addView(View(context), flex())
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8.dp })
        }
        if (pages > 0) library.addView(row().apply {
            fun turn(delta: Int) {
                page += delta
                managing = null
                libraryScroll.scrollTo(0, 0)
                renderLibrary()
            }
            addView(button("Previous") { turn(-1) }.apply { isEnabled = page > 0 }, flex())
            addView(note(" ${page + 1} / ${pages + 1} "))
            addView(button("Next") { turn(1) }.apply { isEnabled = page < pages }, flex())
        })
        if (!queue && !setup && client) {
            library.addView(note("Showing games saved by Steam on this device. Some titles may be missing."))
            library.addView(button("Check full library in Steam") { handoff(SteamAction.LIBRARY) }, -1, -2)
        }
        if (queue && client) {
            library.addView(button("Manage queue in Steam") { handoff(SteamAction.DOWNLOADS) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12.dp })
        }
        libraryScroll.post { libraryScroll.scrollTo(0, focusRow?.top ?: previousY) }
    }

    private fun syncButton(): TextView {
        val running = ProotService.isDesktopRunning() && shelf.running && synced
        val text = when {
            refreshing -> "Syncing…"
            !shelf.managed -> "Connect"
            tab == GamesPage.DOWNLOADS && !running -> "Connect"
            else -> "Sync"
        }
        return button(text) {
            when {
                !shelf.managed -> handoff(SteamAction.LIBRARY)
                running -> loadLibrary()
                else -> menu = AlertDialog.Builder(this)
                    .setMessage("Start Steam in the background to sync this device. Existing downloads may resume.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Start Steam") { _, _ -> connect() }
                    .showHome("Connect Steam?", colors)
            }
        }.apply {
            contentDescription = if (tab == GamesPage.DOWNLOADS) "Sync downloads" else "Sync Steam library"
            isEnabled = !refreshing && pendingControl == null && connection.current == null
            setPadding(6.dp, 2.dp, 6.dp, 2.dp)
            setTextColor(accent)
            setShadowLayer(2f * resources.displayMetrics.density, 0f, resources.displayMetrics.density, ink)
            background = null
            foreground = homeFocusForeground(colors.selection, accent)
        }
    }

    private fun install(item: LibraryGame) {
        if (pendingControl != null || connection.current != null || !foreground || hidden(HomeGames.client.key)) return
        when (item.action(true, shelf, games)) {
            GameAction.REVIEW -> return handoff(SteamAction.install(item.id))
            GameAction.DOWNLOAD -> Unit
            else -> return changed()
        }
        hideKeyboard()
        if (canControl()) {
            confirmInstall(item)
            return
        }
        menu = AlertDialog.Builder(this)
            .setMessage("Start Steam in the background to refresh your library. " +
                "You’ll confirm the download in Android after Steam connects. " +
                "Steam may resume existing downloads.")
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Review in Steam") { _, _ -> handoff(SteamAction.install(item.id)) }
            .setPositiveButton("Start Steam") { _, _ -> connect(item) }
            .showHome("Download ${item.name}?", colors)
    }

    private fun confirmInstall(item: LibraryGame) {
        val request = SteamControl.install(shelf, item.id)
        if (!canControl() || request == null || !request.current(shelf, games)) return changed()
        menu = AlertDialog.Builder(this)
            .setMessage("Steam profile · ${shelf.profile}\n\n" +
                "Download ${item.name} on this device. " +
                "Steam checks access and may also download compatibility tools. " +
                "To check size and location first, choose Review in Steam.")
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Review in Steam") { _, _ -> handoff(SteamAction.install(item.id)) }
            .setPositiveButton("Download") { _, _ -> sendControl(request) }
            .showHome("Download ${item.name}?", colors)
    }

    private fun changed() {
        Toast.makeText(this, "Steam changed. Refresh and try again.", Toast.LENGTH_LONG).show()
    }

    private fun connect(game: LibraryGame? = null) {
        if (!foreground || pendingControl != null || hidden(HomeGames.client.key)) return
        if (game != null && (!shelf.canInstall(game.id, games) || shelf.titles[game.id] != game.name)) return changed()
        val attempt = connection.begin(game, shelf, ProotService.isDesktopRunning(), SystemClock.elapsedRealtime()) ?: return
        controlNotice = null
        libraryJob?.cancel()
        if (attempt.session == null) {
            loadLibrary()
        } else {
            // Only the opaque, single-use desktop startup ticket leaves Android's
            // Steam screen. The title stays here until a second confirmation.
            runCatching { WorkspaceRouting.startSession(this, attempt.session) }.onFailure {
                connection.finish(attempt)
                Toast.makeText(this, "Could not start Omarchy.", Toast.LENGTH_LONG).show()
                loadLibrary()
            }
        }
    }

    private fun waitForSteam(attempt: SteamConnection.Attempt) {
        fun cancel() {
            connection.finish(attempt)
            loadLibrary(rescan = false)
        }
        waiting = AlertDialog.Builder(this)
            .setMessage("Checking your library in Omarchy. Stopping here leaves Steam and Desktop running.")
            .setNegativeButton("Stop waiting") { _, _ -> cancel() }
            .setOnCancelListener { cancel() }
            .showHome("Connecting to Steam…", colors)
        libraryJob = lifecycleScope.launch {
            var first = true
            var message = "Steam didn’t connect. Open Steam to check for updates or sign in."
            var ready = false
            while (foreground && connection.current === attempt && attempt.session?.ready != false &&
                ProotService.isDesktopRunning() && !attempt.expired(SystemClock.elapsedRealtime())) {
                synced = refreshLibrary(first)
                if (!synced) break
                readShelf()
                if (!ProotService.isDesktopRunning() || hidden(HomeGames.client.key) || pendingControl != null) break
                when (attempt.advance(SystemClock.elapsedRealtime(), shelf, games)) {
                    SteamConnection.Step.START -> {
                        // Exactly one library launch. Never forward an install to a cold client.
                        if (!withContext(catalogWorker) { HomeLibrary.enqueue(filesDir, SteamAction.LIBRARY) }) break
                    }
                    SteamConnection.Step.WAIT -> Unit
                    SteamConnection.Step.READY -> {
                        ready = true
                        break
                    }
                    SteamConnection.Step.CHANGED -> {
                        message = "The profile, library or queue changed. Check the game in your refreshed library."
                        break
                    }
                    SteamConnection.Step.STOPPED -> {
                        message = "Steam closed during startup. Use the Games menu to sign in."
                        break
                    }
                    SteamConnection.Step.TIMEOUT -> break
                }
                first = false
                delay(2_000)
            }
            if (connection.current !== attempt || !foreground) return@launch
            connection.finish(attempt)
            waiting?.dismiss()
            waiting = null
            if (ready) {
                attempt.game?.let { confirmInstall(it) }
            } else {
                controlNotice = message
                noticeUntil = SystemClock.elapsedRealtime() + 20_000L
                Toast.makeText(this@SteamActivity, message, Toast.LENGTH_LONG).show()
            }
            // A sync started cold needs one title refresh after Steam opens. A pending
            // install confirmation must keep its exact revision until the user responds.
            loadLibrary(rescan = ready && attempt.game == null)
        }
    }

    private fun canControl() = foreground && synced && !refreshing && warning == null &&
        ProotService.isDesktopRunning() && shelf.managed && shelf.running && shelf.controlReady && !hidden(HomeGames.client.key)

    private fun sendControl(request: SteamControl) {
        if (pendingControl != null || connection.current != null) return
        if (!canControl() || !request.current(shelf, games)) return changed()
        val pending = PendingControl(request, SystemClock.elapsedRealtime())
        pendingControl = pending
        controlNotice = null
        renderLibrary()
        selection?.let { drawDetail(it, detailStatus) }
        // Publishing once is independent of the Activity surviving a fold.
        lifecycleScope.launch {
            val sent = withContext(catalogWorker) { HomeLibrary.control(filesDir, request) }
            if (!sent) finishControl(pending, false)
            else if (foreground) watchReceipt()
        }
    }

    private fun watchReceipt() {
        val pending = pendingControl ?: return
        receiptJob?.cancel()
        receiptJob = lifecycleScope.launch {
            var reply: Boolean? = null
            while (foreground && pendingControl === pending &&
                SystemClock.elapsedRealtime() - pending.start < 22_000L) {
                reply = withContext(catalogWorker) { pending.request.delivered(HomeLibrary.receipt(filesDir)) }
                if (reply != null) break
                delay(400)
            }
            finishControl(pending, reply)
        }
    }

    private fun finishControl(pending: PendingControl, sent: Boolean?) {
        if (pending !== pendingControl) return
        pendingControl = null
        val request = pending.request
        val message = when (sent) {
            true -> "${request.title} requested. Check Steam if the queue doesn’t change."
            false -> "Couldn’t send ${request.title}. Open Steam and check the queue."
            null -> "No reply from Omarchy. Check Steam before retrying."
        }
        if (sent == true) request.installId?.let {
            requests.record(it, SystemClock.elapsedRealtime())
            managing = null
        }
        controlNotice = message
        noticeUntil = SystemClock.elapsedRealtime() + 20_000L
        if (foreground) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            if (sent == true && request.installId != null && tab != GamesPage.DOWNLOADS) {
                navigate(GamesPage.DOWNLOADS)
            } else loadLibrary(rescan = false)
        }
    }

    private fun queueControls(live: Boolean) = column().apply {
        shelf.speed(live, System.currentTimeMillis() / 1000)?.let {
            addView(label(it, 13, colors.green, true).padded())
        }
        if (canControl() && games.any { it.inQueue }) {
            addView(row().apply {
                for (action in listOf(SteamControl.pause(), SteamControl.resume())) {
                    addView(button(action.title) { sendControl(action) }.apply {
                        isEnabled = pendingControl == null
                        alpha = if (isEnabled) 1f else .55f
                    }, flex().apply { if (isNotEmpty()) marginStart = 6.dp })
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6.dp })
        }
        val status = pendingControl?.let { "Sending ${it.request.title}…" } ?: controlNotice
        if (status != null) addView(note(status))
    }

    private fun libraryArtwork(item: LibraryGame) = ImageView(this).apply {
        setImageResource(R.drawable.home_games)
        setColorFilter(colors.rule)
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            private var job: Job? = null
            override fun onViewAttachedToWindow(v: View) {
                job = lifecycleScope.launch {
                    val cover = SteamArtwork.load(applicationContext, item.id)
                    if (cover != null) {
                        clearColorFilter()
                        setImageBitmap(cover)
                    } else {
                        item.installed?.key?.let { key ->
                            withContext(catalogWorker) { catalog.icon(key) }?.let {
                                clearColorFilter()
                                setImageDrawable(it)
                            }
                        }
                    }
                }
            }
            override fun onViewDetachedFromWindow(v: View) { job?.cancel() }
        })
    }

    private fun gameCard(item: LibraryGame, client: Boolean, live: Boolean) = column().apply {
        applyGlass(colors, HomeGlassTier.CARD, gamesBackdrop)
        setPadding(12.dp, 12.dp, 12.dp, 12.dp)
        val transfer = item.transfer
        val game = item.installed
        val action = item.action(client, shelf, games)
        val tint = when {
            transfer != null || item.setup != null -> colors.orange
            game != null -> colors.green
            else -> accent
        }
        val activity = transfer?.activity(live, System.currentTimeMillis() / 1000)
        val state = when {
            transfer != null -> if (live && (activity != null || transfer.phase != "Downloading"))
                transfer.phase else "Last update · ${transfer.phase}"
            item.setup != null -> if (live || item.setup.step == InstallStep.PREVIOUS)
                item.setup.step.label else "Last update · ${item.setup.step.label}"
            game != null -> game.steamBytes?.let { "Installed · ${steamBytes(it)}" } ?: "Installed"
            else -> "In library"
        }
        addView(row().apply {
            val side = if (this@SteamActivity.width < 345) 60 else 72
            addView(libraryArtwork(item), LinearLayout.LayoutParams(side.dp, (side * 1.5).roundToInt().dp)
                .apply { marginEnd = 11.dp })
            addView(column().apply {
                addView(label(item.name, 16, paper, true).apply {
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, 0, 0, 2.dp)
                })
                addView(label(state, 12, tint))
                addView(row().apply {
                    fun primary(title: String, click: () -> Unit) {
                        addView(button(title, true, click).apply {
                            contentDescription = "$title · ${item.name}"
                            background = homeAccentButton(colors, tint)
                            setPadding(3.dp, 6.dp, 3.dp, 6.dp)
                            isEnabled = action != GameAction.DOWNLOAD || pendingControl == null
                        }, flex())
                    }
                    when (action) {
                        GameAction.PLAY -> if (game != null) primary(playLabel(game)) { choose(game.key, game.steamId) }
                        GameAction.DOWNLOAD -> primary("Download") { install(item) }
                        GameAction.QUEUE -> if (tab == GamesPage.LIBRARY) {
                            primary("Queue") { navigate(GamesPage.DOWNLOADS) }
                        }
                        else -> Unit
                    }
                    if (client || game != null) addView(manageButton(item).apply {
                        setPadding(3.dp, 6.dp, 3.dp, 6.dp)
                    }, flex().apply { if (isNotEmpty()) marginStart = 8.dp })
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6.dp })
            }, flex())
        })
        activity?.let {
            addView(label(it, 13, colors.green, true).padded())
        }
        transfer?.progress?.let { text ->
            addView(label("Saved · $text", 12, paper).padded())
            addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = transfer.percent ?: 0
                progressTintList = android.content.res.ColorStateList.valueOf(tint)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(colors.divider)
            }, -1, 8.dp)
        }
        if (managing == item.id && (client || game != null)) addView(
            management(item),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6.dp },
        )
    }

    private fun manageButton(item: LibraryGame): TextView {
        val expanded = item.id == managing
        val caption = if (expanded) "Done" else "Manage"
        return button(caption) {
            showCompatibility = false
            managing = if (expanded) null else item.id
            hideKeyboard()
            renderLibrary(managing)
            selection?.let { drawDetail(it, detailStatus) }
        }.apply { contentDescription = "$caption · ${item.name}" }
    }

    /** Keep management on Android. A Steam-only action always names its destination. */
    private fun management(item: LibraryGame) = column().apply {
        val desktop = ProotService.isDesktopRunning()
        val setup = item.setup
        val id = item.id
        fun action(text: String, primary: Boolean = false, onClick: () -> Unit) {
            addView(button(text, primary, onClick), LinearLayout.LayoutParams(-1, -2).apply { topMargin = 5.dp })
        }
        item.installed?.let { game ->
            action("Graphics") { menu = GameGraphics.show(this@SteamActivity, game, colors) }
        }
        if (hidden(HomeGames.client.key)) return@apply
        val message = when (setup?.step) {
            InstallStep.REQUESTED -> "Request sent. Check Steam if confirmation or sign-in is needed."
            InstallStep.UNCONFIRMED -> "Steam hasn’t reported a transfer. Check the queue or sign in before retrying."
            InstallStep.PREPARING -> "Steam queued this game and requested compatibility tools. No game progress yet."
            InstallStep.STALLED -> "Steam queued this game, then reported no setup progress for at least 90 seconds."
            InstallStep.PREVIOUS -> "Steam previously requested standard Proton. No transfer was recorded."
            null -> when {
                item.installed != null -> null
                item.transfer != null -> "Steam saves progress periodically. Files can grow between updates."
                else -> "Steam checks access before downloading."
            }
        }
        message?.let { addView(note(it)) }
        if (!desktop && item.inQueue) addView(note("Choose Connect in Downloads to update progress."))
        if (desktop && item.inQueue) action(if (refreshing) "Refreshing…" else "Refresh status") {
            if (!refreshing) loadLibrary()
        }
        item.installed?.let { game ->
            action("Open in Desktop") { choose(game.key, game.steamId, desktop = true) }
        }
        if (item.inQueue) action("Open Steam queue") { handoff(SteamAction.DOWNLOADS) }
        if (setup?.step == InstallStep.REQUESTED || setup?.step == InstallStep.UNCONFIRMED) {
            action("Dismiss local request") {
                requests.dismiss(id)
                managing = null
                loadLibrary()
            }
        }
        if (item.installed == null && item.setup == null && !item.inQueue) action("Review install in Steam") {
            handoff(SteamAction.install(id))
        }
        if (item.installed == null) action("Graphics for next play") {
            menu = GameGraphics.show(this@SteamActivity, id, item.name, colors)
        }
        action("Properties in Steam") { handoff(SteamAction.properties(id)) }
        val needsHelp = setup?.step in setOf(InstallStep.STALLED, InstallStep.PREVIOUS, InstallStep.UNCONFIRMED) ||
            item.transfer?.phase in setOf("Incomplete", "Update needed")
        if (!needsHelp) {
            action(if (showCompatibility) "Hide compatibility" else "Windows compatibility") {
                showCompatibility = !showCompatibility
                renderLibrary(id)
                selection?.let { drawDetail(it, detailStatus) }
            }
            if (!showCompatibility) return@apply
        }
        addView(section("WINDOWS GAMES"))
        if (setup?.step == InstallStep.STALLED || setup?.step == InstallStep.PREVIOUS) {
            if (desktop && setup.step == InstallStep.STALLED) {
                addView(note("If Steam is frozen, save other work and close Desktop before trying again."))
            }
            if (setup.tool == "standard") {
                val reason = if (setup.step == InstallStep.STALLED) "Steam requested standard Proton. " else ""
                addView(note(reason + "In Properties → Compatibility, try an ARM64 tool before retrying."))
            }
        }
        val ge = shelf.ge
        addView(note(when {
            geRequestedAt != null -> "Waiting for Omarchy to start setup…"
            ge == ProtonSetup.INSTALLING && desktop -> "Setting up GE-Proton ARM64. Keep Desktop running."
            ge == ProtonSetup.RESTART -> "GE-Proton is installed. Exit Steam fully and reopen it to load the tool."
            ge == ProtonSetup.READY -> "To use GE-Proton, choose Omdroid GE-Proton 11-20 ARM64 under Properties → Compatibility."
            ge == ProtonSetup.FAILED -> "Setup didn’t finish. Check the network, free space and existing tools."
            else -> "Optional GE-Proton ARM64 includes Wine and FEX."
        }))
        if (shelf.managed && geRequestedAt == null && ge != ProtonSetup.READY &&
            ge != ProtonSetup.RESTART && (ge != ProtonSetup.INSTALLING || !desktop)) {
            action("Set up GE-Proton ARM64") { confirmProton() }
        }
        if (needsHelp) {
            action("Retry install in Steam", true) { handoff(SteamAction.install(id)) }
        }
    }

    private fun confirmProton() {
        if (!shelf.managed || hidden(HomeGames.client.key)) return
        menu = AlertDialog.Builder(this)
            .setMessage("Download 683 MB from GitHub into Omarchy. Allow 4 GB free and keep Desktop running. " +
                "This adds an optional tool for all games. Restart Steam and select it per game in Properties → Compatibility. " +
                "Your current selection and game downloads stay unchanged.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Set up") { _, _ ->
                if (!ProotService.isDesktopRunning()) {
                    handoff(SteamAction.SETUP_GE)
                } else {
                    // An existing desktop can install the optional tool without taking focus.
                    lifecycleScope.launch {
                        val sent = withContext(catalogWorker) { HomeLibrary.enqueue(filesDir, SteamAction.SETUP_GE) }
                        if (sent) {
                            geRequestedAt = SystemClock.elapsedRealtime()
                            loadLibrary()
                        } else {
                            Toast.makeText(this@SteamActivity, "Desktop is busy. Try again.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }.showHome("Set up GE-Proton ARM64?", colors)
    }

    private fun gamesMenu() {
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (tab == GamesPage.STORE) {
            options += (if (linux) "Show all platforms" else "Show Linux games only") to {
                unselect()
                linux = !linux
                display()
            }
        }
        options += "Saved games" to { navigate(GamesPage.SAVED) }
        options += "Other games" to { choose(OTHER_GAMES) }
        options += "Android game mode" to ::androidGameMode
        options += "Game runtime" to ::gameRuntime
        options += "Steam account & purchases ↗" to ::account
        if (!hidden(HomeGames.client.key)) {
            options += "Sign in or view full Steam library" to { handoff(SteamAction.LIBRARY) }
        }
        if (!hidden(HomeGames.client.key) || !hidden("games")) options += "Advanced…" to ::advanced
        showOptions("Games", options)
    }

    private fun androidGameMode() {
        val installed = GamePresentation.available(this)
        val enabled = prefs.getBoolean(GamePresentation.ENABLED, false)
        val description = if (installed) {
            "Omdroid Games is installed. " + if (enabled) "Games open there automatically." else "Games currently play in Home."
        } else {
            "Install the matching Omdroid Games companion to use this option. You can keep playing in Home."
        }
        menu = AlertDialog.Builder(this)
            .setMessage("$description\n\n" +
                "Omdroid Games shows your running game in an Android game window and declares Standard, Performance and Battery game modes. " +
                "Your phone decides whether to offer Game Booster; some devices require classifying sideloaded apps manually (such as Samsung Good Lock → Game Booster+). " +
                "Home keeps your library and saves.\n\nTap with two fingers to return to Home for controls.")
            .setNegativeButton("Cancel", null)
            .apply {
                if (installed || enabled) {
                    setPositiveButton(if (enabled) "Play in Home" else "Use Omdroid Games") { _, _ ->
                        prefs.edit { putBoolean(GamePresentation.ENABLED, !enabled) }
                    }
                }
            }.showHome("Android game mode", colors)
    }

    private fun gameRuntime() {
        val available = GameRuntime.available(this)
        val current = GameRuntime.selected(this)
        val activeNative = current == GameRuntime.NATIVE && available
        val summary = when {
            activeNative -> "Native · experimental is active for games launched from Home."
            current == GameRuntime.NATIVE -> "Native is selected, but this device is using PRoot as fallback."
            available -> "PRoot (default) is active for games."
            else -> "PRoot (default) is active. Native requires ARM64 Android."
        }
        menu = AlertDialog.Builder(this)
            .setMessage("$summary\n\n" +
                "Native runs private Steam game windows and The Powder Toy directly through the ARM64 loader " +
                "(TracerPid = 0, faster startup and lower syscall overhead). Desktop, Terminal, Agent and " +
                "regular Linux apps stay on PRoot, and all Steam files and saves are shared.\n\n" +
                "Changes apply on the next Play.")
            .setNegativeButton("Cancel", null)
            .apply {
                if (activeNative || current == GameRuntime.NATIVE) {
                    setPositiveButton("Use PRoot (default)") { _, _ ->
                        GameRuntime.save(this@SteamActivity, GameRuntime.PROOT)
                        Toast.makeText(this@SteamActivity, "Games will use PRoot on next Play.", Toast.LENGTH_SHORT).show()
                    }
                } else if (available) {
                    setPositiveButton("Use Native (experimental)") { _, _ ->
                        lifecycleScope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { GameRuntime.probe(applicationContext) }
                            }
                            result.onSuccess {
                                GameRuntime.save(this@SteamActivity, GameRuntime.NATIVE)
                                Toast.makeText(this@SteamActivity, "Native game runtime enabled for next Play.", Toast.LENGTH_SHORT).show()
                            }.onFailure { error ->
                                Toast.makeText(
                                    this@SteamActivity,
                                    error.message ?: "Native loader check failed. Keeping PRoot.",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    }
                }
            }.showHome("Game runtime", colors)
    }

    private fun advanced() {
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (!hidden(HomeGames.client.key)) {
            options += "Steam Big Picture" to { choose(HomeGames.client.key) }
            options += "Steam download manager" to { handoff(SteamAction.DOWNLOADS) }
        }
        if (!hidden("games")) options += "Linux game library" to { choose("games") }
        showOptions("Advanced", options)
    }

    private fun showOptions(title: String, options: List<Pair<String, () -> Unit>>) {
        val actions = column().apply {
            setPadding(12.dp, 0, 12.dp, 0)
            for ((name, run) in options) {
                addView(button(name) {
                    menu?.dismiss()
                    run()
                }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = 5.dp })
            }
        }
        menu = AlertDialog.Builder(this)
            .setView(ScrollView(this).apply { addView(actions) })
            .setNegativeButton("Cancel", null).showHome(title, colors)
    }

    private fun hidden(key: String) = prefs.getBoolean("hidden/$key", false)

    private fun choose(key: String, steamId: String? = null, desktop: Boolean = false) {
        setResult(RESULT_OK, Intent().putExtra(ACTION, key)
            .putExtra(STEAM_ID, steamId).putExtra(DESKTOP, desktop))
        finish()
    }

    private fun account() {
        val pages = listOf(
            "My games" to MY_GAMES,
            "Steam wishlist" to "${SteamStore.BASE}wishlist/",
            "Cart" to "${SteamStore.BASE}cart/",
            "Account & sign-in" to "${SteamStore.BASE}account/",
            "Full store" to SteamStore.BASE,
        )
        showOptions("Steam  /  $region", pages.map { (name, url) -> "$name ↗" to { link(url) } })
    }

    private fun link(url: String) {
        val request = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        runCatching { startActivity(request) }.onFailure {
            Toast.makeText(this, "Install or enable an Android browser to open Steam.", Toast.LENGTH_LONG).show()
        }
    }

    private inner class Listings : BaseAdapter() {
        override fun getCount() = visible.size
        override fun getItem(position: Int) = visible[position]
        override fun getItemId(position: Int) = getItem(position).id
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = getItem(position)
            val kept = saved.any { it.id == item.id }
            val active = selection?.id == item.id
            val id = item.id.toString()
            val game = games.find { it.id == id }
            val state = when {
                game?.inQueue == true -> "In downloads"
                game?.installed != null -> "Installed"
                game != null -> "In library"
                else -> null
            }
            val signature = StoreCell(item, kept, active, state, grid.numColumns, tab)
            if (convertView?.tag == signature) return convertView
            val fallback = item.platforms.joinToString(" / ") { if (it == "Windows") "Win" else it }
            val caption = state ?: if (tab == GamesPage.SAVED) "Saved" else item.offer.ifEmpty { fallback }
            val detail = if (state != null && tab == GamesPage.STORE) item.offer else ""
            return column().apply {
                tag = signature
                foreground = homeRipple(colors.selection)
                applyGlass(colors, HomeGlassTier.CARD, gamesBackdrop, forcedFocus = active && wide)
                setPadding(0, 0, 0, 6.dp)
                addView(cover(item, tile = true), -1, -2)
                addView(label(item.name, 14, paper, true).apply {
                    maxLines = if (detail.isEmpty()) 2 else 1
                    minLines = maxLines
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(8.dp, 6.dp, 8.dp, 0)
                }, -1, -2)
                if (detail.isNotEmpty()) addView(label(detail, 14, accent).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(8.dp, 0, 8.dp, 0)
                }, -1, -2)
                val tone = if (state != null || item.offer.isNotEmpty()) colors.green else accent
                addView(label((if (kept && tab != GamesPage.SAVED) "★ " else "") + caption, 12, tone, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(8.dp, 3.dp, 8.dp, 3.dp)
                }, -1, -2)
            }
        }
    }

    private data class StoreCell(val title: SteamTitle, val saved: Boolean, val active: Boolean,
                                 val status: String?, val columns: Int, val page: GamesPage)

    // GridView may ask for the first view before it knows its column width.
    // Measure the actual cell instead of caching that first estimate.
    private inner class StoreCover(private val tile: Boolean) : AppCompatImageView(this@SteamActivity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (!tile) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val height = (width * .467f).roundToInt().coerceAtMost(142.dp)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
    }

    private fun cover(item: SteamTitle, tile: Boolean = false) = StoreCover(tile).apply {
        setBackgroundColor(homeAlpha(colors.panel, 128))
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageResource(R.drawable.home_store)
        setColorFilter(colors.rule)
        if (item.art != null) {
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                private var job: Job? = null
                override fun onViewAttachedToWindow(v: View) {
                    job = lifecycleScope.launch {
                        val bitmap = try {
                            SteamClient.cover(item)
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) { null }
                        if (bitmap != null) {
                            clearColorFilter()
                            if (tile) scaleType = ImageView.ScaleType.CENTER_CROP
                            setImageBitmap(bitmap)
                        }
                    }
                }
                override fun onViewDetachedFromWindow(v: View) { job?.cancel() }
            })
        }
    }

    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun flex() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun fill() = LinearLayout.LayoutParams(-1, 0, 1f)
    private fun label(value: String, size: Int, color: Int = paper, strong: Boolean = false) =
        TextView(this).apply {
            text = value
            setTextColor(color)
            textSize = size.toFloat()
            typeface = if (strong) bold else mono
        }
    private fun TextView.padded() = apply { setPadding(4.dp, 9.dp, 4.dp, 9.dp) }
    private fun note(value: String) = label(value, 13).padded()
    private fun section(value: String) = label(value, 14, accent, true).padded()
    private fun icon(resource: Int, description: String, action: () -> Unit) = ImageView(this).apply {
        layoutParams = LinearLayout.LayoutParams(48.dp, 48.dp)
        contentDescription = description
        setImageResource(resource)
        setPadding(12.dp, 12.dp, 12.dp, 12.dp)
        setColorFilter(accent)
        if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        foreground = homeFocusForeground(colors.selection, accent)
        isFocusable = true
        setOnClickListener { action() }
    }
    private fun button(value: String, primary: Boolean = false, action: () -> Unit) =
        label(value, 13, if (primary) ink else paper, true).apply {
            if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
            background = if (primary) homeAccentButton(colors) else homeGlass(colors, HomeGlassTier.CONTROL)
            foreground = homeRipple(colors.selection)
            gravity = Gravity.CENTER
            minimumHeight = 48.dp
            minimumWidth = 48.dp
            isFocusable = true
            setPadding(10.dp, 6.dp, 10.dp, 6.dp)
            setOnClickListener { action() }
        }
}

private const val MY_GAMES = "https://steamcommunity.com/my/games/?tab=all"
