package com.phoshdroid.app.ai

import com.phoshdroid.app.storage.AgentModelsLock
import com.phoshdroid.app.storage.AgentStorageLayout
import java.io.File
import java.util.Locale

/** Result of the free-space check before starting or resuming a model download. */
sealed class DownloadSpacePlan {
    abstract val totalBytes: Long
    abstract val requiredBytes: Long
    abstract val availableBytes: Long

    data class Proceed(
        override val totalBytes: Long,
        override val requiredBytes: Long,
        override val availableBytes: Long,
    ) : DownloadSpacePlan()

    data class InsufficientSpace(
        override val totalBytes: Long,
        override val requiredBytes: Long,
        override val availableBytes: Long,
        val message: String,
    ) : DownloadSpacePlan()
}

/** What to do for a single staged file before issuing an HTTP request. */
sealed class FileResumeAction {
    /** Final staged file already has exact expected size (still verify sha256 if pinned). */
    data object VerifyExistingFinal : FileResumeAction()

    /** `.part` file already reached exact expected size; verify and promote without HTTP. */
    data object VerifyCompletedPart : FileResumeAction()

    /** Resume `.part` with `Range: bytes=<offsetBytes>-`. */
    data class ResumeFrom(val offsetBytes: Long) : FileResumeAction()

    /** Start from byte 0 (delete any corrupt/oversize `.part` first). */
    data object RestartFromZero : FileResumeAction()
}

/** How to interpret the HTTP status returned for a file request starting at [requestedOffset]. */
sealed class HttpResumeAction {
    data class AppendFrom(val offsetBytes: Long) : HttpResumeAction()

    data object TruncateAndWriteFromZero : HttpResumeAction()

    /** Server rejected Range (416); delete stale `.part` and retry fresh from byte 0. */
    data object RestartFreshFromZero : HttpResumeAction()

    data class HttpError(val statusCode: Int) : HttpResumeAction()
}

/** Snapshot of model download progress in both percent and MiB. */
data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val percent: Int,
    val downloadedMib: Double,
    val totalMib: Double,
    val currentFile: String? = null,
    val filesCompleted: Int = 0,
    val totalFiles: Int = 0,
    val bytesPerSecond: Long = 0L,
) {
    fun formattedSummary(): String =
        String.format(
            Locale.US,
            "%d%% · %.0f / %.0f MiB",
            percent,
            downloadedMib,
            totalMib,
        )

    fun formattedWithRate(): String {
        val base = formattedSummary()
        return if (bytesPerSecond > 0L) {
            val mibPerSec = bytesPerSecond.toDouble() / ModelDownloadPlan.BYTES_PER_MIB
            String.format(Locale.US, "%s · %.1f MiB/s", base, mibPerSec)
        } else {
            base
        }
    }
}

/** Network eligibility check respecting the Wi-Fi-only switch. */
sealed class DownloadNetworkDecision {
    data object Allowed : DownloadNetworkDecision()

    data class NeedsMeteredConfirmation(val message: String) : DownloadNetworkDecision()

    data class Offline(val message: String) : DownloadNetworkDecision()
}

/** Whether deleting a model directory may proceed immediately or must stop the running session first. */
sealed class ModelDeleteDecision {
    data object CanDeleteNow : ModelDeleteDecision()

    data class MustStopSessionFirst(val message: String) : ModelDeleteDecision()
}

/**
 * Pure planning, resume, progress, network and delete rules for TensorFold model management.
 *
 * Kept free of Android framework classes so every rule has fast, deterministic JVM unit tests.
 */
object ModelDownloadPlan {
    const val BYTES_PER_MIB: Long = 1024L * 1024L
    const val BYTES_PER_GIB: Long = 1024L * 1024L * 1024L
    const val FREE_SPACE_HEADROOM_BYTES: Long = 256L * BYTES_PER_MIB
    const val STAGING_DIR_NAME: String = ".staging"
    const val PART_SUFFIX: String = ".part"
    const val MAX_NETWORK_RETRIES: Int = 3
    const val MAX_MISMATCH_RETRIES: Int = 1

    /**
     * Free-space gate: requires `(total - alreadyStaged) + 256 MiB` free on the data volume.
     * For a fresh download (`alreadyStagedBytes = 0`), this is `total + 256 MiB`.
     */
    fun planSpace(
        files: List<ModelFileSpec>,
        availableBytes: Long,
        alreadyStagedBytes: Long = 0L,
    ): DownloadSpacePlan {
        val total = files.sumOf { it.bytes }
        val remaining = (total - alreadyStagedBytes.coerceAtLeast(0L)).coerceAtLeast(0L)
        val required = remaining + FREE_SPACE_HEADROOM_BYTES
        val clampedAvail = availableBytes.coerceAtLeast(0L)
        if (clampedAvail < required) {
            val msg =
                String.format(
                    Locale.US,
                    "Not enough storage space to download: need %s free (%s + 256 MiB headroom), have %s available.",
                    formatBytes(required),
                    formatBytes(remaining),
                    formatBytes(clampedAvail),
                )
            return DownloadSpacePlan.InsufficientSpace(
                totalBytes = total,
                requiredBytes = required,
                availableBytes = clampedAvail,
                message = msg,
            )
        }
        return DownloadSpacePlan.Proceed(
            totalBytes = total,
            requiredBytes = required,
            availableBytes = clampedAvail,
        )
    }

