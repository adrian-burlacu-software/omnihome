package com.phoshdroid.app.proot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RootBrokerAuthTest {
    private fun builder() = ProotCommandBuilder(nativeLibDir = "/native", prefixDir = "/prefix", distroName = "omarchy")

    @Test
    fun `guest unprivileged shell invocation strips all broker token env vars and argv flags`() {
        val b = builder()
        val rawCmd = b.buildLoginCommand("/etc/phoshdroid/start.sh")
        val poisonedGuestCmd =
            rawCmd +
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
            mapOf("HOME" to "/home/omarchy", "XDG_RUNTIME_DIR" to "/run/user/1000") +
                mapOf(
                    RootBrokerAuth.ENV_TOKEN_VALUE to "deadbeef".repeat(8),
                    RootBrokerAuth.ENV_TOKEN_FILE to "/run/user/1000/omdroid-root.token",
                    RootBrokerAuth.ENV_REQUIRE_TOKEN to "1",
                )

        val runner = SanitizedGuestProcessRunner()
        val pb = runner.buildProcessBuilder(poisonedGuestCmd, poisonedGuestEnv)

        assertEquals(rawCmd, pb.command())
        assertEquals(listOf("/bin/bash", "/etc/phoshdroid/start.sh"), pb.command().takeLast(2))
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
}
