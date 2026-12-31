package com.phoshdroid.app

import com.phoshdroid.app.DirectProgress.Screen
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DirectGameTest {
    private val tag = "b".repeat(32)
    private val game = DirectGame("311560", "Display only ; do not send", DirectGame.Graphics("30", true), tag)

    @Test fun `only the single use Home game ticket can send the bounded request`(@TempDir dir: Path) {
        val runtime = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        val token = HomeLibrary.request(game)
        val request = "play:311560:$tag:30:hud"
        assertFalse(HomeLibrary.validId(request))
        assertNull(HomeLibrary.consume(request))
        assertFalse(HomeLibrary.enqueue(dir.toFile(), request))
        assertFalse(HomeLibrary.enqueue(dir.toFile(), HomeLibrary.Selection(request + "x", game)))
        val selection = requireNotNull(HomeLibrary.consume(token))
        assertNull(HomeLibrary.consume(token))
        assertEquals(game, selection.game)
        assertTrue(HomeLibrary.enqueue(dir.toFile(), selection))
        assertEquals(request, Files.readString(runtime.resolve("open-home-app")))
        assertFalse(HomeLibrary.enqueue(dir.toFile(), selection))
    }

    @Test fun `only canonical app ids and fixed graphics options may cross into Linux`() {
        assertTrue(DirectGame.validAppId("4294967295"))
        for (id in listOf("0", "-1", " 1", "123\n", "01", "１１", "4294967296", "12:30:hud")) {
            assertThrows(IllegalArgumentException::class.java) { game.copy(appId = id) }
        }
        assertThrows(IllegalArgumentException::class.java) { game.copy(tag = "../$tag") }
        assertThrows(IllegalArgumentException::class.java) { DirectGame.Graphics("0:extra") }
        assertEquals("play:311560:$tag:auto:off", game.copy(graphics = DirectGame.Graphics()).request)
    }

    @Test fun `match display resolves on each launch and never becomes a guest argument`() {
        val rates = listOf(59.94f to "30", 60f to "30", 89.9f to "45", 90f to "45", 119.88f to "40", 120f to "40")
        for ((rate, expected) in rates) {
            val cap = DirectGame.Graphics.resolveCap("match", rate)
            assertEquals(expected, cap)
            assertEquals("play:311560:$tag:$cap:off", game.copy(graphics = DirectGame.Graphics(cap)).request)
            for (fixed in listOf("auto", "30", "40", "45", "60")) {
                assertEquals(fixed, DirectGame.Graphics.resolveCap(fixed, rate))
            }
        }
        for (unknown in listOf(0f, -30f, 72f, 144f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals("auto", DirectGame.Graphics.resolveCap("match", unknown))
        }
        for (choice in listOf(null, "45:off", "60\n", "MATCH", "144")) {
            assertEquals("auto", DirectGame.Graphics.resolveCap(choice, 120f))
        }
        assertThrows(IllegalArgumentException::class.java) { DirectGame.Graphics("match") }
    }

    @Test fun `status and signals are scoped to this launch and cannot follow guest links`(@TempDir dir: Path) {
        val files = dir.toFile()
        assertFalse(HomeLibrary.refreshGames(files))
        val runtime = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        val report = runtime.resolve("steam-direct-$tag")
        Files.writeString(report, "running")
        assertNull(HomeLibrary.directReport(files, DirectGame("311560", "Same game")))
        assertEquals("running", HomeLibrary.directReport(files, game))
        Files.write(report, ByteArray(33))
        assertNull(HomeLibrary.directReport(files, game))
        Files.delete(report)
        val victim = Files.writeString(dir.resolve("other"), "closed")
        Files.createSymbolicLink(report, victim)
        assertNull(HomeLibrary.directReport(files, game))
        Files.createSymbolicLink(runtime.resolve("steam-detach-$tag"), victim)
        assertFalse(HomeLibrary.detach(files, game))
        assertTrue(HomeLibrary.refreshGames(files))
        assertTrue(HomeLibrary.refreshPending(files))
        Files.delete(runtime.resolve("refresh-home-games"))
        assertFalse(HomeLibrary.refreshPending(files))
        assertEquals("closed", Files.readString(victim))
    }

    @Test fun `sign in and splash handoff precede a real exit`() {
        val progress = DirectProgress(0)
        assertEquals(Screen.STARTING, progress.update(null, 100))
        assertEquals(Screen.STARTING, progress.update("waiting", 200))
        assertEquals(Screen.DESKTOP, progress.update("prompt", 8000))
        assertEquals(Screen.DESKTOP, progress.update("waiting", 16000))
        assertEquals(Screen.GAME, progress.update("running", 23000))
        assertEquals(Screen.TRANSITION, progress.update("transition", 25000))
        assertEquals(Screen.GAME, progress.update("running", 27000))
        assertEquals(Screen.DESKTOP, progress.update("prompt", 35000))
        assertEquals(Screen.GAME, progress.update("running", 46000))
        assertEquals(Screen.HOME, progress.update("closed", 120000))
    }

    @Test fun `a missing helper or early exit never counts as successful play`() {
        for (phase in listOf("closed", "failed", "bogus", "missing", "busy", "timeout", "unavailable", "detached")) {
            val screen = DirectProgress(0).update(phase, 900)
            assertFalse(screen in listOf(Screen.GAME, Screen.HOME, Screen.TRANSITION))
        }
        assertEquals(Screen.FAILED, DirectProgress(0).update(null, 21_000))
        assertEquals(Screen.TIMEOUT, DirectProgress(0).update("waiting", 311_000))
    }
}
