package com.phoshdroid.app.ai

import com.phoshdroid.app.launch.GuestOverlay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory

class TensorFoldManifestAndOverlayTest {
    @TempDir
    lateinit var guestRoot: File

    @Test
    fun `merged manifest exposes the right launcher entries and provider authority for this product flavour`() {
        val config = Properties()
        checkNotNull(javaClass.getResourceAsStream("/com/android/tools/test_config.properties"))
            .use { config.load(it) }
        val manifestFile = File(checkNotNull(config.getProperty("android_merged_manifest")))
        val doc =
            DocumentBuilderFactory
                .newInstance()
                .apply { isNamespaceAware = true }
                .newDocumentBuilder()
                .parse(manifestFile)
        val androidNs = "http://schemas.android.com/apk/res/android"
        val packageName = doc.documentElement.getAttribute("package")

        val activities =
            (0 until doc.getElementsByTagName("activity").length)
                .map { doc.getElementsByTagName("activity").item(it) as Element }

        fun isLauncher(activity: Element): Boolean {
            val filters = activity.getElementsByTagName("intent-filter")
            for (i in 0 until filters.length) {
                val filter = filters.item(i) as Element
                val actions =
                    (0 until filter.getElementsByTagName("action").length)
                        .map { (filter.getElementsByTagName("action").item(it) as Element).getAttributeNS(androidNs, "name") }
                val categories =
                    (0 until filter.getElementsByTagName("category").length)
                        .map { (filter.getElementsByTagName("category").item(it) as Element).getAttributeNS(androidNs, "name") }
                if ("android.intent.action.MAIN" in actions && "android.intent.category.LAUNCHER" in categories) {
                    return true
                }
            }
            return false
        }

        val launcherNames = activities.filter(::isLauncher).map { it.getAttributeNS(androidNs, "name") }.toSet()
        val allActivityNames = activities.map { it.getAttributeNS(androidNs, "name") }.toSet()

        val providers =
            (0 until doc.getElementsByTagName("provider").length)
                .map { doc.getElementsByTagName("provider").item(it) as Element }
        val documentsProvider =
            providers.single { it.getAttributeNS(androidNs, "name") == "com.phoshdroid.app.storage.OmdroidDocumentsProvider" }

        val appElement = doc.getElementsByTagName("application").item(0) as Element
        val tfActivity = activities.single { it.getAttributeNS(androidNs, "name") == "com.phoshdroid.app.TensorFoldActivity" }
        assertEquals("@style/Theme.TensorFold", tfActivity.getAttributeNS(androidNs, "theme"))
        assertEquals("@string/tensorfold_launcher_label", tfActivity.getAttributeNS(androidNs, "label"))

        when (packageName) {
            "com.phoshdroid.app", "com.phoshdroid.fold" -> {
                assertEquals("@style/Theme.Phoshdroid", appElement.getAttributeNS(androidNs, "theme"))
                assertEquals(
                    setOf("com.phoshdroid.app.WorkspaceEntryActivity"),
                    launcherNames,
                )
                val mainLauncher = activities.single { it.getAttributeNS(androidNs, "name") == "com.phoshdroid.app.LauncherActivity" }
                assertEquals("singleTask", mainLauncher.getAttributeNS(androidNs, "launchMode"))
                assertEquals("", mainLauncher.getAttributeNS(androidNs, "theme"))
                assertEquals("$packageName.desktop", mainLauncher.getAttributeNS(androidNs, "taskAffinity"))
                assertEquals("$packageName.tensorfold", tfActivity.getAttributeNS(androidNs, "taskAffinity"))
                val terminal = activities.single { it.getAttributeNS(androidNs, "name").endsWith("WorkspaceTerminalActivity") }
                assertEquals("false", terminal.getAttributeNS(androidNs, "exported"))
                assertEquals("$packageName.terminal", terminal.getAttributeNS(androidNs, "taskAffinity"))
                assertEquals("$packageName.documents", documentsProvider.getAttributeNS(androidNs, "authorities"))
            }
            "com.phoshdroid.tensorfold" -> {
                assertEquals("@style/Theme.TensorFold", appElement.getAttributeNS(androidNs, "theme"))
                assertEquals(setOf("com.phoshdroid.app.TensorFoldActivity"), launcherNames)
                assertFalse("com.phoshdroid.app.LauncherActivity" in allActivityNames)
                assertFalse("com.termux.x11.MainActivity" in allActivityNames)
                assertEquals("com.phoshdroid.tensorfold.documents", documentsProvider.getAttributeNS(androidNs, "authorities"))
            }
            else -> error("Unexpected package name in merged manifest: $packageName")
        }
    }

    @Test
    fun `guest overlay sync creates the ai directory and marks shell and python scripts executable`() {
        val changed =
            GuestOverlay.sync(
                mapOf(
                    "etc/phoshdroid/ai/omdroid-ai.sh" to "#!/bin/bash\necho ai\n".toByteArray(),
                    "etc/phoshdroid/ai/qwen-demo-server.py" to "#!/usr/bin/env python3\n".toByteArray(),
                    "etc/phoshdroid/ai/models.json" to """{"version":1,"models":[]}""".toByteArray(),
                ),
                guestRoot,
            )

        assertEquals(
            listOf(
                "etc/phoshdroid/ai/omdroid-ai.sh",
                "etc/phoshdroid/ai/qwen-demo-server.py",
                "etc/phoshdroid/ai/models.json",
            ),
            changed,
        )
        val aiDir = File(guestRoot, "etc/phoshdroid/ai")
        assertTrue(aiDir.isDirectory)
        assertEquals(
            "rwxr-xr-x",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(File(aiDir, "omdroid-ai.sh").toPath())),
        )
        assertEquals(
            "rwxr-xr-x",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(File(aiDir, "qwen-demo-server.py").toPath())),
        )
        assertFalse(File(aiDir, "models.json").canExecute())
    }
}
