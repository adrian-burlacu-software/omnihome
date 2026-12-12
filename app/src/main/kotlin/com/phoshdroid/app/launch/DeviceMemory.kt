package com.phoshdroid.app.launch

import android.app.ActivityManager
import android.content.Context

/**
 * Device memory tier for low-spec desktop tuning.
 *
 * Linux reports total RAM after modem/DSP carveouts:
 * - 4 GB phones typically report ~3.5–4.1 GB ([tightMemory] + [lowMemory])
 * - 6 GB phones typically report ~5.2–6.1 GB ([lowMemory])
 * - 8 GB+ devices report ~7.2 GB+ (neither flag)
 */
data class DeviceMemoryTier(
    val totalBytes: Long,
    val androidLowRam: Boolean,
    val lowMemory: Boolean,
    val tightMemory: Boolean,
)

/**
 * Classifies the host's RAM budget so 4–6 GB devices get lighter defaults
 * (60 Hz refresh cap, leaner shader/browser caches, lazy root broker) and
 * <= 4 GB devices also get automatic half-resolution scaling, while 8 GB+
 * flagship devices keep their unchanged defaults.
 */
object DeviceMemory {
    /** Upper bound for 4 GB class devices (accounts for firmware carveouts). */
    const val TIGHT_MEMORY_MAX_BYTES = 4_500_000_000L

    /** Upper bound for 6 GB class devices (below 8 GB devices' ~7.2+ GB reported total). */
    const val LOW_MEMORY_MAX_BYTES = 6_500_000_000L

    fun classify(
        totalBytes: Long,
        androidLowRam: Boolean,
    ): DeviceMemoryTier {
        if (totalBytes <= 0L) {
            return DeviceMemoryTier(
                totalBytes = totalBytes,
                androidLowRam = androidLowRam,
                lowMemory = androidLowRam,
                tightMemory = androidLowRam,
            )
        }
        val tight = androidLowRam || totalBytes <= TIGHT_MEMORY_MAX_BYTES
        val low = tight || totalBytes <= LOW_MEMORY_MAX_BYTES
        return DeviceMemoryTier(
            totalBytes = totalBytes,
            androidLowRam = androidLowRam,
            lowMemory = low,
            tightMemory = tight,
        )
    }

    fun read(context: Context): DeviceMemoryTier =
        try {
            val am = context.getSystemService(ActivityManager::class.java)
            if (am == null) {
                classify(0L, false)
            } else {
                val info = ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                classify(info.totalMem, am.isLowRamDevice)
            }
        } catch (_: Exception) {
            classify(0L, false)
        }
}
