package com.phoshdroid.app.launch

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import com.phoshdroid.app.settings.PhoshdroidPreferences
import java.io.File
import java.util.Locale

/** Broad GPU family detected from Android build/system properties and the Adreno KGSL node. */
enum class GpuVendor(val label: String) {
    ADRENO("Qualcomm Adreno"),
    MALI("ARM Mali / Immortalis"),
    XCLIPSE("Samsung Xclipse"),
    POWERVR("Imagination PowerVR"),
    UNKNOWN("Generic / Unknown GPU"),
}

/**
 * Overall hardware recommendation tier for Omdroid.
 *
 * Omdroid runs a full Arch Linux ARM userland, nested Wayland/X11 desktop, Steam + Box64/FEX/Proton,
 * and on-device LLMs inside an unrooted Android app. It is built and recommended for higher-end
 * ARM64 flagship phones and tablets.
 */
enum class HardwareTier(val title: String) {
    RECOMMENDED("Recommended · High-end flagship"),
    COMPATIBLE("Compatible · Partial acceleration or 8 GB tier"),
    BELOW_RECOMMENDED("Below recommended · Higher-end device recommended"),
}

/** Per-pillar hardware summary for settings diagnostics and user guidance. */
data class PillarCapabilities(
    val homeAndLinuxApps: String,
    val desktop: String,
    val steamGames: String,
    val localAi: String,
)

/** Snapshot of this device's hardware capabilities as Omdroid sees them. */
data class HardwareProfile(
    val primaryAbi: String,
    val arm64Native: Boolean,
    val sdkInt: Int,
    val totalRamBytes: Long,
    val androidLowRam: Boolean,
    val freeStorageBytes: Long,
    val pageSizeBytes: Long,
    val gpuVendor: GpuVendor,
    val kgslOpenable: Boolean,
    val resolvedGpu: GpuMode,
    val socSummary: String,
    val tier: HardwareTier,
    val recommendation: String,
    val pillars: PillarCapabilities,
) {
    val totalRamGib: Double
        get() = totalRamBytes.coerceAtLeast(0L).toDouble() / GIB_BYTES

    val freeStorageGib: Double
        get() = freeStorageBytes.coerceAtLeast(0L).toDouble() / GIB_BYTES

    val pageSizeKib: Long
        get() = if (pageSizeBytes > 0L) pageSizeBytes / 1024L else 0L

    fun summaryLine(): String {
        val ramText = if (totalRamBytes > 0L) String.format(Locale.US, "%.1f GiB RAM", totalRamGib) else "RAM unknown"
        val gpuText =
            if (resolvedGpu == GpuMode.KGSL) {
                "${gpuVendor.label} (KGSL)"
            } else {
                "${gpuVendor.label} (software)"
            }
        val pageText = if (pageSizeKib > 0L) "${pageSizeKib} KiB pages" else "page size unknown"
        return "$ramText · $gpuText · $pageText"
    }

    companion object {
        const val GIB_BYTES: Long = 1024L * 1024L * 1024L
    }
}

/**
 * Pure hardware classifier and Android probe for Omdroid's compatibility matrix.
 *
 * Classifies ARM64 devices across Snapdragon (Adreno KGSL), MediaTek Dimensity (Mali / Immortalis),
 * Samsung Exynos (Xclipse), and Google Pixel Tensor (Mali / PowerVR), plus 4 KiB vs 16 KiB kernels
 * and RAM tiers, while clearly positioning Omdroid for higher-end Android devices (12 GB+ RAM
 * flagship recommended; 8 GB class minimum for serious workloads).
 */
object DeviceHardware {
    /** 12 GB class phones/tablets typically report ~10.8–11.8 GB after firmware/modem carveouts. */
    const val RECOMMENDED_RAM_MIN_BYTES: Long = 10_200_000_000L

    /** 8 GB class devices typically report ~7.1–7.8 GB after carveouts. */
    const val CAPABLE_RAM_MIN_BYTES: Long = 7_000_000_000L

    const val PAGE_SIZE_4K: Long = 4096L

