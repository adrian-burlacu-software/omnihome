package com.phoshdroid.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.StatFs
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.phoshdroid.app.ai.AiModelFile
import com.phoshdroid.app.ai.ModelCatalogue
import com.phoshdroid.app.ai.ModelEntry
import com.phoshdroid.app.ai.ModelSelection
import com.phoshdroid.app.ai.ModelSelectionResult
import com.phoshdroid.app.ai.RamGate
import com.phoshdroid.app.ai.TensorFoldEndpoints
import com.phoshdroid.app.ai.TensorFoldEntryAction
import com.phoshdroid.app.ai.TensorFoldFailureReason
import com.phoshdroid.app.ai.TensorFoldHttpProbe
import com.phoshdroid.app.ai.TensorFoldLaunchDecision
import com.phoshdroid.app.ai.TensorFoldReadinessDecision
import com.phoshdroid.app.ai.TensorFoldStartAction
import com.phoshdroid.app.ai.TensorFoldWaitPhase
import com.phoshdroid.app.extraction.AssetExtractor
import com.phoshdroid.app.launch.GuestOverlay
import com.phoshdroid.app.launch.GuestRuntimeAccess
import com.phoshdroid.app.launch.HostRuntimeUpdate
import com.phoshdroid.app.proot.ProotLinkStorage
import com.phoshdroid.app.launch.GuestOverlayAssets
import com.phoshdroid.app.launch.SessionPrep
import com.phoshdroid.app.proot.HeadlessExitEvent
import com.phoshdroid.app.proot.ProotService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Headless TensorFold entry point: boots the guest via `/etc/phoshdroid/ai/omdroid-ai.sh` without
 * cage, Hyprland or Quickshell, enforces the free-RAM gate, shows a model picker from `models.json`,
 * displays startup progress states, and presents the local chat page (`http://127.0.0.1:8081`) in
 * a WebView once the engine is answering.
 */
class TensorFoldActivity : AppCompatActivity() {
    private lateinit var rootContainer: LinearLayout
    private lateinit var statusLine: TextView
    private lateinit var ramLine: TextView
    private lateinit var startStopButton: MaterialButton
    private lateinit var pickerContainer: ScrollView
    private lateinit var progressCard: LinearLayout
    private lateinit var progressMessage: TextView
    private lateinit var progressLogTail: TextView
    private lateinit var errorCard: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var noModelsCard: LinearLayout
    private lateinit var noModelsText: TextView
    private lateinit var modelListContainer: LinearLayout
    private lateinit var chatWebView: WebView

    private var catalogue: ModelCatalogue? = null
    private var selectedModelId: String? = null
    private var installedModelPaths: Set<String> = emptySet()
    private var noModelsMessage: String? = null
    private var activeJob: Job? = null
    private var ramWarningDialog: AlertDialog? = null
    private var webViewLoadedForCurrentSession = false

    private val notificationPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { /* proceed regardless */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tensorfold)

