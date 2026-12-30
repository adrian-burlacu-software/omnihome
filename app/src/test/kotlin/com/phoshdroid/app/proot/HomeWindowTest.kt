package com.phoshdroid.app.proot

import com.phoshdroid.app.launch.SessionPrep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

class HomeWindowTest {
    private fun builder(runtime: String, home: Boolean = false) =
        ProotCommandBuilder("/native", "/prefix", "omarchy", runtimeName = runtime, homeLauncher = home)

    @Test
    fun `only the Home desktop exports the catalogue switch`() {
        val home = builder("omarchy-runtime", home = true)
        assertEquals("1", home.buildEnvironment(0, 0, 1, 60_000)["OMDROID_HOME"])
        assertFalse("OMDROID_HOME" in home.buildHeadlessEnvironment())
        assertFalse("OMDROID_HOME" in home.buildWindowEnvironment())
        assertFalse("OMDROID_HOME" in builder("omarchy-runtime").buildEnvironment(0, 0, 1, 60_000))
    }

    @Test
    fun `standalone clients share the Linux home and have distinct private sockets and buses`() {
        val first = builder(SessionPrep.newWindowRuntime())
        val second = builder(SessionPrep.newWindowRuntime())
        assertNotEquals(first.runtimeDir, second.runtimeDir)
        for (client in listOf(first, second)) {
            val command = client.buildWindowCommand("org.gnome.Papers.desktop")
            assertTrue("1000:1000" in command)
            assertTrue("--kill-on-exit" in command)
            assertTrue("/home/omarchy" in command)
            assertTrue("/prefix/var/lib/proot-distro/installed-rootfs/omarchy" in command)
            assertTrue("${client.runtimeDir}:/run/user/1000" in command)
            assertFalse(command.any { "/sdcard" in it || "/models" in it || "-c" == it })
            assertEquals(
                listOf("/usr/bin/dbus-run-session", "--", "/usr/bin/bash",
                    "/etc/phoshdroid/complete/home-window.sh", "org.gnome.Papers.desktop"),
                command.takeLast(5),
            )
            val env = client.buildWindowEnvironment()
            assertEquals("/run/user/1000", env["XDG_RUNTIME_DIR"])
            assertEquals("wayland-0", env["WAYLAND_DISPLAY"])
            assertEquals("wayland", env["XDG_SESSION_TYPE"])
            assertEquals("1", env["LIBGL_ALWAYS_SOFTWARE"])
            assertEquals("/native/libproot-loader.so", env["PROOT_LOADER"])
            assertFalse("DISPLAY" in env || "OMDROID_PROXY_PORT" in env || "OMDROID_ENGINE_PORT" in env)
            assertTrue("/sdcard:/home/omarchy/Phone" in client.buildWindowCommand("mpv.desktop", true))
            assertEquals("storage", client.buildWindowEnvironment(true)["OMARCHY_SHARE"])
        }
    }

    @Test
    fun `only standalone app buses skip the unavailable desktop portal`() {
        val client = builder(SessionPrep.newWindowRuntime())
        val portal = "/dev/null:/usr/share/dbus-1/services/org.freedesktop.portal.Desktop.service"
        assertTrue(listOf("-b", portal) in client.buildWindowCommand("folio.desktop").windowed(2))
        assertFalse(portal in client.buildLoginCommand("/etc/phoshdroid/start.sh"))
        assertFalse(portal in client.buildHeadlessCommand())
    }

    @Test
    fun `window launcher rejects paths commands and malformed desktop IDs`() {
        val client = builder(SessionPrep.newWindowRuntime())
        for (id in listOf("", ".desktop", "a".repeat(181) + ".desktop", "../mpv.desktop", "mpv.desktop\n",
            "run;python.desktop", "other app.desktop", "/bin/app", "a\u0000.desktop", "a.desktop --flag")) {
            assertThrows(IllegalArgumentException::class.java) { client.buildWindowCommand(id) }
        }
        val id = "org.example.Test-app_v2+linux.desktop"
        assertEquals(id, client.buildWindowCommand(id).last())
    }

    @Test
    fun `shutdown removes only the owning runtime and never follows guest links`(@TempDir tmp: File) {
        val first = SessionPrep.newWindowRuntime()
        val second = SessionPrep.newWindowRuntime()
        val window = SessionPrep(tmp, first)
        window.prepare(keepXServer = true)
        val socket = File(tmp, "$first/wayland-0").apply { writeText("one") }
        SessionPrep(tmp, second).prepare(keepXServer = true, sharedLive = true)
        val peer = File(tmp, "$second/wayland-0").apply { writeText("two") }
        val desktop = SessionPrep(tmp)
        desktop.prepare(sharedLive = true)
        assertTrue(socket.isFile)
        Files.createSymbolicLink(File(tmp, "$first/link").toPath(), peer.parentFile!!.toPath())
        window.removeWindowRuntime()
        assertFalse(File(tmp, first).exists())
        assertEquals("two", peer.readText())
        assertThrows(IllegalArgumentException::class.java) { desktop.removeWindowRuntime() }
        val staleLink = File(tmp, SessionPrep.newWindowRuntime())
        val project = File(tmp, "home-project").apply { mkdirs() }
        Files.createSymbolicLink(staleLink.toPath(), project.toPath())
        desktop.prepare()
        assertFalse(peer.exists())
        assertFalse(Files.exists(staleLink.toPath(), NOFOLLOW_LINKS))
        assertTrue(project.isDirectory)
    }

    @Test
    fun `closing a task waits for its own process and leaves a second window alive`() = runBlocking {
        val first = ProcessBuilder("/bin/sleep", "15").start()
        val second = ProcessBuilder("/bin/sleep", "15").start()
        try {
            val started = CompletableDeferred<Unit>()
            val task = launch(Dispatchers.IO) {
                started.complete(Unit)
                first.awaitWindowExit()
            }
            withTimeout(8_000) {
                started.await()
                task.cancelAndJoin()
            }
            assertFalse(first.isAlive)
            assertTrue(second.isAlive)
            assertEquals(7, ProcessBuilder("/bin/sh", "-c", "exit 7").start().awaitWindowExit())
        } finally {
            first.destroyForcibly()
            second.destroyForcibly()
        }
    }
}
