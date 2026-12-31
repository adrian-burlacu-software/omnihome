package com.phoshdroid.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.phoshdroid.app.proot.ProotCommandBuilder
import com.phoshdroid.window.GameLink
import dev.omalauncher.wayland.XdgToplevel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal fun canShowSteam(id: String, phase: SteamWindow.Phase?) =
    id != SteamWindow.POWDER && SteamWindow.appId(id) != null && when (phase) {
        SteamWindow.Phase.WAITING, SteamWindow.Phase.TRANSITION,
        SteamWindow.Phase.COMPAT, SteamWindow.Phase.PROFILE, SteamWindow.Phase.STANDARD, SteamWindow.Phase.OPTION -> true
        else -> false
    }

internal fun autoShowsTerminalKeyboard(id: String) =
    id == "foot.desktop" || id == "nvim.desktop"

/** The document URI identifies the Linux application, never a command line. */
class HomeWindowActivity : AppCompatActivity() {
    private lateinit var surface: HomeWaylandSurface
    private val session by lazy { ViewModelProvider(this)[HomeWaylandSession::class.java] }
    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()
    private var menu: AlertDialog? = null
    private var gameId: String? = null
    private var backToLaunch: (() -> Unit)? = null
    private var presentation: GamePresentation? = null
    private val handoff = GamePlayerHandoff()
    private var lastGameMode: Int? = null
    private var syncReveal: (() -> Unit)? = null
    private val transitionTimeout = Runnable { syncReveal?.invoke() }
    private val player = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val requestedControls = result.resultCode == RESULT_OK
        val wasPresenting = presentation != null
        handoff.onPlayerResult(requestedControls = requestedControls, wasPresenting = wasPresenting)
        stopPresentation(byHost = false)
        if (requestedControls && ::surface.isInitialized) surface.post { controls() }
        else if (::surface.isInitialized) surface.post { syncReveal?.invoke() }
    }

    private fun stopPresentation(byHost: Boolean) {
        if (::surface.isInitialized) {
            surface.holdPresentation = false
            surface.removeCallbacks(transitionTimeout)
        }
        val active = presentation ?: return
        presentation = null
        if (byHost) handoff.onHostDismissed()
        active.gameMode?.let { lastGameMode = it }
        active.close()
    }

    private fun presentGame(manual: Boolean = false) {
        if (!::surface.isInitialized || !surface.canPresent || presentation != null ||
            handoff.awaitingResult || isFinishing || isDestroyed) return
        val uid = GameLink.partner(this, GameLink.player) ?: return
        if (manual) handoff.onManualPresent()
        val link = GamePresentation(uid, surface) { mode -> lastGameMode = mode }
        presentation = link
        handoff.onLaunchStarted()
        try {
            player.launch(link.intent())
        } catch (_: RuntimeException) {
            stopPresentation(byHost = true)
            handoff.onLaunchFailed()
            Toast.makeText(this, "Omdroid Games unavailable. Playing in Home.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) syncReveal?.invoke()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(PAUSED_IN_HOME, handoff.pausedByUser)
    }

    private val dark = Color.rgb(14, 18, 23)
    private val accent = Color.rgb(108, 230, 174)

    @Suppress("DEPRECATION")
    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.data?.lastPathSegment
        val appId = id?.let(SteamWindow::appId)
        if (id == null || intent.data != documentFor(id) || (appId == null && !ProotCommandBuilder.WINDOW_ID.matches(id))) {
            finishAndRemoveTask()
            return
        }
        handoff.restore(savedInstanceState?.getBoolean(PAUSED_IN_HOME) == true)
        gameId = appId
        val game = appId != null
        val media = HomeMediaInput.forApp(id)
        val label = intent.getStringExtra(LABEL)?.take(80)?.trim().orEmpty().ifBlank { id.removeSuffix(".desktop") }
        title = label
        setTaskDescription(ActivityManager.TaskDescription(label, taskIcon(label), dark))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(dark)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightNavigationBars = false
            isAppearanceLightStatusBars = false
            if (game) {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            if (game && ::surface.isInitialized) surface.keyboardVisibility(insets.isVisible(WindowInsetsCompat.Type.ime()))
            val safe = insets.getInsets(
                (if (game) 0 else WindowInsetsCompat.Type.systemBars()) or WindowInsetsCompat.Type.ime() or
                    WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        fun text(label: String, size: Float) = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = size
            typeface = resources.getFont(R.font.jetbrains_mono)
            gravity = Gravity.CENTER
            setPadding(12.dp, 8.dp, 12.dp, 8.dp)
        }
        fun action(label: String, block: () -> Unit) = text(label, 13f).apply {
            minHeight = 48.dp
            minWidth = 48.dp
            setTextColor(accent)
            isFocusable = true
            val background = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, background, true)
            if (background.resourceId != 0) setBackgroundResource(background.resourceId)
            setOnClickListener { block() }
        }

        val frame = FrameLayout(this)
        val loading = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(dark)
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(16.dp, 16.dp, 16.dp, 16.dp)
        }
        val progress = ProgressBar(this)
        val status = text("", 14f)
        // The task ID identifies the app, never a document. Android's result registry
        // survives recreation while the picker is in front. The ViewModel owns the copy.
        val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (isFinishing || session.started || media == null) return@registerForActivityResult
            if (uri == null) finishAndRemoveTask()
            else session.start(application, id, taskId, surface.initialOutput(), uri)
        }
        val choose = media?.let {
            action(it.prompt) {
                try {
                    picker.launch(arrayOf(*it.types))
                } catch (_: RuntimeException) {
                    status.text = "Android could not open the file picker.\n\n${HomeMediaInput.NOTICE}"
                }
            }
        }
        val fallback = action("Open in Omarchy Desktop") {
            if (id == SteamWindow.POWDER) {
                val saved = getSharedPreferences("home", MODE_PRIVATE).getString(GameRenderer.PREFERENCE, null)
                WorkspaceRouting.desktopApp(this, GameRenderer.saved(saved).id)
            } else if (appId != null) WorkspaceRouting.playInDesktop(this, appId, label)
            else WorkspaceRouting.desktopApp(this, if (id == "vector-run.desktop") "vector-run" else id)
            finishAndRemoveTask()
        }
        val artwork = appId?.let { steamId ->
            val cover = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                visibility = View.GONE
            }
            panel.addView(cover, 168.dp, 108.dp)
            lifecycleScope.launch {
                SteamArtwork.load(applicationContext, steamId)?.let {
                    cover.setImageBitmap(it)
                    if (session.state.value.gePrompt == null) cover.visibility = View.VISIBLE
                }
            }
            cover
        }
        panel.addView(progress)
        panel.addView(text(label, 20f))
        panel.addView(status)
        val hint = text(if (game) "Tap with two fingers for graphics, keyboard and game controls."
            else "Tap with two fingers for the keyboard and window controls.", 13f).apply {
            setTextColor(0xffaeb7ca.toInt())
        }
        panel.addView(hint)
        val geActions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        panel.addView(geActions)
        var offered: SteamWindow.GePrompt? = null
        if (choose != null) panel.addView(choose)
        val requested = intent.getLongExtra(STARTED, 0L)
        var first = savedInstanceState == null
        val retry = action("Retry") {
            if (game && session.state.value.error != null) {
                first = false
                handoff.resetForRetry()
                session.retry(application, id, taskId, surface.initialOutput(), displayHz = display?.refreshRate ?: 0f)
            }
        }.apply { visibility = View.GONE }
        val settings = action("Launch settings") {
            if (appId != null && session.state.value.error != null) graphics(appId)
        }.apply { visibility = View.GONE }
        panel.addView(retry)
        panel.addView(settings)
        panel.addView(fallback)
        val close = action("Close") {
            val state = session.state.value
            when {
                !game || state.error != null || state.preparing -> finishAndRemoveTask()
                state.phase == SteamWindow.Phase.CLOSING || state.phase == SteamWindow.Phase.TRANSITION -> moveTaskToBack(true)
                else -> session.closeGame()
            }
        }
        panel.addView(close)
        loading.addView(panel)
        lateinit var showSteam: TextView
        var preview: SteamWindow.Phase? = null
        var drawn = false
        fun reveal(state: HomeWaylandSession.State) {
            val available = drawn && state.active != null && state.error == null
            val canPreview = available && !state.closing && canShowSteam(id, state.phase)
            if (!canPreview || state.phase != preview) preview = null
            showSteam.visibility = if (canPreview) View.VISIBLE else View.GONE
            backToLaunch = if (preview == null) null else {
                {
                    preview = null
                    reveal(session.state.value)
                }
            }
            val ready = available && (state.phase?.reveal != false || preview != null)
            if (game) {
                val now = SystemClock.elapsedRealtime()
                val decision = handoff.decide(
                    available = available,
                    closing = state.closing,
                    previewing = preview != null,
                    phase = state.phase,
                    presenting = presentation != null,
                    autoEnabled = getSharedPreferences("home", MODE_PRIVATE).getBoolean(GamePresentation.ENABLED, false),
                    hasFocus = hasWindowFocus() && !isFinishing && !isDestroyed,
                    menuOpen = menu?.isShowing == true,
                    nowMs = now,
                )
                surface.holdPresentation = decision == GamePlayerHandoff.Decision.HOLD
                surface.gameDisplay(ready, state.phase == SteamWindow.Phase.RUNNING)
                loading.visibility = if (ready) View.GONE else View.VISIBLE
                surface.keepScreenOn = ready
                surface.removeCallbacks(transitionTimeout)
                when (decision) {
                    GamePlayerHandoff.Decision.PRESENT -> presentGame(manual = false)
                    GamePlayerHandoff.Decision.HOLD -> {
                        presentation?.setLoading(true)
                        val remaining = ((handoff.transitionDeadlineMs ?: now) - now).coerceAtLeast(1L)
                        surface.postDelayed(transitionTimeout, remaining)
                    }
                    GamePlayerHandoff.Decision.DISMISS -> stopPresentation(byHost = true)
                    GamePlayerHandoff.Decision.NONE -> {
                        if (presentation != null && state.phase == SteamWindow.Phase.RUNNING) {
                            presentation?.setLoading(false)
                        }
                    }
                }
            } else {
                loading.visibility = if (ready) View.GONE else View.VISIBLE
            }
        }
        // Only uncover this game's existing surface. Never launch a second Steam client.
        showSteam = action("Show Steam") {
            val state = session.state.value
            preview = state.phase
            reveal(state)
        }.apply { visibility = View.GONE }
        panel.addView(showSteam, panel.indexOfChild(close))
        surface = HomeWaylandSurface(this, ::controls, game = game, autoShowTerminal = autoShowsTerminalKeyboard(id)) {
            if (first && requested > 0) {
                Log.i(TAG, "First Linux frame in ${SystemClock.elapsedRealtime() - requested} ms")
            }
            first = false
            drawn = true
            session.firstFrame()
            reveal(session.state.value)
        }
        if (appId != null) {
            applyScaling(GameGraphics.upscaling(this, appId))
        }
        syncReveal = { reveal(session.state.value) }
        ViewCompat.addAccessibilityAction(surface, "Window controls") { _, _ ->
            controls()
            true
        }
        frame.addView(surface)
        frame.addView(loading)
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) {
            when {
                !session.started || session.state.value.error != null -> finishAndRemoveTask()
                else -> moveTaskToBack(true)
            }
        }
        lifecycleScope.launch {
            var visible: XdgToplevel? = null
            session.state.collect { state ->
                if (state.ended) {
                    stopPresentation(byHost = true)
                    finishAndRemoveTask()
                    return@collect
                }
                if (state.active !== visible) {
                    drawn = false
                    visible = state.active
                    loading.visibility = View.VISIBLE
                    stopPresentation(byHost = true)
                    surface.show(visible, state.steamPad, session.graphics)
                }
                val choosing = !session.started && media != null
                val prompt = state.gePrompt?.takeUnless { state.closing }
                if (prompt !== offered) {
                    offered = prompt
                    geActions.removeAllViews()
                    if (prompt != null) {
                        geActions.addView(action(prompt.action) { session.answerGe(prompt, accept = true) })
                        geActions.addView(action("Use Steam settings") { session.answerGe(prompt, accept = false) })
                    }
                    geActions.visibility = if (prompt != null) View.VISIBLE else View.GONE
                    artwork?.let { it.visibility = if (prompt == null && it.drawable != null) View.VISIBLE else View.GONE }
                }
                choose?.visibility = if (choosing) View.VISIBLE else View.GONE
                hint.visibility = if (!choosing && state.error == null && !state.waiting && prompt == null) View.VISIBLE else View.GONE
                progress.visibility = if (!choosing && state.error == null && prompt == null) View.VISIBLE else View.GONE
                status.text = when {
                    state.error != null -> state.error
                    choosing -> "${media.explanation}\n\n${HomeMediaInput.NOTICE}"
                    state.waiting -> "Still waiting for the app. You can try it in Desktop instead."
                    state.closing -> "Waiting for the game to close…"
                    prompt != null -> {
                        val retryMessage = if (state.geReplyFailed) "Could not send your choice. Try again.\n\n" else ""
                        retryMessage + prompt.phase.message + "\n\nTo skip setup for this launch only, use Steam settings."
                    }
                    state.phase == SteamWindow.Phase.GE_SELECT || state.phase == SteamWindow.Phase.GE_INSTALL ->
                        "Preparing to launch…"
                    id == SteamWindow.POWDER && state.phase == SteamWindow.Phase.WAITING -> "Preparing The Powder Toy…"
                    state.phase != null && !state.preparing -> state.phase.message
                    state.preparing && media != null -> "Preparing Linux and copying your selection…"
                    state.preparing -> "Preparing Linux… Initial setup can take a few minutes."
                    else -> "Opening…"
                }
                fallback.visibility = if (!choosing && (state.error != null || state.waiting)) View.VISIBLE else View.GONE
                if (game) {
                    retry.visibility = if (state.error != null) View.VISIBLE else View.GONE
                    settings.visibility = if (id != SteamWindow.POWDER && state.error != null) View.VISIBLE else View.GONE
                    close.isEnabled = !state.closing
                    close.text = if (state.error == null) "Cancel launch" else "Close"
                    if (state.phase == SteamWindow.Phase.CLOSING || state.phase == SteamWindow.Phase.TRANSITION) {
                        close.text = "Hide game"
                        close.isEnabled = true
                    }
                    reveal(state)
                } else if (state.error != null || state.waiting) loading.visibility = View.VISIBLE
            }
        }
        if (media == null && !session.started) startWindow(id)
    }

    private fun startWindow(id: String) {
        fun launchWindow() = session.start(application, id, taskId, surface.initialOutput(), displayHz = display?.refreshRate ?: 0f)
        val settings = getSharedPreferences("home", MODE_PRIVATE)
        val offer = DesktopController.offerSteamInput(id, settings) {
            val manager = getSystemService(InputManager::class.java)
            manager != null && manager.inputDeviceIds.any { manager.getInputDevice(it).isPhysicalController() }
        }
        if (!offer) return launchWindow()

        // Steam and Wine decide which drivers to use at startup. Ask before creating the session.
        fun choose(enabled: Boolean) {
            if (isFinishing || isDestroyed || session.started) return
            DesktopController.chooseSteamInput(settings, enabled)
            launchWindow()
        }
        menu = AlertDialog.Builder(this)
            .setTitle("Use Steam Input?")
            .setMessage("A controller is connected. Home can send its buttons and sticks to Steam as an Xbox controller. " +
                "This is experimental. Change your choice in Games → Controller.")
            .setPositiveButton("Use Steam Input") { _, _ -> choose(true) }
            .setNegativeButton("Keep off") { _, _ -> choose(false) }
            .setOnCancelListener { finishAndRemoveTask() }
            .show()
    }

    private fun applyScaling(settings: GameGraphics.Upscaling) {
        surface.apexEnabled = settings.enabled
        surface.sharpness = settings.sharpness
    }

    private fun graphics(appId: String) {
        val colors = HomeAppearance.read(getSharedPreferences("home", MODE_PRIVATE).all)
            .palette(resources.configuration.isNightModeActive)
        menu = GameGraphics.show(this, appId, title.toString(), colors,
            showDxvk = intent.data?.lastPathSegment != SteamWindow.POWDER,
            onSaved = ::applyScaling, onPreview = ::applyScaling)
    }

    override fun onResume() {
        super.onResume()
        if (::surface.isInitialized) gameId?.let { applyScaling(GameGraphics.upscaling(this, it)) }
    }

    private fun controls() {
        val state = session.state.value
        val active = state.active ?: return
        if (isFinishing || isDestroyed || menu?.isShowing == true) return
        val appId = gameId
        if (appId != null && !surface.gameInputEnabled) return
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (appId != null) {
            backToLaunch?.let { actions += "Back to launch" to it }
            val mode = if (surface.apexActive) "Apex SR 2 · ${(surface.sharpness * 100).roundToInt()}%" else "Standard scaling"
            val graphics = session.graphics
            val fps = surface.presentationFps ?: graphics.fps
            val limit = if (fps < graphics.fps) "cooling · $fps FPS limit" else "$fps FPS limit"
            actions += "Graphics · ${graphics.resolution.height}p · $limit · $mode" to { graphics(appId) }
            if (surface.canPresent && GamePresentation.available(this)) {
                val modeLabel = GamePresentation.modeName(lastGameMode)?.let { " · Game Mode $it" }.orEmpty()
                actions += "Play in Omdroid Games$modeLabel" to { presentGame(manual = true) }
            }
            val controller = SteamPad.label(intent.data?.lastPathSegment.orEmpty(), DesktopController.steamInput,
                state.steamPad, DesktopController.layout)
            actions += "Controller · $controller" to {
                startActivity(Intent(this, WorkspaceActivity::class.java)
                    .putExtra(WorkspaceActivity.GAME_WITHOUT_PAD,
                        intent.data?.lastPathSegment != SteamWindow.POWDER && state.steamPad == null)
                    .setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        actions += "Toggle keyboard" to { surface.post { surface.toggleKeyboard() } }
        if (state.count > 1) actions += "Next window" to { session.cycle() }
        if (appId == null) {
            actions += "Hide app" to { moveTaskToBack(true) }
            actions += "Close window" to { session.closeWindow() }
        } else {
            actions += "Hide game" to { moveTaskToBack(true) }
            if (!state.closing) actions += "Request close" to { session.closeGame() }
        }
        menu = AlertDialog.Builder(this)
            .setTitle(if (appId != null) title else active.title.takeIf { it.isNotBlank() }?.take(100) ?: title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, index ->
                if (session.state.value.active === active) actions[index].second()
            }.show()
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_MENU ||
            (event.keyCode == KeyEvent.KEYCODE_SPACE && event.isCtrlPressed && event.isAltPressed)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) controls()
            return true
        }
        if (::surface.isInitialized && surface.forwardWindowKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (::surface.isInitialized && surface.forwardControllerMotion(event)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.data == this.intent.data) Log.i(TAG, "Reused document task=$taskId")
    }

    override fun onDestroy() {
        syncReveal = null
        menu?.dismiss()
        stopPresentation(byHost = true)
        if (::surface.isInitialized) surface.show(null)
        super.onDestroy()
    }

    private fun taskIcon(label: String): Bitmap {
        val bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(dark)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            textSize = 68f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(label.take(2).uppercase(), 80f, 80f - (paint.ascent() + paint.descent()) / 2, paint)
        return bitmap
    }

    companion object {
        private const val TAG = "OmdroidWindow"
        private const val STARTED = "requestedAt"
        private const val LABEL = "linuxLabel"
        private const val PAUSED_IN_HOME = "pausedInHome"

        fun open(activity: Activity, desktopId: String, label: String) {
            require(ProotCommandBuilder.WINDOW_ID.matches(desktopId))
            openTask(activity, desktopId, label)
        }

        internal fun play(activity: Activity, item: HomeItem) {
            if (item == HomeGames.powder) return openTask(activity, SteamWindow.POWDER, item.name)
            require(item.steam && item.game && item.route == HomeRoute.CONFIRM_DESKTOP)
            openTask(activity, SteamWindow.key(requireNotNull(item.steamId)), item.name)
        }

        private fun documentFor(id: String) = Uri.Builder().scheme("omdroid").authority("window").appendPath(id).build()

        private fun openTask(activity: Activity, id: String, label: String) {
            val started = SystemClock.elapsedRealtime()
            val document = documentFor(id)
            // intoExisting matches both the private component and the document URI.
            // On return, keep the root Activity and avoid the normal task-launch
            // animation. A task removed in the meantime starts normally.
            val request = Intent(activity, HomeWindowActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(document)
                .putExtra(LABEL, label)
                .putExtra(STARTED, started)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (HomeWindowTasks.live.taskFor(id) != null) {
                request.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            activity.startActivity(request)
        }
    }
}
