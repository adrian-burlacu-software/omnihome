package com.phoshdroid.app.ai

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ModelDownloaderTest {
    @TempDir
    lateinit var rootfs: File

    private var serverSocket: ServerSocket? = null
    private var serverThread: Thread? = null

    @AfterEach
    fun tearDown() {
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverThread?.join(1_000)
        serverSocket = null
        serverThread = null
    }

    private data class TestRequest(
        val path: String,
        val headers: Map<String, String>,
    )

    private data class TestResponse(
        val statusCode: Int,
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
    )

    private fun startServer(handler: (TestRequest) -> TestResponse): String {
        val srv = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = srv
        val thread =
            Thread(
                {
                    while (!srv.isClosed) {
                        val socket =
                            try {
                                srv.accept()
                            } catch (_: SocketException) {
                                break
                            } catch (_: Exception) {
                                break
                            }
                        try {
                            socket.use { s ->
                                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                                val requestLine = reader.readLine() ?: return@use
                                val path = requestLine.split(" ").getOrNull(1) ?: "/"
                                val headers = LinkedHashMap<String, String>()
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    val idx = line.indexOf(':')
                                    if (idx > 0) {
                                        headers[line.substring(0, idx).trim().lowercase(Locale.US)] =
                                            line.substring(idx + 1).trim()
                                    }
                                }
                                val resp = handler(TestRequest(path, headers))
                                val out = s.getOutputStream()
                                val headerText =
                                    buildString {
                                        append("HTTP/1.1 ").append(resp.statusCode).append(" OK\r\n")
                                        append("Content-Length: ").append(resp.body.size).append("\r\n")
                                        append("Connection: close\r\n")
                                        for ((k, v) in resp.headers) {
                                            append(k).append(": ").append(v).append("\r\n")
                                        }
                                        append("\r\n")
                                    }
                                out.write(headerText.toByteArray(Charsets.ISO_8859_1))
                                if (resp.body.isNotEmpty()) {
                                    out.write(resp.body)
                                }
                                out.flush()
                            }
                        } catch (_: Exception) {
                            // Expected when client closes mid-transfer on cancellation
                        }
                    }
                },
                "ModelDownloaderTestHttp",
            )
        serverThread = thread
        thread.start()
        return "http://127.0.0.1:${srv.localPort}"
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun buildModel(files: Map<String, Pair<ByteArray, Boolean>>): ModelEntry {
        val specs =
            files.map { (name, pair) ->
                val (data, pinSha) = pair
                ModelFileSpec(
                    path = name,
                    bytes = data.size.toLong(),
                    sha256 = if (pinSha) sha256Hex(data) else null,
                )
            }
        return ModelEntry(
            id = "test-2b",
            name = "Test-2B",
            arch = "qwen35_hybrid",
            weightsGib = 1.4,
            path = "Test-2B-MLX-4bit",
            status = ModelEntry.STATUS_EXPECTED,
            licence = "Apache-2.0",
            download =
                ModelDownloadSpec(
                    repo = "org/Test-2B",
                    revision = "d6e65f9fd475d078d015ee4aa3f26d683b2f1c1a",
                    files = specs,
                ),
        )
    }

    @Test
    fun `downloads via redirect, verifies sha256 and size, and atomically installs into models dir`() {
        val weights = ByteArray(128 * 1024) { (it * 31 + 7).toByte() }
        val config = """{"hidden_size": 2048}""".toByteArray()
        val model = buildModel(linkedMapOf("model.safetensors" to (weights to true), "config.json" to (config to false)))

        val base =
            startServer { req ->
                when {
                    req.path.endsWith("/model.safetensors") && !req.path.startsWith("/cdn/") ->
                        TestResponse(302, headers = mapOf("Location" to "/cdn/model.safetensors"))
                    req.path == "/cdn/model.safetensors" ->
                        TestResponse(200, body = weights)
                    req.path.endsWith("/config.json") ->
                        TestResponse(200, body = config)
                    else -> TestResponse(404)
                }
            }

        val verifiedFiles = mutableListOf<String>()
        val downloader = ModelDownloader(baseUrl = base, sleepFn = {})
        val result =
            downloader.downloadAndInstall(
                model = model,
                rootfsDir = rootfs,
                cancelled = AtomicBoolean(false),
                onVerifying = { filePath, _ -> verifiedFiles.add(filePath) },
            )

        val installed = assertInstanceOf(ModelDownloadResult.Installed::class.java, result)
        val finalDir = ModelDownloadPlan.modelFinalDir(rootfs, model.path)
        assertEquals(finalDir, installed.finalDir)
        assertEquals(weights.size.toLong() + config.size.toLong(), installed.totalBytes)
        assertTrue(finalDir.isDirectory)
        assertArrayEquals(weights, File(finalDir, "model.safetensors").readBytes())
        assertArrayEquals(config, File(finalDir, "config.json").readBytes())
        assertFalse(ModelDownloadPlan.modelStagingDir(rootfs, model.path).exists())
        assertEquals(listOf("model.safetensors", "config.json"), verifiedFiles)
    }

    @Test
    fun `resumes an existing part file using HTTP Range 206`() {
        val payload = ByteArray(100_000) { (it and 0xff).toByte() }
        val model = buildModel(mapOf("model.safetensors" to (payload to true)))
        val stagingDir = ModelDownloadPlan.modelStagingDir(rootfs, model.path).apply { mkdirs() }
        val prefixLen = 40_000
        File(stagingDir, "model.safetensors.part").writeBytes(payload.copyOfRange(0, prefixLen))

        var sawRangeHeader: String? = null
        val base =
            startServer { req ->
                sawRangeHeader = req.headers["range"]
                val slice = payload.copyOfRange(prefixLen, payload.size)
                TestResponse(
                    statusCode = 206,
                    body = slice,
                    headers = mapOf("Content-Range" to "bytes $prefixLen-${payload.size - 1}/${payload.size}"),
                )
            }

        val result =
            ModelDownloader(baseUrl = base, sleepFn = {}).downloadAndInstall(
                model = model,
                rootfsDir = rootfs,
                cancelled = AtomicBoolean(false),
            )

        val installed = assertInstanceOf(ModelDownloadResult.Installed::class.java, result)
        assertEquals("bytes=$prefixLen-", sawRangeHeader)
        assertEquals((payload.size - prefixLen).toLong(), installed.transferredBytes)
        assertArrayEquals(payload, File(installed.finalDir, "model.safetensors").readBytes())
    }

    @Test
    fun `restarts file cleanly from zero when server answers 200 instead of 206`() {
        val payload = ByteArray(32_000) { ((it * 13) and 0xff).toByte() }
        val model = buildModel(mapOf("model.safetensors" to (payload to true)))
        val stagingDir = ModelDownloadPlan.modelStagingDir(rootfs, model.path).apply { mkdirs() }
        // Stale part file whose bytes will be overwritten when server answers 200
        File(stagingDir, "model.safetensors.part").writeBytes(ByteArray(10_000) { 0x55 })

        val base =
            startServer {
                // Ignore Range and answer 200 with full body
                TestResponse(200, body = payload)
            }

        val result =
            ModelDownloader(baseUrl = base, sleepFn = {}).downloadAndInstall(
                model = model,
                rootfsDir = rootfs,
                cancelled = AtomicBoolean(false),
            )

        val installed = assertInstanceOf(ModelDownloadResult.Installed::class.java, result)
        assertArrayEquals(payload, File(installed.finalDir, "model.safetensors").readBytes())
    }

    @Test
    fun `retries transient HTTP errors up to three times before succeeding`() {
        val payload = "hello-weights".toByteArray()
        val model = buildModel(mapOf("config.json" to (payload to false)))
        val attempts = AtomicInteger(0)

        val base =
            startServer {
                if (attempts.incrementAndGet() <= 3) {
                    TestResponse(503)
                } else {
                    TestResponse(200, body = payload)
                }
            }

        val result =
            ModelDownloader(baseUrl = base, sleepFn = {}).downloadAndInstall(
                model = model,
                rootfsDir = rootfs,
                cancelled = AtomicBoolean(false),
            )

        assertInstanceOf(ModelDownloadResult.Installed::class.java, result)
        assertEquals(4, attempts.get())
    }

    @Test
    fun `fails after exhausting retries and names the failing file`() {
        val payload = "hello".toByteArray()
        val model = buildModel(mapOf("tokenizer.json" to (payload to true)))
        val attempts = AtomicInteger(0)

        val base =
            startServer {
                attempts.incrementAndGet()
                TestResponse(502)
            }

        val result =
            ModelDownloader(baseUrl = base, sleepFn = {}).downloadAndInstall(
                model = model,
                rootfsDir = rootfs,
                cancelled = AtomicBoolean(false),
            )

        val failed = assertInstanceOf(ModelDownloadResult.Failed::class.java, result)
        assertEquals("tokenizer.json", failed.filePath)
        assertTrue(failed.message.contains("tokenizer.json"))
        assertTrue(failed.message.contains("502"))
        assertEquals(ModelDownloadPlan.MAX_NETWORK_RETRIES + 1, attempts.get())
        assertFalse(ModelDownloadPlan.modelFinalDir(rootfs, model.path).exists())
    }

    @Test
    fun `deletes bad file and retries once on sha256 mismatch, succeeding if retry matches`() {
        val good = ByteArray(4096) { (it and 0xff).toByte() }
        val corrupt = ByteArray(4096) { ((it xor 0xff) and 0xff).toByte() }
        val model = buildModel(mapOf("model.safetensors" to (good to true)))
        val calls = AtomicInteger(0)

        val base =
            startServer {
                val body = if (calls.incrementAndGet() == 1) corrupt else good
                TestResponse(200, body = body)
            }

        val result =
            ModelDownloader(baseUrl = base, sleepFn = {}).downloadAndInstall(
                model = model,
                rootfsDir = rootfs,
                cancelled = AtomicBoolean(false),
            )

        val installed = assertInstanceOf(ModelDownloadResult.Installed::class.java, result)
        assertEquals(2, calls.get())
        assertArrayEquals(good, File(installed.finalDir, "model.safetensors").readBytes())
    }

    @Test
    fun `fails naming the file when sha256 mismatch persists after retry`() {
        val good = ByteArray(4096) { (it and 0xff).toByte() }
        val corrupt = ByteArray(4096) { 0x42 }
        val model = buildModel(mapOf("model.safetensors" to (good to true)))
        val calls = AtomicInteger(0)

        val base =
            startServer {
                calls.incrementAndGet()
                TestResponse(200, body = corrupt)
            }

        val result =
            ModelDownloader(baseUrl = base, sleepFn = {}).downloadAndInstall(
                model = model,
                rootfsDir = rootfs,
                cancelled = AtomicBoolean(false),
            )

        val failed = assertInstanceOf(ModelDownloadResult.Failed::class.java, result)
        assertEquals("model.safetensors", failed.filePath)
        assertTrue(failed.message.contains("model.safetensors"))
        assertTrue(failed.message.contains("SHA-256"))
        assertEquals(2, calls.get())
        assertFalse(ModelDownloadPlan.modelFinalDir(rootfs, model.path).exists())
    }

    @Test
    fun `cancellation preserves part files in staging without exposing model as installed`() {
        val large = ByteArray(512 * 1024) { (it and 0xff).toByte() }
        val model = buildModel(mapOf("model.safetensors" to (large to true)))
        val cancelled = AtomicBoolean(false)
        var fakeClock = 0L

        val base = startServer { TestResponse(200, body = large) }

        val result =
            ModelDownloader(
                baseUrl = base,
                sleepFn = {},
                clockMs = {
                    fakeClock += 250L
                    fakeClock
                },
            ).downloadAndInstall(
                model = model,
                rootfsDir = rootfs,
                cancelled = cancelled,
                onProgress = { progress ->
                    if (progress.downloadedBytes in 1L until large.size.toLong()) {
                        cancelled.set(true)
                    }
                },
            )

        assertEquals(ModelDownloadResult.Cancelled, result)
        assertFalse(ModelDownloadPlan.modelFinalDir(rootfs, model.path).exists())
        val stagedBytes = ModelDownloadPlan.scanStagedBytes(model, rootfs)
        assertTrue(stagedBytes in 1L until large.size.toLong(), "Expected partial staged bytes (got $stagedBytes)")
    }

    @Test
    fun `refuses to overwrite a model directory currently served by an active session`() {
        val data = "weights".toByteArray()
        val model = buildModel(mapOf("config.json" to (data to false)))

        val result =
            ModelDownloader(
                baseUrl = "http://127.0.0.1:1",
                sleepFn = {},
                isTargetServed = { it == model.path },
            ).downloadAndInstall(
                model = model,
                rootfsDir = rootfs,
                cancelled = AtomicBoolean(false),
            )

        val failed = assertInstanceOf(ModelDownloadResult.Failed::class.java, result)
        assertTrue(failed.message.contains(model.path))
    }
}
