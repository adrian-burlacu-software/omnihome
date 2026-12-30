package com.phoshdroid.app

import com.phoshdroid.app.direct.DirectDesktopActivity
import com.phoshdroid.app.direct.DirectDisplay
import com.phoshdroid.app.direct.DirectDisplayMode
import com.phoshdroid.app.extraction.BasePackKeepAlive
import com.phoshdroid.app.extraction.BasePacks
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.StatFs
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.phoshdroid.app.extraction.AssetExtractor
import com.phoshdroid.app.extraction.GuestImage
import com.phoshdroid.app.extraction.GuestImageInstaller
import com.phoshdroid.app.extraction.OverlayBackup
import com.phoshdroid.app.launch.DeviceMemory
import com.phoshdroid.app.launch.DisplayGeometry
import com.phoshdroid.app.launch.DockState
import com.phoshdroid.app.launch.DockStatus
import com.phoshdroid.app.launch.DockStatusReader
import com.phoshdroid.app.launch.FailedLaunch
import com.phoshdroid.app.launch.FailedLaunchScreen
import com.phoshdroid.app.launch.GpuModeRule
import com.phoshdroid.app.launch.OverlayOta
import com.phoshdroid.app.launch.DesktopUpdate
import com.phoshdroid.app.launch.DesktopUpdateError
import com.phoshdroid.app.launch.DesktopUpdateFailure
import com.phoshdroid.app.launch.GuestRuntimeAccess
import com.phoshdroid.app.launch.GuestUpdateService
import com.phoshdroid.app.launch.guestUpdateProgressText
import com.phoshdroid.app.launch.HostRuntimeUpdate
import com.phoshdroid.app.launch.ReadyReason
import com.phoshdroid.app.launch.LaunchAction
import com.phoshdroid.app.launch.LaunchDecision
import com.phoshdroid.app.launch.LaunchReadiness
import com.phoshdroid.app.launch.ReadyDecision
import com.phoshdroid.app.launch.RefreshRate
import com.phoshdroid.app.launch.SessionPrep
import com.phoshdroid.app.launch.SoftwareResolution
import com.phoshdroid.app.launch.UiModeFile
import com.phoshdroid.app.launch.UiModePolicy
import com.phoshdroid.app.launch.UiScale
import com.phoshdroid.app.launch.UiScaleFile
import com.phoshdroid.app.launch.XGeometry
import com.phoshdroid.app.proot.ProotCommandBuilder
import com.phoshdroid.app.proot.ProotDistroManager
import com.phoshdroid.app.proot.ProotService
import com.phoshdroid.app.settings.PhoshdroidPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.File

class LauncherActivity : AppCompatActivity() {
    private lateinit var statusText: TextView
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var errorText: TextView

    /** Shown with the session-ended/did-not-start screens; hidden otherwise. */
    private lateinit var startAgainButton: android.widget.Button

    private val notificationPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { /* proceed regardless */ }

    // The running proot session's window dimensions are persisted in
    // SharedPreferences. onCreate compares CURRENT display to LAST SAVED
    // dimensions; if they differ (e.g. user folded the phone between launches)
    // we kill the process and relaunch so the new proot run picks up the
    // current metrics. Persisted state survives process death.
    private var restartInFlight = false
    private var showingSettings = false

    /** Milliseconds since the launcher was created, for the contract's `launch:` lines. */
    private val createdAtMs = SystemClock.elapsedRealtime()

