package com.phoshdroid.app.ai

import com.phoshdroid.app.storage.AgentModelsLock
import com.phoshdroid.app.storage.AgentStorageLayout
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Outcome of running [ModelDownloader.downloadAndInstall]. */
sealed class ModelDownloadResult {
    data class Installed(
        val finalDir: File,
        val totalBytes: Long,
        val transferredBytes: Long,
        val elapsedMs: Long,
    ) : ModelDownloadResult()

    data object Cancelled : ModelDownloadResult()

    data class Failed(
        val filePath: String?,
        val message: String,
    ) : ModelDownloadResult()
}

private class DownloadCancelledException : RuntimeException("Download cancelled")

private class VerificationMismatchException(
    val filePath: String,
    message: String,
) : IOException(message)

/**
 * Pure-JVM resumable downloader, verifier and atomic installer for TensorFold checkpoints.
 *
 * Downloads every file into `[ModelDownloadPlan.modelsRootDir]/.staging/<dir>/<file>.part`
 * (`filesDir/models/agent/.staging/<dir>/` in production), verifies byte length everywhere and
 * SHA-256 wherever the catalogue pins one, promotes verified files inside `.staging/<dir>/`, and
 * finally performs a single atomic directory rename to `[ModelDownloadPlan.modelsRootDir]/<dir>`.
 *
 * When targeting the externalized app-private models directory, wraps models-root mutations in
 * [AgentModelsLock.withWritable] and restores the POSIX read-only lock (`0555`/`0444`) immediately
 * afterwards (leaving `.staging` writable for `.part` resume).
 */
