package com.phoshdroid.app

import com.phoshdroid.app.launch.SessionPrep
import com.phoshdroid.app.proot.AudioOwners
import com.phoshdroid.app.proot.NativeAudio
import com.phoshdroid.app.proot.windowExitReason
import com.phoshdroid.app.proot.windowNeedsAudio
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class HomeMediaInputTest {
    @Test
    fun `only reviewed media apps request a matching document`() {
        val expected = mapOf(
            "imv.desktop" to setOf("image/*"),
            "omasnap.desktop" to setOf("image/*"),
            "mpv.desktop" to setOf("video/*"),
            "omacut.desktop" to setOf("video/*"),
            "omaview.desktop" to setOf("image/*", "video/*"),
        )
        for ((id, types) in expected) {
            val spec = checkNotNull(HomeMediaInput.forApp(id))
            assertEquals(types, spec.types.toSet())
            assertEquals("image/*" in types, spec.accepts("image/png"))
            assertEquals("video/*" in types, spec.accepts("video/mp4"))
            assertFalse(spec.accepts("application/pdf"))
            assertFalse(spec.accepts(null))
        }
        for (id in listOf("foot.desktop", "mpv.desktop.sh", "../mpv.desktop", "MPV.desktop")) {
            assertNull(HomeMediaInput.forApp(id))
        }
    }

    @Test
    fun `audio-capable media windows and games acquire audio while silent tools stay cheap`(@TempDir tmp: File) {
        for (id in listOf("mpv.desktop", "omacut.desktop", "omaview.desktop", SteamWindow.key("2523770"), SteamWindow.POWDER)) {
            assertTrue(windowNeedsAudio(id), id)
        }
        for (id in listOf("omacalc.desktop", "omawrite.desktop", "foot.desktop", "imv.desktop", "omasnap.desktop", "folio.desktop")) {
            assertFalse(windowNeedsAudio(id), id)
        }
        // Cold media player without Desktop acquires and releases its own audio server;
        // closing Desktop while a media player is active keeps audio alive until the player closes.
        val audio = AudioOwners()
        val started = mutableListOf<NativeAudio>()
        fun attach(owner: String) = audio.acquire(owner, { NativeAudio(tmp) {} }) { server, _ -> started += server }
        attach("mpv.desktop")
        assertEquals(1, started.size)
        assertSame(started.single(), audio.release("mpv.desktop")?.process)
        attach("desktop")
        attach("mpv.desktop")
        assertEquals(2, started.size)
        assertNull(audio.release("desktop"))
        assertSame(started.last(), audio.release("mpv.desktop")?.process)
    }

    @Test
    fun `a single read-only copy belongs to its own runtime and disappears on cleanup`(@TempDir tmp: File) {
        val original = File(tmp, "My Photo (2026).png").apply { writeText("abcd") }
        val name = SessionPrep.newWindowRuntime()
        val session = SessionPrep(tmp, name)
        session.prepare(keepXServer = true)
        val runtime = File(tmp, name)
        val input = File(runtime, "input")
        original.inputStream().use { HomeMediaInput.stage(it, original.length(), runtime, maximum = 4L) }
        assertEquals(listOf("input"), runtime.list()?.toList())
        assertEquals("abcd", input.readText())
        assertEquals("r--------", PosixFilePermissions.toString(Files.getPosixFilePermissions(input.toPath())))
        session.removeWindowRuntime()
        assertFalse(input.exists())
        assertEquals("abcd", original.readText())
    }

    @Test
    fun `rejects empty oversized and truncated streams including unknown sizes`(@TempDir runtime: File) {
        assertEquals(256L * 1024 * 1024, HomeMediaInput.MAX_BYTES)
        for ((content, size) in listOf("" to -1L, "abc" to 5L, "abcde" to -1L, "abcde" to 3L, "abc" to 4L)) {
            val error = assertThrows(HomeMediaInput.InvalidSelection::class.java) {
                HomeMediaInput.stage(content.byteInputStream(), size, runtime, maximum = 4L)
            }
            assertTrue(error.message.orEmpty().contains("256 MiB"))
            assertFalse(File(runtime, "input").exists())
        }
        HomeMediaInput.stage("abcd".byteInputStream(), -1L, runtime, maximum = 4L)
        assertEquals("abcd", File(runtime, "input").readText())
    }

    @Test
    fun `cancelled streaming leaves no partial copy`(@TempDir runtime: File) {
        var checks = 0
        assertThrows(CancellationException::class.java) {
            HomeMediaInput.stage("partial".byteInputStream(), -1L, runtime) {
                if (++checks == 3) throw CancellationException("closed window")
            }
        }
        assertFalse(File(runtime, "input").exists())
    }

    @Test
    fun `never follows a redirected directory or existing input`(@TempDir tmp: File) {
        val runtime = File(tmp, "runtime").apply { mkdir() }
        val original = File(tmp, "original").apply { writeText("keep") }
        val link = Files.createSymbolicLink(File(runtime, "input").toPath(), original.toPath())
        assertThrows(IOException::class.java) {
            HomeMediaInput.stage("new".byteInputStream(), 3L, runtime)
        }
        assertEquals("keep", original.readText())
        assertTrue(Files.isSymbolicLink(link))
        val redirect = Files.createSymbolicLink(File(tmp, "redirect").toPath(), tmp.toPath())
        assertThrows(IllegalStateException::class.java) {
            HomeMediaInput.stage("new".byteInputStream(), 3L, redirect.toFile())
        }
        assertFalse(File(tmp, "input").exists())
    }

    @Test
    fun `standalone launcher failures are specific to the app and only before first frame`() {
        val cases = mapOf(
            72 to ("Docker.desktop" to "Docker service"),
            73 to ("qvidcap.desktop" to "video device"),
            74 to ("foot.desktop" to "standalone display"),
            75 to ("imv.desktop" to "selected file"),
            76 to ("foot.desktop" to "installed or visible"),
        )
        for ((code, expected) in cases) {
            val (id, message) = expected
            assertTrue(windowExitReason(id, code, false).orEmpty().contains(message))
            assertEquals("Linux app exited with status $code", windowExitReason(id, code, true))
        }
        for (code in listOf(72, 73, 75, 99)) {
            assertEquals("Linux app exited with status $code", windowExitReason("plain.desktop", code, false))
        }
        assertNull(windowExitReason("foot.desktop", 0, false))
    }
}
