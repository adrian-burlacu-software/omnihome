package com.phoshdroid.app.home

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

class HomeAppListTest {
    private val firefoxAndroid = HomeApp("android:org.mozilla.firefox/x#0", "Firefox", AppSource.ANDROID, listOf("org.mozilla.firefox"))
    private val firefoxLinux = HomeApp("linux:firefox.desktop", "Firefox", AppSource.LINUX, listOf("browser"))
    private val files = HomeApp("linux:org.gnome.Nautilus.desktop", "Files", AppSource.LINUX, listOf("folder"))
    private val maps = HomeApp("android:com.google.android.apps.maps/x#0", "Maps", AppSource.ANDROID)
    private val all = listOf(maps, files, firefoxLinux, firefoxAndroid)

    private fun visible(
        filter: HomeFilter = HomeFilter.ALL,
        query: String = "",
        favorites: Set<String> = emptySet(),
        hidden: Set<String> = emptySet(),
        showHidden: Boolean = false,
    ) = HomeAppList.visible(all, filter, query, favorites, hidden, showHidden).map { it.key }

    @Test
    fun `alphabetical, Android before Linux for the same name`() {
        assertEquals(listOf(files.key, firefoxAndroid.key, firefoxLinux.key, maps.key), visible())
    }

    @Test
    fun `favorites come first`() {
        assertEquals(maps.key, visible(favorites = setOf(maps.key)).first())
        assertEquals(listOf(maps.key), visible(HomeFilter.FAVORITES, favorites = setOf(maps.key)))
    }

    @Test
    fun `filters by source`() {
        assertEquals(listOf(files.key, firefoxLinux.key), visible(HomeFilter.LINUX))
        assertEquals(listOf(firefoxAndroid.key, maps.key), visible(HomeFilter.ANDROID))
    }

    @Test
    fun `search matches labels and extra terms`() {
        assertEquals(listOf(files.key), visible(query = "fold"))
        assertEquals(listOf(firefoxLinux.key), visible(query = "browser"))
        assertEquals(listOf(firefoxAndroid.key, firefoxLinux.key), visible(query = "FIRE"))
    }

    @Test
    fun `hidden apps stay out unless asked for`() {
        assertFalse(maps.key in visible(hidden = setOf(maps.key)))
        assertTrue(maps.key in visible(hidden = setOf(maps.key), showHidden = true))
    }

    @Test
    fun `launch requests carry only a valid desktop id`() {
        assertEquals("launch firefox.desktop 100\n", GuestLaunchInbox.line(GuestAppAction.LAUNCH, "firefox.desktop", 100))
        assertTrue(GuestLaunchInbox.isValidId("omarchy-webapp-chat.gpt.desktop"))
        assertFalse(GuestLaunchInbox.isValidId("\$(rm -rf ~).desktop"))
        assertFalse(GuestLaunchInbox.isValidId("../etc/passwd.desktop"))
        assertFalse(GuestLaunchInbox.isValidId("a b.desktop"))
        assertThrows(IllegalArgumentException::class.java) { GuestLaunchInbox.line(GuestAppAction.LAUNCH, "x;y", 1) }
    }

    @TempDir
    lateinit var dir: File

    @Test
    fun `the catalog reads guest entries and follows guest-absolute links`() {
        val root = File(dir, "rootfs")
        val apps = File(root, "usr/share/applications").apply { mkdirs() }
        File(apps, "files.desktop").writeText("[Desktop Entry]\nType=Application\nName=Files\nExec=nautilus")
        File(apps, "hidden.desktop").writeText("[Desktop Entry]\nType=Application\nName=H\nExec=h\nNoDisplay=true")
        val user = File(root, "home/omarchy/.local/share/applications").apply { mkdirs() }
        // A user entry with the same id hides the system one (and here, hides it for good).
        File(user, "files.desktop").writeText("[Desktop Entry]\nType=Application\nName=My Files\nExec=nautilus")
        // An absolute link inside the guest must resolve inside the rootfs, not on the host.
        File(root, "opt/apps").mkdirs()
        File(root, "opt/apps/btop.desktop").writeText("[Desktop Entry]\nType=Application\nName=btop\nExec=btop\nTerminal=true")
        Files.createSymbolicLink(File(apps, "btop.desktop").toPath(), File("/opt/apps/btop.desktop").toPath())

        val entries = LinuxAppCatalog(root).load()

        assertEquals(listOf("btop", "My Files"), entries.map { it.name })
    }
}
