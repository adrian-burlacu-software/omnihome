package com.phoshdroid.app.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.util.Locale

/** One legacy model entry discovered inside `<rootfs>/home/omarchy/models/`. */
data class LegacyModelEntry(
    val name: String,
    val path: File,
    val bytes: Long,
    val fileCount: Int,
)

/** Summary of legacy model data still residing inside a guest rootfs. */
data class LegacyModelsReport(
    val legacyDir: File,
    val entries: List<LegacyModelEntry>,
    val totalBytes: Long,
) {
    val hasModels: Boolean get() = entries.isNotEmpty()

    fun summary(): String {
        if (!hasModels) return "No legacy in-rootfs models under ${legacyDir.path}"
        val names = entries.joinToString(", ") { "${it.name} (${formatBytes(it.bytes)})" }
        return "Found ${entries.size} legacy in-rootfs model(s) under ${legacyDir.path} " +
            "totaling ${formatBytes(totalBytes)}: $names"
    }

    private fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1024L * 1024L * 1024L ->
                String.format(Locale.US, "%.2f GiB", safe.toDouble() / (1024.0 * 1024.0 * 1024.0))
            safe >= 1024L * 1024L ->
                String.format(Locale.US, "%.1f MiB", safe.toDouble() / (1024.0 * 1024.0))
            else -> "$safe B"
        }
    }
}

/** Pure decision for one-time migration of legacy in-rootfs models to `filesDir/models/agent`. */
sealed class ModelsMigrationPlan {
    data class AlreadyMigrated(val legacyReport: LegacyModelsReport) : ModelsMigrationPlan()

    data object NothingToMigrate : ModelsMigrationPlan()

    data class TargetNotEmpty(
        val legacyReport: LegacyModelsReport,
        val existingEntries: List<String>,
    ) : ModelsMigrationPlan()

    data class ReadyToMigrate(val legacyReport: LegacyModelsReport) : ModelsMigrationPlan()
}

/** Outcome of invoking [AgentStorageMigration.migrateModelsOnce]. */
sealed class ModelsMigrationOutcome {
    data class Migrated(
        val movedEntries: List<String>,
        val totalBytes: Long,
    ) : ModelsMigrationOutcome()

    data class SkippedAlreadyMigrated(val legacyReport: LegacyModelsReport) : ModelsMigrationOutcome()

    data object SkippedNothingToMigrate : ModelsMigrationOutcome()

    data class SkippedTargetNotEmpty(
        val legacyReport: LegacyModelsReport,
        val existingEntries: List<String>,
    ) : ModelsMigrationOutcome()
}

/** Pure decision for one-time migration of legacy in-rootfs chats/UI prefs to `filesDir/agent-state`. */
sealed class StateMigrationPlan {
    data object AlreadyMigrated : StateMigrationPlan()

    data object NothingToMigrate : StateMigrationPlan()

    data class TargetNotEmpty(val existingChatFiles: Int, val hasUiPrefs: Boolean) : StateMigrationPlan()

    data class ReadyToMigrate(
        val chatFileNames: List<String>,
        val hasUiPrefs: Boolean,
        val totalBytes: Long,
    ) : StateMigrationPlan()
}

/** Outcome of invoking [AgentStorageMigration.migrateStateOnce]. */
sealed class StateMigrationOutcome {
    data class Migrated(
        val chatCount: Int,
        val migratedUiPrefs: Boolean,
        val totalBytes: Long,
    ) : StateMigrationOutcome()

    data object SkippedAlreadyMigrated : StateMigrationOutcome()

    data object SkippedNothingToMigrate : StateMigrationOutcome()

    data class SkippedTargetNotEmpty(val existingChatFiles: Int, val hasUiPrefs: Boolean) : StateMigrationOutcome()
}

/**
 * Marker-guarded, idempotent one-time migration logic for moving agent weights and chat/prefs
 * state out of the guest rootfs into app-private directories.
 *
 * Key safety invariants:
 * - **Models (gigabytes)**: [migrateModelsOnce] runs automatically before any model listing,
 *   download, delete, or headless session start when the marker is absent, the target directory is
 *   empty, and the legacy source exists, using atomic same-filesystem `ATOMIC_MOVE` renames (zero
 *   extra disk space) with rollback on error, then locks `filesDir/models/agent` read-only and
 *   durably writes the marker.
 * - **Chats & UI prefs (small JSONs)**: [migrateStateOnce] stages verified copies with `fsync`
 *   before promoting into `filesDir/agent-state` and writing the marker, leaving the legacy source
 *   intact and never overwriting non-empty target state or re-importing after the marker exists.
 * - Never follows symlinks when scanning, copying, or moving.
 */
