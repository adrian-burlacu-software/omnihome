package com.phoshdroid.app.ai

import com.phoshdroid.app.storage.AgentStorageLayout
import com.phoshdroid.app.storage.AgentStorageMigration
import com.phoshdroid.app.storage.LegacyModelsReport
import java.io.File
import java.util.Locale

/** Result of resolving which catalogue model should be selected given what exists on disk. */
sealed class ModelSelectionResult {
    /** At least one catalogue model directory exists under [ModelSelection.resolveModelsDir]. */
    data class Selected(
        val model: ModelEntry,
        val installedPaths: Set<String>,
        /** True when a saved selection (`ai-model` or preference) pointed at a missing model. */
        val fellBackFromMissing: Boolean,
    ) : ModelSelectionResult()

    /** No catalogue model directory exists under [ModelSelection.resolveModelsDir]. */
    data class NoneInstalled(
        val message: String,
    ) : ModelSelectionResult()
}

/**
 * Pure model-availability and default-selection rules for the TensorFold picker.
 *
 * A device may only have a subset of the catalogue on disk (for example only Qwen3.5-9B).
 * Defaulting to the first *installed* entry avoids a broken first Start; when nothing is
 * installed, Start is disabled with a message naming `~/models` and the expected checkpoint sizes.
 */
object ModelSelection {
    /**
     * Relative to the guest rootfs (and the guest-visible path `/home/omarchy/models`);
     * `/etc/phoshdroid/ai/omdroid-ai.sh` looks here for models.
     */
    const val MODELS_RELATIVE_DIR = AgentStorageLayout.ROOTFS_MODELS_RELATIVE

    /**
     * Resolves the host models directory for [rootfsDir].
     *
     * When [rootfsDir] sits under the standard app prefix
     * (`<filesDir>/usr/var/lib/proot-distro/installed-rootfs/<distro>`), returns the externalized
     * app-private `filesDir/models/agent` directory only once it is authoritative — the one-time
     * migration has run or weights already live there ([AgentStorageLayout.modelsAreExternalized]).
     * Until then the user's weights are still in the guest's own `~/models`, so the listing must
     * resolve there; the same rule gates the headless read-only bind, so listing and engine can
     * never disagree about where the models are. Synthetic test rootfs directories outside that
     * hierarchy fall back to `<rootfsDir>/home/omarchy/models`.
     */
    fun resolveModelsDir(rootfsDir: File): File {
        val layout = AgentStorageLayout.fromRootfsDir(rootfsDir) ?: return File(rootfsDir, MODELS_RELATIVE_DIR)
        return if (layout.modelsAreExternalized()) layout.modelsDir else File(rootfsDir, MODELS_RELATIVE_DIR)
    }

    /**
     * Returns the set of catalogue [ModelEntry.path] values whose directory exists under
     * [resolveModelsDir]`(rootfsDir)`.
     */
    fun scanInstalledPaths(
        catalogue: ModelCatalogue,
        rootfsDir: File,
    ): Set<String> = scanModelsDir(catalogue, resolveModelsDir(rootfsDir))

    /**
     * Returns the set of catalogue [ModelEntry.path] values installed directly under [modelsDir].
     */
    fun scanModelsDir(
        catalogue: ModelCatalogue,
        modelsDir: File,
    ): Set<String> {
        if (!modelsDir.isDirectory) return emptySet()
        return catalogue.models
            .asSequence()
            .filter { ModelCatalogue.isValidModelDirName(it.path) }
            .filter { isInstalled(it, File(modelsDir, it.path)) }
            .map { it.path }
            .toSet()
    }

    /**
     * Scans only the legacy in-rootfs `<rootfsDir>/home/omarchy/models` path without migrating
     * anything, so callers can detect and report models left inside an older rootfs.
     */
    fun scanLegacyRootfsPaths(
        catalogue: ModelCatalogue,
        rootfsDir: File,
    ): Set<String> = scanModelsDir(catalogue, File(rootfsDir, MODELS_RELATIVE_DIR))

    /** Reports any legacy model entries still residing inside `<rootfsDir>/home/omarchy/models`. */
    fun inspectLegacyModels(rootfsDir: File): LegacyModelsReport =
        AgentStorageMigration.inspectLegacyModels(rootfsDir)

    /**
     * TensorFold: the model directory exists (the downloader renames it into place only once complete,
     * the rule this check has always had). llama.cpp: every catalogue file is also present at its exact
     * byte size, because a GGUF missing a shard cannot load, and an entry offered as runnable that cannot
     * run is worse than no entry. Sizes only: hashing 22 GB on every picker refresh is not an option, and
     * the downloader verified the sha256 before the rename.
     */
    fun isInstalled(
        entry: ModelEntry,
        modelDir: File,
    ): Boolean {
        if (!modelDir.isDirectory) return false
        if (entry.backend != InferenceBackend.LLAMACPP) return true
        val files = entry.download?.files ?: return false
        return files.all { spec ->
            val file = File(modelDir, spec.path)
            file.isFile && file.length() == spec.bytes
        }
    }

    /**
     * Resolves the active picker selection from [models] and [installedPaths].
     *
     * Priority:
     * 1. If no catalogue model is installed, return [ModelSelectionResult.NoneInstalled].
     * 2. If [savedPath] (from `ai-model`) matches an installed model, keep it.
     * 3. If [savedPath] is non-blank but missing on disk, fall back to the first installed model
     *    with [ModelSelectionResult.Selected.fellBackFromMissing] = `true`.
     * 4. Otherwise honour [savedId] if installed, else pick the first installed model.
     */
    fun resolveSelection(
        models: List<ModelEntry>,
        installedPaths: Set<String>,
        savedPath: String? = null,
        savedId: String? = null,
    ): ModelSelectionResult {
        val installed = models.filter { it.path in installedPaths }
        if (installed.isEmpty()) {
            return ModelSelectionResult.NoneInstalled(
                message = noModelsInstalledMessage(models),
            )
        }

        val cleanSavedPath = savedPath?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanSavedPath != null) {
            val matchedByPath = installed.firstOrNull { it.path == cleanSavedPath }
            if (matchedByPath != null) {
                return ModelSelectionResult.Selected(
                    model = matchedByPath,
                    installedPaths = installedPaths,
                    fellBackFromMissing = false,
                )
            }
            return ModelSelectionResult.Selected(
                model = installed.first(),
                installedPaths = installedPaths,
                fellBackFromMissing = true,
            )
        }

        val cleanSavedId = savedId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanSavedId != null) {
            val matchedById = installed.firstOrNull { it.id == cleanSavedId }
            if (matchedById != null) {
                return ModelSelectionResult.Selected(
                    model = matchedById,
                    installedPaths = installedPaths,
                    fellBackFromMissing = false,
                )
            }
            return ModelSelectionResult.Selected(
                model = installed.first(),
                installedPaths = installedPaths,
                fellBackFromMissing = true,
            )
        }

        return ModelSelectionResult.Selected(
            model = installed.first(),
            installedPaths = installedPaths,
            fellBackFromMissing = false,
        )
    }

    /** Clear user-facing explanation shown when app model storage has none of the catalogue checkpoints. */
    fun noModelsInstalledMessage(models: List<ModelEntry>): String {
        if (models.isEmpty()) {
            return "No models installed in app model storage (mounted read-only at ~/models). Download a model before starting."
        }
        val expected =
            models.joinToString(" or ") { entry ->
                String.format(Locale.US, "~%.2f GiB for %s", entry.weightsGib, entry.name)
            }
        return "No models installed in app model storage (mounted read-only at ~/models). Download a model before starting (expect $expected)."
    }
}