        rootContainer = findViewById(R.id.rootContainer)
        statusLine = findViewById(R.id.statusLine)
        ramLine = findViewById(R.id.ramLine)
        startStopButton = findViewById(R.id.startStopButton)
        pickerContainer = findViewById(R.id.pickerContainer)
        progressCard = findViewById(R.id.progressCard)
        progressMessage = findViewById(R.id.progressMessage)
        progressLogTail = findViewById(R.id.progressLogTail)
        errorCard = findViewById(R.id.errorCard)
        errorText = findViewById(R.id.errorText)
        noModelsCard = findViewById(R.id.noModelsCard)
        noModelsText = findViewById(R.id.noModelsText)
        modelListContainer = findViewById(R.id.modelListContainer)
        chatWebView = findViewById(R.id.chatWebView)

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, insets ->
            val bars =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime(),
                )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        configureWebView()
        loadCatalogue()
        refreshRamReadout()

        startStopButton.setOnClickListener {
            if (startInProgress || ProotService.isHeadlessRunning()) {
                stopSession()
            } else {
                startSelectedModel()
            }
        }

        errorCard.setOnClickListener {
            val text = errorText.text?.toString().orEmpty()
            if (text.isNotEmpty()) {
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(ClipData.newPlainText("TensorFold Error", text))
                Toast.makeText(this, getString(R.string.tf_copied), Toast.LENGTH_SHORT).show()
            }
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (chatWebView.visibility == View.VISIBLE && chatWebView.canGoBack()) {
                        chatWebView.goBack()
                    } else {
                        finish()
                    }
                }
            },
        )

        observeHeadlessExits()
        syncEntryState()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        refreshInstalledModels()
        refreshRamReadout()
        syncEntryState()
    }

    override fun onResume() {
        super.onResume()
        refreshInstalledModels()
        refreshRamReadout()
        syncEntryState()
    }

    override fun onDestroy() {
        ramWarningDialog?.dismiss()
        ramWarningDialog = null
        activeJob?.cancel()
        activeJob = null
        // Never stop ProotService here: the foreground service + wake lock keep inference alive
        // while the screen is off or the user switches apps.
        chatWebView.stopLoading()
        chatWebView.destroy()
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        chatWebView.setBackgroundColor(Color.parseColor("#14100f"))
        chatWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
        }
        chatWebView.webViewClient =
            object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val url = request?.url?.toString()
                    return !TensorFoldEndpoints.isAllowedChatUrl(url)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true && engineReady) {
                        val description = error?.description?.toString() ?: "connection error"
                        showFailure(
                            status = getString(R.string.tf_status_stopped),
                            detail = getString(R.string.tf_error_webview, description),
                        )
                    }
                }
            }
    }

    private fun loadCatalogue() {
        try {
            val loaded = assets.open(ModelCatalogue.ASSET_NAME).use(ModelCatalogue::parse)
            catalogue = loaded
            refreshInstalledModels()
            renderModelRows()
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to parse ${ModelCatalogue.ASSET_NAME}", e)
            showFailure(
                status = getString(R.string.tf_status_stopped),
                detail = getString(R.string.tf_error_catalogue, e.message ?: e.javaClass.simpleName),
            )
        }
    }

    private fun refreshInstalledModels() {
        val loaded = catalogue ?: return
        val rootfs = guestRootfsDir()
        installedModelPaths = ModelSelection.scanInstalledPaths(loaded, rootfs)
        val savedPath = selectedModel()?.path ?: AiModelFile(rootfs).read()
        val savedId = selectedModelId ?: getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(KEY_SELECTED_MODEL, null)
        when (
            val resolved =
                ModelSelection.resolveSelection(
                    models = loaded.models,
                    installedPaths = installedModelPaths,
                    savedPath = savedPath,
                    savedId = savedId,
                )
        ) {
            is ModelSelectionResult.Selected -> {
                selectedModelId = resolved.model.id
                noModelsMessage = null
                if (resolved.fellBackFromMissing) {
                    android.util.Log.i(
                        TAG,
                        "tensorfold: saved model '$savedPath' not installed; fell back to ${resolved.model.path}",
                    )
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putString(KEY_SELECTED_MODEL, resolved.model.id)
                        .apply()
                }
            }
            is ModelSelectionResult.NoneInstalled -> {
                selectedModelId = null
                noModelsMessage = resolved.message
            }
        }
    }

    private fun renderModelRows() {
        modelListContainer.removeAllViews()
        val entries = catalogue?.models.orEmpty()
        val inflater = LayoutInflater.from(this)
        val sessionBusy = startInProgress || ProotService.isHeadlessRunning()
        for (entry in entries) {
            val row = inflater.inflate(R.layout.item_tensorfold_model, modelListContainer, false)
            val installed = entry.path in installedModelPaths
            val isSelected = installed && entry.id == selectedModelId
            val rowSelectable = installed && !sessionBusy
            row.setBackgroundResource(
                if (isSelected) R.drawable.bg_model_card_selected else R.drawable.bg_model_card,
            )
            val radio = row.findViewById<RadioButton>(R.id.modelRadio)
            radio.isChecked = isSelected
            radio.isEnabled = installed
            row.findViewById<TextView>(R.id.modelName).text = entry.name

            val statusView = row.findViewById<TextView>(R.id.modelStatus)
            if (!installed) {
                statusView.text = getString(R.string.tf_status_not_installed)
                statusView.setTextColor(Color.parseColor("#f0b29a"))
            } else {
                statusView.text = entry.statusLabel()
                if (entry.status == ModelEntry.STATUS_VERIFIED_ADRENO_840) {
                    statusView.setTextColor(Color.parseColor("#9ce6cf"))
                } else {
                    statusView.setTextColor(Color.parseColor("#d4c5bf"))
                }
            }

            row.findViewById<TextView>(R.id.modelWeights).text =
                getString(R.string.tf_model_weights, entry.weightsGib, RamGate.requiredGib(entry.weightsGib))
            row.findViewById<TextView>(R.id.modelDetails).text =
                if (!installed) {
                    getString(
                        R.string.tf_model_details_not_installed,
                        entry.statusLabel(),
                        entry.arch,
                        entry.licence,
                        entry.path,
                    )
                } else {
                    getString(R.string.tf_model_details, entry.arch, entry.licence, entry.path)
                }

            row.alpha =
                when {
                    !installed -> 0.50f
                    sessionBusy -> 0.65f
                    else -> 1.0f
                }
            row.isEnabled = rowSelectable
            row.isClickable = rowSelectable
            if (rowSelectable) {
                row.setOnClickListener {
                    if (!startInProgress && !ProotService.isHeadlessRunning()) {
                        selectedModelId = entry.id
                        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                            .edit()
                            .putString(KEY_SELECTED_MODEL, entry.id)
                            .apply()
                        clearError()
                        renderModelRows()
                    }
                }
            } else {
                row.setOnClickListener(null)
            }
            modelListContainer.addView(row)
        }
    }

    private fun selectedModel(): ModelEntry? =
        selectedModelId?.let { catalogue?.byId(it) }

    private fun readMemoryInfo(): Pair<Long, Long> {
        val am = getSystemService(ActivityManager::class.java) ?: return 0L to 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.availMem to info.totalMem
    }

    private fun refreshRamReadout() {
        val (availBytes, totalBytes) = readMemoryInfo()
        val availGib = availBytes.toDouble() / RamGate.BYTES_PER_GIB
        val totalGib = totalBytes.toDouble() / RamGate.BYTES_PER_GIB
        ramLine.text = getString(R.string.tf_free_ram, availGib, totalGib)
    }

    private fun observeHeadlessExits() {
        lifecycleScope.launch {
            ProotService.headlessExitEvents.collect { event ->
                if (event != null && event.atMs > lastHandledExitAtMs) {
                    lastHandledExitAtMs = event.atMs
                    handleUnexpectedExit(event)
                }
            }
        }
    }

    private fun handleUnexpectedExit(event: HeadlessExitEvent) {
        activeJob?.cancel()
        activeJob = null
        startInProgress = false
        engineReady = false
        webViewLoadedForCurrentSession = false
        chatWebView.stopLoading()
        chatWebView.visibility = View.GONE
        pickerContainer.visibility = View.VISIBLE
        progressCard.visibility = View.GONE
        val headline = getString(R.string.tf_error_exited, event.exitCode)
        val tail = event.outputTail.trim().ifEmpty { readAiLogTail() }
        val detail = if (tail.isEmpty()) headline else "$headline\n\n$tail"
        showFailure(
            status = getString(R.string.tf_status_exited, event.exitCode),
            detail = detail,
        )
        updateStartStopButton(running = false)
        renderModelRows()
    }

    private fun syncEntryState() {
        val action =
            TensorFoldLaunchDecision.decideOnEntry(
                startInProgress = startInProgress,
                headlessSessionRunning = ProotService.isHeadlessRunning(),
                engineReady = engineReady,
            )
        when (action) {
            TensorFoldEntryAction.WAIT_STARTING -> {
                updateStartStopButton(running = true)
                renderModelRows()
                showProgress(
                    status = getString(R.string.tf_status_starting),
                    detail = getString(R.string.tf_progress_starting_session),
                )
                if (activeJob?.isActive != true && ProotService.isHeadlessRunning()) {
                    attachReadinessPoller()
                }
            }
            TensorFoldEntryAction.SHOW_READY -> {
                updateStartStopButton(running = true)
                renderModelRows()
                showChatReady()
            }
            TensorFoldEntryAction.ATTACH_WAITING -> {
                updateStartStopButton(running = true)
                renderModelRows()
                showProgress(
                    status = getString(R.string.tf_status_waiting_engine),
                    detail = getString(R.string.tf_progress_waiting_engine),
                )
                if (activeJob?.isActive != true) {
                    attachReadinessPoller()
                }
            }
            TensorFoldEntryAction.IDLE -> {
                engineReady = false
                webViewLoadedForCurrentSession = false
                chatWebView.visibility = View.GONE
                pickerContainer.visibility = View.VISIBLE
                progressCard.visibility = View.GONE
                if (errorCard.visibility != View.VISIBLE) {
                    statusLine.text = getString(R.string.tf_status_stopped)
                }
                updateStartStopButton(running = false)
                renderModelRows()
            }
        }
    }

    private fun startSelectedModel(confirmLowRam: Boolean = false) {
        val loaded = catalogue
        if (loaded != null) {
            installedModelPaths = ModelSelection.scanInstalledPaths(loaded, guestRootfsDir())
        }
        val (availBytes, totalBytes) = readMemoryInfo()
        refreshRamReadout()
        val decision =
            TensorFoldLaunchDecision.decideStart(
                selectedModel = selectedModel(),
                startInProgress = startInProgress,
                headlessSessionRunning = ProotService.isHeadlessRunning(),
                desktopSessionRunning = ProotService.isDesktopRunning(),
                availMemBytes = availBytes,
                totalMemBytes = totalBytes,
                confirmLowRam = confirmLowRam,
                installedPaths = installedModelPaths,
                catalogueModels = loaded?.models.orEmpty(),
            )
        when (decision) {
            TensorFoldStartAction.NoModelSelected -> {
                showFailure(
                    status = getString(R.string.tf_status_stopped),
                    detail = getString(R.string.tf_error_no_model),
                )
            }
            is TensorFoldStartAction.ModelNotInstalled -> {
                selectedModelId = null
                noModelsMessage = decision.message
                updateStartStopButton(running = false)
                renderModelRows()
            }
            is TensorFoldStartAction.FallbackToInstalled -> {
                selectedModelId = decision.model.id
                noModelsMessage = null
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(KEY_SELECTED_MODEL, decision.model.id)
                    .apply()
                showFailure(
                    status = getString(R.string.tf_status_stopped),
                    detail = getString(R.string.tf_fallback_to_installed, decision.model.name),
                )
                updateStartStopButton(running = false)
                renderModelRows()
            }
            TensorFoldStartAction.AlreadyRunning -> Unit
            is TensorFoldStartAction.BlockedByRam -> {
                android.util.Log.i(TAG, "tensorfold: start blocked by RAM gate: ${decision.check.message}")
                showFailure(
                    status = getString(R.string.tf_status_stopped),
                    detail = decision.check.message,
                )
            }
            is TensorFoldStartAction.ConfirmLowRam -> {
                android.util.Log.i(TAG, "tensorfold: showing low-RAM confirmation: ${decision.check.message}")
                showLowRamConfirmation(decision.check.message)
            }
            is TensorFoldStartAction.Start -> {
                launchHeadlessSession(decision.model, decision.stopDesktopFirst)
            }
        }
    }

    private fun showLowRamConfirmation(message: String) {
        ramWarningDialog?.dismiss()
        ramWarningDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.tf_ram_warn_title)
                .setMessage(message)
                .setPositiveButton(R.string.tf_action_start_anyway) { _, _ ->
                    startSelectedModel(confirmLowRam = true)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    private fun launchHeadlessSession(
        model: ModelEntry,
        stopDesktopFirst: Boolean,
    ) {
        clearError()
        ProotService.clearHeadlessExitEvent()
        requestNotificationPermission()
        startInProgress = true
        engineReady = false
        webViewLoadedForCurrentSession = false
        updateStartStopButton(running = true)
        renderModelRows()

        activeJob?.cancel()
        activeJob =
            lifecycleScope.launch {
                try {
                    if (stopDesktopFirst || ProotService.isRunning()) {
                        showProgress(
                            status = getString(R.string.tf_status_starting),
                            detail = getString(R.string.tf_progress_stopping_desktop),
                        )
                        withContext(Dispatchers.IO) {
                            ProotService.stop(applicationContext)
                            val deadline = SystemClock.elapsedRealtime() + PREVIOUS_SESSION_STOP_TIMEOUT_MS
                            while (ProotService.isRunning() && SystemClock.elapsedRealtime() < deadline) {
                                Thread.sleep(100)
                            }
                        }
                    }

                    val prepared = prepareGuestEnvironment()
                    if (!prepared) {
                        startInProgress = false
                        updateStartStopButton(running = false)
                        renderModelRows()
                        return@launch
                    }

                    val rootfsDir = guestRootfsDir()
                    val tmpDir = File(prefixDir(), "tmp")
                    withContext(Dispatchers.IO) {
                        SessionPrep(tmpDir).prepare(keepXServer = true)
                        AiModelFile(rootfsDir).write(model.path)
                    }
                    android.util.Log.i(TAG, "tensorfold: wrote ai-model=${model.path}, starting headless service")

                    showProgress(
                        status = getString(R.string.tf_status_starting),
                        detail = getString(R.string.tf_progress_starting_session),
                    )
                    ProotService.startHeadless(
                        context = this@TensorFoldActivity,
                        modelName = model.name,
                    )
                    startInProgress = false
                    pollUntilReady()
                } catch (c: CancellationException) {
                    startInProgress = false
                    throw c
                } catch (e: Exception) {
                    android.util.Log.e(TAG, "tensorfold: start failed", e)
                    startInProgress = false
                    engineReady = false
                    ProotService.stop(applicationContext)
                    showFailure(
                        status = getString(R.string.tf_status_stopped),
                        detail = "Startup failed: ${e.message ?: e.javaClass.simpleName}",
                    )
                    updateStartStopButton(running = false)
                    renderModelRows()
                }
            }
    }

    private fun attachReadinessPoller() {
        activeJob?.cancel()
        activeJob =
            lifecycleScope.launch {
                try {
                    pollUntilReady()
                } catch (c: CancellationException) {
                    throw c
                }
            }
    }

    private suspend fun pollUntilReady() {
        val startedAt = SystemClock.elapsedRealtime()
        while (lifecycleScope.isActive) {
            val probe = withContext(Dispatchers.IO) { TensorFoldHttpProbe.probe() }
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            val decision =
                TensorFoldLaunchDecision.decideReadiness(
                    proxyReachable = probe.proxyReachable,
                    engineAnswering = probe.engineAnswering,
                    sessionAlive = ProotService.isHeadlessRunning(),
                    elapsedMs = elapsed,
                )
            when (decision) {
                TensorFoldReadinessDecision.Ready -> {
                    engineReady = true
                    showChatReady()
                    return
                }
                is TensorFoldReadinessDecision.Waiting -> {
                    updateWaitingPhase(decision.phase)
                    delay(READY_POLL_INTERVAL_MS)
                }
                is TensorFoldReadinessDecision.Failed -> {
                    engineReady = false
                    when (decision.reason) {
                        TensorFoldFailureReason.SESSION_EXITED -> {
                            val code = ProotService.lastExitCode
                            val headline =
                                if (code != Int.MIN_VALUE) {
                                    getString(R.string.tf_error_exited, code)
                                } else {
                                    getString(R.string.tf_status_stopped)
                                }
                            val tail = ProotService.lastHeadlessOutput.trim().ifEmpty { readAiLogTail() }
                            val detail = if (tail.isEmpty()) headline else "$headline\n\n$tail"
                            val status =
                                if (code != Int.MIN_VALUE) {
                                    getString(R.string.tf_status_exited, code)
                                } else {
                                    getString(R.string.tf_status_stopped)
                                }
                            showFailure(status = status, detail = detail)
                        }
                        TensorFoldFailureReason.TIMED_OUT -> {
                            ProotService.stop(applicationContext)
                            val tail = ProotService.lastHeadlessOutput.trim().ifEmpty { readAiLogTail() }
                            val base = getString(R.string.tf_error_timeout)
                            val detail = if (tail.isEmpty()) base else "$base\n\n$tail"
                            showFailure(
                                status = getString(R.string.tf_status_timeout),
                                detail = detail,
                            )
                        }
                    }
                    updateStartStopButton(running = false)
                    renderModelRows()
                    return
                }
            }
        }
    }

    private fun updateWaitingPhase(phase: TensorFoldWaitPhase) {
        val (statusRes, progressRes) =
            when (phase) {
                TensorFoldWaitPhase.STARTING_SESSION ->
                    R.string.tf_status_starting to R.string.tf_progress_starting_session
                TensorFoldWaitPhase.WAITING_FOR_ENGINE ->
                    R.string.tf_status_waiting_engine to R.string.tf_progress_waiting_engine
                TensorFoldWaitPhase.WAITING_FOR_PROXY ->
                    R.string.tf_status_waiting_proxy to R.string.tf_progress_waiting_proxy
            }
        showProgress(
            status = getString(statusRes),
            detail = getString(progressRes),
            logTail = ProotService.lastHeadlessOutput,
        )
    }

    private fun showChatReady() {
        statusLine.text = getString(R.string.tf_status_ready)
        progressCard.visibility = View.GONE
        errorCard.visibility = View.GONE
        pickerContainer.visibility = View.GONE
        chatWebView.visibility = View.VISIBLE
        if (!webViewLoadedForCurrentSession) {
            webViewLoadedForCurrentSession = true
            chatWebView.loadUrl(TensorFoldEndpoints.CHAT_UI_URL)
        }
    }

    private fun stopSession() {
        activeJob?.cancel()
        activeJob = null
        startInProgress = false
        engineReady = false
        webViewLoadedForCurrentSession = false
        ProotService.stop(applicationContext)
        chatWebView.stopLoading()
        chatWebView.loadUrl("about:blank")
        chatWebView.visibility = View.GONE
        pickerContainer.visibility = View.VISIBLE
        progressCard.visibility = View.GONE
        clearError()
        statusLine.text = getString(R.string.tf_status_stopped)
        refreshInstalledModels()
        updateStartStopButton(running = false)
        refreshRamReadout()
        renderModelRows()
    }

    /**
     * Ensures Termux bootstrap, the guest rootfs and the APK's guest overlay (including
     * `/etc/phoshdroid/ai/`) are present on disk before starting headless proot. Does not start
     * X11 or apply desktop updates.
     */
    private suspend fun prepareGuestEnvironment(): Boolean {
        val filesDir = applicationContext.filesDir
        val bootstrapDir = prefixDir()
        val extractor = AssetExtractor()

        if (!File(bootstrapDir, ".extraction_complete").exists()) {
            showProgress(
                status = getString(R.string.tf_status_extracting),
                detail = getString(R.string.tf_progress_extracting_termux),
            )
            val extracted =
                withContext(Dispatchers.IO) {
                    assets.open("bootstrap.bin").use { input ->
                        extractor.extract(input, -1, bootstrapDir)
                    }
                }
            if (!extracted) {
                showFailure(
                    status = getString(R.string.tf_status_stopped),
                    detail = getString(R.string.tf_error_extract_bootstrap),
                )
                return false
            }
        }

        val nativeLibDir = applicationInfo.nativeLibraryDir
        withContext(Dispatchers.IO) {
            val binDir = File(bootstrapDir, "bin")
            binDir.mkdirs()
            mapOf("bash" to "libbash.so", "proot" to "libproot.so").forEach { (name, soName) ->
                val link = File(binDir, name)
                val target = File(nativeLibDir, soName)
                if (target.exists() && !link.exists()) {
                    Runtime.getRuntime()
                        .exec(arrayOf("ln", "-sf", target.absolutePath, link.absolutePath))
                        .waitFor()
                }
            }
        }

        val rootfsDir = guestRootfsDir()
        // Never write a new overlay or model selection into an old/unconfirmed
        // runtime. Migration remains owned by the explicit desktop update flow.
        if (File(rootfsDir, ".extraction_complete").exists() &&
            GuestRuntimeAccess.availableRoot(this) == null) {
            showFailure(getString(R.string.tf_status_stopped), getString(R.string.tf_error_runtime_update))
            return false
        }
        if (!File(rootfsDir, ".extraction_complete").exists()) {
            showProgress(
                status = getString(R.string.tf_status_extracting),
                detail = getString(R.string.tf_progress_extracting_rootfs),
            )
            val availableBytes = StatFs(filesDir.absolutePath).availableBytes
            if (availableBytes < REQUIRED_EXTRACT_BYTES) {
                showFailure(
                    status = getString(R.string.tf_status_stopped),
                    detail =
                        getString(
                            R.string.error_no_space,
                            formatSize(REQUIRED_EXTRACT_BYTES),
                            formatSize(availableBytes),
                        ),
                )
                return false
            }
            rootfsDir.mkdirs()
            val extracted =
                withContext(Dispatchers.IO) {
                    assets.open("rootfs.bin").use { input ->
                        extractor.extract(input, -1, rootfsDir)
                    }
                }
            if (!extracted) {
                showFailure(
                    status = getString(R.string.tf_status_stopped),
                    detail = getString(R.string.tf_error_extract_rootfs),
                )
                return false
            }
        }

        if (GuestRuntimeAccess.availableRoot(this) == null) {
            showFailure(getString(R.string.tf_status_stopped), getString(R.string.tf_error_runtime_update))
            return false
        }
        if (File(rootfsDir, ".extraction_complete").exists()) {
            showProgress(
                status = getString(R.string.tf_status_extracting),
                detail = getString(R.string.tf_progress_syncing_overlay),
            )
            try {
                withContext(Dispatchers.IO) {
                    val manifest = assets.open(HostRuntimeUpdate.MANIFEST_ASSET).use(HostRuntimeUpdate.Manifest::read)
                    HostRuntimeUpdate(File(filesDir, "host-runtime")).prepare(manifest, { assets.open("bootstrap.bin") }) { input, target ->
                        extractor.extract(input, manifest.bytes, target)
                    }
                    ProotLinkStorage.prepare(rootfsDir)
                    val overlay = GuestOverlayAssets(assets)
                    val files = overlay.manifest()
                    val changed = GuestOverlay.sync(files, rootfsDir, overlay::open)
                    android.util.Log.i(TAG, "tensorfold: guest-overlay files=${files.size} changed=${changed.size}")
                }
            } catch (e: Exception) {
                android.util.Log.w(TAG, "tensorfold: guest preparation failed: ${e.message}", e)
                showFailure(getString(R.string.tf_status_stopped), getString(R.string.error_host_runtime_update))
                return false
            }
        }
        return true
    }

    private fun prefixDir(): File = File(applicationContext.filesDir, "usr")

    private fun guestRootfsDir(): File = GuestRuntimeAccess.selectedRoot(this)

    private fun readAiLogTail(maxLines: Int = 20): String =
        try {
            val log = File(prefixDir(), "tmp/${ProotService.HEADLESS_LOG_FILE}")
            if (!log.isFile) {
                ""
            } else {
                val tail = ArrayDeque<String>(maxLines)
                log.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (tail.size == maxLines) tail.removeFirst()
                        tail.addLast(line)
                    }
                }
                tail.joinToString("\n")
            }
        } catch (_: Exception) {
            ""
        }

    private fun showProgress(
        status: String,
        detail: String,
        logTail: String = "",
    ) {
        statusLine.text = status
        pickerContainer.visibility = View.VISIBLE
        chatWebView.visibility = View.GONE
        progressCard.visibility = View.VISIBLE
        progressMessage.text = detail
        val trimmed = logTail.trim()
        if (trimmed.isNotEmpty()) {
            val lastLines = trimmed.lines().takeLast(6).joinToString("\n")
            progressLogTail.text = lastLines
            progressLogTail.visibility = View.VISIBLE
        } else {
            progressLogTail.visibility = View.GONE
        }
    }

    private fun showFailure(
        status: String,
        detail: String,
    ) {
        statusLine.text = status
        pickerContainer.visibility = View.VISIBLE
        chatWebView.visibility = View.GONE
        progressCard.visibility = View.GONE
        errorCard.visibility = View.VISIBLE
        errorText.text = detail
    }

    private fun clearError() {
        errorCard.visibility = View.GONE
        errorText.text = ""
    }

    private fun updateStartStopButton(running: Boolean) {
        if (running) {
            startStopButton.text = getString(R.string.tf_action_stop)
            startStopButton.isEnabled = true
            startStopButton.alpha = 1.0f
            noModelsCard.visibility = View.GONE
        } else {
            startStopButton.text = getString(R.string.tf_action_start)
            val missingMsg = noModelsMessage
            val canStart = missingMsg == null && selectedModelId != null
            startStopButton.isEnabled = canStart
            startStopButton.alpha = if (canStart) 1.0f else 0.45f
            if (missingMsg != null) {
                noModelsText.text = missingMsg
                noModelsCard.visibility = View.VISIBLE
            } else {
                noModelsCard.visibility = View.GONE
            }
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun formatSize(bytes: Long): String {
        val mb = bytes / (1024 * 1024)
        return if (mb > 1024) String.format(Locale.US, "%d GB", mb / 1024) else String.format(Locale.US, "%d MB", mb)
    }

    companion object {
        private const val TAG = "Phoshdroid"
        private const val PREFS_NAME = "tensorfold_prefs"
        private const val KEY_SELECTED_MODEL = "selected_model_id"
        private const val PREVIOUS_SESSION_STOP_TIMEOUT_MS = 5_000L
        private const val READY_POLL_INTERVAL_MS = 400L
        private const val REQUIRED_EXTRACT_BYTES = 6_500_000_000L

        @Volatile
        private var startInProgress = false

        @Volatile
        private var engineReady = false

        @Volatile
        private var lastHandledExitAtMs = 0L
    }
}
