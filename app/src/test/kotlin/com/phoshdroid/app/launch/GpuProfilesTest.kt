package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class GpuProfilesTest {
    private val allNodes = setOf(GpuModeRule.KGSL_DEVICE, GpuModeRule.MALI_DEVICE, GpuModeRule.DRI_RENDER_DEVICE)
    private val allDrivers = setOf(GpuMode.KGSL, GpuMode.MALI, GpuMode.XCLIPSE)

    private fun select(
        renderer: String?,
        maker: String? = null,
        soc: String? = null,
        nodes: Set<String> = allNodes,
        installed: Set<GpuMode> = allDrivers,
    ) = GpuProfiles.select(GpuProbe(renderer, maker, soc, nodes, installed))

    @Test
    fun `the renderer picks the driver`() {
        val table =
            listOf(
                "Adreno (TM) 740" to "kgsl",
                "Adreno (TM) 830" to "kgsl",
                "Adreno (TM) 619" to "kgsl",
                "Mali-G68 MC4" to "mali",
                "Mali-G710 MC10" to "mali",
                "Immortalis-G720 MC12" to "mali",
                "Mali-G57 MC2" to "mali",
                "Mali-G52 MC2" to "mali",
                "Mali-T880" to "software",
                "Samsung Xclipse 920" to "xclipse",
                "Samsung Xclipse 530" to "xclipse",
                "PowerVR B-Series BXM-8-256" to "software",
                "Something New 9000" to "software",
            )
        for ((renderer, expected) in table) assertEquals(expected, select(renderer).mode.value, renderer)
    }

    @Test
    fun `Galaxy A55 (Exynos 1480) gets the Xclipse driver, flagged experimental`() {
        val s = select("Samsung Xclipse 530", "Samsung", "s5e8845")
        assertEquals(GpuMode.XCLIPSE, s.mode)
        assertEquals("Xclipse 530", s.identity.model)
        assertTrue(s.experimental)
    }

    @Test
    fun `the Xclipse 920 is the validated part`() {
        val s = select("Samsung Xclipse 920", "Samsung", "s5e9925")
        assertEquals(GpuMode.XCLIPSE, s.mode)
        assertFalse(s.experimental)
    }

    @Test
    fun `without a renderer the SoC id still identifies the GPU`() {
        assertEquals("Xclipse 530", select(null, "Samsung", "s5e8845").identity.model)
        assertEquals(GpuMode.XCLIPSE, select(null, "Samsung", "s5e9945").mode)
        assertEquals(GpuMode.KGSL, select(null, "QTI", "SM8650").mode)
        assertEquals(GpuMode.MALI, select(null, "Samsung", "s5e8825").mode) // Exynos 1280
        assertEquals(GpuMode.MALI, select(null, "Google", "zuma").mode) // Tensor G3
        assertEquals(GpuMode.SOFTWARE, select(null, "Google", "laguna").mode) // Tensor G5, PowerVR
        assertEquals(GpuMode.SOFTWARE, select(null, "Mediatek", "MT6789").mode)
    }

    @Test
    fun `software is used only when no hardware path fits`() {
        assertEquals(GpuMode.SOFTWARE, select("Mali-G68", nodes = emptySet()).mode)
        assertEquals(GpuMode.SOFTWARE, select("Samsung Xclipse 530", installed = setOf(GpuMode.KGSL)).mode)
        assertTrue(select("Samsung Xclipse 530", installed = setOf(GpuMode.KGSL)).reason.contains("no xclipse driver installed"))
        assertEquals(GpuMode.SOFTWARE, select("Adreno (TM) 740", nodes = setOf(GpuModeRule.MALI_DEVICE)).mode)
    }

    @Test
    fun `Mali architectures follow PanVK numbering`() {
        assertEquals(7, GpuProfiles.maliArch("G", 52))
        assertEquals(9, GpuProfiles.maliArch("G", 78))
        assertEquals(10, GpuProfiles.maliArch("G", 710))
        assertEquals(12, GpuProfiles.maliArch("G", 720))
        assertEquals(13, GpuProfiles.maliArch("G", 925))
        assertEquals(5, GpuProfiles.maliArch("T", 880))
    }

    @Test
    fun `a user choice wins over detection, auto follows it`() {
        assertEquals(GpuMode.MALI, GpuModeRule.resolve("auto", GpuMode.MALI))
        assertEquals(GpuMode.SOFTWARE, GpuModeRule.resolve("software", GpuMode.XCLIPSE))
        assertEquals(GpuMode.XCLIPSE, GpuModeRule.resolve("xclipse", GpuMode.SOFTWARE))
        assertEquals(GpuModeRule.SOURCE_SETTING, GpuModeRule.source("mali"))
    }

    @TempDir
    lateinit var dir: File

    @Test
    fun `installed drivers are read from the guest's Vulkan ICD manifests`() {
        File(dir, "opt/omarchy-android/mesa").mkdirs()
        File(dir, "opt/omarchy-android/mesa/freedreno_icd.json").writeText("{}")
        File(dir, "etc/phoshdroid/vulkan/panvk").mkdirs()
        File(dir, "etc/phoshdroid/vulkan/panvk/panfrost_icd.json").writeText("{}")
        assertEquals(setOf(GpuMode.KGSL, GpuMode.MALI), GpuDetector.installedModes(dir))
    }

    @Test
    fun `only the validated Mali arch is not experimental`() {
        assertFalse(select("Mali-G615 MC6").experimental)
        assertTrue(select("Mali-G68 MC4").experimental)
    }
}