    /** The X root size predicted for this hand-over; every consumer shares it. */
    private var geometry = XGeometry(0, 0, 0)
    private var winWidth = 0
    private var winHeight = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent?.action == ACTION_SETTINGS) {
            showSettings()
            return
        }

        showLauncher()

        if (checkForDisplayShift("onCreate")) return

        // The guest asked for a restart (Reboot in the Omarchy menu): the service has
        // already ended the old session, so this is the START path (launch contract, section 11).
        if (consumeSessionRestart(intent)) {
            logLaunch("restart requested by the guest")
            if (!bootstrapInProgress) startBootstrap()
            return
        }

        // The service brought us here because the guest exited on its own.
        // Show it; a session must never start from this screen.
        val endedExitCode = consumeSessionEnded(intent)
        if (endedExitCode != null) {
            showSessionEnded(endedExitCode)
            return
        }

        when (LaunchDecision.decide(bootstrapInProgress, bootstrapCompleted, ProotService.activeKind())) {
            LaunchAction.WAIT -> {
                // A previous LauncherActivity instance in this process already
                // kicked off bootstrap — it is extracting or suspended in
                // waitForDesktopReady. Starting a second one would tear down the
                // first's session mid-setup, so show the splash and let it
                // finish.
                logLaunch("decision wait")
            }

            LaunchAction.FORWARD -> {
                // The desktop is up from a previous
                // bootstrap in this process. Re-tapping the icon lands here;
                // forward instead of sitting on the loading screen.
                logLaunch("decision forward")
                showDesktop()
            }

            LaunchAction.START -> {
                logLaunch("decision start")
                startBootstrap()
            }
        }
    }

    private fun showSettings() {
        showingSettings = true
        // The preference fragment is transparent. Give it an empty host so
        // launcher artwork and progress controls cannot show through it.
        setContentView(FrameLayout(this))
        applySystemBarInsets()
        supportFragmentManager.beginTransaction()
            .replace(android.R.id.content, SettingsFragment()).commitNow()
    }

    /** Protect both launcher controls and the Settings fragment from Android's bars. */
    private fun applySystemBarInsets() {
        val content = findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(content)
    }

    private fun showLauncher() {
        // singleTask reuses the Settings activity for a launcher icon tap and
        // for the return after factory reset. Recreate and bind the launcher
        // views before any START/FORWARD/error path touches them.
        supportFragmentManager.findFragmentById(android.R.id.content)?.let {
            supportFragmentManager.beginTransaction().remove(it).commitNow()
        }
        showingSettings = false
        setContentView(R.layout.activity_launcher)
        // Target 35 draws behind Android's bars. Keep retry controls outside
        // the taskbar/cutout, including when a long session log needs scrolling.
        applySystemBarInsets()
        statusText = findViewById(R.id.statusText)
        progressBar = findViewById(R.id.progressBar)
        errorText = findViewById(R.id.errorText)
        startAgainButton = findViewById(R.id.startAgainButton)
        startAgainButton.setOnClickListener {
            if (!bootstrapInProgress) {
                logLaunch("explicit retry requested")
                GuestRuntimeAccess.requestRetry()
                startBootstrap()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The launcher icon (or the FGS notification) was tapped while this
        // LauncherActivity was already alive in the background. The same
        // decision as onCreate: forward if the desktop is up, wait if a
        // bootstrap is running, start otherwise (the previous session ended).
        setIntent(intent)
        if (intent.action == ACTION_SETTINGS) {
            showSettings()
            return
        }
        if (showingSettings) {
            showLauncher()
            if (checkForDisplayShift("settings return")) return
        }
        if (restartInFlight) return
        if (consumeSessionRestart(intent)) {
            logLaunch("restart requested by the guest")
            if (!bootstrapInProgress) startBootstrap()
            return
        }
        val endedExitCode = consumeSessionEnded(intent)
        if (endedExitCode != null) {
            showSessionEnded(endedExitCode)
            return
        }
        when (LaunchDecision.decide(bootstrapInProgress, bootstrapCompleted, ProotService.activeKind())) {
            LaunchAction.WAIT -> logLaunch("decision wait")
            LaunchAction.FORWARD -> {
                logLaunch("decision forward")
                showDesktop()
            }
            LaunchAction.START -> {
                logLaunch("decision start")
                startBootstrap()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (showingSettings || restartInFlight || isFinishing) return
        // Catches the case where bootstrap completed while we were paused
        // (Android backed our startActivity call out as BAL_BLOCK). Only
        // FORWARD acts here: a START from onResume would restart the session
        // every time an error screen is resumed.
        if (LaunchDecision.decide(bootstrapInProgress, bootstrapCompleted, ProotService.activeKind()) ==
            LaunchAction.FORWARD
        ) {
            logLaunch("decision forward")
            showDesktop()
        }
    }

    /** The START path: one bootstrap at a time, from the splash or an error screen. */
    private fun startBootstrap() {
        if (bootstrapInProgress) return
        bootstrapInProgress = true
        bootstrapCompleted = false
        // A Start again or an icon tap clears whatever the error screen showed.
        startAgainButton.visibility = View.GONE
        showProgress(getString(R.string.preparing_desktop))
        requestNotificationPermission()
        lifecycleScope.launch {
            try {
                // bootstrap() returning false means the error screen is up: the
                // flag stays unset, so the next icon tap takes the START path
                // again instead of forwarding to a display nothing draws on.
                if (bootstrap() && ProotService.isDesktopRunning()) bootstrapCompleted = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError("Startup failed: ${e.message}\n\n${e.stackTraceToString()}", copyable = true)
            } finally {
                bootstrapInProgress = false
                // Omnihome: the GPU drew nothing; the same start again, in software.
                if (retryInSoftware) {
                    retryInSoftware = false
                    window.decorView.post { startBootstrap() }
                }
            }
        }
    }

    /** Omnihome: set when a session on the GPU drew nothing and the launch goes again in software. */
    private var retryInSoftware = false

    // onConfigurationChanged / onResume / DisplayListener inside this
    // activity intentionally do NOT trigger shift detection — splash-time
    // dimension flicker would otherwise look like a shift and tear down
    // the in-flight bootstrap. The cold-start onCreate check below covers
    // initial-launch shifts; subsequent foreground events (including ones
    // that happen while the desktop is on top, not LauncherActivity) are
    // handled by DisplayShiftMonitor at the Application level.

    private fun currentDisplayId(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.displayId ?: 0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay?.displayId ?: 0
        }

    /**
     * Compares the activity's current display to whatever the running proot
     * session was started against.
     *
     * A size change is never a reason to die by default: a fresh process has
     * no session to restart, and a live one follows the X root (contract
     * section 3), so a restart would only destroy the user's open apps. The
     * old restart path stays reachable behind [RESTART_SESSION_ON_DISPLAY_SHIFT]
     * for a device round that finds the guest fails to follow. Returns true
     * only when a restart was actually initiated.
     *
     * Uses WindowManager.currentWindowMetrics instead of resources.displayMetrics
     * because the latter can return stale values during onCreate before Android
     * has finished propagating the activity's final configuration — which would
     * otherwise cause false-positive shifts on subsequent lifecycle callbacks.
     */
    private fun checkForDisplayShift(source: String): Boolean {
        if (restartInFlight) return true
        val bounds = windowManager.currentWindowMetrics.bounds
        val currentW = bounds.width()
        val currentH = bounds.height()
        val currentId = currentDisplayId()
        val prefs = getSharedPreferences(DISPLAY_STATE_PREFS, MODE_PRIVATE)
        val lastW = prefs.getInt("last_w", 0)
        val lastH = prefs.getInt("last_h", 0)
        val lastId = prefs.getInt("last_id", -1)

        if (lastW != 0 && (lastW != currentW || lastH != currentH || lastId != currentId)) {
            val freshProcess = !bootstrapCompleted && !bootstrapInProgress && !ProotService.isDesktopRunning()
            val restart = RESTART_SESSION_ON_DISPLAY_SHIFT && !freshProcess
            android.util.Log.i(
                "Phoshdroid",
                "[$source] display shift ${lastW}x$lastH@$lastId -> ${currentW}x$currentH@$currentId, " +
                    if (restart) "restarting" else "recording",
            )
            prefs
                .edit()
                .putInt("last_w", currentW)
                .putInt("last_h", currentH)
                .putInt("last_id", currentId)
                .commit() // sync so a restarted process sees the new values
            if (restart) {
                restartInFlight = true
                restartApp()
                return true
            }
            return false
        }
        // First run or same dimensions — record and move on.
        prefs
            .edit()
            .putInt("last_w", currentW)
            .putInt("last_h", currentH)
            .putInt("last_id", currentId)
            .apply()
        return false
    }

    /**
     * Predicts the X root size for this hand-over from the window it will be
     * shown in (contract section 1), for the guest's `OMARCHY_OUTPUT_*` hint.
     *
     * Three sources of dimensions for a 0x0 window, in order of preference:
     *   1. WindowManager.currentWindowMetrics — authoritative once the activity
     *      is attached, but can return 0x0 during very early lifecycle phases
     *      (observed on Pixel 9 Pro Fold coming out of Doze).
     *   2. resources.displayMetrics — activity bounds on Android 11+, same edge
     *      case.
     *   3. The last-known dims checkForDisplayShift already wrote — always
     *      populated, a guaranteed-non-zero fallback.
     *
     * Without (3) an empty size propagates into the guest's start.sh, which
     * writes an empty `mode=` line.
     *
     * Docked (a3), every input comes from the TARGET display instead.
     */
    private fun computeGeometry(): XGeometry {
        val dock = dockStatus()
        val dockedDisplay = dock.display
        if (dock.docked && dockedDisplay != null && dockedDisplay.width > 0 && dockedDisplay.height > 0) {
            winWidth = dockedDisplay.width
            winHeight = dockedDisplay.height
            return DisplayGeometry.forDisplay(
                displayWidth = dockedDisplay.width,
                displayHeight = dockedDisplay.height,
            )
        }
        return builtinGeometry(recordWindow = true)
    }

    /**
     * The undocked prediction: the launcher's own window on the built-in display.
     * [recordWindow] false leaves [winWidth]/[winHeight] alone.
     */
    private fun builtinGeometry(recordWindow: Boolean): XGeometry {
        val metrics = windowManager.currentWindowMetrics
        val bounds = metrics.bounds
        var width = bounds.width()
        var height = bounds.height()
        var insetLeft = 0
        var insetTop = 0
        var insetRight = 0
        var insetBottom = 0
        if (width > 0 && height > 0) {
            // Omnihome: with Android's status and navigation bars on screen (the default), the
            // X view is laid out between them, so they come off the prediction too; a root
            // predicted for the full window put the desktop's bottom under the navigation bar
            // and left Hyprland's output pinned to a mode the X root never had.
            // Under the bars (wallpaper behind them), the X view is the whole window, cutout
            // included: nothing comes off.
            val insetTypes = 0
            val cutout =
                if (insetTypes == 0) android.graphics.Insets.NONE
                else metrics.windowInsets.getInsetsIgnoringVisibility(insetTypes)
            insetLeft = cutout.left
            insetTop = cutout.top
            insetRight = cutout.right
            insetBottom = cutout.bottom
        } else {
            val dm = resources.displayMetrics
            width = dm.widthPixels
            height = dm.heightPixels
        }
        if (width <= 0 || height <= 0) {
            val prefs = getSharedPreferences(DISPLAY_STATE_PREFS, MODE_PRIVATE)
            width = prefs.getInt("last_w", 0)
            height = prefs.getInt("last_h", 0)
        }
        if (recordWindow) {
            winWidth = width
            winHeight = height
        }

        return DisplayGeometry.compute(
            windowWidth = width,
            windowHeight = height,
            insetLeft = insetLeft,
            insetTop = insetTop,
            insetRight = insetRight,
            insetBottom = insetBottom,
        )
    }

    /**
     * Omnihome: when this session ran on the GPU, ends it and has the launch go again in software
     * (GpuDetector.softwareFallbackReason, kept for the rest of this run); false when it already
     * ran in software, for the caller to show the error.
     */
    private suspend fun endForSoftware(
        gpu: com.phoshdroid.app.launch.GpuMode,
        reason: String,
    ): Boolean {
        if (gpu == com.phoshdroid.app.launch.GpuMode.SOFTWARE) return false
        com.phoshdroid.app.launch.GpuDetector.softwareFallbackReason = reason
        logLaunch("gpu failed: $reason; again in software")
        statusText.text = getString(R.string.direct_display_fell_back)
        runInterruptible(Dispatchers.IO) {
            if (ProotService.isDesktopRunning()) ProotService.stopAndAwait(applicationContext)
            DirectDisplay.stop()
            DirectDisplayMode.end()
        }
        retryInSoftware = true
        return true
    }

    /** Omnihome: true once Hyprland drew on direct display, false after the timeout or its exit. */
    private suspend fun waitForDirectFrame(): Boolean {
        val until = System.currentTimeMillis() + DirectDisplayMode.FIRST_FRAME_TIMEOUT_MS
        while (System.currentTimeMillis() < until) {
            if (DirectDisplay.frames() > 0) {
                logLaunch("display direct first frame")
                return true
            }
            if (!ProotService.isDesktopRunning()) return false
            delay(250)
        }
        return false
    }

    /** Hands over to the desktop screen (direct/DirectDesktopActivity.kt). */
    private fun showDesktop() {
        startActivity(Intent(this, DirectDesktopActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        logLaunch("handover done direct")
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    /** The dock state right now (a1), from the Android edge. */
    private fun dockStatus(): DockStatus = DockStatusReader.read(this)

    /** a3: the scale is resolved against the display the desktop will be on. */
    private fun targetDensityDpi(dock: DockStatus): Int {
        val fromDisplay = if (dock.docked) dock.display?.densityDpi ?: 0 else 0
        return if (fromDisplay > 0) fromDisplay else resources.displayMetrics.densityDpi
    }

    private fun restartApp() {
        try {
            com.phoshdroid.app.proot.ProotService
                .stop(this)
        } catch (_: Exception) {
        }
        val restartIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (restartIntent != null) {
            restartIntent.addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK,
            )
            val pending =
                android.app.PendingIntent.getActivity(
                    this,
                    0,
                    restartIntent,
                    android.app.PendingIntent.FLAG_IMMUTABLE,
                )
            val am = getSystemService(android.app.AlarmManager::class.java)
            am?.set(android.app.AlarmManager.RTC, System.currentTimeMillis() + 200, pending)
        }
        finishAffinity()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        // Do not open the all-files settings page from the launch path. That
        // system activity stops LauncherActivity, so the Android 14 BAL guard
        // at the end of bootstrap() sees a non-STARTED activity and skips the
        // desktop hand-over on every cold start: the phone lands on the
        // Settings screen and the desktop only appears once the user backs out.
        // MANAGE_EXTERNAL_STORAGE is only needed by the "Mount /sdcard"
        // preference, so requestAllFilesAccess() belongs behind that setting,
        // not here.
    }

    private suspend fun bootstrap(): Boolean {
        val filesDir = applicationContext.filesDir
        val extractor = AssetExtractor()

        // A START that finds a live session (a Stop that has not reached the
        // service yet, or a guest exit is still being noticed) stops it first:
        // one X server, one guest, one session. Off the main thread, bounded —
        // a guest that will not die must not hang the launch forever.
        if (ProotService.hasLiveProcesses()) {
            runInterruptible(Dispatchers.IO) { ProotService.stopAndAwait(applicationContext) }
            logLaunch("stopped previous session")
        }

        // Phases 1 and 2: the Termux prefix with its host runtime, and the guest image.
        val prefixDir = "$filesDir/usr"
        var rootfsDir = extractHostAndGuest(filesDir, extractor) ?: return false
        // Never mix a new native overlay with the old guest's libraries. A
        // complete dependency migration must finish before either is updated.
        var desktopUpdate: DesktopUpdate? = null
        val matchesTarget = withContext(Dispatchers.IO) { GuestRuntimeAccess.matchesTarget(applicationContext) }
        if (!matchesTarget) {
            if (!GuestRuntimeAccess.bootReady(this)) {
                showError(getString(R.string.guest_update_restart))
                return false
            }
            if (GuestRuntimeAccess.rejected(this)) {
                showGuestUpdateProblem(getString(R.string.guest_update_retry))
                return false
            }
            showProgress(getString(R.string.updating_desktop))
            progressBar.isIndeterminate = true
            // A foreground service must be started from the visible launcher.
            while (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) delay(100)
            val progressUpdates = lifecycleScope.launch {
                while (true) {
                    statusText.text = guestUpdateProgressText()
                    delay(1000)
                }
            }
            try {
                GuestUpdateService.start(this)
                rootfsDir = runInterruptible(Dispatchers.IO) {
                    GuestRuntimeAccess.prepare(applicationContext) { clone ->
                        desktopUpdate = installGuestPayload(clone, requireCurrentDesktop = true)
                    }
                }
                logLaunch("guest-migrated root=${rootfsDir.name}")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.e("Phoshdroid", "Guest package update failed", error)
                showGuestUpdateProblem(getString(R.string.guest_update_retry), error)
                return false
            } finally {
                progressUpdates.cancel()
                GuestUpdateService.stop(applicationContext)
            }
        }
        try {
            if (desktopUpdate == null) desktopUpdate = withContext(Dispatchers.IO) {
                GuestRuntimeAccess.prepareImageOverlays(applicationContext, rootfsDir)
                installGuestPayload(rootfsDir).also { OverlayOta.maybeAutoCheck(applicationContext) }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.e("Phoshdroid", "Desktop update failed", error)
            when (val failure = DesktopUpdateFailure.classify(error)) {
                is DesktopUpdateError.InsufficientSpace ->
                    showError(
                        getString(
                            R.string.error_no_space,
                            formatSize(failure.requiredBytes),
                            formatSize(failure.availableBytes),
                        ),
                        copyable = true,
                    )
                is DesktopUpdateError.Failed ->
                    showError(
                        getString(R.string.error_desktop_update) +
                            "\n\n" +
                            getString(R.string.error_desktop_update_reason, failure.detail),
                        copyable = true,
                    )
            }
            startAgainButton.visibility = View.VISIBLE
            return false
        }
        val installedDesktop = checkNotNull(desktopUpdate)
        val requireMarker = installedDesktop.pending || GuestRuntimeAccess.pending(this)
        // Do not launch a new desktop behind another foreground app after a long download.
        while (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) delay(100)

        // Phase 3: Set up rootfs for proot (bypass proot-distro, call proot directly)
        statusText.text = getString(R.string.preparing_desktop)
        progressBar.visibility = View.GONE

        // Ensure the shared tmp dir exists for the guest's runtime dir and sockets
        File(prefixDir, "tmp").mkdirs()
        withContext(Dispatchers.IO) {
            com.phoshdroid.app.proot.ProotLinkStorage.prepare(rootfsDir)
        }

        // Phase 4 is gone: the guest session runs as uid 1000 (proot -i), so
        // there is no root-side prep script to feed. The launcher prepares the
        // runtime dir (SessionPrep); ProotService writes resolv.conf.

        // The dock state is read once here, before anything below is written.
        val dock = dockStatus()
        android.util.Log.i("Phoshdroid", DockState.logLine(dock))
        android.util.Log.i("Phoshdroid", "dock: inputs ${DockStatusReader.describeInputs(this)}")
        // The predicted output is computed first because the software half-resolution rule
        // needs the window the session will be shown in (its scale is resolved from that window).
        // It feeds the guest's OMARCHY_OUTPUT_* hint (contract section 1).
        geometry = computeGeometry()
        // One display decision per session (SoftwareResolution): the GPU path the guest will
        // actually rasterise on, the resolved UI scale, and the dock state. The display's buffer
        // size, the predicted output, OMARCHY_SCALE and the live ui-scale file all read
        // this one answer, so they cannot disagree.
        val sessionPrefs = PhoshdroidPreferences(this)
        val memoryTier = DeviceMemory.read(this)
        // Omnihome: the per-GPU detector (Adreno, Mali, Xclipse), not upstream's Adreno-only check,
        // which reads every other GPU as software and would halve the resolution and cap the refresh.
        val gpuMode =
            com.phoshdroid.app.launch.GpuDetector.forSession(
                this,
                sessionPrefs.gpuMode,
                runCatching { GuestRuntimeAccess.selectedRoot(this) }.getOrNull(),
            ).first
        val sessionDisplay =
            SoftwareResolution.forSession(
                gpu = gpuMode,
                scale =
                    UiScale.resolve(
                        sessionPrefs.uiScale,
                        targetDensityDpi(dock),
                        minOf(winWidth, winHeight),
                    ),
                docked = dock.docked,
                preference = sessionPrefs.displayResolution,
                tightMemory = memoryTier.tightMemory,
            )
        val targetDisplay = if (dock.docked) dock.display else dock.builtin
        val sessionRefreshMhz =
            RefreshRate.resolve(
                stored = sessionPrefs.refreshMode,
                displayRefreshHz = targetDisplay?.refreshHz ?: 0f,
                gpu = gpuMode,
                lowMemory = memoryTier.lowMemory,
            )
        if (sessionDisplay.halfResolution) geometry = SoftwareResolution.halved(geometry)
        logLaunch(
            "display-mode half=${sessionDisplay.halfResolution} " +
                "gpu=${gpuMode.value} guest-scale=${sessionDisplay.guestScale} " +
                "refresh=${sessionRefreshMhz}mHz low-mem=${memoryTier.lowMemory} " +
                "tight-mem=${memoryTier.tightMemory} root=${geometry.width}x${geometry.height}",
        )

        // Phase 5: the display, then proot, then the desktop screen.
        statusText.text = getString(R.string.starting_desktop)

        val tmpDir = File(prefixDir, "tmp")
        val removedStale =
            withContext(Dispatchers.IO) {
                tmpDir.mkdirs()
                SessionPrep(tmpDir).prepare()
            }
        removedStale.forEach {
            android.util.Log.i("Phoshdroid", "launch: removed stale $it")
        }
        val launchWidth = geometry.width
        val launchHeight = geometry.height

        val sessionScale = sessionDisplay.guestScale
        val (ui, scaleOutcome) =
            withContext(Dispatchers.IO) {
                val uiResult =
                    UiModeFile(rootfsDir).apply(
                        keyboard = dock.keyboard,
                        diagonalInches = dock.builtinDiagonalInches,
                        thresholdInches = sessionPrefs.uiModeThreshold,
                    )
                val scaleResult =
                    try {
                        UiScaleFile(rootfsDir).apply(sessionScale)
                    } catch (e: Exception) {
                        null
                    }
                uiResult to scaleResult
            }

        // Start the guest while the user still sees this loading screen
        // (logo + "Starting desktop…").
        android.util.Log.e("Phoshdroid", "Starting ProotService...")
        logLaunch(
            "ui ${ui.effective} ${if (ui.written != null) "written" else "kept"} (${ui.reason}) " +
                "kb=${if (dock.keyboard) 1 else 0} " +
                "in=${UiModePolicy.formatInches(dock.builtinDiagonalInches)} " +
                "thr=${UiModePolicy.formatInches(sessionPrefs.uiModeThreshold)} " +
                "mouse=${if (dock.mouse) 1 else 0}",
        )
        logLaunch(
            "ui-scale $sessionScale half=${sessionDisplay.halfResolution} " +
                "${if (scaleOutcome?.written == true) "written" else "kept"}",
        )
        val launchStartedAtMs = System.currentTimeMillis()
        // Omnihome: the display starts lending buffers now (direct/DirectDisplayMode.kt):
        // Hyprland has to draw before the desktop can be ready at all. The software half path
        // draws at half each axis; Android scales it up.
        val displayError = DirectDisplayMode.begin(this, File(prefixDir), sessionDisplay.halfResolution)
        if (displayError != null) {
            logLaunch("display failed: $displayError")
            showSessionProblem(getString(R.string.error_desktop_not_started, displayError))
            return false
        }
        logLaunch("display direct ${DirectDisplayMode.sessionSize}")
        ProotService.start(
            this,
            launchWidth,
            launchHeight,
            sessionScale,
            dock.launchDisplayId,
            sessionRefreshMhz,
        )
        logLaunch("session-started")
        statusText.text = getString(R.string.starting_desktop)

        // Omnihome: Hyprland must draw its first frame in time, or this session ends at once
        // instead of waiting out the ready timeout on a display nothing draws on: on the GPU it
        // starts again in software, already in software it is an error.
        if (!waitForDirectFrame()) {
            val reason =
                when {
                    DirectDisplay.connections() == 0L -> "Hyprland never connected"
                    !ProotService.isDesktopRunning() -> "Hyprland exited after connecting"
                    else -> "Hyprland drew no frame"
                }
            logLaunch("display direct failed: $reason")
            if (endForSoftware(gpuMode, reason)) return false
            runInterruptible(Dispatchers.IO) {
                if (ProotService.isDesktopRunning()) ProotService.stopAndAwait(applicationContext)
                DirectDisplay.stop()
                DirectDisplayMode.end()
                GuestRuntimeAccess.rejectUnconfirmed(applicationContext)
            }
            showSessionProblem(getString(R.string.error_desktop_not_started, reason))
            return false
        }

        // Hand over only once the guest is actually drawn (contract section 2):
        // the ready marker, or the fallback for a guest image that has no marker
        // writer. The old probe treated any `hypr/<instance>` directory as ready,
        // so a leftover from the previous run made it return at once.
        val decision = waitForDesktopReady(File(prefixDir, "tmp/omarchy-runtime"), requireMarker)
        logLaunch("ready ${decision.reason.name.lowercase()}")
        if (!decision.ready || (requireMarker && decision.reason != ReadyReason.MARKER)) {
            // A blank display is worse than an error screen: stop the
            // half-started session, say what went wrong and let the user retry.
            // The old path handed over anyway and left the user staring at a
            // display nothing drew on.
            val reason = decision.reason.name.lowercase()
            logLaunch("failed $reason")
            // Omnihome: on the GPU, try once more in software before showing an error.
            if (endForSoftware(gpuMode, "the desktop was not ready ($reason)")) return false
            runInterruptible(Dispatchers.IO) {
                if (ProotService.isDesktopRunning()) ProotService.stopAndAwait(applicationContext)
                GuestRuntimeAccess.rejectUnconfirmed(applicationContext)
            }
            // A guest that died during this launch is told by its exit code, like the ended screen.
            when (
                val screen =
                    FailedLaunch.screen(
                        decision.reason,
                        ProotService.lastExitCode,
                        ProotService.lastExitAtMs,
                        launchStartedAtMs,
                    )
            ) {
                is FailedLaunchScreen.ExitCode -> showSessionEnded(screen.code)
                is FailedLaunchScreen.NotStarted ->
                    showSessionProblem(getString(R.string.error_desktop_not_started, screen.reason))
            }
            return false
        }

        withContext(Dispatchers.IO) {
            installedDesktop.confirmBoot()
            GuestRuntimeAccess.confirmBoot(applicationContext)
        }

        // The session drew its ready marker on this tree, so the overlays it runs on
        // are good: drop their rollback copies, all but the newest applied one
        // (OverlayBackup). Never fatal: a failed prune is retried at the next ready.
        if (decision.reason == ReadyReason.MARKER) {
            withContext(Dispatchers.IO) {
                try {
                    val pruned = OverlayBackup.prune(rootfsDir, OverlayBackup.newestApplied(rootfsDir))
                    if (pruned.isNotEmpty()) logLaunch("overlay-backup pruned=${pruned.joinToString(",")}")
                } catch (e: Exception) {
                    android.util.Log.w("Phoshdroid", "launch: overlay-backup prune failed: ${e.message}", e)
                }
            }
        }

        android.util.Log.i("Phoshdroid", "Launching the desktop screen...")
        // Hand over only from RESUMED. A permission dialog pauses the
        // launcher, and starting the display under it buries the dialog; when
        // that happens onResume() completes the hand-over from a foreground
        // context, which is also what Android 14+ BAL allows.
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            logLaunch("handover deferred")
            android.util.Log.i(
                "Phoshdroid",
                "bootstrap finished while not resumed; onResume will hand over",
            )
            return true
        }
        showDesktop()
        return true
    }

    /**
     * Phases 1 and 2 of a launch: the Termux prefix with its versioned host runtime, and
     * the guest image. Each is skipped when its marker is there, which is every launch but
     * the first.
     *
     * On a first start all three are unpacked, and they share no file: the guest root is
     * its own directory under the prefix, and the host runtime is beside it. So the guest
     * image, by far the longest of the three, starts first and unpacks while the host side
     * is prepared, instead of waiting behind it.
     *
     * Returns the guest root, or null when an error screen is already showing.
     */
    private suspend fun extractHostAndGuest(filesDir: File, extractor: AssetExtractor): File? = coroutineScope {
        val bootstrapDir = File(filesDir, "usr")
        // The marker is the whole readiness test: the host no longer ships a
        // compositor, so there is no weston library to check for.
        val prefixReady = File(bootstrapDir, ".extraction_complete").exists()
        val hostManifest =
            try {
                withContext(Dispatchers.IO) {
                    assets.open(HostRuntimeUpdate.MANIFEST_ASSET).use(HostRuntimeUpdate.Manifest::read)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.e("Phoshdroid", "Host runtime update failed", error)
                showError(getString(R.string.error_host_runtime_update))
                return@coroutineScope null
            }

        // Phase 2 is decided first so that it can run beside phase 1. The guest goes
        // directly into proot's expected location: the old "extract to files/rootfs/, then
        // rename-move" layout left a half-populated rootfs when the process was killed
        // between the two steps.
        withContext(Dispatchers.IO) { GuestRuntimeAccess.rejectUnconfirmed(applicationContext) }
        val rootfsDir = GuestRuntimeAccess.selectedRoot(this@LauncherActivity)
        // Omnihome: the desktop's big unchanging files are not in the APK (extraction/BasePack.kt).
        // A first start fetches what it is about to unpack here, with its own progress and errors.
        val wanted = buildList {
            if (!prefixReady) add(BasePacks.BOOTSTRAP)
            if (!File(rootfsDir, ".extraction_complete").exists()) {
                add(BasePacks.ROOTFS)
                add(BasePacks.DESKTOP)
            }
        }
        if (!downloadBasePack(wanted)) return@coroutineScope null
        var guestImage: Deferred<Boolean>? = null
        if (!File(rootfsDir, ".extraction_complete").exists()) {
            showProgress(getString(R.string.extracting_rootfs))

            // On a first start the prefix and the host runtime are written while the image
            // unpacks, so their space is asked for up front too: the bootstrap twice.
            val hostBytes = if (prefixReady) 0L else 2 * hostManifest.expandedBytes + 64L * 1024 * 1024
            val availableBytes = StatFs(filesDir.absolutePath).availableBytes
            // The Omarchy guest is ~900 MB as a zstd asset and ~3.4 GB extracted;
            // the required free space is a per-flavour BuildConfig value because an
            // agent APK ships a much smaller guest than the desktop one.
            val requiredBytes = BuildConfig.GUEST_IMAGE_REQUIRED_BYTES + hostBytes
            if (availableBytes < requiredBytes) {
                showError(
                    getString(
                        R.string.error_no_space,
                        formatSize(requiredBytes),
                        formatSize(availableBytes),
                    ),
                )
                return@coroutineScope null
            }

            progressBar.isIndeterminate = true
            rootfsDir.mkdirs()
            // Clean up any leftover staging dir from older APK versions that
            // used the two-phase layout, plus the pmOS guest from the Phosh
            // build, so we reclaim that disk space.
            withContext(Dispatchers.IO) {
                File(filesDir, "rootfs").deleteRecursively()
                File(bootstrapDir, "var/lib/proot-distro/installed-rootfs/postmarketos").deleteRecursively()
            }
            // GUEST_IMAGE_ASSET is rootfs.bin in every flavour that has desktop
            // mode (the tensorfold APK removes LauncherActivity from its manifest).
            guestImage =
                async(Dispatchers.IO) {
                    GuestRuntimeAccess.prepareFreshRoot(this@LauncherActivity, rootfsDir, hostBytes)
                }
        }

        // Phase 1: the Termux prefix.
        if (!prefixReady) {
            if (guestImage == null) {
                showProgress(getString(R.string.extracting_termux))
                progressBar.isIndeterminate = true
            }
            val extracted =
                withContext(Dispatchers.IO) {
                    GuestImageInstaller.installFresh(
                        bootstrapDir, GuestImage("bootstrap.bin", BuildConfig.VERSION_CODE.toLong()),
                        { BasePacks.open(this@LauncherActivity, BasePacks.BOOTSTRAP) }, extractor,
                    )
                }
            if (!extracted) {
                showError("Failed to extract Termux environment.")
                return@coroutineScope null
            }
        }
        logLaunch("prefix-extracted already=$prefixReady")
        // The prefix contains user guest roots. Update managed host binaries in
        // a separate versioned directory instead of extracting over that tree.
        try {
            withContext(Dispatchers.IO) {
                HostRuntimeUpdate(File(filesDir, "host-runtime")).prepare(hostManifest, { BasePacks.open(this@LauncherActivity, BasePacks.BOOTSTRAP) }) { input, target ->
                    GuestImageInstaller.installFresh(
                        target, GuestImage("bootstrap.bin", BuildConfig.VERSION_CODE.toLong()),
                        { input }, extractor,
                    )
                }
                logLaunch("host-runtime-ready ${hostManifest.sha256.take(12)}")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.e("Phoshdroid", "Host runtime update failed", error)
            showError(getString(R.string.error_host_runtime_update))
            return@coroutineScope null
        }
        // Create symlinks from prefix/bin to native lib dir binaries
        // (native lib dir is the only place Android allows exec)
        val nativeLibDir = applicationInfo.nativeLibraryDir
        withContext(Dispatchers.IO) {
            val binDir = File(bootstrapDir, "bin")
            binDir.mkdirs()
            mapOf("bash" to "libbash.so", "proot" to "libproot.so").forEach { (name, soName) ->
                val link = File(binDir, name)
                val target = File(nativeLibDir, soName)
                if (target.exists() && !link.exists()) {
                    Runtime.getRuntime().exec(arrayOf("ln", "-sf", target.absolutePath, link.absolutePath)).waitFor()
                }
            }
        }

        if (guestImage != null && !guestImage.await()) {
            showError("Failed to extract the guest image.")
            return@coroutineScope null
        }
        logLaunch("rootfs-extracted")
        rootfsDir
    }

    /** A native overlay failure is fatal: running mixed ABI files is not a fallback. */
    private fun installGuestPayload(root: File, requireCurrentDesktop: Boolean = false): DesktopUpdate {
        val update = DesktopUpdate(root)
        val manifest = assets.open("desktop.properties").use(DesktopUpdate.Manifest::read)
        val changed = update.install(manifest) { BasePacks.open(this, BasePacks.DESKTOP) }
        // A migrated package cohort must boot its matching desktop. A regular
        // desktop-only update retains the established prior-desktop fallback.
        if (requireCurrentDesktop) check(!update.isRejected(manifest)) { "The desktop payload failed its previous boot" }
        // A newer Omarchy that `omarchy update` prepared goes in now, before the session runs it.
        val live = if (changed) null else update.applyLive(manifest)
        // The downloaded overlay (docs/omarchy/overlay-ota.md) when it is verified and of a higher generation than this
        // APK, otherwise the APK's own; either way the same GuestOverlay.sync writes it.
        val synced = OverlayOta.syncGuest(applicationContext, root)
        logLaunch(
            "desktop-update version=${manifest.version} changed=$changed live=${live ?: "-"} overlay=${synced.changed.size} " +
                "overlay-source=${synced.origin}",
        )
        return update
    }

    /**
     * Waits for the guest to report the desktop as drawn (contract section 2):
     * the `omarchy-ready` marker, or — for a guest image that has no marker
     * writer — a `hypr/<instance>` directory that has existed for 25 s. Gives
     * up at once when the session dies, and after 120 s regardless. The rule
     * itself is the pure [LaunchReadiness.decide].
     */
    private suspend fun waitForDesktopReady(runtimeDir: File, requireMarker: Boolean = false): ReadyDecision.Done =
        withContext(Dispatchers.IO) {
            val marker = File(runtimeDir, "omarchy-ready")
            val hyprDir = File(runtimeDir, "hypr")
            val startedAt = SystemClock.elapsedRealtime()
            var instanceFirstSeen: Long? = null
            var decision: ReadyDecision = ReadyDecision.Waiting
            while (decision is ReadyDecision.Waiting) {
                if (!requireMarker && instanceFirstSeen == null) {
                    val instance = hyprDir.listFiles()?.firstOrNull { it.isDirectory }
                    if (instance != null) {
                        instanceFirstSeen = SystemClock.elapsedRealtime()
                    }
                }
                val now = SystemClock.elapsedRealtime()
                decision =
                    LaunchReadiness.decide(
                        markerPresent = marker.exists(),
                        instanceDirAgeMs = instanceFirstSeen?.let { now - it },
                        elapsedMs = now - startedAt,
                        sessionAlive = ProotService.isDesktopRunning(),
                        requireMarker = requireMarker,
                    )
                // Retain the old polling bound for session death, old images
                // and devices where inotify is unavailable. An event wakes early.
                if (decision is ReadyDecision.Waiting) ProotService.awaitReadyEvent(200)
            }
            decision as ReadyDecision.Done
        }

    /** One line per launch phase; the contract's log section reads these. */
    private fun logLaunch(phase: String) {
        android.util.Log.i("Phoshdroid", "launch: $phase ${SystemClock.elapsedRealtime() - createdAtMs}ms")
    }

    /**
     * Reads and clears the `session_ended` extra. One shot: a later icon tap
     * must fall through to the START path, not replay the ended screen.
     */
    private fun consumeSessionEnded(intent: Intent?): Int? {
        if (intent == null || !intent.getBooleanExtra(EXTRA_SESSION_ENDED, false)) return null
        val exitCode = intent.getIntExtra(EXTRA_SESSION_EXIT_CODE, -1)
        intent.removeExtra(EXTRA_SESSION_ENDED)
        intent.removeExtra(EXTRA_SESSION_EXIT_CODE)
        return exitCode
    }

    /** Reads and clears the `session_restart` extra, one shot like [consumeSessionEnded]. */
    private fun consumeSessionRestart(intent: Intent?): Boolean {
        if (intent == null || !intent.getBooleanExtra(EXTRA_SESSION_RESTART, false)) return false
        intent.removeExtra(EXTRA_SESSION_RESTART)
        return true
    }

    /**
     * The guest exited on its own: show why, with the session log's tail, and
     * wait for Start again. Never starts a session — the launcher decides that,
     * and the decision for this screen is the user's.
     */
    private fun showSessionEnded(exitCode: Int) {
        logLaunch("ended-screen exit=$exitCode")
        val headline =
            if (exitCode == 0) {
                getString(R.string.error_session_ended)
            } else {
                getString(R.string.error_session_stopped_unexpectedly, exitCode)
            }
        showSessionProblem(headline)
    }

    /** Error view for a failed launch: the headline, the log tail and Start again. */
    private fun showSessionProblem(headline: String) {
        val tail = sessionLogTail(SESSION_LOG_TAIL_LINES)
        showError(if (tail.isEmpty()) headline else "$headline\n\n$tail", copyable = true)
        startAgainButton.visibility = View.VISIBLE
    }

    /** Error view for a failed staged guest migration: never shows an unrelated session log. */
    private fun showGuestUpdateProblem(headline: String, error: Throwable? = null) {
        showError(GuestRuntimeAccess.formatFailure(applicationContext, headline, error), copyable = true)
        startAgainButton.visibility = View.VISIBLE
    }

    /**
     * The last [lines] lines of the guest session log. Read streaming so a
     * long-running session's log does not have to fit in memory; missing or
     * unreadable means an empty tail, never a failed error screen.
     */
    private fun sessionLogTail(lines: Int): String =
        try {
            val log = File(applicationContext.filesDir, "usr/tmp/omarchy-session.log")
            if (!log.isFile) {
                ""
            } else {
                val tail = ArrayDeque<String>()
                log.bufferedReader().useLines { sequence ->
                    sequence.forEach { line ->
                        if (tail.size == lines) tail.removeFirst()
                        tail.addLast(line)
                    }
                }
                tail.joinToString("\n")
            }
        } catch (e: Exception) {
            "could not read the session log: ${e.message}"
        }

    private fun showProgress(message: String) {
        statusText.visibility = View.VISIBLE
        statusText.text = message
        progressBar.visibility = View.VISIBLE
        progressBar.progress = 0
        errorText.visibility = View.GONE
    }

    private fun showError(
        message: String,
        copyable: Boolean = false,
    ) {
        statusText.visibility = View.GONE
        progressBar.visibility = View.GONE
        errorText.visibility = View.VISIBLE
        errorText.text = message

        if (copyable) {
            errorText.setOnClickListener {
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(ClipData.newPlainText("Omdroid Error", message))
                Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }
        } else {
            errorText.setOnClickListener(null)
        }
    }

    /**
     * Omnihome: downloads whichever of [names] neither the APK nor files/base-pack/ has, showing
     * progress. False when an error screen is showing instead.
     */
    private suspend fun downloadBasePack(names: List<String>): Boolean {
        val pack = withContext(Dispatchers.IO) { BasePacks.get(this@LauncherActivity) }
        val missing = names.filterNot(pack::available)
        if (missing.isEmpty()) return true
        val total = pack.missingBytes(missing)
        val available = StatFs(filesDir.absolutePath).availableBytes
        val required = total + BuildConfig.GUEST_IMAGE_REQUIRED_BYTES
        if (available < required) {
            showError(getString(R.string.error_no_space, formatSize(required), formatSize(available)))
            return false
        }
        showProgress(getString(R.string.base_pack_downloading, formatSize(0), formatSize(total)))
        progressBar.isIndeterminate = false
        progressBar.max = 1000
        // A foreground service with wake and Wi-Fi locks: with the screen off the download
        // otherwise stops until the screen comes back.
        BasePackKeepAlive.start(this)
        return try {
            withContext(Dispatchers.IO) {
                var before = 0L
                for (name in missing) {
                    var lastShown = -1
                    pack.ensure(name) { p ->
                        val done = before + p.done
                        val permille = (done * 1000 / total).toInt()
                        if (permille != lastShown) {
                            lastShown = permille
                            runOnUiThread {
                                statusText.text = getString(R.string.base_pack_downloading, formatSize(done), formatSize(total))
                                progressBar.progress = permille
                            }
                            if (permille % 10 == 0) BasePackKeepAlive.progress(this@LauncherActivity, done, total)
                        }
                    }
                    before += pack.manifest.files[name]?.bytes ?: 0L
                }
            }
            logLaunch("base-pack downloaded ${missing.joinToString(",")}")
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.e("Phoshdroid", "Base pack download failed", error)
            showError(getString(R.string.base_pack_failed, error.message ?: error.javaClass.simpleName))
            false
        } finally {
            BasePackKeepAlive.stop(this)
        }
    }

    private fun formatSize(bytes: Long): String {
        val mb = bytes / (1024 * 1024)
        return if (mb > 1024) "${mb / 1024} GB" else "$mb MB"
    }

    companion object {
        const val ACTION_SETTINGS = "com.phoshdroid.app.SETTINGS"

        // One switch shared by LauncherActivity and DisplayShiftMonitor: by
        // default a display size change is only recorded, because the guest
        // follows the X root (contract section 3) and a restart would destroy
        // the user's open apps. Flip this only if a device round shows the
        // guest cannot follow a live size change.
        const val RESTART_SESSION_ON_DISPLAY_SHIFT = false

        private const val DISPLAY_STATE_PREFS = "phoshdroid_display_state"

        /** Extras the service sets when the guest exited on its own. */
        const val EXTRA_SESSION_ENDED = "session_ended"
        const val EXTRA_SESSION_EXIT_CODE = "session_exit_code"

        /** Set by the service after a guest `restart` request: start a fresh session. */
        const val EXTRA_SESSION_RESTART = "session_restart"

        /** Lines of `<prefix>/tmp/omarchy-session.log` shown under an error. */
        private const val SESSION_LOG_TAIL_LINES = 20

        // Per-process flag: true once desktop bootstrap() has run to completion.
        // Cleared whenever the desktop session ends, is replaced by another kind,
        // or a new bootstrap begins; also resets when the process is killed.
        @Volatile
        private var bootstrapCompleted = false

        // Per-process flag: set while bootstrap() is actively running so a
        // second onCreate in the same process (e.g. user re-tapping the icon
        // while the first bootstrap is still in waitForPhoshReady) doesn't
        // kick off a concurrent second bootstrap and wipe the first's sockets.
        @Volatile
        private var bootstrapInProgress = false

        /**
         * Clears the desktop bootstrap-completed flag when the desktop session ends
         * or is replaced, so a later launch starts cleanly instead of forwarding to
         * a blank display.
         */
        fun clearDesktopBootstrapCompleted() {
            bootstrapCompleted = false
        }

        /**
         * Read-only view of bootstrapInProgress for DisplayShiftMonitor.
         * Lives here rather than in the monitor because the same flag also
         * gates the duplicate-bootstrap branch of onCreate.
         */
        fun bootstrapInProgressForMonitor(): Boolean = bootstrapInProgress
    }
}
