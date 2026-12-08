package com.phoshdroid.app.storage

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Snapshot returned by [AgentStorage.prepareForHeadlessSession]. */
data class HeadlessStorageReport(
    val layout: AgentStorageLayout,
    val stateMigration: StateMigrationOutcome,
    val modelsMigrationPlan: ModelsMigrationPlan,
    val modelsLockedReadOnly: Boolean,
)

/**
 * Coordinates externalized app-private storage before launching a headless Omdroid Agent session.
 *
 * Guarantees:
 * 1. `filesDir/models/agent` and `filesDir/agent-state` exist so PRoot bind mounts never fail on
 *    missing host directories.
 * 2. Legacy in-rootfs chats and UI prefs are migrated once (with a durable marker) when the target
 *    is empty and the source exists.
 * 3. Legacy in-rootfs models are inspected and reported — never silently moved — because moving
 *    gigabytes must be an explicit, visible one-time migration ([AgentStorageMigration.migrateModelsOnce]).
 * 4. `filesDir/models/agent` is locked read-only (`0555`/`0444`) before the guest starts.
 */
object AgentStorage {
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

        // 2. Ensure models directory exists, report any legacy in-rootfs models WITHOUT moving them,
        //    and lock filesDir/models/agent read-only so the guest cannot modify or delete weights.
        ensureDirectory(layout.modelsDir, "agent models directory")
        val modelsPlan = AgentStorageMigration.planModelsMigration(layout, rootfsDir)
        when (modelsPlan) {
            is ModelsMigrationPlan.ReadyToMigrate ->
                log("agent-storage: ${modelsPlan.legacyReport.summary()}; run explicit one-time migration")
            is ModelsMigrationPlan.TargetNotEmpty ->
                log(
                    "agent-storage: ${modelsPlan.legacyReport.summary()}; " +
                        "target ${layout.modelsDir.path} already contains ${modelsPlan.existingEntries.joinToString(", ")}",
                )
            is ModelsMigrationPlan.AlreadyMigrated ->
                if (modelsPlan.legacyReport.hasModels) {
                    log("agent-storage: migration marker present; legacy rootfs still has ${modelsPlan.legacyReport.summary()}")
                }
            ModelsMigrationPlan.NothingToMigrate -> Unit
        }
        AgentModelsLock.lockReadOnly(layout.modelsDir)

        return HeadlessStorageReport(
            layout = layout,
            stateMigration = stateOutcome,
            modelsMigrationPlan = modelsPlan,
            modelsLockedReadOnly = AgentModelsLock.isReadOnly(layout.modelsDir),
        )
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
}