object AgentStorageMigration {
    /**
     * Inspects `<rootfsDir>/home/omarchy/models` without modifying or reading model file contents.
     * Uses `lstat` sizes only so inspecting 22+ GiB of shards completes in milliseconds.
     */
    fun inspectLegacyModels(rootfsDir: File): LegacyModelsReport {
        val legacyDir = AgentStorageLayout.legacyModelsDir(rootfsDir)
        val legacyPath = legacyDir.toPath()
        if (!Files.isDirectory(legacyPath, NOFOLLOW_LINKS)) {
            return LegacyModelsReport(legacyDir, emptyList(), 0L)
        }
        val children =
            try {
                legacyDir.listFiles()
            } catch (_: SecurityException) {
                null
            } ?: return LegacyModelsReport(legacyDir, emptyList(), 0L)

        val entries = mutableListOf<LegacyModelEntry>()
        var grandTotal = 0L
        for (child in children.sortedBy { it.name }) {
            if (child.name.startsWith(".")) continue
            val childPath = child.toPath()
            if (Files.isSymbolicLink(childPath)) continue
            val (bytes, count) = measureSubtree(childPath)
            entries += LegacyModelEntry(name = child.name, path = child, bytes = bytes, fileCount = count)
            grandTotal = Math.addExact(grandTotal, bytes)
        }
        return LegacyModelsReport(legacyDir, entries, grandTotal)
    }

    /** Decides whether legacy in-rootfs models may be migrated to `filesDir/models/agent`. */
    fun planModelsMigration(
        layout: AgentStorageLayout,
        rootfsDir: File,
    ): ModelsMigrationPlan {
        val report = inspectLegacyModels(rootfsDir)
        if (Files.exists(layout.modelsMigrationMarker.toPath(), NOFOLLOW_LINKS)) {
            return ModelsMigrationPlan.AlreadyMigrated(report)
        }
        if (!report.hasModels) {
            return ModelsMigrationPlan.NothingToMigrate
        }
        val existing = listTargetModelEntries(layout.modelsDir)
        if (existing.isNotEmpty()) {
            return ModelsMigrationPlan.TargetNotEmpty(report, existing)
        }
        return ModelsMigrationPlan.ReadyToMigrate(report)
    }

    /**
     * Runs the one-time models migration ONLY when [planModelsMigration] returns
     * [ModelsMigrationPlan.ReadyToMigrate] (marker absent, target empty, source non-empty).
     *
     * Moves each entry atomically on the same filesystem (no multi-gigabyte copy), rolls back if
     * any move fails, locks `filesDir/models/agent` read-only, and durably writes the marker.
     */
    fun migrateModelsOnce(
        layout: AgentStorageLayout,
        rootfsDir: File,
    ): ModelsMigrationOutcome {
        return when (val plan = planModelsMigration(layout, rootfsDir)) {
            is ModelsMigrationPlan.AlreadyMigrated ->
                ModelsMigrationOutcome.SkippedAlreadyMigrated(plan.legacyReport)
            ModelsMigrationPlan.NothingToMigrate ->
                ModelsMigrationOutcome.SkippedNothingToMigrate
            is ModelsMigrationPlan.TargetNotEmpty ->
                ModelsMigrationOutcome.SkippedTargetNotEmpty(plan.legacyReport, plan.existingEntries)
            is ModelsMigrationPlan.ReadyToMigrate -> executeModelsMigration(layout, plan.legacyReport)
        }
    }

