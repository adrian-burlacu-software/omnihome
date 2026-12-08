package com.phoshdroid.app.proot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

class RootBrokerCommandTest {

    private fun builder(filesDir: String? = null) =
        ProotCommandBuilder(
            nativeLibDir = "/native",
            prefixDir = "/prefix",
            distroName = "omarchy",
            filesDir = filesDir,
        )

    /**
     * The login command with exactly the three documented differences applied:
     * `-i 1000:1000` -> `-0`, the work directory -> `/root`, and the program ->
     * the broker. Anything else differing means the two proots are not looking
     * at the same guest.
     */
    private fun loginAsBroker(): MutableList<String> = sessionAsBroker(builder().buildLoginCommand("/etc/phoshdroid/start.sh"))

    /** [session] (a desktop or headless session command) with the three documented differences applied. */
    private fun sessionAsBroker(session: List<String>): MutableList<String> {
        val expected = session.toMutableList()
        val identity = expected.indexOf("-i")
        expected[identity] = "-0"
        expected.removeAt(identity + 1)
        expected[expected.indexOf("-w") + 1] = "/root"
        val shell = expected.indexOf("/bin/bash")
        expected[shell] = "/usr/bin/python3"
        expected[shell + 1] = ProotCommandBuilder.BROKER_SCRIPT
        return expected
    }

    @Test
    fun `root broker command is the login command with fake root, a root workdir and the broker program`() {
        assertEquals(loginAsBroker(), builder().buildRootBrokerCommand())
    }

    @Test
    fun `agent session broker matches headless sandbox plumbing without exposing agent-only storage binds`() {
        // ProotService starts this broker for the headless session too: same rootfs, base binds
        // and shared /tmp as that session, so its sudo reaches /tmp/omdroid-root/sock. The
        // headless-only models and agent-state binds stay out of the broker so root commands
        // cannot mutate externalized weights or chats.
        // The models bind is withheld while the external tree is empty, so give the layout a
        // populated one: this test is about which binds the broker must NOT inherit.
        val storage = Files.createTempDirectory("broker-storage").toFile()
        assertTrue(File(storage, "models/agent/qwen4").mkdirs())
        assertTrue(File(storage, "agent-state").mkdirs())
        val agentBindSpecs =
            setOf(
                "${storage.absolutePath}/models/agent:/home/omarchy/models",
                "${storage.absolutePath}/agent-state:/home/omarchy/.local/share/tensorfold",
            )
        for (share in listOf(false, true)) {
            val headless = builder(filesDir = storage.absolutePath).buildHeadlessCommand(bindSdcard = share)
            val broker = builder(filesDir = storage.absolutePath).buildRootBrokerCommand(bindSdcard = share)

            val headlessWithoutAgentBinds = mutableListOf<String>()
            var i = 0
            while (i < headless.size) {
                if (headless[i] == "-b" && i + 1 < headless.size && headless[i + 1] in agentBindSpecs) {
                    i += 2
                } else {
                    headlessWithoutAgentBinds += headless[i]
                    i++
                }
            }

            assertEquals(sessionAsBroker(headlessWithoutAgentBinds), broker)
            assertTrue(headless.contains("/prefix/tmp:/tmp") && broker.contains("/prefix/tmp:/tmp"))
            for (spec in agentBindSpecs) {
                assertTrue(headless.contains(spec), "headless must bind $spec")
                assertFalse(broker.contains(spec), "root broker must not bind $spec")
            }
        }
    }

    @Test
    fun `root broker runs as fake root and never as the session uid`() {
        val broker = builder().buildRootBrokerCommand()

        assertEquals(1, broker.count { it == "-0" })
        assertFalse(broker.contains("-i"))
        assertFalse(broker.contains("1000:1000"))
    }

    @Test
    fun `root broker shares the guest tmp so the sudo client can reach its socket`() {
        val broker = builder().buildRootBrokerCommand()

        assertTrue(broker.contains("/prefix/tmp:/tmp"))
        assertTrue(broker.contains(ProotCommandBuilder.BROKER_SCRIPT))
        assertTrue(broker.contains("/usr/bin/python3"))
    }

    @Test
    fun `root broker keeps the same rootfs and the same proc shadows`() {
        val broker = builder().buildRootBrokerCommand()

        assertTrue(broker.contains("/prefix/var/lib/proot-distro/installed-rootfs/omarchy"))
        assertTrue(broker.contains("/prefix/var/lib/proot-distro/installed-rootfs/omarchy/etc/phoshdroid/fake-proc/stat:/proc/stat"))
        assertTrue(broker.contains("--kill-on-exit"))
    }

    @Test
    fun `root broker follows the sdcard bind like the session`() {
        val broker = builder().buildRootBrokerCommand(bindSdcard = true)

        assertTrue(broker.contains("/sdcard:/home/omarchy/Phone"))
        assertTrue(broker.contains("/sdcard:/sdcard"))
    }

    @Test
    fun `login command still runs the session script as uid 1000`() {
        val login = builder().buildLoginCommand("/etc/phoshdroid/start.sh")

        assertTrue(login.contains("-i"))
        assertTrue(login.contains("1000:1000"))
        assertEquals(listOf("/bin/bash", "/etc/phoshdroid/start.sh"), login.takeLast(2))
    }
}
