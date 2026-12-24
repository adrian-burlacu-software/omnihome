package com.phoshdroid.app.ai

import java.net.URI

/** What `TensorFoldActivity` should do when opened or resumed. */
enum class TensorFoldEntryAction {
    /** A launch/extraction sequence is already in flight in this process. */
    WAIT_STARTING,

    /** The headless session is running and the engine is answering: show the chat WebView. */
    SHOW_READY,

    /** The headless session is running, engine not answering yet: show progress and keep polling. */
    ATTACH_WAITING,

    /** No headless session is running: show the model picker and wait for Start. */
    IDLE,
}

/** Outcome when the user taps Start in `TensorFoldActivity`. */
sealed class TensorFoldStartAction {
    data object NoModelSelected : TensorFoldStartAction()

    data class ModelNotInstalled(val message: String) : TensorFoldStartAction()

    data class FallbackToInstalled(val model: ModelEntry) : TensorFoldStartAction()

    data object AlreadyRunning : TensorFoldStartAction()

    data class BlockedByRam(val check: RamCheckResult.Block) : TensorFoldStartAction()

    data class ConfirmLowRam(
        val model: ModelEntry,
        val stopDesktopFirst: Boolean,
        val check: RamCheckResult.ProceedWithWarning,
    ) : TensorFoldStartAction()

    data class Start(
        val model: ModelEntry,
        val stopDesktopFirst: Boolean,
    ) : TensorFoldStartAction()
}

/** Progress stage while waiting for a headless TensorFold session to become ready. */
enum class TensorFoldWaitPhase {
    /** Proot/script started; neither the chat proxy (8081) nor the engine (8080) answers yet. */
    STARTING_SESSION,

    /** Chat proxy on 8081 is reachable, engine on 8080 is still uploading weights / booting. */
    WAITING_FOR_ENGINE,

    /** Engine on 8080 answered `/v1/models`, waiting for the chat proxy on 8081. */
    WAITING_FOR_PROXY,
}

enum class TensorFoldFailureReason {
    SESSION_EXITED,
    TIMED_OUT,
}

/** One polling tick of readiness for the headless TensorFold engine and chat proxy. */
sealed class TensorFoldReadinessDecision {
    data object Ready : TensorFoldReadinessDecision()

    data class Waiting(val phase: TensorFoldWaitPhase) : TensorFoldReadinessDecision()

    data class Failed(val reason: TensorFoldFailureReason) : TensorFoldReadinessDecision()
}

/**
 * Pure launch, start-gate and readiness rules for headless TensorFold mode.
 *
 * Kept independent of Android classes so JVM unit tests exercise every branch without a device.
 */
object TensorFoldLaunchDecision {
    const val DEFAULT_READY_TIMEOUT_MS: Long = 120_000L

    /**
     * Decides what `TensorFoldActivity` should show on `onCreate` / `onNewIntent` / `onResume`.
     *
     * Unlike `LauncherActivity`, TensorFold never auto-starts a session on icon tap: the user
     * chooses a model from `models.json` and taps Start (so the RAM gate runs against their choice).
     */
    fun decideOnEntry(
        startInProgress: Boolean,
        headlessSessionRunning: Boolean,
        engineReady: Boolean,
    ): TensorFoldEntryAction =
        when {
            startInProgress -> TensorFoldEntryAction.WAIT_STARTING
            headlessSessionRunning && engineReady -> TensorFoldEntryAction.SHOW_READY
            headlessSessionRunning -> TensorFoldEntryAction.ATTACH_WAITING
            else -> TensorFoldEntryAction.IDLE
        }