    private fun executeModelsMigration(
        layout: AgentStorageLayout,
        report: LegacyModelsReport,
    ): ModelsMigrationOutcome.Migrated {
        val targetDir = layout.modelsDir
        val targetPath = targetDir.toPath()
        val legacyPath = report.legacyDir.toPath()
        check(!Files.isSymbolicLink(targetPath)) { "Target models directory must not be a symlink" }
        check(!Files.isSymbolicLink(legacyPath)) { "Legacy models directory must not be a symlink" }

        if (!Files.exists(targetPath, NOFOLLOW_LINKS)) {
            check(targetDir.mkdirs() || Files.isDirectory(targetPath, NOFOLLOW_LINKS)) {
                "Could not create target models directory: ${targetDir.path}"
            }
        }
        AgentModelsLock.unlockForWrite(targetDir)
        val priorLegacyPerms = ensureOwnerWrite(legacyPath)

        val moved = mutableListOf<Pair<Path, Path>>()
        val unlockedDirs = mutableListOf<Pair<Path, Set<PosixFilePermission>>>()
        try {
            for (entry in report.entries) {
                val src = entry.path.toPath()
                val dst = File(targetDir, entry.name).toPath()
                check(!Files.isSymbolicLink(src)) { "Refusing to migrate symlinked model entry: ${entry.name}" }
                check(!Files.exists(dst, NOFOLLOW_LINKS)) { "Target model entry already exists: ${entry.name}" }
                if (Files.isDirectory(src, NOFOLLOW_LINKS)) {
                    ensureOwnerWrite(src)?.let { prior -> unlockedDirs += src to prior }
                }
                Files.move(src, dst, ATOMIC_MOVE)
                moved += src to dst
            }
        } catch (error: Exception) {
            for ((src, dst) in moved.asReversed()) {
                try {
                    Files.move(dst, src, ATOMIC_MOVE)
                } catch (rollbackError: Exception) {
                    error.addSuppressed(rollbackError)
                }
            }
            for ((srcPath, prior) in unlockedDirs) {
                restorePermsQuietly(srcPath, prior)
            }
            restorePermsQuietly(legacyPath, priorLegacyPerms)
            runCatching {
                if (Files.isDirectory(targetPath, NOFOLLOW_LINKS)) {
                    AgentModelsLock.lockReadOnly(targetDir)
                }
            }
            throw error
        }

        restorePermsQuietly(legacyPath, priorLegacyPerms)
        AgentModelsLock.lockReadOnly(targetDir)
        fsyncDirectory(targetPath)
        writeMarker(
            marker = layout.modelsMigrationMarker,
            content =
                buildString {
                    appendLine("format=1")
                    appendLine("source=${report.legacyDir.path}")
                    appendLine("target=${targetDir.path}")
                    appendLine("entries=${report.entries.size}")
                    appendLine("bytes=${report.totalBytes}")
                    appendLine("migrated_ms=${System.currentTimeMillis()}")
                },
        )
        return ModelsMigrationOutcome.Migrated(
            movedEntries = report.entries.map { it.name },
            totalBytes = report.totalBytes,
        )
    }

    /** Decides whether legacy in-rootfs chats and UI prefs may be migrated to `filesDir/agent-state`. */
    fun planStateMigration(
        layout: AgentStorageLayout,
        rootfsDir: File,
    ): StateMigrationPlan {
        if (Files.exists(layout.stateMigrationMarker.toPath(), NOFOLLOW_LINKS)) {
            return StateMigrationPlan.AlreadyMigrated
        }
        val legacyStateDir = AgentStorageLayout.legacyAgentStateDir(rootfsDir)
        if (!Files.isDirectory(legacyStateDir.toPath(), NOFOLLOW_LINKS)) {
            return StateMigrationPlan.NothingToMigrate
        }

        val legacyChatsDir = File(legacyStateDir, "chats")
        val legacyChats = listRegularChatJsonFiles(legacyChatsDir)
        val legacyPrefs = File(legacyStateDir, "ui-prefs.json")
        val hasLegacyPrefs = Files.isRegularFile(legacyPrefs.toPath(), NOFOLLOW_LINKS)
        if (legacyChats.isEmpty() && !hasLegacyPrefs) {
            return StateMigrationPlan.NothingToMigrate
        }

        val existingTargetChats = listRegularChatJsonFiles(layout.chatsDir)
        val hasTargetPrefs = Files.isRegularFile(layout.uiPrefsFile.toPath(), NOFOLLOW_LINKS)
        if (existingTargetChats.isNotEmpty() || hasTargetPrefs) {
            return StateMigrationPlan.TargetNotEmpty(
                existingChatFiles = existingTargetChats.size,
                hasUiPrefs = hasTargetPrefs,
            )
        }

        var totalBytes = 0L
        for (chat in legacyChats) {
            totalBytes = Math.addExact(totalBytes, chat.length())
        }
        if (hasLegacyPrefs) {
            totalBytes = Math.addExact(totalBytes, legacyPrefs.length())
        }
        return StateMigrationPlan.ReadyToMigrate(
            chatFileNames = legacyChats.map { it.name },
            hasUiPrefs = hasLegacyPrefs,
            totalBytes = totalBytes,
        )
    }

