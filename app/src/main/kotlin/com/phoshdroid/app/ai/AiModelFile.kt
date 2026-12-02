package com.phoshdroid.app.ai

import java.io.File

/**
 * The guest-side model selection file, `<rootfs>/home/omarchy/.config/omdroid/ai-model`, written
 * before a headless TensorFold session starts and read by `/etc/phoshdroid/ai/omdroid-ai.sh`.
 *
 * Lives beside the host-owned `ui` and `ui-scale` files under `/home/omarchy/.config/omdroid/`
 * and uses the same atomic temp-file + rename write pattern as `UiModeFile` and `UiScaleFile`.
 */
class AiModelFile(
    private val rootfsDir: File,
) {
    /** Reads the currently configured model directory name, or null if absent/blank/unreadable. */
    fun read(): String? =
        try {
            val file = File(rootfsDir, PATH)
            if (!file.isFile) {
                null
            } else {
                file.useLines { lines ->
                    lines.map { it.trim() }.firstOrNull { it.isNotEmpty() }
                }
            }
        } catch (_: Exception) {
            null
        }

    /** Writes [modelDirName] (one line, trailing newline) atomically into the guest config dir. */
    fun write(modelDirName: String) {
        val clean = modelDirName.trim()
        require(ModelCatalogue.isValidModelDirName(clean)) {
            "Invalid model directory name: '$modelDirName'"
        }
        val file = File(rootfsDir, PATH)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText("$clean\n")
        if (!tmp.renameTo(file)) {
            file.writeText("$clean\n")
            tmp.delete()
        }
    }

    companion object {
        /** Relative to the guest rootfs; `/etc/phoshdroid/ai/omdroid-ai.sh` reads this path. */
        const val PATH = "home/omarchy/.config/omdroid/ai-model"
    }
}