class ModelDownloader(
    private val baseUrl: String = ModelDownloadSpec.HUGGINGFACE_BASE_URL,
    private val sleepFn: (Long) -> Unit = Thread::sleep,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val isTargetServed: (String) -> Boolean = { false },
    private val lockModelsReadOnly: Boolean? = null,
) {
    private fun <T> withModelsRootWritable(
        modelsRoot: File,
        manageReadOnlyLock: Boolean,
        block: () -> T,
    ): T =
        if (manageReadOnlyLock) {
            AgentModelsLock.withWritable(modelsRoot, block)
        } else {
            block()
        }

    fun downloadAndInstall(
        model: ModelEntry,
        rootfsDir: File,
        cancelled: AtomicBoolean,
        onProgress: (DownloadProgress) -> Unit = {},
        onVerifying: (filePath: String, progress: DownloadProgress) -> Unit = { _, _ -> },
    ): ModelDownloadResult {
        val spec =
            model.download
                ?: return ModelDownloadResult.Failed(null, "${model.name} has no download metadata in models.json.")
        val totalBytes = spec.totalBytes
        val totalFiles = spec.files.size
        val modelsRoot = ModelDownloadPlan.modelsRootDir(rootfsDir)
        val stagingDir = ModelDownloadPlan.modelStagingDir(rootfsDir, model.path)
        val finalDir = ModelDownloadPlan.modelFinalDir(rootfsDir, model.path)
        val manageReadOnlyLock = lockModelsReadOnly ?: (AgentStorageLayout.fromRootfsDir(rootfsDir) != null)
        val startedAtMs = clockMs()

        if (isTargetServed(model.path)) {
            return ModelDownloadResult.Failed(
                null,
                "Cannot install ${model.name} while a session is currently running on ${model.path}.",
            )
        }
        val stagingReady =
            try {
                withModelsRootWritable(modelsRoot, manageReadOnlyLock) {
                    stagingDir.exists() || stagingDir.mkdirs()
                }
            } catch (e: Exception) {
                return ModelDownloadResult.Failed(
                    null,
                    "Could not prepare staging directory ${stagingDir.path}: ${e.message ?: e.javaClass.simpleName}",
                )
            }
        if (!stagingReady) {
            return ModelDownloadResult.Failed(null, "Could not create staging directory ${stagingDir.path}.")
        }

        // Compute bytes already completed from earlier runs before starting the transfer loop.
        var completedFiles = 0
        val completedBytesByFile = LinkedHashMap<String, Long>(totalFiles)
        for (file in spec.files) {
            val f = File(stagingDir, file.path)
            val p = File(stagingDir, "${file.path}${ModelDownloadPlan.PART_SUFFIX}")
            completedBytesByFile[file.path] =
                when {
                    f.isFile && f.length() == file.bytes -> file.bytes
                    p.isFile -> p.length().coerceIn(0L, file.bytes)
                    else -> 0L
                }
        }
        var sessionBytesTransferred = 0L

        fun emitProgress(currentFile: String?) {
            val doneBytes = completedBytesByFile.values.sum()
            val elapsedSec = ((clockMs() - startedAtMs).coerceAtLeast(1L)) / 1000.0
            val bps = if (sessionBytesTransferred > 0L && elapsedSec >= 0.25) {
                (sessionBytesTransferred / elapsedSec).toLong()
            } else {
                0L
            }
            onProgress(
                ModelDownloadPlan.computeProgress(
                    downloadedBytes = doneBytes,
                    totalBytes = totalBytes,
                    currentFile = currentFile,
                    filesCompleted = completedFiles,
                    totalFiles = totalFiles,
                    bytesPerSecond = bps,
                ),
            )
        }

        try {
            emitProgress(spec.files.firstOrNull()?.path)

            for (file in spec.files) {
                if (cancelled.get()) throw DownloadCancelledException()
                val stagedFinal = File(stagingDir, file.path)
                val stagedPart = File(stagingDir, "${file.path}${ModelDownloadPlan.PART_SUFFIX}")
                val fileUrl = spec.fileUrl(file, baseUrl)

                var mismatches = 0
                var fileDone = false
                while (!fileDone) {
                    if (cancelled.get()) throw DownloadCancelledException()

                    val resumeAction =
                        ModelDownloadPlan.resumeOffset(
                            existingFinalBytes = if (stagedFinal.isFile) stagedFinal.length() else null,
                            existingPartBytes = if (stagedPart.isFile) stagedPart.length() else null,
                            expectedBytes = file.bytes,
                        )

                    try {
                        when (resumeAction) {
                            FileResumeAction.VerifyExistingFinal -> {
                                onVerifying(
                                    file.path,
                                    ModelDownloadPlan.computeProgress(
                                        downloadedBytes = completedBytesByFile.values.sum(),
                                        totalBytes = totalBytes,
                                        currentFile = file.path,
                                        filesCompleted = completedFiles,
                                        totalFiles = totalFiles,
                                    ),
                                )
                                verifyFile(stagedFinal, file, cancelled)
                                stagedPart.delete()
                                completedBytesByFile[file.path] = file.bytes
                                completedFiles++
                                fileDone = true
                                emitProgress(file.path)
                            }
                            FileResumeAction.VerifyCompletedPart -> {
                                onVerifying(
                                    file.path,
                                    ModelDownloadPlan.computeProgress(
                                        downloadedBytes = completedBytesByFile.values.sum(),
                                        totalBytes = totalBytes,
                                        currentFile = file.path,
                                        filesCompleted = completedFiles,
                                        totalFiles = totalFiles,
                                    ),
                                )
                                verifyFile(stagedPart, file, cancelled)
                                promotePart(stagedPart, stagedFinal)
                                completedBytesByFile[file.path] = file.bytes
                                completedFiles++
                                fileDone = true
                                emitProgress(file.path)
                            }
                            FileResumeAction.RestartFromZero,
                            is FileResumeAction.ResumeFrom,
                            -> {
                                if (resumeAction is FileResumeAction.RestartFromZero) {
                                    stagedPart.delete()
                                    completedBytesByFile[file.path] = 0L
                                }
                                stagedFinal.delete()

                                downloadFileWithRetries(
                                    urlString = fileUrl,
                                    file = file,
                                    partFile = stagedPart,
                                    cancelled = cancelled,
                                    onBytesWritten = { partSize, delta ->
                                        completedBytesByFile[file.path] = partSize.coerceIn(0L, file.bytes)
                                        sessionBytesTransferred += delta
                                        emitProgress(file.path)
                                    },
                                )

                                onVerifying(
                                    file.path,
                                    ModelDownloadPlan.computeProgress(
                                        downloadedBytes = completedBytesByFile.values.sum(),
                                        totalBytes = totalBytes,
                                        currentFile = file.path,
                                        filesCompleted = completedFiles,
                                        totalFiles = totalFiles,
                                    ),
                                )
                                verifyFile(stagedPart, file, cancelled)
                                promotePart(stagedPart, stagedFinal)
                                completedBytesByFile[file.path] = file.bytes
                                completedFiles++
                                fileDone = true
                                emitProgress(file.path)
                            }
                        }
                    } catch (mismatch: VerificationMismatchException) {
                        stagedPart.delete()
                        stagedFinal.delete()
                        completedBytesByFile[file.path] = 0L
                        if (ModelDownloadPlan.shouldRetryAfterMismatch(mismatches)) {
                            mismatches++
                            emitProgress(file.path)
                        } else {
                            return ModelDownloadResult.Failed(file.path, mismatch.message ?: "Verification failed for ${file.path}")
                        }
                    }
                }
            }

            if (cancelled.get()) throw DownloadCancelledException()
            val promoteError =
                withModelsRootWritable(modelsRoot, manageReadOnlyLock) {
                    if (isTargetServed(model.path)) {
                        return@withModelsRootWritable "Cannot install ${model.name} while a session is currently running on ${model.path}."
                    }
                    if (finalDir.exists() && !finalDir.deleteRecursively()) {
                        return@withModelsRootWritable "Could not replace existing directory ${finalDir.path}."
                    }
                    if (!stagingDir.renameTo(finalDir)) {
                        return@withModelsRootWritable "Could not move staged model into ${finalDir.path}."
                    }
                    // Tidy empty .staging parent if no other partial downloads remain.
                    stagingDir.parentFile?.let { stagingRoot ->
                        if (stagingRoot.isDirectory && stagingRoot.list().isNullOrEmpty()) {
                            stagingRoot.delete()
                        }
                    }
                    null
                }
            if (promoteError != null) {
                return ModelDownloadResult.Failed(null, promoteError)
            }

            val elapsedMs = (clockMs() - startedAtMs).coerceAtLeast(0L)
            return ModelDownloadResult.Installed(
                finalDir = finalDir,
                totalBytes = totalBytes,
                transferredBytes = sessionBytesTransferred,
                elapsedMs = elapsedMs,
            )
        } catch (_: DownloadCancelledException) {
            return ModelDownloadResult.Cancelled
        } catch (e: FileDownloadException) {
            return ModelDownloadResult.Failed(e.filePath, e.message ?: "Failed downloading ${e.filePath}")
        } catch (e: Exception) {
            return ModelDownloadResult.Failed(null, e.message ?: e.javaClass.simpleName)
        } finally {
            if (manageReadOnlyLock && modelsRoot.isDirectory) {
                runCatching { AgentModelsLock.lockReadOnly(modelsRoot) }
            }
        }
    }

    private fun downloadFileWithRetries(
        urlString: String,
        file: ModelFileSpec,
        partFile: File,
        cancelled: AtomicBoolean,
        onBytesWritten: (partSize: Long, delta: Long) -> Unit,
    ) {
        var lastError: String = "unknown error"
        for (attempt in 0..ModelDownloadPlan.MAX_NETWORK_RETRIES) {
            if (cancelled.get()) throw DownloadCancelledException()
            if (attempt > 0) {
                sleepInterruptibly(ModelDownloadPlan.retryBackoffMs(attempt - 1), cancelled)
            }
            try {
                val existingSize = if (partFile.isFile) partFile.length() else 0L
                val offset = if (existingSize in 1L until file.bytes) existingSize else 0L
                if (existingSize > file.bytes) partFile.delete()
                streamFileOnce(urlString, file, partFile, offset, cancelled, onBytesWritten)
                return
            } catch (c: DownloadCancelledException) {
                throw c
            } catch (e: RestartFreshException) {
                partFile.delete()
                onBytesWritten(0L, 0L)
                lastError = e.message ?: "HTTP 416 range reset"
            } catch (e: IOException) {
                lastError = e.message ?: e.javaClass.simpleName
            }
        }
        throw FileDownloadException(
            file.path,
            "Failed to download ${file.path} after ${ModelDownloadPlan.MAX_NETWORK_RETRIES + 1} attempts: $lastError",
        )
    }

    private fun streamFileOnce(
        urlString: String,
        file: ModelFileSpec,
        partFile: File,
        requestedOffset: Long,
        cancelled: AtomicBoolean,
        onBytesWritten: (partSize: Long, delta: Long) -> Unit,
    ) {
        val conn = openFollowingRedirects(urlString, requestedOffset, cancelled)
        try {
            val statusCode = conn.responseCode
            val action = ModelDownloadPlan.handleHttpResponse(requestedOffset, statusCode)
            val append =
                when (action) {
                    is HttpResumeAction.AppendFrom -> true
                    HttpResumeAction.TruncateAndWriteFromZero -> {
                        if (requestedOffset > 0L) {
                            onBytesWritten(0L, 0L)
                        }
                        false
                    }
                    HttpResumeAction.RestartFreshFromZero -> {
                        throw RestartFreshException("Server returned HTTP 416 for ${file.path}; restarting file")
                    }
                    is HttpResumeAction.HttpError -> {
                        throw IOException("HTTP ${action.statusCode} for ${file.path}")
                    }
                }

            var partSize = if (append) requestedOffset else 0L
            var lastEmitMs = clockMs()
            var pendingDelta = 0L

            conn.inputStream.use { input ->
                FileOutputStream(partFile, append).use { output ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        if (cancelled.get()) throw DownloadCancelledException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        partSize += read
                        pendingDelta += read
                        val now = clockMs()
                        if (now - lastEmitMs >= PROGRESS_EMIT_INTERVAL_MS || partSize >= file.bytes) {
                            onBytesWritten(partSize, pendingDelta)
                            pendingDelta = 0L
                            lastEmitMs = now
                        }
                    }
                    output.flush()
                }
            }
            if (pendingDelta > 0L) {
                onBytesWritten(partSize, pendingDelta)
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(
        startUrl: String,
        requestedOffset: Long,
        cancelled: AtomicBoolean,
    ): HttpURLConnection {
        var currentUrl = URL(startUrl)
        for (hop in 0..MAX_REDIRECTS) {
            if (cancelled.get()) throw DownloadCancelledException()
            val scheme = currentUrl.protocol.lowercase()
            val host = currentUrl.host.lowercase()
            val allowedScheme =
                scheme == "https" || (scheme == "http" && (host == "127.0.0.1" || host == "localhost"))
            if (!allowedScheme) {
                throw IOException("Blocked unsupported redirect URL scheme: $scheme")
            }

            val conn =
                (currentUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    useCaches = false
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept-Encoding", "identity")
                    if (requestedOffset > 0L) {
                        setRequestProperty("Range", "bytes=$requestedOffset-")
                    }
                }

            val code =
                try {
                    conn.responseCode
                } catch (e: IOException) {
                    conn.disconnect()
                    throw e
                }

            if (code in REDIRECT_CODES) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("HTTP $code redirect without Location header")
                }
                if (hop == MAX_REDIRECTS) {
                    throw IOException("Too many redirects (>$MAX_REDIRECTS)")
                }
                currentUrl = URL(currentUrl, location)
                continue
            }
            return conn
        }
        throw IOException("Too many redirects")
    }

    private fun verifyFile(
        target: File,
        spec: ModelFileSpec,
        cancelled: AtomicBoolean,
    ) {
        if (!target.isFile) {
            throw VerificationMismatchException(spec.path, "Missing downloaded file ${spec.path}")
        }
        val actualSize = target.length()
        if (actualSize != spec.bytes) {
            throw VerificationMismatchException(
                spec.path,
                "Size mismatch for ${spec.path}: expected ${spec.bytes} bytes, got $actualSize bytes",
            )
        }
        val expectedSha = spec.sha256 ?: return
        val actualSha = sha256Of(target, cancelled)
        if (actualSha != expectedSha) {
            throw VerificationMismatchException(
                spec.path,
                "SHA-256 mismatch for ${spec.path}: expected ${expectedSha.take(12)}…, got ${actualSha.take(12)}…",
            )
        }
    }

    private fun promotePart(partFile: File, finalFile: File) {
        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            throw IOException("Could not finalize ${finalFile.name}")
        }
    }

    private fun sleepInterruptibly(ms: Long, cancelled: AtomicBoolean) {
        if (ms <= 0L) return
        val step = 100L
        var remaining = ms
        while (remaining > 0L) {
            if (cancelled.get()) throw DownloadCancelledException()
            val chunk = minOf(remaining, step)
            sleepFn(chunk)
            remaining -= chunk
        }
    }

    private class FileDownloadException(
        val filePath: String,
        message: String,
    ) : IOException(message)

    private class RestartFreshException(message: String) : IOException(message)

    companion object {
        private const val BUFFER_BYTES = 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val PROGRESS_EMIT_INTERVAL_MS = 200L
        private const val MAX_REDIRECTS = 10
        private const val USER_AGENT = "OmdroidAgent-Android/1.0"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        fun sha256Of(file: File, cancelled: AtomicBoolean = AtomicBoolean(false)): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER_BYTES)
            file.inputStream().use { input ->
                while (true) {
                    if (cancelled.get()) throw DownloadCancelledException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > 0) digest.update(buffer, 0, count)
                }
            }
            val bytes = digest.digest()
            val hex = "0123456789abcdef"
            return CharArray(bytes.size * 2).also { chars ->
                bytes.forEachIndexed { idx, b ->
                    val v = b.toInt() and 0xff
                    chars[idx * 2] = hex[v ushr 4]
                    chars[idx * 2 + 1] = hex[v and 0x0f]
                }
            }.concatToString()
        }
    }
}
