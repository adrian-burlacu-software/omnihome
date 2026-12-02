package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TensorFoldLaunchDecisionTest {
    private val model2b =
        ModelEntry(
            id = "qwen35-2b-mlx4",
            name = "Qwen3.5-2B",
            arch = "qwen35_hybrid",
            weightsGib = 1.4,
            path = "Qwen3.5-2B-MLX-4bit",
            status = ModelEntry.STATUS_EXPECTED,
            licence = "Apache-2.0",
        )

    private val model9b =
        ModelEntry(
            id = "qwen35-9b-mlx4",
            name = "Qwen3.5-9B",
            arch = "qwen35_hybrid",
            weightsGib = 5.57,
            path = "Qwen3.5-9B-MLX-4bit",
            status = ModelEntry.STATUS_VERIFIED_ADRENO_840,
            licence = "Apache-2.0",
        )

    @Test
    fun `entry waits when a headless start is already in progress`() {
        assertEquals(
            TensorFoldEntryAction.WAIT_STARTING,
            TensorFoldLaunchDecision.decideOnEntry(
                startInProgress = true,
                headlessSessionRunning = false,
                engineReady = false,
            ),
        )
        assertEquals(
            TensorFoldEntryAction.WAIT_STARTING,
            TensorFoldLaunchDecision.decideOnEntry(
                startInProgress = true,
                headlessSessionRunning = true,
                engineReady = true,
            ),
        )
    }

    @Test
    fun `entry shows ready WebView when headless session is running and engine answered`() {
        assertEquals(
            TensorFoldEntryAction.SHOW_READY,
            TensorFoldLaunchDecision.decideOnEntry(
                startInProgress = false,
                headlessSessionRunning = true,
                engineReady = true,
            ),
        )
    }

    @Test
    fun `entry attaches and polls when headless session is alive before engine is ready`() {
        assertEquals(
            TensorFoldEntryAction.ATTACH_WAITING,
            TensorFoldLaunchDecision.decideOnEntry(
                startInProgress = false,
                headlessSessionRunning = true,
                engineReady = false,
            ),
        )
    }

    @Test
    fun `entry stays idle in the model picker when no headless session is running`() {
        assertEquals(
            TensorFoldEntryAction.IDLE,
            TensorFoldLaunchDecision.decideOnEntry(
                startInProgress = false,
                headlessSessionRunning = false,
                engineReady = true,
            ),
        )
    }

    @Test
    fun `start refuses when no model is selected`() {
        val action =
            TensorFoldLaunchDecision.decideStart(
                selectedModel = null,
                startInProgress = false,
                headlessSessionRunning = false,
                desktopSessionRunning = false,
                availMemBytes = 12L * RamGate.BYTES_PER_GIB,
            )
        assertEquals(TensorFoldStartAction.NoModelSelected, action)
    }

    @Test
    fun `start is ignored when headless session is already starting or running`() {
        assertEquals(
            TensorFoldStartAction.AlreadyRunning,
            TensorFoldLaunchDecision.decideStart(
                selectedModel = model9b,
                startInProgress = true,
                headlessSessionRunning = false,
                desktopSessionRunning = false,
                availMemBytes = 12L * RamGate.BYTES_PER_GIB,
            ),
        )
        assertEquals(
            TensorFoldStartAction.AlreadyRunning,
            TensorFoldLaunchDecision.decideStart(
                selectedModel = model9b,
                startInProgress = false,
                headlessSessionRunning = true,
                desktopSessionRunning = false,
                availMemBytes = 12L * RamGate.BYTES_PER_GIB,
            ),
        )
    }

    @Test
    fun `start refuses when free RAM fails the RAM gate`() {
        val action =
            TensorFoldLaunchDecision.decideStart(
                selectedModel = model9b,
                startInProgress = false,
                headlessSessionRunning = false,
                desktopSessionRunning = false,
                availMemBytes = 5L * RamGate.BYTES_PER_GIB,
            )
        val refused = assertInstanceOf(TensorFoldStartAction.RefusedByRam::class.java, action)
        assertTrue(refused.check.message.contains("Qwen3.5-9B"))
    }

    @Test
    fun `start launches directly when RAM passes and desktop is not running`() {
        val action =
            TensorFoldLaunchDecision.decideStart(
                selectedModel = model9b,
                startInProgress = false,
                headlessSessionRunning = false,
                desktopSessionRunning = false,
                availMemBytes = 8L * RamGate.BYTES_PER_GIB,
            )
        assertEquals(TensorFoldStartAction.Start(model = model9b, stopDesktopFirst = false), action)
    }

    @Test
    fun `start requests stopping desktop first when desktop session is running`() {
        val action =
            TensorFoldLaunchDecision.decideStart(
                selectedModel = model9b,
                startInProgress = false,
                headlessSessionRunning = false,
                desktopSessionRunning = true,
                availMemBytes = 8L * RamGate.BYTES_PER_GIB,
            )
        assertEquals(TensorFoldStartAction.Start(model = model9b, stopDesktopFirst = true), action)
    }

    @Test
    fun `start is blocked with models directory message when no catalogue model is installed`() {
        val action =
            TensorFoldLaunchDecision.decideStart(
                selectedModel = model9b,
                startInProgress = false,
                headlessSessionRunning = false,
                desktopSessionRunning = false,
                availMemBytes = 12L * RamGate.BYTES_PER_GIB,
                installedPaths = emptySet(),
                catalogueModels = listOf(model2b, model9b),
            )
        val blocked = assertInstanceOf(TensorFoldStartAction.ModelNotInstalled::class.java, action)
        assertTrue(blocked.message.contains("~/models"))
        assertTrue(blocked.message.contains("5.57 GiB"))
    }

    @Test
    fun `start falls back to the first installed model instead of launching a missing selection`() {
        val action =
            TensorFoldLaunchDecision.decideStart(
                selectedModel = model2b,
                startInProgress = false,
                headlessSessionRunning = false,
                desktopSessionRunning = false,
                availMemBytes = 12L * RamGate.BYTES_PER_GIB,
                installedPaths = setOf(model9b.path),
                catalogueModels = listOf(model2b, model9b),
            )
        assertEquals(TensorFoldStartAction.FallbackToInstalled(model9b), action)
    }

    @Test
    fun `start proceeds when the selected model is installed and passes the RAM gate`() {
        val action =
            TensorFoldLaunchDecision.decideStart(
                selectedModel = model9b,
                startInProgress = false,
                headlessSessionRunning = false,
                desktopSessionRunning = false,
                availMemBytes = 8L * RamGate.BYTES_PER_GIB,
                installedPaths = setOf(model9b.path),
                catalogueModels = listOf(model2b, model9b),
            )
        assertEquals(TensorFoldStartAction.Start(model = model9b, stopDesktopFirst = false), action)
    }

    @Test
    fun `readiness reports ready only when session is alive and both proxy and engine answer`() {
        assertEquals(
            TensorFoldReadinessDecision.Ready,
            TensorFoldLaunchDecision.decideReadiness(
                proxyReachable = true,
                engineAnswering = true,
                sessionAlive = true,
                elapsedMs = 4_000L,
            ),
        )
    }

    @Test
    fun `readiness progresses through starting session and waiting for engine phases`() {
        assertEquals(
            TensorFoldReadinessDecision.Waiting(TensorFoldWaitPhase.STARTING_SESSION),
            TensorFoldLaunchDecision.decideReadiness(
                proxyReachable = false,
                engineAnswering = false,
                sessionAlive = true,
                elapsedMs = 500L,
            ),
        )
        assertEquals(
            TensorFoldReadinessDecision.Waiting(TensorFoldWaitPhase.WAITING_FOR_ENGINE),
            TensorFoldLaunchDecision.decideReadiness(
                proxyReachable = true,
                engineAnswering = false,
                sessionAlive = true,
                elapsedMs = 2_000L,
            ),
        )
        assertEquals(
            TensorFoldReadinessDecision.Waiting(TensorFoldWaitPhase.WAITING_FOR_PROXY),
            TensorFoldLaunchDecision.decideReadiness(
                proxyReachable = false,
                engineAnswering = true,
                sessionAlive = true,
                elapsedMs = 2_000L,
            ),
        )
    }

    @Test
    fun `readiness fails immediately when session dies even if ports previously answered`() {
        assertEquals(
            TensorFoldReadinessDecision.Failed(TensorFoldFailureReason.SESSION_EXITED),
            TensorFoldLaunchDecision.decideReadiness(
                proxyReachable = true,
                engineAnswering = true,
                sessionAlive = false,
                elapsedMs = 1_000L,
            ),
        )
    }

    @Test
    fun `readiness fails with timeout at deadline when not ready`() {
        assertEquals(
            TensorFoldReadinessDecision.Failed(TensorFoldFailureReason.TIMED_OUT),
            TensorFoldLaunchDecision.decideReadiness(
                proxyReachable = true,
                engineAnswering = false,
                sessionAlive = true,
                elapsedMs = TensorFoldLaunchDecision.DEFAULT_READY_TIMEOUT_MS,
            ),
        )
    }

    @Test
    fun `chat URL guard allows loopback http URLs and rejects remote or non-http URLs`() {
        assertTrue(TensorFoldEndpoints.isAllowedChatUrl("http://127.0.0.1:8081"))
        assertTrue(TensorFoldEndpoints.isAllowedChatUrl("http://127.0.0.1:8081/"))
        assertTrue(TensorFoldEndpoints.isAllowedChatUrl("http://localhost:8081/chat"))
        assertFalse(TensorFoldEndpoints.isAllowedChatUrl("https://example.com"))
        assertFalse(TensorFoldEndpoints.isAllowedChatUrl("http://192.168.1.10:8081"))
        assertFalse(TensorFoldEndpoints.isAllowedChatUrl("file:///etc/passwd"))
        assertFalse(TensorFoldEndpoints.isAllowedChatUrl("javascript:alert(1)"))
        assertFalse(TensorFoldEndpoints.isAllowedChatUrl(null))
        assertFalse(TensorFoldEndpoints.isAllowedChatUrl(""))
    }
}
