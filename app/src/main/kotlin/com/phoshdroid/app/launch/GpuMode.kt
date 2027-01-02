package com.phoshdroid.app.launch

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Which GPU path the guest session uses (contract section 9).
 *
 * `KGSL` is the patched Mesa talking to an Adreno GPU through `/dev/kgsl-3d0`. `SOFTWARE` is the
 * same Mesa's llvmpipe rasteriser on the CPU: it needs no GPU node, so it boots on a Mali, Xclipse,
 * PowerVR or Tensor phone, slowly.
 */
enum class GpuMode(
    /** The value of `OMDROID_GPU` in the guest environment. */
    val value: String,
) {
    KGSL("kgsl"),
    SOFTWARE("software"),
}

/**
 * The host's GPU decision: a pure rule plus the one probe that feeds it.
 *
 * The stored preference is `auto` (the default), `kgsl` or `software`. `auto` follows the device:
 * KGSL when the Adreno node is usable, software otherwise. The two explicit choices are honoured
 * even when the probe disagrees, so a user can force KGSL on a device whose node the probe
 * misjudges, or force software on an Adreno phone to compare.
 */
object GpuModeRule {
    const val AUTO = "auto"
    const val KGSL = "kgsl"
    const val SOFTWARE = "software"

    /** The Adreno node the patched Mesa opens. */
    const val KGSL_DEVICE = "/dev/kgsl-3d0"

    /** `OMDROID_GPU_SOURCE` when the mode came from `auto`: the guest may fall back (contract section 9). */
    const val SOURCE_AUTO = "auto"

    /** `OMDROID_GPU_SOURCE` when the user chose the mode: the guest never overrides it. */
    const val SOURCE_SETTING = "setting"

    /** An unknown or missing stored value means `auto`. */
    fun normalise(preference: String?): String =
        when (preference?.trim()) {
            KGSL -> KGSL
            SOFTWARE -> SOFTWARE
            else -> AUTO
        }

    fun resolve(
        preference: String?,
        kgslUsable: Boolean,
    ): GpuMode =
        when (normalise(preference)) {
            KGSL -> GpuMode.KGSL
            SOFTWARE -> GpuMode.SOFTWARE
            else -> if (kgslUsable) GpuMode.KGSL else GpuMode.SOFTWARE
        }

    /**
     * IO thread only. A contained game skips Desktop's startup retry. Some
     * kernels allow access(2) but reject the driver's open(2), so check both
     * before selecting KGSL automatically. Never create or write a device.
     * This checks access only, not the driver's EGL or Vulkan capabilities.
     */
    internal fun resolveGame(preference: String?, device: File = File(KGSL_DEVICE)): GpuMode {
        if (normalise(preference) != AUTO) return resolve(preference, kgslUsable = false)
        return if (isKgslOpenable(device)) GpuMode.KGSL else GpuMode.SOFTWARE
    }

    /**
     * IO thread only. Stronger than [isKgslUsable]: verifies the kernel actually allows `open(2)`
     * for reading and writing on `/dev/kgsl-3d0` without creating or writing the device.
     */
    fun isKgslOpenable(device: File = File(KGSL_DEVICE)): Boolean {
        if (!isKgslUsable(device)) return false
        return try {
            FileChannel.open(device.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE).use { true }
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    /** `auto` or `setting`: who made the choice, so the guest knows whether it may change it. */
    fun source(preference: String?): String =
        if (normalise(preference) == AUTO) SOURCE_AUTO else SOURCE_SETTING

    /**
     * Whether the app can use the Adreno node: it exists and this process may read and write it.
     * `canRead`/`canWrite` go through `access(2)`, which the kernel also checks against SELinux,
     * so a device that hides the node from apps reads as unusable here.
     */
    fun isKgslUsable(device: File = File(KGSL_DEVICE)): Boolean =
        try {
            device.exists() && device.canRead() && device.canWrite()
        } catch (_: SecurityException) {
            false
        }
}
