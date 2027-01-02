package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeviceHardwareTest {
    private val arm64 = arrayOf("arm64-v8a")
    private val gb12 = 11_600_000_000L
    private val gb8 = 7_600_000_000L
    private val gb6 = 5_600_000_000L
    private val storage64 = 64_000_000_000L

    @Test
    fun `flagship 12 GB Adreno 4 KiB device classifies as recommended`() {
        val profile =
            DeviceHardware.classify(
                supported64BitAbis = arm64,
                sdkInt = 35,
                totalRamBytes = gb12,
                androidLowRam = false,
                freeStorageBytes = storage64,
                pageSizeBytes = 4096L,
                kgslOpenable = true,
                gpuPreference = "auto",
                vulkanProp = "adreno",
                eglProp = "adreno",
                socManufacturer = "QTI",
                socModel = "SM8750P",
                boardPlatform = "sun",
            )
        assertEquals(HardwareTier.RECOMMENDED, profile.tier)
        assertEquals(GpuVendor.ADRENO, profile.gpuVendor)
        assertEquals(GpuMode.KGSL, profile.resolvedGpu)
        assertTrue(profile.arm64Native)
        assertTrue(profile.pillars.desktop.contains("KGSL"))
        assertTrue(profile.pillars.localAi.contains("TensorFold Vulkan"))
        assertTrue(profile.pillars.localAi.contains("llama.cpp"))
    }

    @Test
    fun `high-end MediaTek Dimensity Mali flagship classifies as compatible with CPU AI`() {
        val profile =
            DeviceHardware.classify(
                supported64BitAbis = arm64,
                sdkInt = 35,
                totalRamBytes = gb12,
                androidLowRam = false,
                freeStorageBytes = storage64,
                pageSizeBytes = 4096L,
                kgslOpenable = false,
                gpuPreference = "auto",
                vulkanProp = "mali",
                eglProp = "mali",
                socManufacturer = "Mediatek",
                socModel = "MT6991",
                boardPlatform = "mt6991",
            )
        assertEquals(HardwareTier.COMPATIBLE, profile.tier)
        assertEquals(GpuVendor.MALI, profile.gpuVendor)
        assertEquals(GpuMode.SOFTWARE, profile.resolvedGpu)
        assertTrue(profile.pillars.desktop.contains("llvmpipe"))
        assertTrue(profile.pillars.localAi.contains("llama.cpp CPU"))
        assertTrue(profile.pillars.homeAndLinuxApps.contains("GLES 3"))
    }

    @Test
    fun `Samsung Exynos Xclipse and Pixel PowerVR GPUs are detected cleanly`() {
        val exynos =
            DeviceHardware.detectGpuVendor(
                vulkanProp = "xclipse",
                eglProp = "xclipse",
                socManufacturer = "Samsung",
                socModel = "s5e9945",
                boardPlatform = "s5e9945",
                kgslPresent = false,
            )
        val powerVr =
            DeviceHardware.detectGpuVendor(
                vulkanProp = "powervr",
                eglProp = "powervr",
                socManufacturer = "Google",
                socModel = "Tensor G5",
                boardPlatform = "laguna",
                kgslPresent = false,
            )
        assertEquals(GpuVendor.XCLIPSE, exynos)
        assertEquals(GpuVendor.POWERVR, powerVr)
    }

    @Test
    fun `16 KiB page Adreno flagship stays compatible and notes 16 KiB pager limit`() {
        val profile =
            DeviceHardware.classify(
                supported64BitAbis = arm64,
                sdkInt = 36,
                totalRamBytes = gb12,
                androidLowRam = false,
                freeStorageBytes = storage64,
                pageSizeBytes = 16_384L,
                kgslOpenable = true,
                gpuPreference = "auto",
                vulkanProp = "adreno",
            )
        assertEquals(HardwareTier.COMPATIBLE, profile.tier)
        assertTrue(profile.recommendation.contains("16 KiB"))
        assertTrue(profile.pillars.localAi.contains("TensorFold Vulkan"))
        assertTrue(profile.pillars.localAi.contains("4 KiB"))
    }

    @Test
    fun `8 GB Adreno device is compatible while recommending 12 GB for heavy workloads`() {
        val profile =
            DeviceHardware.classify(
                supported64BitAbis = arm64,
                sdkInt = 34,
                totalRamBytes = gb8,
                androidLowRam = false,
                freeStorageBytes = storage64,
                pageSizeBytes = 4096L,
                kgslOpenable = true,
                gpuPreference = "auto",
            )
        assertEquals(HardwareTier.COMPATIBLE, profile.tier)
        assertTrue(profile.recommendation.contains("12 GB+"))
    }

    @Test
    fun `low-RAM or 6 GB or non-ARM64 devices are marked below recommended`() {
        val sixGb =
            DeviceHardware.classify(
                supported64BitAbis = arm64,
                sdkInt = 34,
                totalRamBytes = gb6,
                androidLowRam = false,
                freeStorageBytes = storage64,
                pageSizeBytes = 4096L,
                kgslOpenable = true,
                gpuPreference = "auto",
            )
        val x86 =
            DeviceHardware.classify(
                supported64BitAbis = arrayOf("x86_64", "arm64-v8a"),
                sdkInt = 35,
                totalRamBytes = gb12,
                androidLowRam = false,
                freeStorageBytes = storage64,
                pageSizeBytes = 4096L,
                kgslOpenable = false,
                gpuPreference = "auto",
            )
        assertEquals(HardwareTier.BELOW_RECOMMENDED, sixGb.tier)
        assertTrue(sixGb.recommendation.contains("higher-end Android devices"))
        assertEquals(HardwareTier.BELOW_RECOMMENDED, x86.tier)
        assertFalse(x86.arm64Native)
    }
}