    /** Decides how to resume or start downloading one file given existing staged sizes on disk. */
    fun resumeOffset(
        existingFinalBytes: Long?,
        existingPartBytes: Long?,
        expectedBytes: Long,
    ): FileResumeAction {
        require(expectedBytes > 0L) { "expectedBytes must be positive (got $expectedBytes)" }
        if (existingFinalBytes != null && existingFinalBytes == expectedBytes) {
            return FileResumeAction.VerifyExistingFinal
        }
        if (existingPartBytes != null) {
            return when {
                existingPartBytes == expectedBytes -> FileResumeAction.VerifyCompletedPart
                existingPartBytes in 1L until expectedBytes -> FileResumeAction.ResumeFrom(existingPartBytes)
                else -> FileResumeAction.RestartFromZero
            }
        }
        return FileResumeAction.RestartFromZero
    }

    /** Interprets an HTTP response code for a request that sent `Range` when [requestedOffset] > 0. */
    fun handleHttpResponse(
        requestedOffset: Long,
        statusCode: Int,
    ): HttpResumeAction =
        if (requestedOffset > 0L) {
            when (statusCode) {
                206 -> HttpResumeAction.AppendFrom(requestedOffset)
                200 -> HttpResumeAction.TruncateAndWriteFromZero
                416 -> HttpResumeAction.RestartFreshFromZero
                else -> HttpResumeAction.HttpError(statusCode)
            }
        } else {
            when (statusCode) {
                200 -> HttpResumeAction.TruncateAndWriteFromZero
                else -> HttpResumeAction.HttpError(statusCode)
            }
        }

    /** Exponential backoff delay for retry index `0, 1, 2` (1 s, 2 s, 4 s). */
    fun retryBackoffMs(retryIndex: Int): Long {
        val shift = retryIndex.coerceIn(0, 4)
        return 1_000L shl shift
    }

    /** True when a verification mismatch may delete the bad file and retry once more. */
    fun shouldRetryAfterMismatch(mismatchesSoFar: Int): Boolean = mismatchesSoFar < MAX_MISMATCH_RETRIES

    /** Computes bounded percentage and MiB progress from raw byte counts. */
    fun computeProgress(
        downloadedBytes: Long,
        totalBytes: Long,
        currentFile: String? = null,
        filesCompleted: Int = 0,
        totalFiles: Int = 0,
        bytesPerSecond: Long = 0L,
    ): DownloadProgress {
        val safeTotal = totalBytes.coerceAtLeast(0L)
        val clamped =
            if (safeTotal > 0L) downloadedBytes.coerceIn(0L, safeTotal) else 0L
        val percent =
            if (safeTotal > 0L) ((clamped * 100L) / safeTotal).toInt().coerceIn(0, 100) else 0
        return DownloadProgress(
            downloadedBytes = clamped,
            totalBytes = safeTotal,
            percent = percent,
            downloadedMib = clamped.toDouble() / BYTES_PER_MIB,
            totalMib = safeTotal.toDouble() / BYTES_PER_MIB,
            currentFile = currentFile,
            filesCompleted = filesCompleted.coerceAtLeast(0),
            totalFiles = totalFiles.coerceAtLeast(0),
            bytesPerSecond = bytesPerSecond.coerceAtLeast(0L),
        )
    }

    /** Evaluates Wi-Fi-only policy against live connectivity. */
    fun checkNetwork(
        wifiOnlyEnabled: Boolean,
        hasNetwork: Boolean,
        isUnmeteredWifi: Boolean,
        allowMeteredOverride: Boolean = false,
        modelName: String? = null,
        downloadBytes: Long = 0L,
    ): DownloadNetworkDecision {
        if (!hasNetwork) {
            return DownloadNetworkDecision.Offline("No network connection available. Connect to Wi-Fi and try again.")
        }
        if (wifiOnlyEnabled && !isUnmeteredWifi && !allowMeteredOverride) {
            val subject = if (modelName.isNullOrBlank()) "this model" else modelName
            val sizeNote = if (downloadBytes > 0L) " (${formatBytes(downloadBytes)})" else ""
            val msg =
                "Wi-Fi-only downloads are enabled, and this device is currently on mobile or metered data. " +
                    "Downloading $subject$sizeNote may use your mobile data allowance."
            return DownloadNetworkDecision.NeedsMeteredConfirmation(msg)
        }
        return DownloadNetworkDecision.Allowed
    }

