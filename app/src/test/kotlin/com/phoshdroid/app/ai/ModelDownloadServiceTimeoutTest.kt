package com.phoshdroid.app.ai

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ModelDownloadServiceTimeoutTest {
    @TempDir
    lateinit var rootfs: File

    private fun sampleModel(bytes: Long = 10_000L): ModelEntry =
        ModelEntry(
            id = "qwen-test",
            name = "Qwen Test",
            arch = "qwen3",
            weightsGib = 1.0,
            path = "qwen-test",
            status = ModelEntry.STATUS_EXPECTED,
            licence = "Apache-2.0",
            download =
                ModelDownloadSpec(
                    repo = "example/qwen-test",
                    revision = "deadbeef",
                    files = listOf(ModelFileSpec(path = "weights.bin", bytes = bytes)),
                ),
        )

    @Test
    fun `service explicitly overrides Android 15 onTimeout(startId, fgsType)`() {
        val method =
            ModelDownloadService::class.java.getDeclaredMethod(
                "onTimeout",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        assertNotNull(method)
        assertEquals(ModelDownloadService::class.java, method.declaringClass)
    }

    @Test
    fun `timeout during active download cancels worker stops foreground and preserves staged bytes`() {
        val model = sampleModel(bytes = 20_000_000L)
        val progress = ModelDownloadPlan.computeProgress(downloadedBytes = 7_500_000L, totalBytes = 20_000_000L)
        val decision =
            ModelDownloadTimeoutPolicy.decide(
                currentState = ModelDownloadState.Downloading(model.id, model.name, progress),
                activeModel = model,
                stagedBytes = 7_500_000L,
                nowMs = 1_700_000_000_000L,
            )

        assertTrue(decision.cancelWorker)
        assertTrue(decision.stopForeground)
        assertTrue(decision.stopSelf)
        assertEquals(
            ModelDownloadState.Cancelled(
                modelId = "qwen-test",
                modelName = "Qwen Test",
                stagedBytes = 7_500_000L,
                totalBytes = 20_000_000L,
                atMs = 1_700_000_000_000L,
            ),
            decision.nextState,
        )
    }

    @Test
    fun `timeout during verification cancels cleanly and records resumable staged bytes`() {
        val model = sampleModel(bytes = 5_000L)
        val progress = ModelDownloadPlan.computeProgress(downloadedBytes = 5_000L, totalBytes = 5_000L)
        val decision =
            ModelDownloadTimeoutPolicy.decide(
                currentState = ModelDownloadState.Verifying(model.id, model.name, "weights.bin", progress),
                activeModel = model,
                stagedBytes = 5_000L,
                nowMs = 42L,
            )

        assertTrue(decision.cancelWorker)
        assertTrue(decision.stopForeground)
        assertTrue(decision.stopSelf)
        assertEquals(
            ModelDownloadState.Cancelled(
                modelId = "qwen-test",
                modelName = "Qwen Test",
                stagedBytes = 5_000L,
                totalBytes = 5_000L,
                atMs = 42L,
            ),
            decision.nextState,
        )
    }

    @Test
    fun `timeout when already idle or terminal stops service without overwriting state`() {
        for (terminal in listOf(
            ModelDownloadState.Idle,
            ModelDownloadState.Completed("qwen-test", "Qwen Test", 100L, 100L, 10L, 1L),
            ModelDownloadState.Failed("qwen-test", "Qwen Test", null, "network", 2L),
        )) {
            val decision =
                ModelDownloadTimeoutPolicy.decide(
                    currentState = terminal,
                    activeModel = null,
                    stagedBytes = 0L,
                    nowMs = 99L,
                )
            assertFalse(decision.cancelWorker)
            assertTrue(decision.stopForeground)
            assertTrue(decision.stopSelf)
            assertNull(decision.nextState)
        }
    }

    @Test
    fun `timeout cancellation leaves partial download on disk and resumes via Range`() {
        val payload = ByteArray(256 * 1024) { (it % 251).toByte() }
        val model = sampleModel(bytes = payload.size.toLong())
        val rangeRequests = AtomicInteger(0)
        val cancelled = AtomicBoolean(false)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            if (range != null && range.startsWith("bytes=")) {
                val start = range.removePrefix("bytes=").substringBefore("-").toInt()
                rangeRequests.incrementAndGet()
                val slice = payload.copyOfRange(start, payload.size)
                exchange.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                exchange.sendResponseHeaders(206, slice.size.toLong())
                exchange.responseBody.use { it.write(slice) }
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { out ->
                    // Stream in 64 KiB chunks so deterministic clock ticks fire onProgress mid-file.
                    var offset = 0
                    val chunk = 64 * 1024
                    while (offset < payload.size) {
                        val len = minOf(chunk, payload.size - offset)
                        out.write(payload, offset, len)
                        out.flush()
                        offset += len
                    }
                }
            }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            var syntheticClock = 0L
            val downloader =
                ModelDownloader(
                    baseUrl = baseUrl,
                    sleepFn = {},
                    clockMs = {
                        syntheticClock += 500L
                        syntheticClock
                    },
                )

            val firstResult =
                downloader.downloadAndInstall(
                    model = model,
                    rootfsDir = rootfs,
                    cancelled = cancelled,
                    onProgress = { progress ->
                        if (progress.downloadedBytes > 0L) {
                            cancelled.set(true)
                        }
                    },
                )
            assertEquals(ModelDownloadResult.Cancelled, firstResult)

            val partFile = File(ModelDownloadPlan.modelStagingDir(rootfs, model.path), "weights.bin.part")
            assertTrue(partFile.isFile, "Timeout cancellation must leave .part file on disk")
            val stagedBytes = ModelDownloadPlan.scanStagedBytes(model, rootfs)
            assertTrue(stagedBytes in 1L until payload.size.toLong(), "Expected partial bytes staged, got $stagedBytes")
            assertEquals(
                FileResumeAction.ResumeFrom(stagedBytes),
                ModelDownloadPlan.resumeOffset(null, stagedBytes, payload.size.toLong()),
            )

            // Resume completes from the saved .part offset using HTTP 206 Range.
            val resumedResult =
                downloader.downloadAndInstall(
                    model = model,
                    rootfsDir = rootfs,
                    cancelled = AtomicBoolean(false),
                )
            assertTrue(resumedResult is ModelDownloadResult.Installed, "Expected Installed, got $resumedResult")
            assertEquals(1, rangeRequests.get())
            assertTrue(File(ModelDownloadPlan.modelFinalDir(rootfs, model.path), "weights.bin").readBytes().contentEquals(payload))
        } finally {
            server.stop(0)
        }
    }
}
