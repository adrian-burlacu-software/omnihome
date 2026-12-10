package com.phoshdroid.app.androidapps

import com.phoshdroid.app.LauncherActivity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class AndroidAppIndexTest {
    private val firefox = AndroidApp("org.mozilla.firefox", "org.mozilla.fenix.HomeActivity", "Firefox", 0, true)

    @Test
    fun `ids are stable, valid and differ per activity and profile`() {
        val id = AndroidAppIndex.id(firefox)
        assertEquals(id, AndroidAppIndex.id(firefox.copy(label = "Renamed")))
        assertTrue(AndroidAppIndex.isValidId(id))
        assertTrue(id.startsWith("org.mozilla.firefox-"))
        assertNotEquals(id, AndroidAppIndex.id(firefox.copy(activityName = "Other")))
        assertNotEquals(id, AndroidAppIndex.id(firefox.copy(userSerial = 10, mainUser = false)))
        // Anything a package name can hold still maps into the safe alphabet.
        assertTrue(AndroidAppIndex.isValidId(AndroidAppIndex.id(firefox.copy(packageName = "Com.Ex_ample.APP"))))
        assertTrue(AndroidAppIndex.isValidId(AndroidAppIndex.id(firefox.copy(packageName = "_.x"))))
    }

    @Test
    fun `only valid ids pass`() {
        for (bad in listOf("", "-x", "a b", "a;rm", "a/b", "A", "a\$b", "x".repeat(200))) {
            assertFalse(AndroidAppIndex.isValidId(bad), bad)
        }
    }

    @Test
    fun `desktop entry runs the opener with the id and nothing else`() {
        val id = AndroidAppIndex.id(firefox)
        val entry = AndroidAppIndex.desktopEntry(firefox, id, hasIcon = true)
        assertTrue(entry.startsWith("[Desktop Entry]\nType=Application\n"))
        assertTrue(entry.contains("\nName=Firefox\n"))
        assertTrue(entry.contains("\nExec=${AndroidAppIndex.OPENER} $id\n"))
        assertTrue(entry.contains("\nIcon=${AndroidAppIndex.GUEST_ICONS}/$id.png\n"))
        assertFalse(AndroidAppIndex.desktopEntry(firefox, id, hasIcon = false).contains("Icon="))
    }

    @Test
    fun `labels cannot inject lines and work apps are marked`() {
        val evil = firefox.copy(label = "Evil\nExec=rm -rf /", mainUser = false, userSerial = 10)
        val entry = AndroidAppIndex.desktopEntry(evil, AndroidAppIndex.id(evil), hasIcon = false)
        assertEquals(1, entry.lines().count { it.startsWith("Exec=") })
        assertTrue(entry.contains("\nName=Evil Exec=rm -rf / (Work)\n"))
    }

    @Test
    fun `android apps keep their names, work-profile apps say so`() {
        assertEquals("", AndroidAppIndex.marker("Firefox", mainUser = true))
        assertEquals("", AndroidAppIndex.marker("Android Settings", mainUser = true))
        assertEquals(" (Work)", AndroidAppIndex.marker("Gmail", mainUser = false))
        assertEquals("", AndroidAppIndex.marker("Gmail (Work)", mainUser = false))
    }

    @Test
    fun `entry file names round-trip and foreign files are ignored`() {
        val id = AndroidAppIndex.id(firefox)
        assertEquals(id, AndroidAppIndex.idOfEntryFile(AndroidAppIndex.entryFileName(id)))
        assertNull(AndroidAppIndex.idOfEntryFile("firefox.desktop"))
        assertNull(AndroidAppIndex.idOfEntryFile("omnihome-android-.desktop"))
    }

    @Test
    fun `requests need the verb, a valid id and a fresh stamp`() {
        val now = 1_000_000L
        assertEquals("org.x-1", AndroidAppIndex.parseRequest("open org.x-1 $now\n", now))
        assertNull(AndroidAppIndex.parseRequest("open org.x-1 ${now - 500}", now))
        assertNull(AndroidAppIndex.parseRequest("launch org.x-1 $now", now))
        assertNull(AndroidAppIndex.parseRequest("open ../x $now", now))
        assertNull(AndroidAppIndex.parseRequest("open a b $now", now))
        assertNull(AndroidAppIndex.parseRequest(null, now))
    }

    @Test
    fun `the guest opener writes a request the host accepts`() {
        val script =
            generateSequence(File("").absoluteFile) { it.parentFile }
                .map { File(it, "rootfs/overlay/etc/phoshdroid/complete/omnihome-android-open.sh") }
                .first { it.isFile }
        val box = Files.createTempDirectory("android-open").toFile()
        try {
            val id = AndroidAppIndex.id(firefox)
            val ok = ProcessBuilder("bash", script.path, id).redirectErrorStream(true)
            ok.environment()["OMNIHOME_ANDROID_MAILBOX"] = box.path
            val p = ok.start()
            assertTrue(p.waitFor(10, TimeUnit.SECONDS))
            assertEquals(0, p.exitValue())
            val req = box.listFiles { f -> f.name.endsWith(".req") }!!.single()
            assertEquals(id, AndroidAppIndex.parseRequest(req.readText(), System.currentTimeMillis() / 1000))

            val bad = ProcessBuilder("bash", script.path, "x;reboot").redirectErrorStream(true)
            bad.environment()["OMNIHOME_ANDROID_MAILBOX"] = box.path
            val q = bad.start()
            assertTrue(q.waitFor(10, TimeUnit.SECONDS))
            assertEquals(2, q.exitValue())
            assertEquals(1, box.listFiles { f -> f.name.endsWith(".req") }!!.size)
        } finally {
            box.deleteRecursively()
        }
    }

    @Test
    fun `links open only as one fresh http or https line with a host`() {
        val now = 1_000_000L
        val login = "https://claude.com/cai/oauth/authorize?code=true&redirect_uri=http%3A%2F%2Flocalhost%3A34421%2Fcallback"
        assertEquals(AndroidAppIndex.Request.OpenUrl(login), AndroidAppIndex.parseCommand("url $login $now\n", now))
        assertEquals(
            AndroidAppIndex.Request.OpenUrl("http://localhost:8080/"),
            AndroidAppIndex.parseCommand("url http://localhost:8080/ $now", now),
        )
        assertNull(AndroidAppIndex.parseCommand("url $login ${now - 500}", now))
        assertNull(AndroidAppIndex.parseCommand("url file:///etc/passwd $now", now))
        assertNull(AndroidAppIndex.parseCommand("url intent://x#Intent;end $now", now))
        assertNull(AndroidAppIndex.parseCommand("url javascript:alert(1) $now", now))
        assertNull(AndroidAppIndex.parseCommand("url https:///nohost $now", now))
        assertNull(AndroidAppIndex.parseCommand("url https://a b $now", now))
        assertNull(AndroidAppIndex.parseCommand("url https://x.org/${"a".repeat(3000)} $now", now))
    }

    @Test
    fun `the guest link opener writes a request the host accepts`() {
        val script =
            generateSequence(File("").absoluteFile) { it.parentFile }
                .map { File(it, "rootfs/overlay/etc/phoshdroid/complete/omnihome-open-url.sh") }
                .first { it.isFile }
        val box = Files.createTempDirectory("android-url").toFile()
        try {
            fun run(arg: String): Int {
                val pb = ProcessBuilder("bash", script.path, arg).redirectErrorStream(true)
                pb.environment()["OMNIHOME_ANDROID_MAILBOX"] = box.path
                val p = pb.start()
                assertTrue(p.waitFor(10, TimeUnit.SECONDS))
                return p.exitValue()
            }
            val url = "https://example.org/a?b=c&d=%20"
            assertEquals(0, run(url))
            val req = box.listFiles { f -> f.name.endsWith(".req") }!!.single()
            assertEquals(
                AndroidAppIndex.Request.OpenUrl(url),
                AndroidAppIndex.parseCommand(req.readText(), System.currentTimeMillis() / 1000),
            )
            assertEquals(2, run("file:///etc/passwd"))
            assertEquals(2, run("https://a b"))
            assertEquals(1, box.listFiles { f -> f.name.endsWith(".req") }!!.size)
        } finally {
            box.deleteRecursively()
        }
    }

    @Test
    fun `the special-keys bar has SUPER`() {
        assertTrue(LauncherActivity.OMNIHOME_EXTRA_KEYS.contains("{key: 'META', display: 'SUPER'}"))
        assertFalse(LauncherActivity.OMNIHOME_EXTRA_KEYS.contains("PREFERENCES"))
        assertFalse(LauncherActivity.OMNIHOME_EXTRA_KEYS.contains("KEYBOARD"))
    }
}
