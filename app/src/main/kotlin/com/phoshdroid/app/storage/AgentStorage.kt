package com.phoshdroid.app.storage

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Locale

/** Snapshot returned by [AgentStorage.prepareForHeadlessSession]. */
data class HeadlessStorageReport(
    val layout: AgentStorageLayout,
    val stateMigration: StateMigrationOutcome,
    val modelsMigration: ModelsMigrationOutcome,
    val modelsLockedReadOnly: Boolean,
)

/**
 * Coordinates externalized app-private storage for Omdroid Agent.
 *
 * Guarantees:
 * 1. `filesDir/models/agent` and `filesDir/agent-state` exist so PRoot bind mounts never fail on
 *    missing host directories.
 * 2. Legacy in-rootfs chats and UI prefs are migrated once (with a durable marker) when the target
 *    is empty and the source exists.
 * 3. Legacy in-rootfs models are migrated once via atomic same-filesystem rename
 *    ([AgentStorageMigration.migrateModelsOnce]) before any model listing, download, delete, or
 *    headless session start, so existing gigabyte weights move with zero extra disk space.
 * 4. `filesDir/models/agent` is locked read-only (`0555`/`0444`) before the guest starts.
 */
object AgentStorage {
    @Volatile
    var lastModelsMigrationOutcome: ModelsMigrationOutcome? = null
        private set

    @Volatile
    var lastHeadlessStorageReport: HeadlessStorageReport? = null
        private set

    /**
     * Migrates legacy in-rootfs models into `filesDir/models/agent` once (atomic rename) when
     * [rootfsDir] sits under the standard app prefix hierarchy. Returns `null` for synthetic
     * flat test directories outside that hierarchy.
     */
    @Synchronized
    fun ensureModelsMigrated(
        rootfsDir: File,
        log: (String) -> Unit = {},
    ): ModelsMigrationOutcome? {
        val layout = AgentStorageLayout.fromRootfsDir(rootfsDir) ?: return null
        return ensureModelsMigrated(layout, rootfsDir, log)
    }

    /**
     * Migrates legacy in-rootfs models into [layout.modelsDir] once (atomic rename) and reports
     * the structured outcome via [log] and [lastModelsMigrationOutcome].
     */
    @Synchronized
    fun ensureModelsMigrated(
        layout: AgentStorageLayout,
        rootfsDir: File,
        log: (String) -> Unit = {},
    ): ModelsMigrationOutcome {
        val outcome = AgentStorageMigration.migrateModelsOnce(layout, rootfsDir)
        lastModelsMigrationOutcome = outcome
        formatModelsMigrationOutcome(layout, outcome)?.let(log)
        return outcome
    }

    /** Formats non-trivial [ModelsMigrationOutcome] values for structured logging and diagnostics. */
    fun formatModelsMigrationOutcome(
        layout: AgentStorageLayout,
        outcome: ModelsMigrationOutcome,
    ): String? =
        when (outcome) {
            is ModelsMigrationOutcome.Migrated ->
                "agent-storage: migrated ${outcome.movedEntries.size} legacy model(s) " +
                    "(${formatBytes(outcome.totalBytes)}) to ${layout.modelsDir.path}: " +
                    outcome.movedEntries.joinToString(", ")
            is ModelsMigrationOutcome.SkippedTargetNotEmpty ->
                "agent-storage: skipped models migration; ${outcome.legacyReport.summary()}; " +
                    "target ${layout.modelsDir.path} already contains ${outcome.existingEntries.joinToString(", ")}"
            is ModelsMigrationOutcome.SkippedAlreadyMigrated ->
                if (outcome.legacyReport.hasModels) {
                    "agent-storage: migration marker present; legacy rootfs still has ${outcome.legacyReport.summary()}"
                } else {
                    null
                }
            ModelsMigrationOutcome.SkippedNothingToMigrate -> null
        }

    @Synchronized
    fun prepareForHeadlessSession(
        layout: AgentStorageLayout,
        rootfsDir: File,
        log: (String) -> Unit = {},
    ): HeadlessStorageReport {
        // 1. Migrate chats/UI prefs BEFORE creating an empty target tree so the atomic directory
        //    promotion path can run cleanly when agent-state does not exist yet.
        val stateOutcome = AgentStorageMigration.migrateStateOnce(layout, rootfsDir)
        ensureDirectory(layout.agentStateDir, "agent state directory")
        ensureDirectory(layout.chatsDir, "agent chats directory")

        // 2. Migrate any legacy in-rootfs models once (atomic O(1) rename) before binding, then
        //    ensure filesDir/models/agent exists and is locked read-only (0555/0444).
        val modelsOutcome = ensureModelsMigrated(layout, rootfsDir, log)
        ensureDirectory(layout.modelsDir, "agent models directory")
        AgentModelsLock.lockReadOnly(layout.modelsDir)

        return HeadlessStorageReport(
            layout = layout,
            stateMigration = stateOutcome,
            modelsMigration = modelsOutcome,
            modelsLockedReadOnly = AgentModelsLock.isReadOnly(layout.modelsDir),
        ).also { lastHeadlessStorageReport = it }
    }

    private fun ensureDirectory(
        dir: File,
        label: String,
    ) {
        val path = dir.toPath()
        check(!Files.isSymbolicLink(path)) { "$label must not be a symlink: ${dir.path}" }
        if (!Files.exists(path, NOFOLLOW_LINKS)) {
            check(dir.mkdirs() || Files.isDirectory(path, NOFOLLOW_LINKS)) {
                "Could not create $label: ${dir.path}"
            }
        }
        check(Files.isDirectory(path, NOFOLLOW_LINKS)) {
            "$label is not a directory: ${dir.path}"
        }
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