    /**
     * Migrates legacy chats and `ui-prefs.json` from `<rootfsDir>/home/omarchy/.local/share/tensorfold`
     * into `filesDir/agent-state` strictly once, guarded by [AgentStorageLayout.stateMigrationMarker].
     *
     * Copies into a sibling staging dir with file + directory `fsync`, verifies byte lengths,
     * promotes into `filesDir/agent-state`, and durably writes the marker. Never follows symlinks.
     */
    fun migrateStateOnce(
        layout: AgentStorageLayout,
        rootfsDir: File,
    ): StateMigrationOutcome {
        return when (val plan = planStateMigration(layout, rootfsDir)) {
            StateMigrationPlan.AlreadyMigrated -> StateMigrationOutcome.SkippedAlreadyMigrated
            StateMigrationPlan.NothingToMigrate -> StateMigrationOutcome.SkippedNothingToMigrate
            is StateMigrationPlan.TargetNotEmpty ->
                StateMigrationOutcome.SkippedTargetNotEmpty(plan.existingChatFiles, plan.hasUiPrefs)
            is StateMigrationPlan.ReadyToMigrate -> executeStateMigration(layout, rootfsDir, plan)
        }
    }

    private fun executeStateMigration(
        layout: AgentStorageLayout,
        rootfsDir: File,
        plan: StateMigrationPlan.ReadyToMigrate,
    ): StateMigrationOutcome.Migrated {
        val legacyStateDir = AgentStorageLayout.legacyAgentStateDir(rootfsDir)
        val legacyChatsDir = File(legacyStateDir, "chats")
        val legacyPrefs = File(legacyStateDir, "ui-prefs.json")
        val stagingDir = layout.stateMigrationStagingDir
        val targetStateDir = layout.agentStateDir

        check(!Files.isSymbolicLink(targetStateDir.toPath())) { "Agent state directory must not be a symlink" }
        check(!Files.isSymbolicLink(stagingDir.toPath())) { "Agent state staging directory must not be a symlink" }

        deleteTreeNoFollow(stagingDir)
        val stagedChatsDir = File(stagingDir, "chats")
        check(stagedChatsDir.mkdirs()) { "Could not create agent state migration staging directory" }

        try {
            for (chatName in plan.chatFileNames) {
                val src = File(legacyChatsDir, chatName)
                val dst = File(stagedChatsDir, chatName)
                copyAndSyncRegularFile(src, dst)
            }
            if (plan.hasUiPrefs) {
                copyAndSyncRegularFile(legacyPrefs, File(stagingDir, "ui-prefs.json"))
            }
            fsyncDirectory(stagedChatsDir.toPath())
            fsyncDirectory(stagingDir.toPath())

            promoteStagedState(stagingDir, targetStateDir, plan)
            fsyncDirectory(layout.chatsDir.toPath())
            fsyncDirectory(targetStateDir.toPath())
        } catch (error: Exception) {
            deleteTreeNoFollow(stagingDir)
            throw error
        }

        writeMarker(
            marker = layout.stateMigrationMarker,
            content =
                buildString {
                    appendLine("format=1")
                    appendLine("source=${legacyStateDir.path}")
                    appendLine("target=${targetStateDir.path}")
                    appendLine("chats=${plan.chatFileNames.size}")
                    appendLine("ui_prefs=${plan.hasUiPrefs}")
                    appendLine("bytes=${plan.totalBytes}")
                    appendLine("migrated_ms=${System.currentTimeMillis()}")
                },
        )
        return StateMigrationOutcome.Migrated(
            chatCount = plan.chatFileNames.size,
            migratedUiPrefs = plan.hasUiPrefs,
            totalBytes = plan.totalBytes,
        )
    }

    private fun promoteStagedState(
        stagingDir: File,
        targetStateDir: File,
        plan: StateMigrationPlan.ReadyToMigrate,
    ) {
        val targetPath = targetStateDir.toPath()
        val stagingPath = stagingDir.toPath()
        val targetChats = File(targetStateDir, "chats")

        // Prefer a single atomic directory rename when target does not exist or is completely empty.
        val canAtomicReplaceDir =
            if (!Files.exists(targetPath, NOFOLLOW_LINKS)) {
                true
            } else {
                val entries = targetStateDir.list()?.toSet().orEmpty()
                entries.isEmpty() || (entries == setOf("chats") && targetChats.list().isNullOrEmpty())
            }

        if (canAtomicReplaceDir) {
            if (Files.exists(targetPath, NOFOLLOW_LINKS)) {
                if (targetChats.isDirectory && targetChats.list().isNullOrEmpty()) {
                    targetChats.delete()
                }
                targetStateDir.delete()
            }
            if (!Files.exists(targetPath, NOFOLLOW_LINKS)) {
                Files.move(stagingPath, targetPath, ATOMIC_MOVE)
                fsyncDirectory(targetPath.parent)
                return
            }
        }

        // Fallback: move each verified staged file into the existing target directory.
        check(targetChats.isDirectory || targetChats.mkdirs()) {
            "Could not create agent chats directory: ${targetChats.path}"
        }
        val stagedChats = File(stagingDir, "chats")
        for (chatName in plan.chatFileNames) {
            Files.move(File(stagedChats, chatName).toPath(), File(targetChats, chatName).toPath(), ATOMIC_MOVE)
        }
        if (plan.hasUiPrefs) {
            Files.move(
                File(stagingDir, "ui-prefs.json").toPath(),
                File(targetStateDir, "ui-prefs.json").toPath(),
                ATOMIC_MOVE,
            )
        }
        deleteTreeNoFollow(stagingDir)
    }

