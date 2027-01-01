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

        val home = activities.filter { activity ->
            val categories = activity.getElementsByTagName("category")
            (0 until categories.length).any {
                (categories.item(it) as Element).getAttributeNS(androidNs, "name") == "android.intent.category.HOME"
            }
        }
        val homeExpected = packageName == "com.phoshdroid.app" || packageName == "com.phoshdroid.home"
        if (homeExpected) {
            assertEquals("com.phoshdroid.app.HomeActivity", home.single().getAttributeNS(androidNs, "name"))
            assertEquals("true", home.single().getAttributeNS(androidNs, "exported"))
            assertEquals("$packageName.home", home.single().getAttributeNS(androidNs, "taskAffinity"))
            val entry = activities.single { it.getAttributeNS(androidNs, "name").endsWith(".WorkspaceEntryActivity") }
            assertEquals("true", entry.getAttributeNS(androidNs, "exported"))
            assertEquals("true", entry.getAttributeNS(androidNs, "noHistory"))
            assertEquals("true", entry.getAttributeNS(androidNs, "excludeFromRecents"))
            val bootstrap = activities.single { it.getAttributeNS(androidNs, "name") == "com.phoshdroid.app.LauncherActivity" }
            val display = activities.single { it.getAttributeNS(androidNs, "name") == "com.termux.x11.MainActivity" }
            assertEquals("$packageName.desktop", display.getAttributeNS(androidNs, "taskAffinity"))
            assertEquals("@mipmap/ic_launcher_desktop", display.getAttributeNS(androidNs, "roundIcon"))
            for (activity in listOf(entry, bootstrap, display)) {
                assertEquals("@string/desktop_launcher_label", activity.getAttributeNS(androidNs, "label"))
                assertEquals("@mipmap/ic_launcher_desktop", activity.getAttributeNS(androidNs, "icon"))
            }
            val window = activities.single { it.getAttributeNS(androidNs, "name").endsWith(".HomeWindowActivity") }
            assertEquals("false", window.getAttributeNS(androidNs, "exported"))
            assertEquals("intoExisting", window.getAttributeNS(androidNs, "documentLaunchMode"))
            // The SurfaceView can accept text, but a return to Calculator is not a request to type.
            assertEquals(setOf("stateHidden", "adjustResize"),
                window.getAttributeNS(androidNs, "windowSoftInputMode").split('|').toSet())
        } else assertTrue(home.isEmpty())
        when (packageName) {
            "com.phoshdroid.app", "com.phoshdroid.fold", "com.phoshdroid.pc", "com.phoshdroid.home" -> {
                assertEquals("@style/Theme.Phoshdroid", appElement.getAttributeNS(androidNs, "theme"))
                val expected = mutableSetOf("com.phoshdroid.app.WorkspaceEntryActivity")
                if (homeExpected) expected.add("com.phoshdroid.app.HomeActivity")
                assertEquals(expected, launcherNames)
                val mainLauncher = activities.single { it.getAttributeNS(androidNs, "name") == "com.phoshdroid.app.LauncherActivity" }
                assertEquals("singleTask", mainLauncher.getAttributeNS(androidNs, "launchMode"))
                assertEquals("", mainLauncher.getAttributeNS(androidNs, "theme"))
                assertEquals("$packageName.desktop", mainLauncher.getAttributeNS(androidNs, "taskAffinity"))
                assertEquals("$packageName.tensorfold", tfActivity.getAttributeNS(androidNs, "taskAffinity"))
                val workspace = activities.single { it.getAttributeNS(androidNs, "name").endsWith(".WorkspaceActivity") }
                assertEquals("false", workspace.getAttributeNS(androidNs, "exported"))
                assertEquals("$packageName.workspace", workspace.getAttributeNS(androidNs, "taskAffinity"))
                val terminal = activities.single { it.getAttributeNS(androidNs, "name").endsWith("WorkspaceTerminalActivity") }
                assertEquals("false", terminal.getAttributeNS(androidNs, "exported"))
                assertEquals("$packageName.terminal", terminal.getAttributeNS(androidNs, "taskAffinity"))
                assertEquals("$packageName.documents", documentsProvider.getAttributeNS(androidNs, "authorities"))
            }
            "com.phoshdroid.tensorfold" -> {
                assertEquals("@style/Theme.TensorFold", appElement.getAttributeNS(androidNs, "theme"))
                assertEquals(setOf("com.phoshdroid.app.TensorFoldActivity"), launcherNames)
                assertFalse("com.phoshdroid.app.LauncherActivity" in allActivityNames)
                assertFalse("com.phoshdroid.app.WorkspaceActivity" in allActivityNames)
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
