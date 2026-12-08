package com.phoshdroid.app.ai

import com.phoshdroid.app.AgentRuntimeRecovery
import com.phoshdroid.app.launch.GuestRootUpdate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

class AgentRuntimeRecoveryTest {
    @TempDir
    lateinit var tempDir: File

    private fun writeFile(root: File, rel: String, text: String): File =
        File(root, rel).apply {
            parentFile!!.mkdirs()
            writeText(text)
        }

    @Test
    fun `moves incompatible rootfs aside without deleting it and preserves models chats and workspace`() {
        val parent = File(tempDir, "installed-rootfs").apply { mkdirs() }
        val activeRoot = File(parent, "omarchy").apply { mkdirs() }
        writeFile(activeRoot, ".extraction_complete", "versionCode=36\nasset=rootfs-agent.bin\n")
        writeFile(activeRoot, "home/omarchy/models/qwen4/weights.gguf", "big-weights")
        writeFile(activeRoot, "home/omarchy/.local/share/tensorfold/chats/c1.json", """{"id":"c1"}""")
        writeFile(activeRoot, "home/omarchy/.local/share/tensorfold/ui-prefs.json", """{"theme":"paper"}""")
        writeFile(activeRoot, "home/omarchy/workspace/notes.md", "keep me")
        writeFile(activeRoot, "home/omarchy/other-file.txt", "still in backup")

        val result =
            AgentRuntimeRecovery.recover(
                activeRoot = activeRoot,
                requiredFreeBytes = 1024L,
                availableBytes = { 4096L },
                stamp = "1700000000",
            ) { root ->
                // Fresh extraction creates a new rootfs with an empty models dir and a default workspace README.
                assertFalse(root.exists(), "Old root must be moved aside before fresh extraction")
                writeFile(root, ".extraction_complete", "versionCode=45\nasset=rootfs-agent.bin\n")
                writeFile(root, "usr/bin/bash", "new-bash")
                writeFile(root, "usr/bin/python3", "new-python3")
                File(root, "home/omarchy/models").mkdirs()
                writeFile(root, "home/omarchy/workspace/README.txt", "default readme")
                true
            }

        assertEquals(activeRoot, result.activeRoot)
        assertEquals(File(parent, "omarchy-backup-1700000000"), result.backupRoot)
        assertTrue(result.backupRoot.isDirectory, "Old rootfs backup must never be deleted")
        assertEquals("still in backup", File(result.backupRoot, "home/omarchy/other-file.txt").readText())

        // Fresh system binaries are active, and all three user directories were moved into the fresh root.
        assertEquals("new-bash", File(activeRoot, "usr/bin/bash").readText())
        assertEquals("big-weights", File(activeRoot, "home/omarchy/models/qwen4/weights.gguf").readText())
        assertEquals("""{"id":"c1"}""", File(activeRoot, "home/omarchy/.local/share/tensorfold/chats/c1.json").readText())
        assertEquals("""{"theme":"paper"}""", File(activeRoot, "home/omarchy/.local/share/tensorfold/ui-prefs.json").readText())
        assertEquals("keep me", File(activeRoot, "home/omarchy/workspace/notes.md").readText())
        assertEquals("default readme", File(activeRoot, "home/omarchy/workspace/README.txt").readText())
        assertEquals(AgentRuntimeRecovery.PRESERVED_RELATIVE_PATHS, result.preservedPaths)

        // Backup directory name does not collide with GuestRootUpdate's active root selection or reset regex.
        val update = GuestRootUpdate(parent, "omarchy")
        assertEquals(activeRoot, update.activeRoot())
    }

