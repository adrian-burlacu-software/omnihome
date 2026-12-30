package com.phoshdroid.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.ProgressBar
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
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
import com.phoshdroid.app.proot.ProotService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.roundToInt

/** Private Home screen. Steam handles all account, ownership and payment flows. */
class SteamActivity : AppCompatActivity() {
    companion object {
        private val requests = SteamRequests()
        private var pendingControl: PendingControl? = null
        internal const val ACTION = "steam.selection"
        internal const val STEAM_ID = "steam.localId"
        internal const val DESKTOP = "steam.desktop"
        internal const val QUERY = "steam.query"
        internal const val SAVED = "steam.saved"
        internal const val LIBRARY = "steam.library"
        internal const val DOWNLOADS = "steam.downloads"
    }

    private enum class Tab(val label: String) { STORE("Store"), SAVED("Saved"), LIBRARY("Library") }
    private val prefs by lazy { getSharedPreferences("home", MODE_PRIVATE) }
    private val day by lazy { appearance.isDay(resources.configuration.isNightModeActive) }
    private val appearance by lazy { HomeAppearance.read(prefs.all) }
    private val colors by lazy { appearance.theme.forDay(day) }
    private val ink get() = colors.background
    private val accent get() = colors.accent
    private val paper get() = colors.foreground
    private val width get() = resources.configuration.screenWidthDp
    private val wide get() = width >= 680
    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()
    private val mono by lazy { resources.getFont(R.font.jetbrains_mono_regular) }
    private val bold by lazy { resources.getFont(R.font.jetbrains_mono_bold) }
    private val region = SteamStore.country(Locale.getDefault().country)
    private val browser by lazy { column() }
    private val panel by lazy { column() }
    private val tabs by lazy { row() }
    private val tools by lazy { column() }
    private val filters by lazy { row() }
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
    private var filter = LibraryFilter.ALL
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
    private var tab = Tab.STORE
    private var feed = SteamFeed.DEALS
    private var linux = false
    private var listJob: Job? = null
    private var detailJob: Job? = null
    private var menu: AlertDialog? = null
    private var detailStatus = ""
    private var initialPosition = 0

