package com.phoshdroid.app.launch

import com.phoshdroid.app.BuildConfig
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Properties
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class GuestRuntimeCompatibilityTest {
    @TempDir lateinit var root: File
    private val manifest = "tested graphics cohort\n"
    private val requirement = GuestRuntimeCompatibility.Requirement(
        "20261130-1",
        MessageDigest.getInstance("SHA-256").digest(manifest.toByteArray())
            .joinToString("") { "%02x".format(it) },
    )

    private fun file(path: String, contents: String) = File(root, path).apply {
        parentFile!!.mkdirs()
        writeText(contents)
    }

    private fun installed(arch: String = "aarch64") {
        file("var/lib/pacman/local/omdroid-graphics-runtime-20261130-1/desc",
            "%NAME%\nomdroid-graphics-runtime\n\n%VERSION%\n20261130-1\n\n%ARCH%\n$arch\n")
        file("usr/share/omdroid/graphics-runtime.json", manifest)
    }

    @Test fun `old guest is rejected without modifying desktop or user files`() {
        val desktop = file("usr/share/omarchy/shell/shell.qml", "old desktop")
        val autostart = file("home/omarchy/.config/hypr/autostart.lua", "user application")
        assertThrows(IllegalStateException::class.java) { GuestRuntimeCompatibility.check(root, requirement) }
        assertEquals("old desktop", desktop.readText())
        assertEquals("user application", autostart.readText())
        assertFalse(File(root, "var/lib/pacman/local").exists())
    }

    @Test fun `matching registered graphics cohort is accepted`() {
        installed()
        assertDoesNotThrow { GuestRuntimeCompatibility.check(root, requirement) }
    }

    @Test fun `unchanged graphics do not hide a changed package target`() {
        installed()
        file("usr/share/omdroid/runtime-target", "a".repeat(64) + "\n")
        assertDoesNotThrow { GuestRuntimeCompatibility.checkTarget(root, requirement.copy(targetId = "a".repeat(64))) }
        assertThrows(IllegalStateException::class.java) {
            GuestRuntimeCompatibility.checkTarget(root, requirement.copy(targetId = "b".repeat(64)))
        }
    }

    @Test fun `an old guest without a package target needs migration even with current graphics`() {
        installed()
        assertThrows(IllegalStateException::class.java) {
            GuestRuntimeCompatibility.checkTarget(root, requirement.copy(targetId = "a".repeat(64)))
        }
    }

    @Test fun `unregistered manifest cannot make a guest compatible`() {
        file("usr/share/omdroid/graphics-runtime.json", manifest)
        assertThrows(IllegalStateException::class.java) { GuestRuntimeCompatibility.check(root, requirement) }
    }

    @Test fun `wrong architecture or build manifest is rejected`() {
        installed("x86_64")
        assertThrows(IllegalStateException::class.java) { GuestRuntimeCompatibility.check(root, requirement) }
        installed()
        file("usr/share/omdroid/graphics-runtime.json", "another build")
        assertThrows(IllegalStateException::class.java) { GuestRuntimeCompatibility.check(root, requirement) }
    }

    @Test fun `manifest rejects a version that could escape the package directory`() {
        val text = "format=1\ngraphics_version=../../wrong\ngraphics_manifest_sha256=${requirement.manifestSha256}\n"
        assertThrows(IllegalArgumentException::class.java) {
            GuestRuntimeCompatibility.Requirement.read(text.byteInputStream())
        }
    }

    @Test fun `no-cohort manifest parses without graphics fields and accepts headless agent roots`() {
        val req = GuestRuntimeCompatibility.Requirement.read("format=1\ncohort=none\n".byteInputStream())
        assertFalse(req.cohortRequired)
        assertEquals(GuestRuntimeCompatibility.NO_COHORT_TARGET_ID, req.targetId)

        // Empty root without agent binaries is still rejected.
        assertThrows(IllegalStateException::class.java) { GuestRuntimeCompatibility.checkTarget(root, req) }

        // Headless root with bash + symlinked python3 and NO graphics cohort metadata is accepted.
        file("usr/bin/bash", "#!/bin/sh\n")
        Files.createSymbolicLink(File(root, "usr/bin/python3").toPath(), File("python3.14").toPath())
        assertDoesNotThrow { GuestRuntimeCompatibility.check(root, req) }
        assertDoesNotThrow { GuestRuntimeCompatibility.checkTarget(root, req) }
    }

    @Test fun `no-cohort manifest rejects graphics fields or unknown cohort mode`() {
        val mixed = "format=1\ncohort=none\ngraphics_version=20261202-2\n"
        assertThrows(IllegalArgumentException::class.java) {
            GuestRuntimeCompatibility.Requirement.read(mixed.byteInputStream())
        }
        val unknown = "format=1\ncohort=experimental\ngraphics_version=20261202-2\ngraphics_manifest_sha256=${requirement.manifestSha256}\n"
        assertThrows(IllegalArgumentException::class.java) {
            GuestRuntimeCompatibility.Requirement.read(unknown.byteInputStream())
        }
    }

    @Test fun `merged guest-runtime asset matches the active product flavour`() {
        val config = Properties()
        checkNotNull(javaClass.getResourceAsStream("/com/android/tools/test_config.properties"))
            .use { config.load(it) }
        val mergedAssetsDir = File(checkNotNull(config.getProperty("android_merged_assets")))
        val manifestFile = File(mergedAssetsDir, GuestRuntimeCompatibility.MANIFEST_ASSET)
        assertTrue(manifestFile.isFile, "Missing merged ${GuestRuntimeCompatibility.MANIFEST_ASSET} in $mergedAssetsDir")

        val req = manifestFile.inputStream().use(GuestRuntimeCompatibility.Requirement::read)
        assertNotNull(req.targetId)
        assertTrue(req.targetId!!.matches(Regex("[0-9a-f]{64}")))

        // Populate a headless agent root (bash + python3 + agent-owned cohort, no desktop cohort).
        file("usr/bin/bash", "elf")
        file("usr/bin/python3", "elf")
        file("var/lib/pacman/local/omdroid-graphics-runtime-20261202-2-agent1/desc",
            "%NAME%\nomdroid-graphics-runtime\n\n%VERSION%\n20261202-2-agent1\n\n%ARCH%\naarch64\n")
        file("usr/share/omdroid/graphics-runtime.json", "{\"variant\":\"agent\"}\n")
        file("usr/share/omdroid/runtime-target", "aa89592bc886e0972bbf37c7900e61c763171d1f1edf5d7783fe5450c454923d\n")

        when (BuildConfig.FLAVOR) {
            "tensorfold" -> {
                assertFalse(req.cohortRequired)
                assertEquals(GuestRuntimeCompatibility.NO_COHORT_TARGET_ID, req.targetId)
                assertDoesNotThrow { GuestRuntimeCompatibility.checkTarget(root, req) }
            }
            "omdroid" -> {
                assertTrue(req.cohortRequired)
                assertEquals("20261202-2", req.version)
                assertThrows(IllegalStateException::class.java) {
                    GuestRuntimeCompatibility.checkTarget(root, req)
                }
            }
            else -> fail("Unexpected flavour: ${BuildConfig.FLAVOR}")
        }
    }
}
