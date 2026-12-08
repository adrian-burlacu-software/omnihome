package com.phoshdroid.app.storage

import java.io.File

/**
 * App-private external storage layout for the headless Omdroid Agent guest.
 *
 * Keeps large model weights and durable conversation state outside the guest rootfs so rootfs
 * clones, package migrations and factory resets never copy or wipe them:
 *
 * - `filesDir/models/agent` -> bound into the headless guest at `/home/omarchy/models` (locked RO)
 * - `filesDir/agent-state`  -> bound into the headless guest at `/home/omarchy/.local/share/tensorfold`
 *
 * Migration markers sit beside (not inside) the guest-bound directories so a guest shell can
 * neither see nor remove them, and locking `models/agent` read-only does not block marker writes.
 */
data class AgentStorageLayout(
    val filesDir: File,
) {
    /** App-private models root bound into headless sessions at [GUEST_MODELS_PATH]. */
    val modelsDir: File get() = File(filesDir, MODELS_DIR_RELATIVE)

    /** App-private chat + UI prefs root bound into headless sessions at [GUEST_AGENT_STATE_PATH]. */
    val agentStateDir: File get() = File(filesDir, AGENT_STATE_DIR_RELATIVE)

    /** Persisted chat JSON directory inside [agentStateDir] (mirrors `~/.local/share/tensorfold/chats`). */
    val chatsDir: File get() = File(agentStateDir, "chats")

    /** Persisted UI prefs JSON file inside [agentStateDir] (mirrors `~/.local/share/tensorfold/ui-prefs.json`). */
    val uiPrefsFile: File get() = File(agentStateDir, "ui-prefs.json")

    /** Marker written atomically once legacy in-rootfs models have been migrated into [modelsDir]. */
    val modelsMigrationMarker: File get() = File(filesDir, MODELS_MIGRATION_MARKER_RELATIVE)

    /** Marker written atomically once legacy in-rootfs chats/prefs have been migrated into [agentStateDir]. */
    val stateMigrationMarker: File get() = File(filesDir, STATE_MIGRATION_MARKER_RELATIVE)

    /** Staging directory used during crash-safe state migration before promotion into [agentStateDir]. */
    val stateMigrationStagingDir: File get() = File(filesDir, STATE_MIGRATION_STAGING_RELATIVE)

    /**
     * True when the external models tree is the authoritative one: either the one-time migration
     * has run (marker present) or weights already sit there. Before that, the guest's in-rootfs
     * `~/models` still holds the user's weights, so both the read-only bind and the installed-model
     * listing must resolve there instead — otherwise the app lists nothing and the engine sees an
     * empty directory.
     */
    fun modelsAreExternalized(): Boolean =
        modelsMigrationMarker.isFile ||
            (modelsDir.isDirectory && modelsDir.list()?.isNotEmpty() == true)

    /**
     * PRoot `-b` bind arguments added ONLY to headless agent sessions (never desktop or root broker).
     *
     * Note on read-only enforcement: Termux PRoot (`libproot.so` v5.1.107.102) only parses `-b host:guest`
     * (no `:ro` flag) and unrooted Android apps cannot call kernel `mount(MS_BIND | MS_RDONLY)`.
     * Read-only enforcement on [modelsDir] is applied via POSIX `0555`/`0444` DAC permissions
     * ([AgentModelsLock.lockReadOnly]), enforced by the Linux kernel for the unprivileged app UID.
     */
    fun headlessBindArgs(): List<String> {
        val args = mutableListOf<String>()
        if (modelsAreExternalized()) {
            args += listOf("-b", "${modelsDir.path}:$GUEST_MODELS_PATH")
        }
        args += listOf("-b", "${agentStateDir.path}:$GUEST_AGENT_STATE_PATH")
        return args
    }

    companion object {
        const val MODELS_DIR_RELATIVE = "models/agent"
        const val AGENT_STATE_DIR_RELATIVE = "agent-state"
        const val MODELS_MIGRATION_MARKER_RELATIVE = "models/.agent-models-migrated"
        const val STATE_MIGRATION_MARKER_RELATIVE = ".agent-state-migrated"
        const val STATE_MIGRATION_STAGING_RELATIVE = ".agent-state-migrating"

        const val GUEST_MODELS_PATH = "/home/omarchy/models"
        const val GUEST_AGENT_STATE_PATH = "/home/omarchy/.local/share/tensorfold"

        /** Relative paths inside a guest rootfs corresponding to the externalized agent mounts. */
        const val ROOTFS_MODELS_RELATIVE = "home/omarchy/models"
        const val ROOTFS_AGENT_STATE_RELATIVE = "home/omarchy/.local/share/tensorfold"

        /**
         * Derives `filesDir` from `prefixDir`.
         *
         * Production callers pass `prefixDir = "${context.filesDir}/usr"`, so the parent of `usr`
         * is `filesDir`. Synthetic test prefixes without a trailing `usr` segment (e.g. `/prefix`)
         * stay rooted under `prefixDir` so tests never escape to `/`.
         */
        fun filesDirFromPrefix(prefixDir: File): File =
            if (prefixDir.name == "usr" && prefixDir.parentFile != null) {
                prefixDir.parentFile!!
            } else {
                prefixDir
            }

        fun fromPrefixDir(prefixDir: File): AgentStorageLayout =
            AgentStorageLayout(filesDirFromPrefix(prefixDir))

        /**
         * Derives the app-private [AgentStorageLayout] from a standard installed rootfs path
         * (`<filesDir>/usr/var/lib/proot-distro/installed-rootfs/<distro>`).
         *
         * Returns `null` when [rootfsDir] does not sit under that prefix hierarchy (for example a
         * flat unit-test temp directory).
         */
        fun fromRootfsDir(rootfsDir: File): AgentStorageLayout? {
            val normalized = rootfsDir.toPath().toAbsolutePath().normalize().toFile()
            val installedRootfs = normalized.parentFile ?: return null
            val prootDistro = installedRootfs.parentFile ?: return null
            val lib = prootDistro.parentFile ?: return null
            val varDir = lib.parentFile ?: return null
            val usr = varDir.parentFile ?: return null
            val filesDir = usr.parentFile ?: return null
            if (installedRootfs.name != "installed-rootfs" ||
                prootDistro.name != "proot-distro" ||
                lib.name != "lib" ||
                varDir.name != "var" ||
                usr.name != "usr"
            ) {
                return null
            }
            return AgentStorageLayout(filesDir)
        }

        fun legacyModelsDir(rootfsDir: File): File = File(rootfsDir, ROOTFS_MODELS_RELATIVE)

        fun legacyAgentStateDir(rootfsDir: File): File = File(rootfsDir, ROOTFS_AGENT_STATE_RELATIVE)
    }
}