    override fun onCreate(state: Bundle?) {
        if (day) setTheme(com.google.android.material.R.style.Theme_Material3_Light_NoActionBar)
        super.onCreate(state)
        window.setBackgroundDrawable(ink.toDrawable())
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = column().apply { setBackgroundColor(ink) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val area = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            root.setPadding(area.left + 12.dp, area.top, area.right + 12.dp, area.bottom)
            insets
        }
        setContentView(root)
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = day
            isAppearanceLightNavigationBars = day
        }
        saved = SteamStore.restore(prefs.getString(SteamStore.SAVED, null))
        tab = when {
            state != null -> Tab.entries.getOrElse(state.getInt("tab")) { Tab.STORE }
            intent.getBooleanExtra(SAVED, false) -> Tab.SAVED
            intent.getBooleanExtra(LIBRARY, false) -> Tab.LIBRARY
            else -> Tab.STORE
        }
        feed = SteamFeed.entries.getOrElse(state?.getInt("feed") ?: 0) { SteamFeed.DEALS }
        query = state?.getString("query")
            ?: SteamStore.clean(intent.getStringExtra(QUERY).orEmpty(), SteamStore.MAX_QUERY)
        linux = state?.getBoolean("linux") == true
        initialPosition = state?.getInt("first") ?: 0
        root.addView(row().apply {
            addView(icon(R.drawable.home_back, "Back", ::back))
            addView(label("STEAM", 20, accent, true).apply { letterSpacing = .09f }, flex())
            addView(label(region, 12, paper, true).apply { setPadding(0, 0, 12.dp, 0) })
            addView(button("Account", false, ::account))
        }, -1, 56.dp)
        root.addView(row().apply {
            addView(browser, LinearLayout.LayoutParams(0, -1, 1f))
            addView(panel, LinearLayout.LayoutParams(0, -1, 1f).apply {
                if (wide) marginStart = 12.dp
            })
        }, fill())
        browser.addView(tabs, -1, -2)
        browser.addView(tools, -1, -2)
        tools.addView(row().apply {
            background = homeBox(colors.panel, colors.rule)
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
                setOnEditorActionListener { _, _, event ->
                    if (event == null || event.action == KeyEvent.ACTION_DOWN) submit()
                    true
                }
            }
            addView(icon(R.drawable.home_search, "Search Steam Store", ::submit))
            addView(search, flex())
            addView(icon(R.drawable.home_close, "Clear search") { search.text.clear(); submit() })
        }, LinearLayout.LayoutParams(-1, 50.dp).apply { topMargin = 8.dp })
        tools.addView(HorizontalScrollView(this).apply { addView(filters) }, -1, 52.dp)
        browser.addView(notice, -1, -2)
        grid.apply {
            verticalSpacing = 7.dp
            horizontalSpacing = 8.dp
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            adapter = this@SteamActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> visible.getOrNull(pos)?.let(::show) }
            isVerticalScrollBarEnabled = false
        }
        browser.addView(grid, fill())
        filter = if (state == null && intent.getBooleanExtra(DOWNLOADS, false)) LibraryFilter.QUEUE
            else LibraryFilter.entries.getOrElse(state?.getInt("libraryFilter") ?: 0) { LibraryFilter.ALL }
        page = state?.getInt("libraryPage") ?: 0
        managing = state?.getString("managing")?.takeIf(DirectGame::validAppId)
        libraryBar.apply {
            background = homeBox(colors.panel, colors.rule)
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
                setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
                doAfterTextChanged {
                    page = 0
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
        browser.addView(libraryScroll, fill())
        onBackPressedDispatcher.addCallback(this) { back() }
        unselect()
        refresh()
        SteamStore.restore(state?.getString("selected")).firstOrNull()?.let(::show)
    }

    override fun onResume() {
        super.onResume()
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
            while (foreground && (tab == Tab.LIBRARY || selection != null) && ProotService.isDesktopRunning()) {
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
        if (tab == Tab.LIBRARY) renderLibrary()
        selection?.let { drawDetail(it, detailStatus) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab.ordinal)
        outState.putInt("libraryFilter", filter.ordinal)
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
        menu?.dismiss()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) { back(); return true }
            if (event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_K) {
                unselect()
                if (tab != Tab.STORE) { tab = Tab.STORE; refresh() }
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
            tab == Tab.STORE && query.isNotEmpty() -> { search.text.clear(); submit() }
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

    private fun refresh(force: Boolean = false) {
        listJob?.cancel()
        tabs.removeAllViews()
        for (item in listOf(Tab.LIBRARY, Tab.STORE, Tab.SAVED)) {
            tabs.addView(button(item.label, item == tab) {
                hideKeyboard()
                unselect()
                tab = item
                refresh(true)
            }, flex())
        }
        tools.isVisible = tab == Tab.STORE
        grid.isVisible = tab != Tab.LIBRARY
        libraryScroll.isVisible = tab == Tab.LIBRARY
        libraryBar.isVisible = tab == Tab.LIBRARY
        loadLibrary()
        notice.removeAllViews()
        results = emptyList()
        visible = emptyList()
        adapter.notifyDataSetChanged()
        when (tab) {
            Tab.SAVED -> display()
            Tab.LIBRARY -> renderLibrary()
            Tab.STORE -> {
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
        if (query.isEmpty()) {
            for (category in SteamFeed.entries) {
                filters.addView(button(category.label, category == feed) {
                    hideKeyboard()
                    unselect()
                    feed = category
                    refresh()
                })
            }
        } else {
            filters.addView(button("All results ↗") { link(SteamStore.searchPage(query)) })
        }
        filters.addView(button("Linux", linux) {
            linux = !linux
            renderFilters()
            display()
        })
    }

    private fun display() {
        notice.removeAllViews()
        visible = if (tab == Tab.SAVED) saved else results.filter { !linux || "Linux" in it.platforms }
        if (tab == Tab.SAVED) {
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
        })
    }

    private fun unselect() {
        detailJob?.cancel()
        panel.removeAllViews()
        panel.isVisible = false
        selection = null
        browser.isVisible = true
        grid.numColumns = if (wide) 2 else 1
        adapter.notifyDataSetChanged()
    }

    private fun show(item: SteamTitle) {
        hideKeyboard()
        detailJob?.cancel()
        selection = item
        panel.removeAllViews()
        loadLibrary()
        browser.isVisible = wide
        panel.isVisible = true
        grid.numColumns = 1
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
        val info = column()
        panel.addView(ScrollView(this).apply {
            addView(info)
            if (previousY > 0) post { scrollTo(0, previousY) }
        }, fill())
        info.addView(cover(item), -1, (if (wide) (width / 2 - 24) else width - 24).coerceIn(160, 530).times(.467f).roundToInt().dp)
        info.addView(label(item.name, 21, paper, true).padded())
        val localItem = SteamStore.match(item, local)
        val id = item.id.toString()
        val current = games.firstOrNull { it.id == id } ?: LibraryGame(id, item.name)
        val client = !hidden(HomeGames.client.key)
        when {
            current.inQueue || current.setup != null -> {
                info.addView(label(current.transfer?.phase ?: current.setup!!.step.label, 14, colors.orange, true).padded())
                current.transfer?.activity(canControl(), System.currentTimeMillis() / 1000)?.let { info.addView(note(it)) }
                current.transfer?.progress?.let { info.addView(note("Saved · $it")) }
            }
            localItem?.steamId != null -> info.addView(gameActions(localItem), -1, -2)
            !hidden(HomeGames.client.key) -> {
                info.addView(button("Install with Steam", true) {
                    install(current)
                }, -1, -2)
                info.addView(note("Steam checks your licence before downloading."))
            }
        }
        if (client) {
            info.addView(manageButton(current), -1, -2)
            if (managing == id) info.addView(management(current), -1, -2)
        }
        if (item.offer.isNotEmpty()) info.addView(label(item.offer, 18, colors.green, true).padded())
        val kept = saved.any { it.id == item.id }
        info.addView(row().apply {
            addView(button("View on Steam ↗") { link(item.listing) }, LinearLayout.LayoutParams(0, -2, 2f))
            addView(button(if (kept) "Unsave" else "Save") {
                if (!kept && saved.size >= SteamStore.MAX_SAVED) {
                    Toast.makeText(this@SteamActivity, "Remove a saved game first", Toast.LENGTH_SHORT).show()
                    return@button
                }
                saved = if (kept) saved.filterNot { it.id == item.id } else listOf(item) + saved
                prefs.edit { putString(SteamStore.SAVED, SteamStore.encode(saved)) }
                if (tab == Tab.SAVED) display() else adapter.notifyDataSetChanged()
                drawDetail(item, status)
            }, flex())
        })
        if (status.isNotBlank()) info.addView(if (status.endsWith("retry.")) button(status) { show(item) } else note(status))
        if (item.platforms.isNotEmpty()) info.addView(label(item.platforms.joinToString("  /  "), 13, accent, true).padded())
        if (localItem != null && localItem.steamId == null) {
            info.addView(button("Play in Desktop…") { choose(localItem.key) }, -1, -2)
        }
        if (!hidden(HomeGames.client.key)) info.addView(button("Open Steam Client…") { choose(HomeGames.client.key) }, -1, -2)
        if (!hidden(HomeGames.link.key)) info.addView(button("Open Steam Link  ·  PC") { choose(HomeGames.link.key) }, -1, -2)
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

    private fun gameActions(item: HomeItem) = row().apply {
        fun action(name: String, weight: Float, primary: Boolean = false, click: () -> Unit) {
            addView(button(name, primary, click).apply {
                contentDescription = "$name · ${item.name}"
            }, LinearLayout.LayoutParams(0, -2, weight).apply {
                if (!primary) marginStart = 4.dp
            })
        }
        action(playLabel(item), 1f, true) { choose(item.key, item.steamId) }
        action("Graphics", 1.3f) { menu = GameGraphics.show(this@SteamActivity, item, colors) }
        action("Open in Desktop", 2f) { choose(item.key, item.steamId, desktop = true) }
    }

    private fun handoff(action: String, disclosed: Boolean = false) {
        if (!SteamAction.valid(action) || hidden(HomeGames.client.key)) return
        hideKeyboard()
        fun open() {
            runCatching {
                WorkspaceRouting.desktopApp(this, action)
                SteamAction.installId(action)?.let {
                    requests.record(it, SystemClock.elapsedRealtime())
                    managing = it
                }
            }.onFailure {
                Toast.makeText(this, "Could not open Steam in Omarchy.", Toast.LENGTH_LONG).show()
            }
        }
        if (shelf.managed || disclosed || local.any { it.steamId != null }) {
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
        if (tab != Tab.LIBRARY) return
        val previousY = libraryScroll.scrollY
        var focusRow: View? = null
        library.removeAllViews()
        val client = !hidden(HomeGames.client.key)
        val desktop = ProotService.isDesktopRunning()
        val live = desktop && synced && shelf.running && warning == null
        val subtitle = when {
            refreshing -> "Syncing with Omarchy…"
            !desktop -> "Desktop closed"
            warning != null -> "Status unavailable"
            !shelf.managed -> "Steam setup"
            live && !shelf.controlReady -> "Steam starting…"
            live -> "Steam open in Omarchy"
            else -> "Steam closed"
        }
        val setup = games.isEmpty() && shelf.profile == null && filter != LibraryFilter.QUEUE
        libraryBar.isVisible = !setup
        library.addView(row().apply {
            addView(column().apply {
                addView(label(shelf.profile?.let { "Last profile · $it" } ?: "Omarchy", 15, paper, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(label(subtitle, 12, if (live) colors.green else accent))
            }, flex())
            if (desktop) addView(button(if (this@SteamActivity.width < 420) "↻" else "Refresh") {
                loadLibrary()
            }.apply {
                isEnabled = !refreshing
                contentDescription = "Refresh library"
                if (text == "↻") textSize = 22f
            })
            if (client && !setup) addView(button("Full library") { handoff(SteamAction.LIBRARY) })
        }.apply { setPadding(2.dp, 10.dp, 0, 10.dp) })
        warning?.let { library.addView(note(it)) }
        if (client && setup) {
            library.addView(steamBanner("Your games", "Connect Steam") {
                handoff(SteamAction.LIBRARY, disclosed = true)
            }, -1, 146.dp)
            library.addView(note(if (shelf.managed) "Sign in inside Steam, let your library load, then return here."
                else "Sign in inside Steam, then return here. First setup downloads about 600 MB and needs 4 GB free before games. Linux apps share your Omarchy files."))
        }
        if (!setup) {
            val installed = games.count { it.installed != null }
            val downloading = games.count { it.inQueue }
            val counts = listOf(games.size, installed, downloading)
            library.addView(row().apply {
                for (item in LibraryFilter.entries) {
                    val count = counts[item.ordinal]
                    val text = if (this@SteamActivity.width < 370 && item != LibraryFilter.ALL) item.label else "${item.label} $count"
                    addView(button(text, item == filter) {
                        filter = item
                        page = 0
                        hideKeyboard()
                        libraryScroll.scrollTo(0, 0)
                        renderLibrary()
                    }.apply {
                        isSelected = item == filter
                        textSize = if (this@SteamActivity.width < 400) 12f else 13f
                        setPadding(3.dp, 4.dp, 3.dp, 4.dp)
                    }, LinearLayout.LayoutParams(0, -2, if (item == LibraryFilter.ALL) .75f else 1.16f))
                }
            })
            if (client && (filter == LibraryFilter.QUEUE || filter == LibraryFilter.ALL &&
                    (downloading > 0 || pendingControl != null || controlNotice != null))) {
                library.addView(queueControls(live))
            }
            val term = librarySearch.text.toString().trim()
            val display = games.filter {
                (filter == LibraryFilter.ALL || filter == LibraryFilter.READY && it.installed != null ||
                    filter == LibraryFilter.QUEUE && it.inQueue) && it.name.contains(term, true)
            }
            if (display.isEmpty()) library.addView(note(when {
                term.isNotEmpty() -> "No games match your search."
                filter == LibraryFilter.QUEUE -> "No download reported. Check Steam for a confirmation or sign-in prompt."
                filter == LibraryFilter.READY -> "No games installed on this device."
                else -> "Open Full library and sign in to Steam, then return here."
            }))
            val pages = display.lastIndex.coerceAtLeast(0) / 20
            page = page.coerceIn(0, pages)
            val span = if (wide && !panel.isVisible) 2 else 1
            for (pair in display.drop(page * 20).take(20).chunked(span)) {
                library.addView(row().apply {
                    gravity = Gravity.TOP
                    if (pair.any { it.id == focusGame }) focusRow = this
                    for ((index, item) in pair.withIndex()) addView(gameCard(item, client, live),
                        flex().apply { if (index > 0) marginStart = 8.dp })
                    if (span > pair.size) addView(View(context), flex())
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8.dp })
            }
            if (pages > 0) library.addView(row().apply {
                fun turn(delta: Int) {
                    page += delta
                    libraryScroll.scrollTo(0, 0)
                    renderLibrary()
                }
                addView(button("Previous") { turn(-1) }.apply { isEnabled = page > 0 }, flex())
                addView(note(" ${page + 1} / ${pages + 1} "))
                addView(button("Next") { turn(1) }.apply { isEnabled = page < pages }, flex())
            })
            if (filter == LibraryFilter.QUEUE) {
                if (client && shelf.managed && !refreshing && !canControl() && pendingControl == null) {
                    library.addView(button("Start Steam", true) { connect() }, -1, -2)
                    library.addView(note("Steam may resume existing downloads when it starts."))
                }
                if (client) library.addView(note("For one game or to reorder downloads, open Steam Downloads."))
                if (client) library.addView(button("Open Downloads") { handoff(SteamAction.DOWNLOADS) }, -1, -2)
            } else if (filter == LibraryFilter.ALL && shelf.profile != null) {
                library.addView(note("Cached titles can be incomplete. Full library opens Steam to check ownership and downloads."))
            }
        }
        libraryScroll.post { libraryScroll.scrollTo(0, focusRow?.top ?: previousY) }
        library.addView(section("TOOLS"))
        if (client) library.addView(button("Steam Big Picture…") { choose(HomeGames.client.key) }, -1, -2)
        libraryExtras()
    }

    private fun install(item: LibraryGame) {
        if (pendingControl != null || connection.current != null || !foreground || hidden(HomeGames.client.key)) return
        if (!shelf.canInstall(item.id, games) || shelf.titles[item.id] != item.name) {
            // Store-only titles have no matching cached profile record.
            if (item.id !in shelf.titles && games.none { it.id == item.id }) {
                handoff(SteamAction.install(item.id))
            } else changed()
            return
        }
        hideKeyboard()
        if (canControl()) {
            confirmInstall(item)
            return
        }
        menu = AlertDialog.Builder(this)
            .setMessage("Start Steam in Omarchy and refresh your library. " +
                "You’ll confirm the download in Android after Steam connects. " +
                "Steam may resume existing downloads.")
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Review in Steam") { _, _ -> handoff(SteamAction.install(item.id)) }
            .setPositiveButton("Start Steam") { _, _ -> connect(item) }
            .showHome("Install ${item.name}?", colors)
    }

    private fun confirmInstall(item: LibraryGame) {
        val request = SteamControl.install(shelf, item.id)
        if (!canControl() || request == null || !request.current(shelf, games)) return changed()
        menu = AlertDialog.Builder(this)
            .setMessage("Last profile · ${shelf.profile}\n\n" +
                "Ask Steam to download ${item.name} to its default library in Omarchy. " +
                "The download can start immediately and may include compatibility tools. " +
                "Steam checks access. To review the size and destination first, choose Review in Steam.")
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Review in Steam") { _, _ -> handoff(SteamAction.install(item.id)) }
            .setPositiveButton("Install") { _, _ -> sendControl(request) }
            .showHome("Install ${item.name}?", colors)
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
                        message = "Steam closed during startup. Open Full library to try again."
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
            loadLibrary(rescan = false)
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
            managing = it
        }
        controlNotice = message
        noticeUntil = SystemClock.elapsedRealtime() + 20_000L
        if (foreground) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            loadLibrary(rescan = false)
        }
    }

    private fun queueControls(live: Boolean) = column().apply {
        shelf.speed(live, System.currentTimeMillis() / 1000)?.let {
            addView(label(it, 13, colors.green, true).padded())
        }
        if (canControl()) {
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
        background = homeBox(colors.panel, colors.rule)
        setPadding(10.dp, 10.dp, 10.dp, 10.dp)
        val transfer = item.transfer
        val game = item.installed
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
            else -> "Cached in Steam"
        }
        addView(row().apply {
            val side = if (this@SteamActivity.width < 375) 52 else 63
            addView(libraryArtwork(item), LinearLayout.LayoutParams(side.dp, (side * 1.5).roundToInt().dp)
                .apply { marginEnd = 11.dp })
            addView(column().apply {
                addView(label(state, 12, tint, true))
                addView(label(item.name, 16, paper, true).apply {
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, 2.dp, 0, 0)
                })
                addView(row().apply {
                    fun primary(title: String, click: () -> Unit) {
                        addView(button(title, true, click).apply {
                            contentDescription = "$title · ${item.name}"
                            background = homeBox(tint)
                            setPadding(4.dp, 6.dp, 4.dp, 6.dp)
                            isEnabled = title != "Install" || pendingControl == null
                        }, flex())
                    }
                    when {
                        game != null -> primary(playLabel(game)) { choose(game.key, game.steamId) }
                        client && transfer == null && item.setup == null -> primary("Install") { install(item) }
                    }
                    if (client) addView(manageButton(item, item.inQueue || item.setup != null).apply {
                        setPadding(4.dp, 6.dp, 4.dp, 6.dp)
                    }, flex().apply { if (isNotEmpty()) marginStart = 5.dp })
                    if (game != null) addView(button("Graphics") {
                        menu = GameGraphics.show(this@SteamActivity, game, colors)
                    }.apply {
                        setPadding(2.dp, 6.dp, 2.dp, 6.dp)
                        textSize = 12f
                    }, LinearLayout.LayoutParams(0, -2, 1.25f).apply { marginStart = 5.dp })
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
            }, -1, 8.dp)
        }
        if (client && managing == item.id) addView(management(item), -1, -2)
    }

    private fun manageButton(item: LibraryGame, primary: Boolean = false): TextView {
        val expanded = item.id == managing
        val caption = if (expanded) "Done" else "Manage"
        return button(caption, primary) {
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
        addView(section(if (item.installed != null) "ON THIS DEVICE" else "DOWNLOAD"))
        val message = when (setup?.step) {
            InstallStep.REQUESTED -> "Request sent. Check Steam if confirmation or sign-in is needed."
            InstallStep.UNCONFIRMED -> "Steam hasn’t reported a transfer. Check the queue or sign in before retrying."
            InstallStep.PREPARING -> "Steam queued this game and requested compatibility tools. No game progress yet."
            InstallStep.STALLED -> "Steam queued this game, then reported no setup progress for at least 90 seconds."
            InstallStep.PREVIOUS -> "Steam previously requested standard Proton. No transfer was recorded."
            null -> when {
                item.installed != null -> "Installed on this device."
                item.transfer != null -> "Steam saves progress periodically. Files can grow between updates."
                else -> "Steam checks your licence and confirms the install size."
            }
        }
        addView(note(message))
        if (!desktop && item.inQueue) addView(note("Reopen Desktop to update progress."))
        if (desktop) action(if (refreshing) "Refreshing…" else "Refresh status") {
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
        action("Properties in Steam") { handoff(SteamAction.properties(id)) }
        if (item.installed == null && item.setup == null && !item.inQueue) action("Review install in Steam") {
            handoff(SteamAction.install(id))
        }
        if (item.installed == null) action("Graphics for next play") {
            menu = GameGraphics.show(this@SteamActivity, id, item.name, colors)
        }
        if (setup?.step in setOf(InstallStep.STALLED, InstallStep.PREVIOUS, InstallStep.UNCONFIRMED) ||
            item.transfer?.phase in setOf("Incomplete", "Update needed")) {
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

    private fun libraryExtras() {
        if (!hidden("games")) {
            library.addView(button("Linux game library…") { choose("games") }, -1, -2)
            library.addView(note("For Windows games, choose Manage on a title to check ARM64 compatibility."))
        }
        library.addView(button("Controller settings") {
            startActivity(Intent(this, WorkspaceActivity::class.java)
                .setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }, -1, -2)
        val other = local.filter { it.steamId == null }
        if (other.isNotEmpty()) library.addView(section("OMDROID  /  DESKTOP"))
        for (item in other) {
            library.addView(button(item.name) { choose(item.key) }, -1, -2)
            if (item.route == HomeRoute.POWDER) library.addView(button("The Powder Toy  ·  Store") {
                show(SteamTitle(SteamStore.POWDER, HomeGames.powder.name))
            }, -1, -2)
        }
        library.addView(section("STEAM  /  PC"))
        if (!hidden(HomeGames.link.key)) library.addView(button("Steam Link") { choose(HomeGames.link.key) }, -1, -2)
        library.addView(button("My games on Steam ↗") { link(MY_GAMES) }, -1, -2)
        library.addView(note("Steam Link streams from a paired PC. My games opens the Steam website."))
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
        val client = !hidden(HomeGames.client.key)
        val options = if (client) listOf("Steam Client on this device…") else emptyList()
        menu = AlertDialog.Builder(this).setItems((options + pages.map { it.first + " ↗" }).toTypedArray()) { _, i ->
            if (client && i == 0) choose(HomeGames.client.key) else link(pages[i - options.size].second)
        }.setNegativeButton("Cancel", null).showHome("Open on Steam", colors)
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
            val signature = Triple(item, kept, active)
            if (convertView?.tag == signature) return convertView
            return row().apply {
                tag = signature
                minimumHeight = 90.dp
                background = homeBox(colors.panel, if (active) accent else colors.rule)
                foreground = homeRipple(colors.selection)
                val size = if (width < 360 || wide && width < 760) 104 else 136
                addView(cover(item), LinearLayout.LayoutParams(size.dp, (size * .47f).roundToInt().dp).apply {
                    marginStart = 7.dp
                })
                addView(column().apply {
                    setPadding(10.dp, 7.dp, 6.dp, 7.dp)
                    addView(label(item.name, 14, paper, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                    if (item.offer.isNotEmpty()) addView(label(item.offer, 13, colors.green, true))
                    val os = if (tab == Tab.SAVED) "Saved" else listOfNotNull(
                        if (kept) "★" else null, item.platforms.joinToString(" / ") { if (it == "Windows") "Win" else it }
                    ).joinToString(" ")
                    if (os.isNotBlank()) addView(label(os, 11, accent))
                }, flex())
            }
        }
    }

    private fun cover(item: SteamTitle) = ImageView(this).apply {
        setBackgroundColor(colors.panel)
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
        foreground = homeRipple(colors.selection)
        isFocusable = true
        setOnClickListener { action() }
    }
    private fun button(value: String, primary: Boolean = false, action: () -> Unit) =
        label(value, 13, if (primary) ink else paper, true).apply {
            background = homeBox(if (primary) accent else colors.panel, if (primary) accent else colors.rule)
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