    private fun listTargetModelEntries(modelsDir: File): List<String> {
        val path = modelsDir.toPath()
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return emptyList()
        return (modelsDir.list() ?: emptyArray()).sorted()
    }

    private fun listRegularChatJsonFiles(chatsDir: File): List<File> {
        val path = chatsDir.toPath()
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return emptyList()
        val files = chatsDir.listFiles() ?: return emptyList()
        return files
            .filter { file ->
                !file.name.startsWith(".") &&
                    file.name.endsWith(".json") &&
                    Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)
            }
            .sortedBy { it.name }
    }

    private fun measureSubtree(root: Path): Pair<Long, Int> {
        var bytes = 0L
        var count = 0
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (attrs.isRegularFile) {
                        bytes = Math.addExact(bytes, attrs.size())
                        count++
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(
                    file: Path,
                    exc: IOException,
                ): FileVisitResult {
                    if (exc is AccessDeniedException) return FileVisitResult.CONTINUE
                    throw exc
                }
            },
        )
        return bytes to count
    }

    private fun copyAndSyncRegularFile(
        src: File,
        dst: File,
    ) {
        val srcPath = src.toPath()
        val dstPath = dst.toPath()
        check(Files.isRegularFile(srcPath, NOFOLLOW_LINKS)) { "Source is not a regular file: ${src.path}" }
        val expectedBytes = Files.size(srcPath)
        val mtime = Files.getLastModifiedTime(srcPath, NOFOLLOW_LINKS)
        src.inputStream().use { input ->
            FileOutputStream(dst).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) output.write(buffer, 0, read)
                }
                output.flush()
                output.fd.sync()
            }
        }
        check(Files.size(dstPath) == expectedBytes) {
            "Migrated file size mismatch for ${src.name}: expected $expectedBytes, got ${Files.size(dstPath)}"
        }
        Files.setLastModifiedTime(dstPath, mtime)
    }

    private fun writeMarker(
        marker: File,
        content: String,
    ) {
        val parent = requireNotNull(marker.parentFile) { "Marker must have a parent directory" }
        check(parent.isDirectory || parent.mkdirs()) { "Could not create marker directory: ${parent.path}" }
        val tmp = File(parent, "${marker.name}.tmp")
        check(!Files.isSymbolicLink(marker.toPath())) { "Migration marker must not be a symlink" }
        check(!Files.isSymbolicLink(tmp.toPath())) { "Migration temp marker must not be a symlink" }
        FileOutputStream(tmp).use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        Files.move(tmp.toPath(), marker.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        fsyncDirectory(parent.toPath())
    }

    private fun fsyncDirectory(dir: Path) {
        FileChannel.open(dir, READ).use { it.force(true) }
    }

    private fun ensureOwnerWrite(dir: Path): Set<PosixFilePermission>? {
        val perms = Files.getPosixFilePermissions(dir, NOFOLLOW_LINKS)
        if (PosixFilePermission.OWNER_WRITE in perms) return null
        val mutable = perms.toMutableSet()
        mutable += PosixFilePermission.OWNER_READ
        mutable += PosixFilePermission.OWNER_WRITE
        mutable += PosixFilePermission.OWNER_EXECUTE
        Files.setPosixFilePermissions(dir, mutable)
        return perms
    }

    private fun restorePermsQuietly(
        dir: Path,
        prior: Set<PosixFilePermission>?,
    ) {
        if (prior == null) return
        try {
            if (Files.isDirectory(dir, NOFOLLOW_LINKS)) {
                Files.setPosixFilePermissions(dir, prior)
            }
        } catch (_: IOException) {
        }
    }

    private fun deleteTreeNoFollow(dir: File) {
        val root = dir.toPath()
        if (!Files.exists(root, NOFOLLOW_LINKS)) return
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(
                    path: Path,
                    exc: IOException?,
                ): FileVisitResult {
                    if (exc != null) throw exc
                    Files.deleteIfExists(path)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }
}
