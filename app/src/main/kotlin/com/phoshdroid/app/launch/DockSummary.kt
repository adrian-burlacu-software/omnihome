package com.phoshdroid.app.launch

/**
 * Pure human-readable status lines for the Home "Dock & DeX" settings section.
 */
object DockSummary {
    fun displayLine(status: DockStatus): String {
        val dex = if (status.deskMode) " · DeX" else ""
        val builtinSize = status.builtin?.let { " (${it.width}×${it.height})" } ?: ""
        val external = status.display
        return when {
            status.launchDisplayId != null && external != null ->
                "Display: External #${external.id} (${external.width}×${external.height})$dex"
            status.docked && external != null ->
                if (external.isPrivate) {
                    "Display: Private external #${external.id} — stays on built-in$builtinSize"
                } else {
                    "Display: Mirroring #${external.id} — stays on built-in$builtinSize"
                }
            else ->
                "Display: Built-in screen$builtinSize$dex"
        }
    }

    fun inputLine(status: DockStatus): String =
        when {
            status.keyboard && status.mouse -> "Input: Physical keyboard & pointer"
            status.keyboard -> "Input: Physical keyboard"
            status.mouse -> "Input: Pointer"
            else -> "Input: Touch only"
        }
}
