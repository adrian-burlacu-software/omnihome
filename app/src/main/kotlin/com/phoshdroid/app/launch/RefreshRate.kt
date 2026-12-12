package com.phoshdroid.app.launch

/**
 * Resolves the desktop compositor's target refresh rate in millihertz (Hyprland's unit).
 *
 * Historically `refresh_mhz` defaulted to 120000 (120 Hz), which forced Hyprland,
 * cage, Xlorie and proot's ptrace tracer to pace 120 commits/s even on 60 Hz panels,
 * 4–6 GB budget devices, and non-Adreno software-GPU sessions (llvmpipe).
 *
 * With `auto` (the default):
 * - An explicit numeric choice (`30000`, `60000`, `90000`, `120000`) always wins.
 * - `auto` snaps the target display's reported refresh rate to a standard tier
 *   (30 / 60 / 90 / 120 Hz; 60 Hz when unreadable).
 * - In software GPU mode or on low-memory (4–6 GB) devices, `auto` caps at 60 Hz
 *   so the fixed-rate nested frame loop does not waste CPU/battery pacing 120 Hz.
 * - On 8 GB+ Adreno devices with a 120 Hz display, `auto` still resolves 120000.
 */
object RefreshRate {
    const val AUTO = "auto"
    const val MHZ_30 = 30_000
    const val MHZ_60 = 60_000
    const val MHZ_90 = 90_000
    const val MHZ_120 = 120_000

    const val MIN_EXPLICIT_MHZ = 30_000
    const val MAX_EXPLICIT_MHZ = 240_000
    const val LOW_SPEC_CAP_MHZ = MHZ_60

    fun normalise(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals(AUTO, ignoreCase = true)) return AUTO
        val parsed = trimmed.toIntOrNull() ?: return AUTO
        return if (parsed in MIN_EXPLICIT_MHZ..MAX_EXPLICIT_MHZ) parsed.toString() else AUTO
    }

    fun snapPanelMhz(displayRefreshHz: Float): Int {
        if (!displayRefreshHz.isFinite() || displayRefreshHz <= 0f) return MHZ_60
        return when {
            displayRefreshHz <= 45f -> MHZ_30
            displayRefreshHz <= 75f -> MHZ_60
            displayRefreshHz <= 105f -> MHZ_90
            else -> MHZ_120
        }
    }

    fun resolve(
        stored: String?,
        displayRefreshHz: Float,
        gpu: GpuMode,
        lowMemory: Boolean = false,
    ): Int {
        val norm = normalise(stored)
        if (norm != AUTO) {
            return norm.toInt()
        }
        val panelMhz = snapPanelMhz(displayRefreshHz)
        return if (gpu == GpuMode.SOFTWARE || lowMemory) {
            minOf(panelMhz, LOW_SPEC_CAP_MHZ)
        } else {
            panelMhz
        }
    }
}
