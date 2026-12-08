package com.phoshdroid.app.proot

import com.phoshdroid.app.launch.GpuMode
import com.phoshdroid.app.launch.GpuModeRule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

class HeadlessProotCommandTest {
    private fun builder(filesDir: String? = null) =
        ProotCommandBuilder(
            nativeLibDir = "/native",
            prefixDir = "/prefix",
            distroName = "omarchy",
            filesDir = filesDir,
        )

    @Test
    fun `headless command reuses proot sandbox plumbing, binds agent storage, and runs omdroid-ai_sh as uid 1000`() {
        // The models bind is conditional on the external tree holding entries (an empty bind would
        // shadow legacy in-rootfs weights before migration), so give the layout a populated tree.
        val storage = Files.createTempDirectory("headless-storage").toFile()
        assertTrue(File(storage, "models/agent/qwen4").mkdirs())
        assertTrue(File(storage, "agent-state").mkdirs())
        val headless = builder(filesDir = storage.absolutePath).buildHeadlessCommand()
        val desktop = builder().buildLoginCommand(ProotCommandBuilder.HEADLESS_AI_SCRIPT)

        val expectedHeadless =
            desktop.dropLast(2) +
                listOf(
                    "-b",
                    "${storage.absolutePath}/models/agent:/home/omarchy/models",
                    "-b",
                    "${storage.absolutePath}/agent-state:/home/omarchy/.local/share/tensorfold",
                ) +
                desktop.takeLast(2)

        assertEquals(expectedHeadless, headless)
        assertEquals(listOf("/bin/bash", "/etc/phoshdroid/ai/omdroid-ai.sh"), headless.takeLast(2))
        assertTrue(headless.contains("1000:1000"))
        assertTrue(headless.contains("--kill-on-exit"))
        assertTrue(headless.contains("/prefix/tmp:/tmp"))
        assertFalse(desktop.any { it.endsWith(":/home/omarchy/models") })
        assertFalse(desktop.any { it.endsWith(":/home/omarchy/.local/share/tensorfold") })
    }

    @Test
    fun `headless command skips the models bind while the external models tree is empty`() {
        val storage = Files.createTempDirectory("headless-empty-storage").toFile()
        assertTrue(File(storage, "agent-state").mkdirs())
        assertTrue(File(storage, "models/agent").mkdirs())

        val headless = builder(filesDir = storage.absolutePath).buildHeadlessCommand()

        assertFalse(
            headless.any { it.endsWith(":/home/omarchy/models") },
            "an empty external models tree must not shadow legacy in-rootfs weights: $headless",
        )
        assertTrue(headless.contains("${storage.absolutePath}/agent-state:/home/omarchy/.local/share/tensorfold"))
    }

    @Test
    fun `headless command honours shared storage binding`() {
        val withShare = builder().buildHeadlessCommand(bindSdcard = true)
        val withoutShare = builder().buildHeadlessCommand(bindSdcard = false)

        assertTrue(withShare.contains("/sdcard:/home/omarchy/Phone"))
        assertFalse(withoutShare.contains("/sdcard:/home/omarchy/Phone"))
    }

    @Test
    fun `headless environment exports Vulkan KGSL and proot loader without desktop variables`() {
        val env = builder().buildHeadlessEnvironment(gpu = GpuMode.KGSL, gpuSource = GpuModeRule.SOURCE_AUTO)

        assertEquals("/home/omarchy", env["HOME"])
        assertEquals("/native/libproot-loader.so", env["PROOT_LOADER"])
        assertEquals("/prefix/tmp", env["PROOT_TMP_DIR"])
        assertEquals("/opt/omarchy-android/mesa/freedreno_icd.json", env["VK_ICD_FILENAMES"])
        assertEquals("kgsl", env["OMDROID_GPU"])
        assertEquals("auto", env["OMDROID_GPU_SOURCE"])
        assertEquals("/native:/opt/omarchy-android/mesa/root/usr/lib", env["LD_LIBRARY_PATH"])

        for (desktopOnly in listOf(
            "WAYLAND_DISPLAY",
            "XDG_SESSION_TYPE",
            "XDG_CURRENT_DESKTOP",
            "XDG_SESSION_DESKTOP",
            "HYPRLAND_SHM_DAMAGE",
            "HYPRLAND_ANDROID_DMABUF",
            "AQ_NO_KMS_REQUIREMENT",
            "QT_QPA_PLATFORM",
            "OMARCHY_OUTPUT_WIDTH",
            "OMARCHY_OUTPUT_HEIGHT",
        )) {
            assertFalse(env.containsKey(desktopOnly), "headless env must not export $desktopOnly")
        }
    }

    @Test
    fun `headless environment swaps GPU variables in software mode and respects bindSdcard`() {
        val env =
            builder().buildHeadlessEnvironment(
                bindSdcard = true,
                gpu = GpuMode.SOFTWARE,
                gpuSource = GpuModeRule.SOURCE_SETTING,
            )

        assertEquals("software", env["OMDROID_GPU"])
        assertEquals("swrast", env["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals("llvmpipe", env["GALLIUM_DRIVER"])
        assertEquals("storage", env["OMARCHY_SHARE"])
        assertFalse(env.containsKey("VK_ICD_FILENAMES"))
    }
}
