package com.phoshdroid.app.launch

import com.phoshdroid.app.DirectGame
import com.phoshdroid.app.GameGraphics
import com.phoshdroid.app.GameRenderer
import com.phoshdroid.app.proot.ProotCommandBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GameRuntimeTest {
    private val runtime = "home-0123456789abcdef"
    private val prefix = "/data/user/0/com.phoshdroid.home/files/usr"
    private val nativeDir = "/data/app/test/lib/arm64"

    @Test
    fun `defaults to proot and accepts only known wire names`() {
        assertEquals(GameRuntime.PROOT, GameRuntime.saved(null))
        assertEquals(GameRuntime.PROOT, GameRuntime.saved(""))
        assertEquals(GameRuntime.PROOT, GameRuntime.saved("NATIVE"))
        assertEquals(GameRuntime.PROOT, GameRuntime.saved("proot"))
        assertEquals(GameRuntime.NATIVE, GameRuntime.saved("native"))
    }

    @Test
    fun `requires primary arm64 abi and default omarchy distro for native`() {
        assertTrue(GameRuntime.nativePlatform(arrayOf("arm64-v8a")))
        assertFalse(GameRuntime.nativePlatform(arrayOf("x86_64", "arm64-v8a")))
        assertFalse(GameRuntime.nativePlatform(emptyArray()))

        assertEquals(
            GameRuntime.NATIVE,
            GameRuntime.resolve("com.phoshdroid.app", "native", "omarchy", executable = true, arm64Primary = true),
        )
        assertEquals(
            GameRuntime.NATIVE,
            GameRuntime.resolve("com.phoshdroid.home", "native", "omarchy", executable = true, arm64Primary = true),
        )
        assertEquals(
            GameRuntime.PROOT,
            GameRuntime.resolve("com.phoshdroid.app", "proot", "omarchy", executable = true, arm64Primary = true),
        )
        assertEquals(
            GameRuntime.PROOT,
            GameRuntime.resolve("com.phoshdroid.home", "proot", "omarchy", executable = true, arm64Primary = true),
        )
        assertEquals(
            GameRuntime.PROOT,
            GameRuntime.resolve("com.phoshdroid.app", "native", "omarchy-v75", executable = true, arm64Primary = true),
        )
        assertEquals(
            GameRuntime.PROOT,
            GameRuntime.resolve("com.phoshdroid.tensorfold", "native", "omarchy", executable = true, arm64Primary = true),
        )
        assertEquals(
            GameRuntime.PROOT,
            GameRuntime.resolve("com.phoshdroid.pc", "native", "omarchy", executable = true, arm64Primary = true),
        )
        assertEquals(
            GameRuntime.PROOT,
            GameRuntime.resolve("com.phoshdroid.app", "native", "omarchy", executable = false, arm64Primary = true),
        )
        assertEquals(
            GameRuntime.PROOT,
            GameRuntime.resolve("com.phoshdroid.app", "native", "omarchy", executable = true, arm64Primary = false),
        )
    }

    @Test
    fun `native game command accepts both default omdroid and home preview files directories`() {
        val appCmd = GameRuntime.nativeGameCommand(
            nativeDir,
            "/data/user/0/com.phoshdroid.app/files/usr",
            runtime,
            share = false,
            program = listOf("/bin/true"),
        )
        assertEquals("/data/user/0/com.phoshdroid.app/files", appCmd[2])
        val legacyDataCmd = GameRuntime.nativeGameCommand(
            nativeDir,
            "/data/data/com.phoshdroid.app/files/usr",
            runtime,
            share = true,
            program = listOf("/bin/true"),
        )
        assertEquals("/data/data/com.phoshdroid.app/files", legacyDataCmd[2])
        assertEquals("share", legacyDataCmd[5])
        assertThrows(IllegalArgumentException::class.java) {
            GameRuntime.nativeGameCommand(
                nativeDir,
                "/data/user/0/com.phoshdroid.tensorfold/files/usr",
                runtime,
                share = false,
                program = listOf("/bin/true"),
            )
        }
    }

    @Test
    fun `native game runtime applies only to private game windows and keeps other sessions on proot`() {
        val builder = ProotCommandBuilder(
            nativeLibDir = nativeDir,
            prefixDir = prefix,
            distroName = "omarchy",
            runtimeName = runtime,
            gameRuntime = GameRuntime.NATIVE,
        )

        val steamCmd = builder.buildGameCommand(
            "292030",
            DirectGame.Graphics("60", true, DirectGame.Resolution.PERFORMANCE),
            share = false,
            mode = GameGraphics.Compatibility.WAYLAND,
        )
        assertEquals(
            listOf(
                "$nativeDir/libomdroid-native.so",
                "--android",
                "/data/user/0/com.phoshdroid.home/files",
                runtime,
                "game",
                "private",
                "/usr/bin/dbus-run-session",
                "--",
                "/usr/bin/python3",
                "/etc/phoshdroid/complete/steam_contained.py",
                "292030",
                "60",
                "hud",
                "wayland",
            ),
            steamCmd,
        )

        val powderCmd = builder.buildPowderCommand(GameRenderer.GLES, share = true)
        assertEquals("game", powderCmd[4])
        assertEquals("share", powderCmd[5])
        assertEquals(listOf("powder", "opengles2", "off"), powderCmd.takeLast(3))

        // Desktop, ordinary Linux windows, headless agent and broker remain on PRoot.
        assertEquals("$nativeDir/libproot.so", builder.buildLoginCommand("/etc/phoshdroid/start.sh").first())
        assertEquals("$nativeDir/libproot.so", builder.buildWindowCommand("omacalc.desktop").first())
        assertEquals("$nativeDir/libproot.so", builder.buildRootBrokerCommand().first())
        assertEquals("$nativeDir/libproot.so", builder.buildHeadlessCommand(prepareStorage = false).first())
    }

    @Test
    fun `native game environment strips proot vars and host native lib dir while keeping guest libs`() {
        val builder = ProotCommandBuilder(
            nativeLibDir = nativeDir,
            prefixDir = prefix,
            distroName = "omarchy",
            runtimeName = runtime,
            gameRuntime = GameRuntime.NATIVE,
        )
        val env = builder.buildGameEnvironment(
            share = false,
            gpu = GpuMode.KGSL,
            source = "auto",
            graphics = DirectGame.Graphics("60", false, DirectGame.Resolution.PERFORMANCE),
        )
        assertEquals("native", env["OMDROID_RUNTIME"])
        assertEquals("1", env["OMARCHY_PROOT"])
        assertEquals("1", env["OMDROID_GAME_WINDOW"])
        assertEquals("tcp:127.0.0.1:4715", env["PULSE_SERVER"])
        assertEquals("960", env["OMARCHY_OUTPUT_WIDTH"])
        assertEquals("540", env["OMARCHY_OUTPUT_HEIGHT"])
        assertTrue(env.keys.none { it.startsWith("PROOT_") })
        val ld = env.getValue("LD_LIBRARY_PATH").split(':')
        assertFalse(nativeDir in ld)
        assertEquals("/etc/phoshdroid/lib", ld.first())
        assertTrue("/opt/omarchy-android/mesa/root/usr/lib" in ld)
        assertNull(env["OMDROID_HOME"])
    }

    @Test
    fun `rejects invalid files path or runtime name for native game command`() {
        assertThrows(IllegalArgumentException::class.java) {
            GameRuntime.nativeGameCommand(nativeDir, "/tmp/usr", runtime, false, listOf("/bin/true"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GameRuntime.nativeGameCommand(nativeDir, prefix, "omarchy-runtime", false, listOf("/bin/true"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GameRuntime.nativeGameCommand(nativeDir, prefix, runtime, false, listOf("relative"))
        }
    }
}