    fun detectGpuVendor(
        vulkanProp: String?,
        eglProp: String?,
        socManufacturer: String?,
        socModel: String?,
        boardPlatform: String?,
        kgslPresent: Boolean,
    ): GpuVendor {
        val graphics = listOfNotNull(vulkanProp, eglProp).joinToString(" ").lowercase(Locale.US)
        val platform = listOfNotNull(socManufacturer, socModel, boardPlatform).joinToString(" ").lowercase(Locale.US)
        val combined = "$graphics $platform"

        return when {
            kgslPresent || "adreno" in graphics || "qcom" in graphics -> GpuVendor.ADRENO
            "xclipse" in combined || "exynos" in platform || "s5e" in platform -> GpuVendor.XCLIPSE
            "powervr" in combined || "pvr" in graphics || "img" in graphics -> GpuVendor.POWERVR
            "mali" in combined || "immortalis" in combined || "mediatek" in platform ||
                "dimensity" in platform || "mt6" in platform || "tensor" in platform ||
                "gs101" in platform || "gs201" in platform || "zuma" in platform -> GpuVendor.MALI
            "qti" in platform || "qualcomm" in platform || "sm8" in platform || "sm7" in platform -> GpuVendor.ADRENO
            else -> GpuVendor.UNKNOWN
        }
    }

    fun classify(
        supported64BitAbis: Array<String>,
        sdkInt: Int,
        totalRamBytes: Long,
        androidLowRam: Boolean,
        freeStorageBytes: Long,
        pageSizeBytes: Long,
        kgslOpenable: Boolean,
        gpuPreference: String?,
        vulkanProp: String? = null,
        eglProp: String? = null,
        socManufacturer: String? = null,
        socModel: String? = null,
        boardPlatform: String? = null,
    ): HardwareProfile {
        val primaryAbi = supported64BitAbis.firstOrNull().orEmpty()
        val arm64Native = primaryAbi == "arm64-v8a"
        val vendor = detectGpuVendor(vulkanProp, eglProp, socManufacturer, socModel, boardPlatform, kgslOpenable)
        val resolvedGpu = GpuModeRule.resolve(gpuPreference, kgslOpenable)
        val memory = DeviceMemory.classify(totalRamBytes, androidLowRam)

        val highEndRam = !memory.lowMemory && totalRamBytes >= RECOMMENDED_RAM_MIN_BYTES
        val capableRam = !memory.lowMemory && totalRamBytes >= CAPABLE_RAM_MIN_BYTES
        val fourKPages = pageSizeBytes == PAGE_SIZE_4K

        val tier =
            when {
                !arm64Native || androidLowRam || !capableRam -> HardwareTier.BELOW_RECOMMENDED
                highEndRam && kgslOpenable && fourKPages -> HardwareTier.RECOMMENDED
                else -> HardwareTier.COMPATIBLE
            }

        val recommendation =
            when {
                !arm64Native ->
                    "Omdroid requires a native 64-bit ARM64 Android device. x86/32-bit devices are not supported."
                tier == HardwareTier.BELOW_RECOMMENDED ->
                    "Omdroid is recommended only for higher-end Android devices (12 GB+ RAM flagship recommended; " +
                        "8 GB minimum). Automatic low-memory tuning is enabled, but heavy desktop apps, Steam games, " +
                        "and large AI models may run slowly or hit Android's memory killer."
                tier == HardwareTier.RECOMMENDED ->
                    "High-end ARM64 flagship with Adreno GPU acceleration and 4 KiB pages. Full support across " +
                        "Home, standalone Linux apps, Omarchy Desktop, Steam games, and local AI."
                !kgslOpenable && !fourKPages ->
                    "High-end non-Adreno device on ${pageSizeBytes / 1024L} KiB pages. Home, standalone Linux apps " +
                        "(host GLES), Terminal, and software Desktop work cleanly; Adreno Vulkan gaming and the " +
                        "4 KiB llama.cpp MoE pager are unavailable."
                !kgslOpenable ->
                    "High-end non-Adreno device (${vendor.label}). Home, standalone Linux apps (host GLES), " +
                        "Terminal, software Desktop, and CPU llama.cpp Agent work; Adreno KGSL GPU acceleration " +
                        "is unavailable so 3D Steam games fall back to software WineD3D."
                !fourKPages ->
                    "High-end Adreno device on ${pageSizeBytes / 1024L} KiB pages. All native libraries are " +
                        "16 KiB aligned: Home, Linux apps, Desktop, Steam, Native game runtime, and TensorFold " +
                        "Vulkan AI work; only the 4 KiB llama.cpp MoE pager is hidden."
                else ->
                    "Capable 8 GB class Adreno device. Accelerated Desktop, Linux apps, and lighter Steam/AI " +
                        "workloads work; 12 GB+ RAM flagships are recommended for AAA Steam titles and 35B AI."
            }

        val homeAndLinux =
            if (arm64Native) {
                "Full support · Android GLES 3 Wayland windows on all GPUs"
            } else {
                "Unsupported CPU ABI (${primaryAbi.ifEmpty { "32-bit" }})"
            }

        val desktop =
            when {
                !arm64Native -> "Unsupported CPU ABI"
                resolvedGpu == GpuMode.KGSL -> "GPU-accelerated (Adreno KGSL)"
                else -> "Software compatibility mode (llvmpipe, auto half-res)"
            }

        val steamGames =
            when {
                !arm64Native -> "Unsupported CPU ABI"
                resolvedGpu == GpuMode.KGSL && highEndRam ->
                    "Accelerated (DXVK/VKD3D + Native runtime + Apex SR 2)"
                resolvedGpu == GpuMode.KGSL ->
                    "Accelerated (DXVK/VKD3D; 12 GB+ RAM recommended for AAA titles)"
                else ->
                    "Compatibility mode (WineD3D software · best for 2D/indie titles)"
            }

        val localAi =
            when {
                !arm64Native -> "Unsupported CPU ABI"
                resolvedGpu == GpuMode.KGSL && fourKPages ->
                    "Full support (TensorFold Vulkan + llama.cpp CPU MoE)"
                resolvedGpu == GpuMode.KGSL ->
                    "TensorFold Vulkan supported (llama.cpp pager needs 4 KiB pages)"
                fourKPages ->
                    "llama.cpp CPU supported (TensorFold Vulkan needs Adreno KGSL)"
                else ->
                    "Unavailable on non-Adreno + ${if (pageSizeBytes > 0L) "${pageSizeBytes / 1024L} KiB" else "non-4 KiB"} pages"
            }

        val socSummary =
            listOfNotNull(
                socManufacturer?.trim()?.takeIf { it.isNotEmpty() },
                socModel?.trim()?.takeIf { it.isNotEmpty() },
            ).joinToString(" ").ifEmpty {
                boardPlatform?.trim()?.takeIf { it.isNotEmpty() } ?: Build.HARDWARE.orEmpty()
            }

        return HardwareProfile(
            primaryAbi = primaryAbi,
            arm64Native = arm64Native,
            sdkInt = sdkInt,
            totalRamBytes = totalRamBytes,
            androidLowRam = androidLowRam,
            freeStorageBytes = freeStorageBytes,
            pageSizeBytes = pageSizeBytes,
            gpuVendor = vendor,
            kgslOpenable = kgslOpenable,
            resolvedGpu = resolvedGpu,
            socSummary = socSummary,
            tier = tier,
            recommendation = recommendation,
            pillars = PillarCapabilities(homeAndLinux, desktop, steamGames, localAi),
        )
    }

