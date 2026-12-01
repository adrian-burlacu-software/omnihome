package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

class GuestOverlayTest {

    @TempDir
    lateinit var guestRoot: File

    private fun permissions(file: File): String =
        PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath()))

    private fun entry(path: String, text: String): GuestOverlay.Entry {
        val bytes = text.toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return GuestOverlay.Entry(path, bytes.size.toLong(), sha)
    }

    @Test
    fun `unchanged overlay verifies disk without opening APK assets`() {
        File(guestRoot, "start.sh").apply { writeText("correct"); setExecutable(true) }
        val changed = GuestOverlay.sync(listOf(entry("start.sh", "correct")), guestRoot) {
            error("Unchanged APK asset was opened")
        }
        assertTrue(changed.isEmpty())
    }

    @Test
    fun `unchanged script with lost execute permission is repaired without asset read or content rewrite`() {
        val target = File(guestRoot, "session-child.sh").apply {
            writeText("#!/bin/sh\nexit 0\n")
            setExecutable(false, false)
            setLastModified(1234000)
        }
        val originalMtime = target.lastModified()
        val changed = GuestOverlay.sync(listOf(entry("session-child.sh", target.readText())), guestRoot) {
            error("Mode repair should not open the APK asset")
        }
        assertEquals(listOf("session-child.sh"), changed)
        assertEquals("rwxr-xr-x", permissions(target))
        assertEquals(originalMtime, target.lastModified())
    }

    @Test
    fun `repairs edited bytes even when size and mtime match and also restores missing files`() {
        val target = File(guestRoot, "start.sh").apply { writeText("wrong!!"); setLastModified(1234000) }
        val entries = listOf(entry("start.sh", "correct"), entry("missing.py", "correct"))
        val opened = mutableListOf<String>()
        val changed = GuestOverlay.sync(entries, guestRoot) { path -> opened.add(path); "correct".byteInputStream() }
        assertEquals(listOf("start.sh", "missing.py"), changed)
        assertEquals(changed, opened)
        assertEquals("correct", target.readText())
    }

    @Test
    fun `bad packaged checksum leaves previous file intact and removes staging file`() {
        val target = File(guestRoot, "start.sh").apply { writeText("old") }
        assertThrows(IllegalStateException::class.java) {
            GuestOverlay.sync(listOf(entry("start.sh", "correct")), guestRoot) { "corrupt".byteInputStream() }
        }
        assertEquals("old", target.readText())
        assertFalse(File(guestRoot, "start.sh.new").exists())
    }

    @Test
    fun `new build manifest updates the existing overlay`() {
        File(guestRoot, "start.sh").writeText("old")
        val entry = entry("start.sh", "new")
        val manifest = "omdroid-overlay-v1\n${entry.sha256}\t${entry.size}\t${entry.path}\n"
        val parsed = GuestOverlay.readManifest(manifest.byteInputStream())
        assertEquals(listOf("start.sh"), GuestOverlay.sync(parsed, guestRoot) { "new".byteInputStream() })
        assertEquals("new", File(guestRoot, "start.sh").readText())
        assertThrows(IllegalArgumentException::class.java) {
            GuestOverlay.readManifest((manifest + "${entry.sha256}\t3\tstart.sh\n").byteInputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            GuestOverlay.readManifest(manifest.replace("start.sh", "../outside").byteInputStream())
        }
    }

    @Test
    fun `writes a missing file and reports it`() {
        val start = "#!/bin/sh\necho start\n".toByteArray()

        val changed = GuestOverlay.sync(mapOf("etc/phoshdroid/start.sh" to start), guestRoot)

        assertEquals(listOf("etc/phoshdroid/start.sh"), changed)
        assertArrayEquals(start, File(guestRoot, "etc/phoshdroid/start.sh").readBytes())
    }

    @Test
    fun `leaves an identical file alone`() {
        val content = "print('fit')\n".toByteArray()
        val target = File(guestRoot, "etc/phoshdroid/fit-x11.py").apply {
            parentFile!!.mkdirs()
            writeBytes(content)
            setExecutable(true)
            setLastModified(1_700_000_000_000L)
        }

        val changed = GuestOverlay.sync(mapOf("etc/phoshdroid/fit-x11.py" to content), guestRoot)

        assertTrue(changed.isEmpty())
        assertEquals(1_700_000_000_000L, target.lastModified())
    }

    @Test
    fun `replaces a file whose content differs`() {
        val target = File(guestRoot, "etc/phoshdroid/session-child.sh").apply {
            parentFile!!.mkdirs()
            writeText("#!/bin/sh\nold\n")
        }

        val changed =
            GuestOverlay.sync(
                mapOf("etc/phoshdroid/session-child.sh" to "#!/bin/sh\nnew\n".toByteArray()),
                guestRoot,
            )

        assertEquals(listOf("etc/phoshdroid/session-child.sh"), changed)
        assertEquals("#!/bin/sh\nnew\n", target.readText())
    }

    @Test
    fun `sets the executable bit on scripts`() {
        GuestOverlay.sync(
            mapOf(
                "etc/phoshdroid/start.sh" to "#!/bin/sh\n".toByteArray(),
                "etc/phoshdroid/fit-x11.py" to "print(1)\n".toByteArray(),
            ),
            guestRoot,
        )

        assertEquals("rwxr-xr-x", permissions(File(guestRoot, "etc/phoshdroid/start.sh")))
        assertEquals("rwxr-xr-x", permissions(File(guestRoot, "etc/phoshdroid/fit-x11.py")))
    }

    @Test
    fun `rejects a path that tries to leave the guest root`() {
        val changed = GuestOverlay.sync(mapOf("../escape.sh" to "x".toByteArray()), guestRoot)

        assertTrue(changed.isEmpty())
        assertEquals(0, guestRoot.listFiles()?.size ?: 0)
    }
}