    /**
     * Decides whether a Start tap may launch a headless session, enforcing model installation
     * (when [installedPaths] is supplied) and the RAM gate first.
     *
     * When [installedPaths] is provided:
     * - If none of [catalogueModels] is installed, returns [TensorFoldStartAction.ModelNotInstalled].
     * - If [selectedModel] is missing on disk while another model is installed, returns
     *   [TensorFoldStartAction.FallbackToInstalled] so the UI updates its selection instead of
     *   starting a missing checkpoint.
     */
    fun decideStart(
        selectedModel: ModelEntry?,
        startInProgress: Boolean,
        headlessSessionRunning: Boolean,
        desktopSessionRunning: Boolean,
        availMemBytes: Long,
        totalMemBytes: Long,
        confirmLowRam: Boolean = false,
        installedPaths: Set<String>? = null,
        catalogueModels: List<ModelEntry> = emptyList(),
    ): TensorFoldStartAction {
        if (startInProgress || headlessSessionRunning) return TensorFoldStartAction.AlreadyRunning
        if (installedPaths != null) {
            val models = catalogueModels.ifEmpty { listOfNotNull(selectedModel) }
            val resolved =
                ModelSelection.resolveSelection(
                    models = models,
                    installedPaths = installedPaths,
                    savedPath = selectedModel?.path,
                )
            when (resolved) {
                is ModelSelectionResult.NoneInstalled ->
                    return TensorFoldStartAction.ModelNotInstalled(resolved.message)
                is ModelSelectionResult.Selected -> {
                    if (selectedModel == null || resolved.fellBackFromMissing) {
                        return TensorFoldStartAction.FallbackToInstalled(resolved.model)
                    }
                }
            }
        }
        if (selectedModel == null) return TensorFoldStartAction.NoModelSelected
        return when (
            val ram =
                RamGate.check(
                    availMemBytes = availMemBytes,
                    totalMemBytes = totalMemBytes,
                    model = selectedModel,
                )
        ) {
            is RamCheckResult.Block -> TensorFoldStartAction.BlockedByRam(ram)
            is RamCheckResult.ProceedWithWarning ->
                if (confirmLowRam) {
                    TensorFoldStartAction.Start(
                        model = selectedModel,
                        stopDesktopFirst = desktopSessionRunning,
                    )
                } else {
                    TensorFoldStartAction.ConfirmLowRam(
                        model = selectedModel,
                        stopDesktopFirst = desktopSessionRunning,
                        check = ram,
                    )
                }
            is RamCheckResult.Proceed ->
                TensorFoldStartAction.Start(
                    model = selectedModel,
                    stopDesktopFirst = desktopSessionRunning,
                )
        }
    }

    /**
     * Decides whether the chat WebView can be shown now, whether to keep showing progress, or
     * whether startup failed.
     */
    fun decideReadiness(
        proxyReachable: Boolean,
        engineAnswering: Boolean,
        sessionAlive: Boolean,
        elapsedMs: Long,
        timeoutMs: Long = DEFAULT_READY_TIMEOUT_MS,
    ): TensorFoldReadinessDecision =
        when {
            !sessionAlive -> TensorFoldReadinessDecision.Failed(TensorFoldFailureReason.SESSION_EXITED)
            proxyReachable && engineAnswering -> TensorFoldReadinessDecision.Ready
            elapsedMs >= timeoutMs -> TensorFoldReadinessDecision.Failed(TensorFoldFailureReason.TIMED_OUT)
            proxyReachable -> TensorFoldReadinessDecision.Waiting(TensorFoldWaitPhase.WAITING_FOR_ENGINE)
            engineAnswering -> TensorFoldReadinessDecision.Waiting(TensorFoldWaitPhase.WAITING_FOR_PROXY)
            else -> TensorFoldReadinessDecision.Waiting(TensorFoldWaitPhase.STARTING_SESSION)
        }
}

/** Local endpoints exposed by `/etc/phoshdroid/ai/omdroid-ai.sh` inside the guest. */
object TensorFoldEndpoints {
    const val CHAT_UI_URL = "http://127.0.0.1:8081"
    const val CHAT_PROXY_STATUS_URL = "http://127.0.0.1:8081/api/status"
    const val ENGINE_MODELS_URL = "http://127.0.0.1:8080/v1/models"

    /** The voice bridge is available to the chat origin alone, including its exact port. */
    fun isAllowedChatUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        return try {
            val uri = URI(rawUrl)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()
            scheme == "http" && host == "127.0.0.1" && uri.rawAuthority == "127.0.0.1:8081"
        } catch (_: Exception) {
            false
        }
    }
}
