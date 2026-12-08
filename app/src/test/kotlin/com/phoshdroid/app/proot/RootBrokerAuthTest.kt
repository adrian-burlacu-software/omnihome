package com.phoshdroid.app.proot

import com.phoshdroid.app.launch.SessionKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class RootBrokerAuthTest {
    @TempDir
    lateinit var tempDir: File

    private fun builder() = ProotCommandBuilder(nativeLibDir = "/native", prefixDir = "/prefix", distroName = "omarchy")

    @Test
    fun `AI broker argv requires token at the runtime token path and never carries the secret value`() {
        val base = builder().buildRootBrokerCommand(bindSdcard = false)
        val aiBroker = RootBrokerAuth.buildBrokerCommand(base, SessionKind.AI)

        assertEquals(
            base + listOf("--require-token", "--token-file", "/run/user/1000/omdroid-root.token"),
            aiBroker,
        )
        assertEquals(
            listOf(
                "/usr/bin/python3",
                ProotCommandBuilder.BROKER_SCRIPT,
                "--require-token",
                "--token-file",
                "/run/user/1000/omdroid-root.token",
            ),
            aiBroker.takeLast(5),
        )
        assertTrue(aiBroker.contains("/prefix/tmp/omarchy-runtime:/run/user/1000"))
        assertFalse(aiBroker.any { it.startsWith("--token=") || it == "--token" })
    }

    @Test
    fun `desktop broker argv and environment stay unchanged without token enforcement`() {
        val b = builder()
        val baseCmd = b.buildRootBrokerCommand(bindSdcard = true)
        val desktopCmd = RootBrokerAuth.buildBrokerCommand(baseCmd, SessionKind.DESKTOP)

        assertEquals(baseCmd, desktopCmd)
        assertFalse(desktopCmd.contains("--require-token"))
        assertFalse(desktopCmd.contains("--token-file"))

        val poisonedBaseEnv =
            b.buildEnvironment(width = 1920, height = 1080, scale = 2, refreshMhz = 120_000) +
                mapOf(
                    RootBrokerAuth.ENV_TOKEN_VALUE to "deadbeef".repeat(8),
                    RootBrokerAuth.ENV_TOKEN_FILE to RootBrokerAuth.GUEST_TOKEN_PATH,
                    RootBrokerAuth.ENV_REQUIRE_TOKEN to "1",
                )
        val desktopEnv = RootBrokerAuth.buildBrokerEnvironment(poisonedBaseEnv, SessionKind.DESKTOP)

        for (key in RootBrokerAuth.SENSITIVE_TOKEN_ENV_KEYS) {
            assertFalse(desktopEnv.containsKey(key), "desktop broker env must not contain $key")
        }
        assertEquals("Hyprland", desktopEnv["XDG_CURRENT_DESKTOP"])
    }

    @Test
    fun `AI broker environment sets token file path and requirement while stripping raw token value`() {
        val baseEnv =
            builder().buildHeadlessEnvironment(bindSdcard = false) +
                mapOf(RootBrokerAuth.ENV_TOKEN_VALUE to "secret-should-never-pass")
        val brokerEnv = RootBrokerAuth.buildBrokerEnvironment(baseEnv, SessionKind.AI)

        assertEquals("/run/user/1000/omdroid-root.token", brokerEnv[RootBrokerAuth.ENV_TOKEN_FILE])
        assertEquals("1", brokerEnv[RootBrokerAuth.ENV_REQUIRE_TOKEN])
        assertFalse(brokerEnv.containsKey(RootBrokerAuth.ENV_TOKEN_VALUE))
        assertEquals("/run/user/1000", brokerEnv["XDG_RUNTIME_DIR"])
    }

    @Test
    fun `guest unprivileged shell invocation strips all broker token env vars and argv flags`() {
        val b = builder()
        val rawHeadlessCmd = b.buildHeadlessCommand(bindSdcard = false)
        val poisonedGuestCmd =
            rawHeadlessCmd +
                listOf(
                    "--require-token",
                    "--token-file",
                    "/run/user/1000/omdroid-root.token",
                    "--token-file=/run/user/1000/omdroid-root.token",
                    "--token",
                    "deadbeef".repeat(8),
                    "--token=cafebabe",
                )
        val poisonedGuestEnv =
            b.buildHeadlessEnvironment(bindSdcard = false) +
                mapOf(
                    RootBrokerAuth.ENV_TOKEN_VALUE to "deadbeef".repeat(8),
                    RootBrokerAuth.ENV_TOKEN_FILE to "/run/user/1000/omdroid-root.token",
                    RootBrokerAuth.ENV_REQUIRE_TOKEN to "1",
                )

        val runner = SanitizedGuestProcessRunner()
        val pb = runner.buildProcessBuilder(poisonedGuestCmd, poisonedGuestEnv)

        assertEquals(rawHeadlessCmd, pb.command())
        assertEquals(listOf("/bin/bash", ProotCommandBuilder.HEADLESS_AI_SCRIPT), pb.command().takeLast(2))
        for (key in RootBrokerAuth.SENSITIVE_TOKEN_ENV_KEYS) {
            assertNull(pb.environment()[key], "guest process builder must strip $key")
        }
        assertEquals("/home/omarchy", pb.environment()["HOME"])
        assertEquals("/run/user/1000", pb.environment()["XDG_RUNTIME_DIR"])

        // Also verify against a real spawned child process that no token env var reaches /bin/sh.
        val result =
            runner.run(
                command = listOf("/bin/sh", "-c", "env"),
                environment = poisonedGuestEnv,
            )
        assertEquals(0, result.exitCode, result.output)
        for (key in RootBrokerAuth.SENSITIVE_TOKEN_ENV_KEYS) {
            assertFalse(result.output.lines().any { it.startsWith("$key=") }, "spawned child leaked $key")
        }
    }

    @Test
    fun `writeFreshToken creates a 0600 32-byte random hex token file and rejects symlinks`() {
        val runtimeDir = File(tempDir, "tmp/omarchy-runtime")

        val token1 = RootBrokerAuth.writeFreshToken(runtimeDir)
        val tokenFile = RootBrokerAuth.tokenFile(runtimeDir)

        assertEquals(File(runtimeDir, "omdroid-root.token"), tokenFile)
        assertTrue(tokenFile.isFile)
        assertEquals(64, token1.length)
        assertTrue(token1.matches(Regex("^[0-9a-f]{64}$")), token1)
        assertEquals("$token1\n", tokenFile.readText(Charsets.US_ASCII))
        assertEquals(
            "rw-------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(tokenFile.toPath())),
        )
        assertEquals(
            "rwx------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(runtimeDir.toPath())),
        )
        assertTrue(
            runtimeDir.listFiles().orEmpty().none { it.name.contains(".tmp.") },
            "atomic write must leave no temporary files",
        )

        val token2 = RootBrokerAuth.writeFreshToken(runtimeDir)
        assertNotEquals(token1, token2, "each session launch must receive a fresh random token")
        assertEquals("$token2\n", tokenFile.readText(Charsets.US_ASCII))

        RootBrokerAuth.clearToken(runtimeDir)
        assertFalse(tokenFile.exists())

        // Symlinked target file must fail closed.
        val decoy = File(tempDir, "decoy").apply { writeText("keep") }
        Files.createSymbolicLink(tokenFile.toPath(), decoy.toPath())
        assertThrows(IllegalStateException::class.java) {
            RootBrokerAuth.writeFreshToken(runtimeDir)
        }
        // clearToken must not follow or remove symlinked targets.
        RootBrokerAuth.clearToken(runtimeDir)
        assertTrue(Files.isSymbolicLink(tokenFile.toPath()))
        assertEquals("keep", decoy.readText())
    }
}