    @Test
    fun `rolls backup back into place if fresh extraction fails so user data is never lost`() {
        val parent = File(tempDir, "installed-rootfs").apply { mkdirs() }
        val activeRoot = File(parent, "omarchy").apply { mkdirs() }
        writeFile(activeRoot, "home/omarchy/models/m1/model.bin", "precious-weights")
        writeFile(activeRoot, "home/omarchy/.local/share/tensorfold/chats/c1.json", "precious-chat")
        writeFile(activeRoot, "home/omarchy/workspace/work.py", "precious-code")

        assertThrows(IllegalStateException::class.java) {
            AgentRuntimeRecovery.recover(
                activeRoot = activeRoot,
                requiredFreeBytes = 1024L,
                availableBytes = { 4096L },
                stamp = "1700000001",
            ) { root ->
                // Simulate a partial extraction that fails halfway through.
                writeFile(root, "usr/bin/partial", "incomplete")
                error("simulated extraction IO error")
            }
        }

        // Original root and all user data are back at activeRoot; partial extraction was moved aside.
        assertEquals("precious-weights", File(activeRoot, "home/omarchy/models/m1/model.bin").readText())
        assertEquals("precious-chat", File(activeRoot, "home/omarchy/.local/share/tensorfold/chats/c1.json").readText())
        assertEquals("precious-code", File(activeRoot, "home/omarchy/workspace/work.py").readText())
        assertTrue(File(parent, "omarchy-failed-1700000001").isDirectory)
        assertFalse(File(parent, "omarchy-backup-1700000001").exists())
    }

    @Test
    fun `refuses before moving rootfs when storage space is insufficient`() {
        val parent = File(tempDir, "installed-rootfs").apply { mkdirs() }
        val activeRoot = File(parent, "omarchy").apply { mkdirs() }
        writeFile(activeRoot, "home/omarchy/workspace/doc.txt", "intact")

        assertThrows(IllegalStateException::class.java) {
            AgentRuntimeRecovery.recover(
                activeRoot = activeRoot,
                requiredFreeBytes = 3_000_000_000L,
                availableBytes = { 500_000_000L },
                stamp = "1700000002",
            ) {
                error("extractFresh must not run when space precheck fails")
            }
        }

        assertTrue(activeRoot.isDirectory)
        assertEquals("intact", File(activeRoot, "home/omarchy/workspace/doc.txt").readText())
        assertFalse(File(parent, "omarchy-backup-1700000002").exists())
    }

    @Test
    fun `rejects symlink rootfs and skips symlink user directories without following them`() {
        val parent = File(tempDir, "installed-rootfs").apply { mkdirs() }
        val outside = File(tempDir, "outside").apply { mkdirs() }
        writeFile(outside, "secret.txt", "do not move")
        val linkRoot = File(parent, "omarchy")
        Files.createSymbolicLink(linkRoot.toPath(), outside.toPath())

        assertThrows(IllegalStateException::class.java) {
            AgentRuntimeRecovery.recover(
                activeRoot = linkRoot,
                requiredFreeBytes = 100L,
                availableBytes = { 1000L },
                stamp = "1700000003",
            ) { true }
        }
        assertEquals("do not move", File(outside, "secret.txt").readText())

        // Now test a real root containing a symlinked workspace dir.
        Files.delete(linkRoot.toPath())
        val realRoot = File(parent, "omarchy").apply { mkdirs() }
        File(realRoot, "home/omarchy").mkdirs()
        Files.createSymbolicLink(File(realRoot, "home/omarchy/workspace").toPath(), outside.toPath())

        val result =
            AgentRuntimeRecovery.recover(
                activeRoot = realRoot,
                requiredFreeBytes = 100L,
                availableBytes = { 1000L },
                stamp = "1700000004",
            ) { root ->
                root.mkdirs()
                true
            }
        assertTrue(result.preservedPaths.isEmpty())
        assertEquals("do not move", File(outside, "secret.txt").readText())
    }

    @Test
    fun `only standalone tensorfold flavour triggers standalone recovery`() {
        assertTrue(AgentRuntimeRecovery.isStandaloneAgentFlavour("tensorfold"))
        assertFalse(AgentRuntimeRecovery.isStandaloneAgentFlavour("omdroid"))
    }
}
