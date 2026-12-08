package com.phoshdroid.app.launch

import java.io.File

/**
 * Which GPU path the guest session uses (contract section 9).
 *
 * Every hardware path is an open-source Mesa Vulkan driver that talks to the phone's *vendor
 * kernel driver* directly, from the glibc guest, through a device node the app may open:
 *
 * - [KGSL]: Adreno. Turnip (Vulkan) and freedreno (GL) on `/dev/kgsl-3d0`.
 * - [MALI]: Mali / Immortalis, arch v6..v14. The universal PanVK kbase ICD on `/dev/mali0`.
 * - [XCLIPSE]: Samsung Xclipse (RDNA). RADV on Samsung's `sgpu` (an amdgpu fork) through the DRM
 *   render node.
 * - [SOFTWARE]: llvmpipe on the CPU. It needs no GPU node, so it boots anywhere, slowly. It is
 *   only chosen when no hardware path fits the device, or after a hardware path failed to start.
 *
 * GL always comes from the one Mesa root the guest ships (`/opt/omarchy-android/mesa`): freedreno
 * on Adreno, Zink (GL on Vulkan) on Mali and Xclipse, llvmpipe in software. Mali and Xclipse only
 * add a Vulkan ICD from their own Mesa tree, loaded by the Vulkan loader through [icd]; no second
 * GL stack is ever loaded into a process.
 */
enum class GpuMode(
    /** The value of `OMDROID_GPU` in the guest environment. */
    val value: String,
    /** The guest path of the Vulkan ICD manifest this mode uses, or null for software. */
    val icd: String?,
) {
    KGSL("kgsl", "${GpuModeRule.MESA}/freedreno_icd.json"),
    MALI("mali", "${GpuModeRule.ICD_MALI}/panfrost_icd.json"),
    XCLIPSE("xclipse", "${GpuModeRule.ICD_XCLIPSE}/radeon_icd.json"),
    SOFTWARE("software", null),
    ;

    val hardware: Boolean get() = icd != null

    companion object {
        fun fromValue(value: String?): GpuMode? = entries.firstOrNull { it.value == value?.trim() }
    }
}

/**
 * The host's GPU decision: a pure rule plus the probes that feed it.
 *
 * The stored preference is `auto` (the default) or one of the [GpuMode] values. `auto` follows the
 * device through [GpuProfiles.select]. An explicit choice is honoured even when the probe
 * disagrees, so a user can force a driver on a device the detection misjudges, or force software
 * to compare.
 */
object GpuModeRule {
    const val AUTO = "auto"
    const val KGSL = "kgsl"
    const val MALI = "mali"
    const val XCLIPSE = "xclipse"
    const val SOFTWARE = "software"

    /** The one GL root: freedreno, Turnip, Zink and llvmpipe (lfdevs/mesa-for-android-container). */
    const val MESA = "/opt/omarchy-android/mesa"

    /**
     * The universal PanVK kbase ICD (zenithblue-oss/panvk-kbase-android). The per-vendor ICDs ship in
     * the APK's guest overlay (rootfs/overlay/etc/phoshdroid/vulkan/), which GuestOverlay writes into
     * every guest on cold start, so a driver update never needs a new guest image.
     */
    const val ICD_MALI = "/etc/phoshdroid/vulkan/panvk"

    /** RADV for Samsung sgpu (Miu-exe/mesa-for-android-container, branch xclipse). */
    const val ICD_XCLIPSE = "/etc/phoshdroid/vulkan/radv-xclipse"

    /** The Adreno node the freedreno/Turnip KGSL backend opens. */
    const val KGSL_DEVICE = "/dev/kgsl-3d0"

    /** The Arm kbase node PanVK's kbase backend opens. */
    const val MALI_DEVICE = "/dev/mali0"

    /** Stands for "a usable DRM render node" (Samsung's sgpu driver exposes one, usually this one). */
    const val DRI_RENDER_DEVICE = "/dev/dri/renderD128"

    /** `OMDROID_GPU_SOURCE` when the mode came from `auto`: the guest may fall back (contract section 9). */
    const val SOURCE_AUTO = "auto"

    /** `OMDROID_GPU_SOURCE` when the user chose the mode: the guest never overrides it. */
    const val SOURCE_SETTING = "setting"

    /** An unknown or missing stored value means `auto`. */
    fun normalise(preference: String?): String = GpuMode.fromValue(preference)?.value ?: AUTO

    /** The mode for [preference]; `auto` uses [detected], the device's own best path. */
    fun resolve(
        preference: String?,
        detected: GpuMode,
    ): GpuMode = GpuMode.fromValue(normalise(preference)) ?: detected

    /** Compatibility form for callers that only know about the Adreno node. */
    fun resolve(
        preference: String?,
        kgslUsable: Boolean,
    ): GpuMode = resolve(preference, if (kgslUsable) GpuMode.KGSL else GpuMode.SOFTWARE)

    /** `auto` or `setting`: who made the choice, so the guest knows whether it may change it. */
    fun source(preference: String?): String =
        if (normalise(preference) == AUTO) SOURCE_AUTO else SOURCE_SETTING

    /**
     * Whether this process can use a device node: it exists and may be read and written.
     * `canRead`/`canWrite` go through `access(2)`, which the kernel also checks against SELinux,
     * so a device that hides the node from apps reads as unusable here.
     */
    fun isNodeUsable(device: File): Boolean =
        try {
            device.exists() && device.canRead() && device.canWrite()
        } catch (_: SecurityException) {
            false
        }

    fun isKgslUsable(device: File = File(KGSL_DEVICE)): Boolean = isNodeUsable(device)
}
