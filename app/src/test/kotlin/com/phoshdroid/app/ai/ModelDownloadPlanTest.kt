package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ModelDownloadPlanTest {
    @TempDir
    lateinit var rootfs: File

    private val sampleFiles =
        listOf(
            ModelFileSpec("model.safetensors", 1_722_271_715L, "2d54703779c249825cba892709acf7afd332f21092426be5ad16a8cdece57e74"),
            ModelFileSpec("tokenizer.json", 19_989_325L, "06b9509352d2af50381ab2247e083b80d32d5c0aba91c272ca9ff729b6a0e523"),
            ModelFileSpec("config.json", 3_113L, null),
        )

    @Test
    fun `planSpace proceeds at exact total plus 256 MiB headroom boundary`() {
        val total = sampleFiles.sumOf { it.bytes }
        val exactRequired = total + ModelDownloadPlan.FREE_SPACE_HEADROOM_BYTES

        val plan = ModelDownloadPlan.planSpace(sampleFiles, availableBytes = exactRequired)
        val proceed = assertInstanceOf(DownloadSpacePlan.Proceed::class.java, plan)
        assertEquals(total, proceed.totalBytes)
        assertEquals(exactRequired, proceed.requiredBytes)
        assertEquals(exactRequired, proceed.availableBytes)
    }

    @Test
    fun `planSpace refuses when 1 byte short and names needed and available space`() {
        val total = sampleFiles.sumOf { it.bytes }
        val required = total + ModelDownloadPlan.FREE_SPACE_HEADROOM_BYTES
        val available = required - 1L

        val plan = ModelDownloadPlan.planSpace(sampleFiles, availableBytes = available)
        val insufficient = assertInstanceOf(DownloadSpacePlan.InsufficientSpace::class.java, plan)
        assertEquals(required, insufficient.requiredBytes)
        assertEquals(available, insufficient.availableBytes)
        assertTrue(insufficient.message.contains("256 MiB"))
        assertTrue(insufficient.message.contains(ModelDownloadPlan.formatBytes(required)))
        assertTrue(insufficient.message.contains(ModelDownloadPlan.formatBytes(available)))
    }

    @Test
    fun `planSpace credits already staged bytes when resuming a partial download`() {
        val total = sampleFiles.sumOf { it.bytes }
        val staged = 1_000_000_000L
        val remaining = total - staged
        val needed = remaining + ModelDownloadPlan.FREE_SPACE_HEADROOM_BYTES

        val plan =
            ModelDownloadPlan.planSpace(
                files = sampleFiles,
                availableBytes = needed,
                alreadyStagedBytes = staged,
            )
        val proceed = assertInstanceOf(DownloadSpacePlan.Proceed::class.java, plan)
        assertEquals(needed, proceed.requiredBytes)
    }

    @Test
    fun `resumeOffset handles existing final, completed part, partial part, and corrupt sizes`() {
        assertEquals(
            FileResumeAction.VerifyExistingFinal,
            ModelDownloadPlan.resumeOffset(existingFinalBytes = 1000L, existingPartBytes = null, expectedBytes = 1000L),
        )
        assertEquals(
            FileResumeAction.VerifyCompletedPart,
            ModelDownloadPlan.resumeOffset(existingFinalBytes = null, existingPartBytes = 1000L, expectedBytes = 1000L),
        )
        assertEquals(
            FileResumeAction.ResumeFrom(420L),
            ModelDownloadPlan.resumeOffset(existingFinalBytes = null, existingPartBytes = 420L, expectedBytes = 1000L),
        )
        // Missing, empty, or oversize part files restart from byte 0
        assertEquals(
            FileResumeAction.RestartFromZero,
            ModelDownloadPlan.resumeOffset(existingFinalBytes = null, existingPartBytes = null, expectedBytes = 1000L),
        )
        assertEquals(
            FileResumeAction.RestartFromZero,
            ModelDownloadPlan.resumeOffset(existingFinalBytes = null, existingPartBytes = 0L, expectedBytes = 1000L),
        )
        assertEquals(
            FileResumeAction.RestartFromZero,
            ModelDownloadPlan.resumeOffset(existingFinalBytes = null, existingPartBytes = 1500L, expectedBytes = 1000L),
        )
        // Wrong-sized final falls back to valid part if present
        assertEquals(
            FileResumeAction.ResumeFrom(250L),
            ModelDownloadPlan.resumeOffset(existingFinalBytes = 500L, existingPartBytes = 250L, expectedBytes = 1000L),
        )
    }

    @Test
    fun `handleHttpResponse appends on 206, restarts on 200, resets on 416, and flags errors`() {
        assertEquals(
            HttpResumeAction.AppendFrom(512L),
            ModelDownloadPlan.handleHttpResponse(requestedOffset = 512L, statusCode = 206),
        )
        assertEquals(
            HttpResumeAction.TruncateAndWriteFromZero,
            ModelDownloadPlan.handleHttpResponse(requestedOffset = 512L, statusCode = 200),
        )
        assertEquals(
            HttpResumeAction.RestartFreshFromZero,
            ModelDownloadPlan.handleHttpResponse(requestedOffset = 512L, statusCode = 416),
        )
        assertEquals(
            HttpResumeAction.HttpError(503),
            ModelDownloadPlan.handleHttpResponse(requestedOffset = 512L, statusCode = 503),
        )
        assertEquals(
            HttpResumeAction.TruncateAndWriteFromZero,
            ModelDownloadPlan.handleHttpResponse(requestedOffset = 0L, statusCode = 200),
        )
        assertEquals(
            HttpResumeAction.HttpError(404),
            ModelDownloadPlan.handleHttpResponse(requestedOffset = 0L, statusCode = 404),
        )
    }

    @Test
    fun `retry backoff doubles from 1s and mismatch allows exactly one retry`() {
        assertEquals(1_000L, ModelDownloadPlan.retryBackoffMs(0))
        assertEquals(2_000L, ModelDownloadPlan.retryBackoffMs(1))
        assertEquals(4_000L, ModelDownloadPlan.retryBackoffMs(2))
        assertTrue(ModelDownloadPlan.shouldRetryAfterMismatch(0))
        assertFalse(ModelDownloadPlan.shouldRetryAfterMismatch(1))
    }

    @Test
    fun `computeProgress computes bounded percent, MiB and formatted summaries`() {
        val half =
            ModelDownloadPlan.computeProgress(
                downloadedBytes = 512L * ModelDownloadPlan.BYTES_PER_MIB,
                totalBytes = 1024L * ModelDownloadPlan.BYTES_PER_MIB,
                bytesPerSecond = 25L * ModelDownloadPlan.BYTES_PER_MIB,
            )
        assertEquals(50, half.percent)
        assertEquals(512.0, half.downloadedMib, 0.001)
        assertEquals(1024.0, half.totalMib, 0.001)
        assertEquals("50% · 512 / 1024 MiB", half.formattedSummary())
        assertEquals("50% · 512 / 1024 MiB · 25.0 MiB/s", half.formattedWithRate())

        // Clamps overflow and handles zero total gracefully
        val overflow = ModelDownloadPlan.computeProgress(downloadedBytes = 2000L, totalBytes = 1000L)
        assertEquals(100, overflow.percent)
        assertEquals(1000L, overflow.downloadedBytes)

        val zero = ModelDownloadPlan.computeProgress(downloadedBytes = 100L, totalBytes = 0L)
        assertEquals(0, zero.percent)
        assertEquals(0L, zero.downloadedBytes)
    }

    @Test
    fun `checkNetwork enforces wifi-only default, warns on metered data and honours override`() {
        assertInstanceOf(
            DownloadNetworkDecision.Offline::class.java,
            ModelDownloadPlan.checkNetwork(wifiOnlyEnabled = true, hasNetwork = false, isUnmeteredWifi = false),
        )
        val metered =
            assertInstanceOf(
                DownloadNetworkDecision.NeedsMeteredConfirmation::class.java,
                ModelDownloadPlan.checkNetwork(
                    wifiOnlyEnabled = true,
                    hasNetwork = true,
                    isUnmeteredWifi = false,
                    allowMeteredOverride = false,
                    modelName = "Qwen3.5-2B",
                    downloadBytes = 1_749_087_341L,
                ),
            )
        assertTrue(metered.message.contains("Qwen3.5-2B"))
        assertTrue(metered.message.contains("mobile"))

        assertEquals(
            DownloadNetworkDecision.Allowed,
            ModelDownloadPlan.checkNetwork(
                wifiOnlyEnabled = true,
                hasNetwork = true,
                isUnmeteredWifi = false,
                allowMeteredOverride = true,
            ),
        )
        assertEquals(
            DownloadNetworkDecision.Allowed,
            ModelDownloadPlan.checkNetwork(wifiOnlyEnabled = true, hasNetwork = true, isUnmeteredWifi = true),
        )
        assertEquals(
            DownloadNetworkDecision.Allowed,
            ModelDownloadPlan.checkNetwork(wifiOnlyEnabled = false, hasNetwork = true, isUnmeteredWifi = false),
        )
    }

    @Test
    fun `deleteDecision blocks deleting the active running model and permits other models`() {
        val blocked =
            assertInstanceOf(
                ModelDeleteDecision.MustStopSessionFirst::class.java,
                ModelDownloadPlan.deleteDecision(
                    modelPath = "Qwen3.5-2B-MLX-4bit",
                    modelName = "Qwen3.5-2B",
                    headlessRunning = true,
                    runningModelPath = "Qwen3.5-2B-MLX-4bit",
                ),
            )
        assertTrue(blocked.message.contains("Stop"))

        // Different model while 9B is running -> allowed without touching 9B
        assertEquals(
            ModelDeleteDecision.CanDeleteNow,
            ModelDownloadPlan.deleteDecision(
                modelPath = "Qwen3.5-2B-MLX-4bit",
                modelName = "Qwen3.5-2B",
                headlessRunning = true,
                runningModelPath = "Qwen3.5-9B-MLX-4bit",
            ),
        )

        // Stopped session -> allowed
        assertEquals(
            ModelDeleteDecision.CanDeleteNow,
            ModelDownloadPlan.deleteDecision(
                modelPath = "Qwen3.5-2B-MLX-4bit",
                modelName = "Qwen3.5-2B",
                headlessRunning = false,
                runningModelPath = "Qwen3.5-2B-MLX-4bit",
            ),
        )
    }

    @Test
    fun `scanStagedBytes counts finished and partial files under dot-staging`() {
        val model =
            ModelEntry(
                id = "test-model",
                name = "Test",
                arch = "qwen35_hybrid",
                weightsGib = 1.0,
                path = "Test-Model",
                status = ModelEntry.STATUS_EXPECTED,
                licence = "Apache-2.0",
                download =
                    ModelDownloadSpec(
                        repo = "org/test",
                        revision = "d6e65f9fd475d078d015ee4aa3f26d683b2f1c1a",
                        files =
                            listOf(
                                ModelFileSpec("a.bin", 100L, null),
                                ModelFileSpec("b.bin", 200L, null),
                            ),
                    ),
            )

        assertEquals(0L, ModelDownloadPlan.scanStagedBytes(model, rootfs))

        val stagingDir = ModelDownloadPlan.modelStagingDir(rootfs, model.path).apply { mkdirs() }
        File(stagingDir, "a.bin").writeBytes(ByteArray(100))
        File(stagingDir, "b.bin.part").writeBytes(ByteArray(75))

        assertEquals(175L, ModelDownloadPlan.scanStagedBytes(model, rootfs))
    }
}