    /** Reads live device hardware state. Prefer calling from a background thread when probing storage/KGSL. */
    fun read(context: Context): HardwareProfile {
        val am = runCatching { context.getSystemService(ActivityManager::class.java) }.getOrNull()
        val memInfo = ActivityManager.MemoryInfo()
        val totalRam =
            if (am != null) {
                runCatching { am.getMemoryInfo(memInfo); memInfo.totalMem }.getOrDefault(0L)
            } else {
                0L
            }
        val lowRam = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
        val freeStorage =
            runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(0L)
        val pageSize =
            runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(-1L)
        val kgslOpenable = GpuModeRule.isKgslOpenable()
        val gpuPref =
            runCatching { PhoshdroidPreferences(context).gpuMode }.getOrNull()

        return classify(
            supported64BitAbis = Build.SUPPORTED_64_BIT_ABIS,
            sdkInt = Build.VERSION.SDK_INT,
            totalRamBytes = totalRam,
            androidLowRam = lowRam,
            freeStorageBytes = freeStorage,
            pageSizeBytes = pageSize,
            kgslOpenable = kgslOpenable,
            gpuPreference = gpuPref,
            socManufacturer = Build.SOC_MANUFACTURER.takeIf { it.isNotBlank() && it != Build.UNKNOWN },
            socModel = Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN },
            boardPlatform = listOf(Build.HARDWARE, Build.BOARD)
                .filter { it.isNotBlank() && it != Build.UNKNOWN }
                .joinToString(" ")
                .takeIf { it.isNotEmpty() },
        )
    }
}
