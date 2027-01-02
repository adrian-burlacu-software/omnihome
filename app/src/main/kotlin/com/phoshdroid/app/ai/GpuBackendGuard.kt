package com.phoshdroid.app.ai

import com.phoshdroid.app.launch.GpuMode

/** Whether an AI inference backend may start with the device's resolved GPU path. */
sealed class GpuBackendDecision {
    data object Allowed : GpuBackendDecision()

    data class Refused(
        val message: String,
    ) : GpuBackendDecision()
}

/**
 * Hardware GPU guard for headless Agent inference backends.
 *
 * - [InferenceBackend.TENSORFOLD] (`vulkan_tf`) runs Vulkan compute through Omdroid's bundled
 *   Adreno freedreno/turnip ICD (`/opt/omarchy-android/mesa/freedreno_icd.json`). When the host
 *   resolves [GpuMode.SOFTWARE] (e.g., MediaTek Dimensity Mali/Immortalis, Samsung Exynos Xclipse,
 *   Google Pixel Tensor Mali/PowerVR, or an explicit software setting), `omdroid-ai.sh` unsets
 *   `VK_ICD_FILENAMES`, so `vulkan_tf` cannot initialize a Vulkan device.
 * - [InferenceBackend.LLAMACPP] (`llama-server`) executes on ARM64 CPU (NEON/dotprod/i8mm) and
 *   needs no GPU ICD, so it runs across all 4 KiB-page ARM64 flagships regardless of GPU vendor.
 */
object GpuBackendGuard {
    fun decide(
        backend: InferenceBackend,
        resolvedGpu: GpuMode,
        modelName: String? = null,
    ): GpuBackendDecision {
        if (backend == InferenceBackend.LLAMACPP) return GpuBackendDecision.Allowed
        if (resolvedGpu == GpuMode.KGSL) return GpuBackendDecision.Allowed
        val subject = modelName?.takeIf { it.isNotBlank() } ?: "This model"
        return GpuBackendDecision.Refused(
            "$subject cannot run on this device: the TensorFold Vulkan backend requires a Qualcomm " +
                "Adreno GPU with usable KGSL acceleration. llama.cpp CPU models do not require Adreno " +
                "and remain available on 4 KiB-page ARM64 flagships.",
        )
    }

    /** Entries whose backend can run under both [resolvedGpu] and [pageSizeBytes]. */
    fun runnableModels(
        models: List<ModelEntry>,
        resolvedGpu: GpuMode,
    ): List<ModelEntry> = models.filter { decide(it.backend, resolvedGpu) == GpuBackendDecision.Allowed }
}