    /** Refuses deleting a model directory while a headless session is serving that model. */
    fun deleteDecision(
        modelPath: String,
        modelName: String,
        headlessRunning: Boolean,
        runningModelPath: String?,
    ): ModelDeleteDecision {
        if (headlessRunning && runningModelPath == modelPath) {
            return ModelDeleteDecision.MustStopSessionFirst(
                "$modelName is currently running. Stop the active session before deleting its files from app model storage.",
            )
        }
        return ModelDeleteDecision.CanDeleteNow
    }

    /**
     * Resolves the host models root directory for [rootfsDir]: always the externalized
     * `filesDir/models/agent` directory for production app rootfs layouts (so downloads and
     * staging never write inside the guest rootfs), falling back to `<rootfsDir>/home/omarchy/models`
     * for synthetic flat unit-test directories.
     */
    fun modelsRootDir(rootfsDir: File): File =
        AgentStorageLayout.fromRootfsDir(rootfsDir)?.modelsDir
            ?: File(rootfsDir, ModelSelection.MODELS_RELATIVE_DIR)

    fun modelFinalDir(rootfsDir: File, modelDirName: String): File =
        File(modelsRootDir(rootfsDir), modelDirName)

    fun modelStagingDir(rootfsDir: File, modelDirName: String): File =
        File(File(modelsRootDir(rootfsDir), STAGING_DIR_NAME), modelDirName)

    /**
     * Removes an installed model directory under [ModelSelection.resolveModelsDir], unlocking the
     * read-only externalized models directory around the delete and restoring the read-only lock
     * afterwards.
     */
    fun deleteInstalledModel(
        rootfsDir: File,
        modelDirName: String,
        lockReadOnlyAfter: Boolean? = null,
    ): Boolean {
        require(ModelCatalogue.isValidModelDirName(modelDirName)) {
            "Invalid model directory name: '$modelDirName'"
        }
        val modelsRoot = ModelSelection.resolveModelsDir(rootfsDir)
        val targetDir = File(modelsRoot, modelDirName)
        if (!targetDir.exists()) return true
        val manageLock =
            lockReadOnlyAfter ?: (AgentStorageLayout.fromRootfsDir(rootfsDir)?.modelsDir == modelsRoot)
        return if (manageLock) {
            AgentModelsLock.withWritable(modelsRoot) {
                !targetDir.exists() || targetDir.deleteRecursively()
            }
        } else {
            !targetDir.exists() || targetDir.deleteRecursively()
        }
    }

    /**
     * Removes a partial download under `[modelsRootDir]/.staging/<modelDirName>` (and the empty
     * `.staging` parent), unlocking the read-only models root around cleanup and re-locking after.
     */
    fun discardStagedModel(
        rootfsDir: File,
        modelDirName: String,
        lockReadOnlyAfter: Boolean = AgentStorageLayout.fromRootfsDir(rootfsDir) != null,
    ): Boolean {
        require(ModelCatalogue.isValidModelDirName(modelDirName)) {
            "Invalid model directory name: '$modelDirName'"
        }
        val modelsRoot = modelsRootDir(rootfsDir)
        val stagingDir = modelStagingDir(rootfsDir, modelDirName)
        if (!stagingDir.exists()) return true
        val cleanup: () -> Boolean = {
            val removed = !stagingDir.exists() || stagingDir.deleteRecursively()
            stagingDir.parentFile?.let { parent ->
                if (parent.isDirectory && parent.list().isNullOrEmpty()) {
                    parent.delete()
                }
            }
            removed
        }
        return if (lockReadOnlyAfter) {
            AgentModelsLock.withWritable(modelsRoot, cleanup)
        } else {
            cleanup()
        }
    }

    /**
     * Scans `[modelsRootDir]/.staging/<dir>/` to measure how many bytes of a
     * resumable partial download already exist on disk. Returns `0` when no staging dir exists.
     */
    fun scanStagedBytes(
        model: ModelEntry,
        rootfsDir: File,
    ): Long {
        val spec = model.download ?: return 0L
        val stagingDir = modelStagingDir(rootfsDir, model.path)
        if (!stagingDir.isDirectory) return 0L
        var total = 0L
        for (file in spec.files) {
            val finalFile = File(stagingDir, file.path)
            val partFile = File(stagingDir, "${file.path}$PART_SUFFIX")
            total +=
                when {
                    finalFile.isFile && finalFile.length() == file.bytes -> file.bytes
                    partFile.isFile -> partFile.length().coerceIn(0L, file.bytes)
                    else -> 0L
                }
        }
        return total
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return if (safe >= BYTES_PER_GIB) {
            String.format(Locale.US, "%.2f GiB", safe.toDouble() / BYTES_PER_GIB)
        } else {
            String.format(Locale.US, "%.0f MiB", safe.toDouble() / BYTES_PER_MIB)
        }
    }
}
