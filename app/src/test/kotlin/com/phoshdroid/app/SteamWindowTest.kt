package com.phoshdroid.app

import com.phoshdroid.app.launch.GpuMode
import com.phoshdroid.app.launch.SessionPrep
import com.phoshdroid.app.proot.AudioOwners
import com.phoshdroid.app.proot.NativeAudio
import com.phoshdroid.app.proot.ProotCommandBuilder
import com.phoshdroid.app.proot.windowExitReason
import java.io.File
import java.nio.file.Files
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SteamWindowTest {
    private val builder = ProotCommandBuilder("/native", "/prefix", "omarchy",
        runtimeName = SessionPrep.newWindowRuntime())

    @Test fun `only numeric keys and the separate Powder Toy installer identify a game document`() {
        assertEquals("4294967295", SteamWindow.appId(SteamWindow.key("4294967295")))
        assertEquals("1148350", SteamWindow.appId(SteamWindow.POWDER))
        assertNotEquals(SteamWindow.key("1148350"), SteamWindow.POWDER)
        for (id in listOf("0", "01", "4294967296", "../123", "123\n", "42:hud", "123.desktop", "powder", "")) {
            assertNull(SteamWindow.appId("steam:$id"))
            assertThrows(IllegalArgumentException::class.java) { SteamWindow.key(id) }
            assertThrows(IllegalArgumentException::class.java) { builder.buildGameCommand(id, DirectGame.Graphics(), false) }
        }
        assertNull(SteamWindow.appId("omacalc.desktop"))
        assertNull(SteamWindow.appId("omdroid-steam-123.desktop"))
        assertThrows(IllegalArgumentException::class.java) { builder.buildWindowCommand(SteamWindow.key("123")) }
    }

    @Test fun `two shortcuts for the same game reuse its Recents key and other games stay separate`() {
        val item = HomeItem("app/omdroid-steam-42.desktop", "Test", "Steam", game = true, steam = true, steamId = "42")
        val tasks = HomeWindowTasks()
        val key = SteamWindow.key("42")
        val owner = tasks.start(key, 200)
        assertEquals(200, tasks.taskFor(key))
        assertFalse(SteamWindow.live(item, tasks.running.value))
        owner.presented()
        assertTrue(SteamWindow.live(item.copy(key = "app/shortcut.desktop"), tasks.running.value))
        assertFalse(SteamWindow.live(item.copy(steamId = "99"), tasks.running.value))
        assertFalse(SteamWindow.live(HomeGames.powder, setOf(SteamWindow.key("1148350"))))
        assertTrue(SteamWindow.live(HomeGames.powder, setOf(SteamWindow.POWDER)))
        owner.release()
        assertNull(tasks.taskFor(key))
        assertFalse(SteamWindow.live(item, tasks.running.value))
    }

    @Test fun `only fixed arguments reach a game with a private display bus and temporary files`() {
        val command = builder.buildGameCommand("292030", DirectGame.Graphics("60", true), false)
        assertEquals(listOf("/usr/bin/dbus-run-session", "--", "/usr/bin/python3",
            "/etc/phoshdroid/complete/steam_contained.py", "292030", "60", "hud"), command.takeLast(7))
        assertTrue("${builder.runtimeDir}/tmp:/tmp" in command)
        assertTrue("${builder.runtimeDir}/tmp:/dev/shm" in command)
        assertTrue("${builder.runtimeDir}:/run/user/1000" in command)
        assertTrue("--kill-on-exit" in command)
        assertFalse(command.any { it == "-c" || it.contains("sdcard") || it.contains("start.sh") })
        assertEquals(listOf("powder", "opengles2", "off"), builder.buildPowderCommand(GameRenderer.GLES, false).takeLast(3))
        assertEquals(listOf("powder", "auto", "off"), builder.buildPowderCommand(GameRenderer.AUTO, false).takeLast(3))
        val game = builder.buildGameEnvironment(false, GpuMode.KGSL, "auto")
        assertEquals("wayland-0", game["WAYLAND_DISPLAY"])
        assertEquals("1280", game["OMARCHY_OUTPUT_WIDTH"])
        assertEquals("720", game["OMARCHY_OUTPUT_HEIGHT"])
        assertEquals("1", game["OMDROID_GAME_WINDOW"])
        assertEquals("1", game["HYPRLAND_ANDROID_DMABUF"])
        assertEquals("kgsl", game["MESA_LOADER_DRIVER_OVERRIDE"])
        assertTrue(game.getValue("LD_LIBRARY_PATH").startsWith("/etc/phoshdroid/lib:"))
        assertNull(game["DISPLAY"])
        assertNull(game["OMDROID_HOME"])
        val software = builder.buildGameEnvironment(true, GpuMode.SOFTWARE, "setting")
        assertEquals("1", software["LIBGL_ALWAYS_SOFTWARE"])
        assertNull(software["HYPRLAND_ANDROID_DMABUF"])
        assertNull(builder.buildWindowEnvironment()["OMDROID_GAME_WINDOW"])
    }

    @Test fun `every game mode uses one size and cadence across Wayland PRoot and Proton`() {
        assertEquals(DirectGame.Resolution.HD, DirectGame.Resolution.saved(1080))
        assertEquals(60, DirectGame.Graphics().fps)
        for (size in DirectGame.Resolution.entries) {
            assertEquals(size, DirectGame.Resolution.saved(size.height))
            for (cap in listOf("auto", "30", "40", "45", "60")) {
                val graphics = DirectGame.Graphics(cap, false, size)
                val output = graphics.outputInfo()
                assertEquals(size.width, output.widthPx)
                assertEquals(size.height, output.heightPx)
                assertEquals(1, output.scale)
                assertEquals((cap.toIntOrNull() ?: 60) * 1000, output.refreshMhz)
                for (gpu in GpuMode.entries) {
                    val env = builder.buildGameEnvironment(false, gpu, "auto", graphics)
                    assertEquals(output.widthPx.toString(), env["OMARCHY_OUTPUT_WIDTH"])
                    assertEquals(output.heightPx.toString(), env["OMARCHY_OUTPUT_HEIGHT"])
                    assertEquals(output.refreshMhz.toString(), env["OMARCHY_REFRESH_MHZ"])
                    assertEquals(output.refreshMhz.toString(), env["AQ_WAYLAND_REFRESH_MHZ"])
                }
                assertEquals(listOf("42", cap, "off"), builder.buildGameCommand("42", graphics, false).takeLast(3))
            }
        }
    }

    @Test fun `compatibility selects only fixed per game arguments and leaves Desktop alone`() {
        val graphics = DirectGame.Graphics("30", true)
        val normal = builder.buildGameCommand("292030", graphics, false)
        for (mode in GameGraphics.Compatibility.entries) {
            assertEquals(mode, GameGraphics.Compatibility.saved(mode.wire))
            val command = builder.buildGameCommand("292030", graphics, false, mode)
            assertEquals(if (mode.wire == "auto") normal else normal + mode.wire, command)
        }
        for (value in listOf(null, "", "wayland;cmd", "portable\n", "WAYLAND", "--display"))
            assertEquals(GameGraphics.Compatibility.AUTO, GameGraphics.Compatibility.saved(value))
        assertTrue(DirectGame("292030", "Game", graphics).request.endsWith(":30:hud"))
    }

    @Test fun `the launch panel exposes only prompts and real games and never follows links`(@TempDir temp: File) {
        val dir = File(temp, "runtime").apply { mkdir() }
        val status = File(dir, "steam-contained")
        val witcher = SteamWindow.key("292030")
        val otherSteam = SteamWindow.key("2523770")
        for (phase in SteamWindow.Phase.entries) {
            status.writeText(phase.wire)
            for (steamId in listOf(witcher, otherSteam, "steam:42")) {
                assertEquals(phase, SteamWindow.read(dir, steamId))
                assertEquals(phase.wire in listOf("ge-select", "ge-install"),
                    SteamWindow.GePrompt.forPhase(dir, steamId, phase) != null)
            }
            assertEquals(phase.wire in listOf("running", "prompt"), phase.reveal)
            for (nonSteam in listOf(SteamWindow.POWDER, "omacalc.desktop", "steam:0")) {
                assertEquals(phase.takeUnless { it.wire.startsWith("ge-") }, SteamWindow.read(dir, nonSteam))
                assertNull(SteamWindow.GePrompt.forPhase(dir, nonSteam, phase))
            }
        }
        for (bad in listOf("", "running\n", "unknown", "waiting".repeat(20))) {
            status.writeText(bad)
            assertNull(SteamWindow.read(dir, witcher))
        }
        status.delete()
        val other = File(temp, "other").apply { writeText("running") }
        Files.createSymbolicLink(status.toPath(), other.toPath())
        assertNull(SteamWindow.read(dir, witcher))
        val marker = File(dir, "steam-close")
        Files.createSymbolicLink(marker.toPath(), other.toPath())
        assertFalse(SteamWindow.requestClose(dir))
        assertEquals("running", other.readText())
        marker.delete()
        assertTrue(SteamWindow.requestClose(dir))
        assertTrue(SteamWindow.requestClose(dir))
        assertEquals(0L, marker.length())
    }

    @Test fun `both GE prompts allow exactly one empty reply in this launch`(@TempDir temp: File) {
        for (gameId in listOf(SteamWindow.key("292030"), SteamWindow.key("2523770"))) {
            for (phase in listOf(SteamWindow.Phase.GE_SELECT, SteamWindow.Phase.GE_INSTALL)) {
                for (accept in listOf(true, false)) {
                    val dir = File(temp, "${gameId.removePrefix("steam:")}-${phase.wire}-$accept").apply { mkdir() }
                    File(dir, "steam-contained").writeText(phase.wire)
                    val prompt = checkNotNull(SteamWindow.GePrompt.forPhase(dir, gameId, phase))
                    val marker = if (accept) "steam-${phase.wire}" else "steam-ge-skip"
                    assertTrue(prompt.answer(accept))
                    assertEquals(setOf("steam-contained", marker), dir.list()!!.toSet())
                    val reply = File(dir, marker)
                    assertTrue(reply.isFile)
                    assertEquals(0L, reply.length())
                    assertTrue(reply.delete())
                    // The guest consumed the marker. A stale Activity still cannot send a second choice.
                    assertFalse(prompt.answer(!accept))
                    assertEquals(listOf("steam-contained"), dir.list()!!.toList())
                }
            }
        }
    }

    @Test fun `GE replies reject changed prompts and pending close or prior decisions`(@TempDir dir: File) {
        val status = File(dir, "steam-contained")
        val prompt = checkNotNull(SteamWindow.GePrompt.forPhase(dir, "steam:292030", SteamWindow.Phase.GE_SELECT))
        for (value in listOf("ge-install", "ge-download", "ge-select\n", "waiting", "prompt")) {
            status.writeText(value)
            assertFalse(prompt.answer(true))
            assertFalse(prompt.answer(false))
            assertEquals(listOf("steam-contained"), dir.list()!!.toList())
        }
        status.writeText("ge-select")
        for (name in listOf("steam-close", "steam-ge-install", "steam-ge-skip", "steam-ge-select")) {
            val other = File(dir, name)
            Files.createSymbolicLink(other.toPath(), File(dir, "absent").toPath())
            assertFalse(prompt.answer(true))
            assertFalse(prompt.answer(false))
            assertTrue(other.delete())
        }
        assertTrue(SteamWindow.requestClose(dir))
        assertFalse(prompt.answer(true))
        assertEquals(setOf("steam-contained", "steam-close"), dir.list()!!.toSet())
    }

    @Test fun `errors after a compositor frame still give a meaningful fallback`() {
        val key = SteamWindow.key("42")
        assertNull(windowExitReason(key, 0, true))
        assertTrue(windowExitReason(key, 77, true)!!.contains("already in use"))
        assertTrue(windowExitReason(key, 76, false)!!.contains("installed"))
        assertTrue(windowExitReason(key, 78, false)!!.contains("display"))
        val witcher = SteamWindow.key("292030")
        assertTrue(windowExitReason(witcher, 81, false)!!.contains("4 GB"))
        assertTrue(windowExitReason(witcher, 82, true)!!.contains("Properties → Compatibility"))
        assertTrue(windowExitReason(witcher, 83, true)!!.contains("untouched"))
        assertFalse(windowExitReason("omacalc.desktop", 77, true)!!.contains("Steam"))
        assertEquals(0.6f, GameGraphics.Upscaling(true, 60).sharpness)
        assertEquals(1f, GameGraphics.Upscaling(true, 160).sharpness)
    }

    @Test fun `game and desktop share one audio output in either launch order`(@TempDir temp: File) {
        for (order in listOf(listOf("game", "desktop"), listOf("desktop", "game"))) {
            val audio = AudioOwners()
            val started = mutableListOf<Pair<NativeAudio, NativeAudio?>>()
            fun attach(owner: String) = audio.acquire(owner, { NativeAudio(temp) {} }) { new, old -> started += new to old }
            order.forEach { attach(it) }
            attach("game")
            assertEquals(1, started.size)
            assertNull(audio.release(order.first()))
            assertNull(audio.release("calculator"))
            assertSame(started.single().first, audio.release(order.last())?.process)
            attach("next")
            assertSame(started.first().first, started.last().second)
            assertNotSame(started.first().first, started.last().first)
            assertNotNull(audio.release("next"))
        }
    }
}
