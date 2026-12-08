package com.phoshdroid.app.storage

import com.phoshdroid.app.ai.ModelCatalogue
import com.phoshdroid.app.ai.ModelEntry
import com.phoshdroid.app.launch.GuestRootUpdate
import com.phoshdroid.app.proot.ProotCommandBuilder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class AgentStorageIsolationTest {
    @TempDir
    lateinit var tempDir: File

    private val lockedDirsToCleanup = mutableListOf<File>()

    @AfterEach
    fun unlockTempDirectoriesForCleanup() {
        for (dir in lockedDirsToCleanup) {
            if (dir.exists()) {
                runCatching { AgentModelsLock.unlockForWrite(dir) }
            }
        }
        lockedDirsToCleanup.clear()
    }

    private fun appFixture(): Triple<File, File, File> {
        val filesDir = File(tempDir, "app/files").apply { mkdirs() }
        val prefixDir = File(filesDir, "usr").apply { mkdirs() }
        val installedRootfs = File(prefixDir, "var/lib/proot-distro/installed-rootfs").apply { mkdirs() }
        val rootfs = File(installedRootfs, "omarchy").apply { mkdirs() }
        lockedDirsToCleanup += File(filesDir, AgentStorageLayout.MODELS_DIR_RELATIVE)
        lockedDirsToCleanup += File(rootfs, AgentStorageLayout.ROOTFS_MODELS_RELATIVE)
        return Triple(filesDir, prefixDir, rootfs)
    }

    private fun writeFile(
        root: File,
        relative: String,
        content: String,
    ): File =
        File(root, relative).apply {
            parentFile!!.mkdirs()
            writeText(content)
        }

    private fun sampleModel(
        id: String = "qwen35-9b-mlx4",
        name: String = "Qwen3.5-9B",
        path: String = "Qwen3.5-9B-MLX-4bit",
    ) = ModelEntry(
        id = id,
        name = name,
        arch = "qwen35_hybrid",
        weightsGib = 5.57,
        path = path,
        status = ModelEntry.STATUS_VERIFIED_ADRENO_840,
        licence = "Apache-2.0",
    )

    // ---- Layout derivation -------------------------------------------------------------------

    @Test
    fun `layout derives app-private models and agent-state directories from production usr prefix and rootfs`() {
        val (filesDir, prefixDir, rootfs) = appFixture()

        val fromPrefix = AgentStorageLayout.fromPrefixDir(prefixDir)
        assertEquals(filesDir, fromPrefix.filesDir)
        assertEquals(File(filesDir, "models/agent"), fromPrefix.modelsDir)
        assertEquals(File(filesDir, "agent-state"), fromPrefix.agentStateDir)

        val fromRootfs = AgentStorageLayout.fromRootfsDir(rootfs)
        assertEquals(fromPrefix, fromRootfs)

        // Synthetic test paths stay self-contained and never climb to filesystem root.
        val synthetic = AgentStorageLayout.fromPrefixDir(File("/prefix"))
        assertEquals(File("/prefix/models/agent"), synthetic.modelsDir)
        assertEquals(File("/prefix/agent-state"), synthetic.agentStateDir)
        assertNull(AgentStorageLayout.fromRootfsDir(File(tempDir, "flat-rootfs")))
    }

    // ---- Read-only lock enforcement ----------------------------------------------------------

    @Test
    fun `models directory locked read-only rejects writes and deletes while allowing reads`() {
        val (filesDir, _, _) = appFixture()
        val layout = AgentStorageLayout(filesDir)
        val weightFile = writeFile(layout.modelsDir, "Qwen3.5-9B-MLX-4bit/model.safetensors", "weight-bytes")
        val stagingFile = writeFile(layout.modelsDir, ".staging/Qwen3.5-2B-MLX-4bit/model.part", "partial")

        AgentModelsLock.lockReadOnly(layout.modelsDir)

        assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir))
        assertEquals("r-xr-xr-x", PosixFilePermissions.toString(Files.getPosixFilePermissions(layout.modelsDir.toPath())))
        assertEquals(
            "r-xr-xr-x",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(weightFile.parentFile!!.toPath())),
        )
        assertEquals("r--r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(weightFile.toPath())))
        // Reads succeed (required for llama-server mmap and vulkan_tf).
        assertEquals("weight-bytes", weightFile.readText())
        // Staging directory stays writable for host downloads.
        stagingFile.appendText("-more")
        assertEquals("partial-more", stagingFile.readText())

        // On non-root Linux/Android (no CAP_DAC_OVERRIDE), kernel DAC blocks all write attempts.
        assumeFalse(
            Files.isWritable(layout.modelsDir.toPath()),
            "POSIX DAC read-only enforcement check requires a non-root process",
        )
        assertThrows(AccessDeniedException::class.java) {
            Files.createFile(File(layout.modelsDir, "unauthorized.txt").toPath())
        }
        assertThrows(IOException::class.java) {
            weightFile.writeText("corrupted")
        }
        assertThrows(AccessDeniedException::class.java) {
            Files.delete(weightFile.toPath())
        }
        assertEquals("weight-bytes", weightFile.readText())

        // Host mutations can unlock cleanly and re-lock even if an operation throws.
        assertThrows(IllegalStateException::class.java) {
            AgentModelsLock.withWritable(layout.modelsDir) {
                weightFile.writeText("host-updated")
                error("abort mid-update")
            }
        }
        assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir))
        assertEquals("host-updated", weightFile.readText())
    }

    // ---- ProotCommandBuilder headless vs desktop isolation -----------------------------------

    @Test
    fun `headless command binds filesDir models read-only and agent-state while desktop stays untouched`() {
        val (filesDir, prefixDir, rootfs) = appFixture()
        val legacyWeight = writeFile(rootfs, "home/omarchy/models/Qwen3.5-9B-MLX-4bit/weights.bin", "legacy-weights")
        writeFile(rootfs, "home/omarchy/.local/share/tensorfold/chats/abc123.json", """{"id":"abc123","title":"Hi","messages":[]}""")
        writeFile(rootfs, "home/omarchy/.local/share/tensorfold/ui-prefs.json", """{"agent_intro_seen":true}""")

        val builder =
            ProotCommandBuilder(
                nativeLibDir = "/native",
                prefixDir = prefixDir.path,
                distroName = "omarchy",
            )

        val desktopCmd = builder.buildLoginCommand("/etc/phoshdroid/start.sh")
        assertFalse(desktopCmd.any { it.endsWith(":/home/omarchy/models") })
        assertFalse(desktopCmd.any { it.endsWith(":/home/omarchy/.local/share/tensorfold") })
        assertFalse(File(filesDir, "models/agent").exists(), "desktop command must not create agent dirs")
        assertFalse(File(filesDir, "agent-state").exists(), "desktop command must not create agent-state")

        val headlessCmd = builder.buildHeadlessCommand()
        val expectedModelsBind = "${File(filesDir, "models/agent").path}:/home/omarchy/models"
        val expectedStateBind = "${File(filesDir, "agent-state").path}:/home/omarchy/.local/share/tensorfold"

        // The external models tree is empty here (legacy weights still live in the rootfs), so the
        // models bind must be withheld: an empty bind would shadow the legacy weights the engine
        // needs to see until the explicit one-time migration moves them.
        assertFalse(
            headlessCmd.contains(expectedModelsBind),
            "empty external models tree must not shadow legacy in-rootfs weights",
        )
        assertTrue(headlessCmd.contains(expectedStateBind), "headless must bind agent-state dir")
        assertTrue(File(filesDir, "models/agent").isDirectory)
        assertTrue(AgentModelsLock.isReadOnly(File(filesDir, "models/agent")))

        // Chats/prefs migrated once automatically; legacy multi-GB models MUST NOT be silently moved.
        assertTrue(File(filesDir, "agent-state/chats/abc123.json").isFile)
        assertTrue(File(filesDir, "agent-state/ui-prefs.json").isFile)
        assertTrue(File(filesDir, AgentStorageLayout.STATE_MIGRATION_MARKER_RELATIVE).isFile)
        assertTrue(legacyWeight.isFile, "legacy in-rootfs models must not be silently moved on launch")
        assertTrue(File(filesDir, "models/agent").list().isNullOrEmpty())

        // Once the explicit migration moves the weights out, the read-only bind applies as designed.
        AgentStorageMigration.migrateModelsOnce(AgentStorageLayout(filesDir), rootfs)
        assertTrue(
            builder.buildHeadlessCommand().contains(expectedModelsBind),
            "models bind applies after the weights are externalized",
        )
    }

    // ---- Models migration decision & execution -----------------------------------------------

    @Test
    fun `models migration reports legacy models, requires empty target, runs once, and is idempotent`() {
        val (filesDir, _, rootfs) = appFixture()
        val layout = AgentStorageLayout(filesDir)

        // 1. Nothing to migrate when legacy directory is missing.
        assertEquals(ModelsMigrationPlan.NothingToMigrate, AgentStorageMigration.planModelsMigration(layout, rootfs))
        assertEquals(
            ModelsMigrationOutcome.SkippedNothingToMigrate,
            AgentStorageMigration.migrateModelsOnce(layout, rootfs),
        )
        assertFalse(layout.modelsMigrationMarker.exists())

        // 2. Legacy model present, target empty -> ReadyToMigrate reports exact entries and bytes.
        writeFile(rootfs, "home/omarchy/models/Qwen3.5-9B-MLX-4bit/shard1.bin", "0123456789")
        writeFile(rootfs, "home/omarchy/models/Qwen3.5-9B-MLX-4bit/config.json", "{}")
        val plan = assertInstanceOf(
            ModelsMigrationPlan.ReadyToMigrate::class.java,
            AgentStorageMigration.planModelsMigration(layout, rootfs),
        )
        assertEquals(listOf("Qwen3.5-9B-MLX-4bit"), plan.legacyReport.entries.map { it.name })
        assertEquals(12L, plan.legacyReport.totalBytes)
        assertTrue(plan.legacyReport.summary().contains("Qwen3.5-9B-MLX-4bit"))

        // 3. Target non-empty -> refuses migration without moving anything.
        val existingTarget = writeFile(layout.modelsDir, "Qwen3.5-2B-MLX-4bit/model.safetensors", "already-there")
        val blockedPlan = assertInstanceOf(
            ModelsMigrationPlan.TargetNotEmpty::class.java,
            AgentStorageMigration.planModelsMigration(layout, rootfs),
        )
        assertEquals(listOf("Qwen3.5-2B-MLX-4bit"), blockedPlan.existingEntries)
        assertInstanceOf(
            ModelsMigrationOutcome.SkippedTargetNotEmpty::class.java,
            AgentStorageMigration.migrateModelsOnce(layout, rootfs),
        )
        assertFalse(layout.modelsMigrationMarker.exists())
        assertTrue(File(rootfs, "home/omarchy/models/Qwen3.5-9B-MLX-4bit/shard1.bin").isFile)

        // 4. Clear target -> one-time migration succeeds, locks target RO, writes marker.
        existingTarget.parentFile!!.deleteRecursively()
        val migrated = assertInstanceOf(
            ModelsMigrationOutcome.Migrated::class.java,
            AgentStorageMigration.migrateModelsOnce(layout, rootfs),
        )
        assertEquals(listOf("Qwen3.5-9B-MLX-4bit"), migrated.movedEntries)
        assertEquals(12L, migrated.totalBytes)
        assertTrue(layout.modelsMigrationMarker.isFile)
        assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir))
        assertEquals("0123456789", File(layout.modelsDir, "Qwen3.5-9B-MLX-4bit/shard1.bin").readText())
        assertFalse(File(rootfs, "home/omarchy/models/Qwen3.5-9B-MLX-4bit").exists())

        // 5. Idempotency: even if another legacy file appears later and target is cleared, marker prevents re-run.
        writeFile(rootfs, "home/omarchy/models/LateModel/shard.bin", "late")
        assertInstanceOf(
            ModelsMigrationPlan.AlreadyMigrated::class.java,
            AgentStorageMigration.planModelsMigration(layout, rootfs),
        )
        assertInstanceOf(
            ModelsMigrationOutcome.SkippedAlreadyMigrated::class.java,
            AgentStorageMigration.migrateModelsOnce(layout, rootfs),
        )
        assertTrue(File(rootfs, "home/omarchy/models/LateModel/shard.bin").isFile)
    }

    // ---- Chats & UI prefs migration + survival across rootfs refresh & reset -----------------

    @Test
    fun `state migration runs once, skips non-empty targets, does not resurrect deleted chats, and survives rootfs refresh`() {
        val (filesDir, _, rootfs) = appFixture()
        val layout = AgentStorageLayout(filesDir)

        // Nothing to migrate initially.
        assertEquals(StateMigrationPlan.NothingToMigrate, AgentStorageMigration.planStateMigration(layout, rootfs))

        // Populate legacy chats, stale .tmp-* file (must be skipped), and ui-prefs.json.
        val chatJson = """{"id":"chat01","title":"Keep me","messages":[{"type":"user","content":"hi"}]}"""
        val prefsJson = """{"agent_intro_seen":true}"""
        writeFile(rootfs, "home/omarchy/.local/share/tensorfold/chats/chat01.json", chatJson)
        writeFile(rootfs, "home/omarchy/.local/share/tensorfold/chats/.tmp-orphan.json", "partial")
        writeFile(rootfs, "home/omarchy/.local/share/tensorfold/ui-prefs.json", prefsJson)

        // Target non-empty guard: must not overwrite newer chats in agent-state.
        val newerChat = writeFile(layout.chatsDir, "chat99.json", """{"id":"chat99","title":"New"}""")
        assertInstanceOf(
            StateMigrationPlan.TargetNotEmpty::class.java,
            AgentStorageMigration.planStateMigration(layout, rootfs),
        )
        assertInstanceOf(
            StateMigrationOutcome.SkippedTargetNotEmpty::class.java,
            AgentStorageMigration.migrateStateOnce(layout, rootfs),
        )
        assertFalse(File(layout.chatsDir, "chat01.json").exists())
        newerChat.delete()

        // Now target is empty -> migrate once.
        val outcome = assertInstanceOf(
            StateMigrationOutcome.Migrated::class.java,
            AgentStorageMigration.migrateStateOnce(layout, rootfs),
        )
        assertEquals(1, outcome.chatCount)
        assertTrue(outcome.migratedUiPrefs)
        assertEquals(chatJson, File(layout.chatsDir, "chat01.json").readText())
        assertEquals(prefsJson, layout.uiPrefsFile.readText())
        assertFalse(File(layout.chatsDir, ".tmp-orphan.json").exists(), "stale temp files must not migrate")
        assertTrue(layout.stateMigrationMarker.isFile)

        // Idempotency: deleting the migrated chat and re-running migration must NOT resurrect it.
        assertTrue(File(layout.chatsDir, "chat01.json").delete())
        assertEquals(StateMigrationOutcome.SkippedAlreadyMigrated, AgentStorageMigration.migrateStateOnce(layout, rootfs))
        assertFalse(File(layout.chatsDir, "chat01.json").exists())

        // Recreate a live chat in agent-state, plus a model in models/agent, then run rootfs upgrade AND reset.
        writeFile(layout.chatsDir, "live02.json", """{"id":"live02","title":"Survives refresh"}""")
        writeFile(layout.modelsDir, "Qwen3.5-9B-MLX-4bit/model.safetensors", "precious-weights")
        AgentModelsLock.lockReadOnly(layout.modelsDir)

        // Even a symlink inside the rootfs pointing at externalized storage must not be followed on reset.
        Files.createSymbolicLink(File(rootfs, "home/omarchy/ext-models-link").toPath(), layout.modelsDir.toPath())
        Files.createSymbolicLink(File(rootfs, "home/omarchy/ext-state-link").toPath(), layout.agentStateDir.toPath())
        writeFile(rootfs, "home/omarchy/Documents/note.txt", "desktop file")

        val updater = GuestRootUpdate(rootfs.parentFile!!, "omarchy")
        val cohort = "c".repeat(64)
        val cloned = updater.prepare(cohort) { }
        updater.confirmBoot()
        assertTrue(File(cloned, "home/omarchy/Documents/note.txt").isFile)
        assertEquals("""{"id":"live02","title":"Survives refresh"}""", File(layout.chatsDir, "live02.json").readText())
        assertEquals("precious-weights", File(layout.modelsDir, "Qwen3.5-9B-MLX-4bit/model.safetensors").readText())

        // Full rootfs factory reset deletes every rootfs version under installed-rootfs/ while leaving
        // app-private filesDir/agent-state and filesDir/models/agent completely intact.
        updater.reset()
        assertFalse(rootfs.exists())
        assertFalse(cloned.exists())
        assertEquals("""{"id":"live02","title":"Survives refresh"}""", File(layout.chatsDir, "live02.json").readText())
        assertEquals(prefsJson, layout.uiPrefsFile.readText())
        assertEquals("precious-weights", File(layout.modelsDir, "Qwen3.5-9B-MLX-4bit/model.safetensors").readText())
        assertTrue(layout.stateMigrationMarker.isFile)
    }

    // ---- GuestRootUpdate exclusion & copy size delta -----------------------------------------

    @Test
    fun `GuestRootUpdate excludes models and agent-state from clone and copySize while preserving other user files`() {
        val (_, _, rootfs) = appFixture()
        writeFile(rootfs, "usr/bin/app", "binary")
        writeFile(rootfs, "home/omarchy/Documents/keep.txt", "user doc")
        writeFile(rootfs, "home/omarchy/.local/state/omdroid/ui/prior.conf", "desktop ui state")

        // Large legacy model + chat payload inside the rootfs that must be excluded.
        val dummyModelPayload = ByteArray(2 * 1024 * 1024) { 0x42 }
        File(rootfs, "home/omarchy/models/Qwen4-35B/shard1.gguf").apply {
            parentFile!!.mkdirs()
            writeBytes(dummyModelPayload)
        }
        writeFile(rootfs, "home/omarchy/.local/share/tensorfold/chats/c1.json", """{"id":"c1"}""")
        writeFile(rootfs, "home/omarchy/.local/share/tensorfold/ui-prefs.json", """{"agent_intro_seen":true}""")

        val updater = GuestRootUpdate(rootfs.parentFile!!, "omarchy")
        val measuredCopyBytes = updater.copySize(rootfs.toPath())
        val expectedNonExcludedBytes =
            "binary".length.toLong() +
                "user doc".length.toLong() +
                "desktop ui state".length.toLong()
        assertEquals(expectedNonExcludedBytes, measuredCopyBytes)

        // Supplying only nonExcluded + 2 GiB headroom succeeds (would fail if the 2 MiB model were counted).
        val tightUpdater =
            GuestRootUpdate(rootfs.parentFile!!, "omarchy") {
                expectedNonExcludedBytes + 2L * 1024 * 1024 * 1024
            }
        val clone = tightUpdater.prepare("d".repeat(64)) { }

        // Ordinary user and desktop state files copied cleanly.
        assertEquals("user doc", File(clone, "home/omarchy/Documents/keep.txt").readText())
        assertEquals("desktop ui state", File(clone, "home/omarchy/.local/state/omdroid/ui/prior.conf").readText())

        // Mount-point directories exist empty in the clone; none of the excluded files were copied.
        assertTrue(File(clone, "home/omarchy/models").isDirectory)
        assertEquals(emptyList<String>(), File(clone, "home/omarchy/models").list()!!.toList())
        assertTrue(File(clone, "home/omarchy/.local/share/tensorfold").isDirectory)
        assertEquals(emptyList<String>(), File(clone, "home/omarchy/.local/share/tensorfold").list()!!.toList())

        // Original rootfs remains untouched.
        assertTrue(File(rootfs, "home/omarchy/models/Qwen4-35B/shard1.gguf").isFile)
        assertTrue(File(rootfs, "home/omarchy/.local/share/tensorfold/chats/c1.json").isFile)
    }

    @Test
    fun `GuestRootUpdate handles mode-000 bind placeholders on models and agent-state without failing`() {
        val (_, _, rootfs) = appFixture()
        writeFile(rootfs, "home/omarchy/Documents/keep.txt", "ok")
        val modelsPlaceholder = File(rootfs, "home/omarchy/models").apply { mkdirs() }
        val statePlaceholder = File(rootfs, "home/omarchy/.local/share/tensorfold").apply { mkdirs() }
        val ownerAccess = PosixFilePermissions.fromString("rwx------")
        Files.setPosixFilePermissions(modelsPlaceholder.toPath(), emptySet())
        Files.setPosixFilePermissions(statePlaceholder.toPath(), emptySet())
        var clone: File? = null
        try {
            clone = GuestRootUpdate(rootfs.parentFile!!, "omarchy").prepare("e".repeat(64)) { }
            assertEquals("ok", File(clone, "home/omarchy/Documents/keep.txt").readText())
            assertTrue(Files.isDirectory(File(clone, "home/omarchy/models").toPath()))
            assertTrue(Files.isDirectory(File(clone, "home/omarchy/.local/share/tensorfold").toPath()))
            assertEquals(emptySet<Any>(), Files.getPosixFilePermissions(File(clone, "home/omarchy/models").toPath()))
            assertEquals(
                emptySet<Any>(),
                Files.getPosixFilePermissions(File(clone, "home/omarchy/.local/share/tensorfold").toPath()),
            )
        } finally {
            for (root in listOfNotNull(rootfs, clone)) {
                for (rel in listOf("home/omarchy/models", "home/omarchy/.local/share/tensorfold")) {
                    val p = File(root, rel).toPath()
                    if (Files.isDirectory(p)) Files.setPosixFilePermissions(p, ownerAccess)
                }
            }
        }
    }

    // ---- ModelSelection resolution against externalized models dir ---------------------------

    @Test
    fun `ModelSelection follows the rootfs until models are externalized, then the app-private dir`() {
        val (filesDir, _, rootfs) = appFixture()
        val layout = AgentStorageLayout(filesDir)
        val model9b = sampleModel()
        val model2b = sampleModel(id = "qwen35-2b-mlx4", name = "Qwen3.5-2B", path = "Qwen3.5-2B-MLX-4bit")
        val catalogue = ModelCatalogue(version = 1, models = listOf(model2b, model9b))

        // Phase 1: the legacy in-rootfs model exists; filesDir/models/agent is empty and unmigrated.
        // The listing must follow the guest's own ~/models, where the weights actually are, exactly
        // as the read-only bind is withheld until externalization — listing and engine agree.
        writeFile(rootfs, "home/omarchy/models/${model2b.path}/model.safetensors", "legacy-2b")
        assertEquals(File(rootfs, "home/omarchy/models"), com.phoshdroid.app.ai.ModelSelection.resolveModelsDir(rootfs))
        assertEquals(
            setOf(model2b.path),
            com.phoshdroid.app.ai.ModelSelection.scanInstalledPaths(catalogue, rootfs),
        )
        assertEquals(
            setOf(model2b.path),
            com.phoshdroid.app.ai.ModelSelection.scanLegacyRootfsPaths(catalogue, rootfs),
        )
        assertEquals(1, com.phoshdroid.app.ai.ModelSelection.inspectLegacyModels(rootfs).entries.size)

        // Phase 2: the explicit one-time migration moves the weights out (atomic rename + marker).
        AgentStorageMigration.migrateModelsOnce(layout, rootfs)
        assertEquals(layout.modelsDir, com.phoshdroid.app.ai.ModelSelection.resolveModelsDir(rootfs))
        assertEquals(
            setOf(model2b.path),
            com.phoshdroid.app.ai.ModelSelection.scanInstalledPaths(catalogue, rootfs),
        )
        assertEquals(
            emptySet<String>(),
            com.phoshdroid.app.ai.ModelSelection.scanLegacyRootfsPaths(catalogue, rootfs),
        )

        // A model in filesDir/models/agent is detected even when locked read-only (0555/0444).
        AgentModelsLock.unlockForWrite(layout.modelsDir)
        writeFile(layout.modelsDir, "${model9b.path}/model.safetensors", "ext-9b")
        AgentModelsLock.lockReadOnly(layout.modelsDir)
        assertEquals(
            setOf(model2b.path, model9b.path),
            com.phoshdroid.app.ai.ModelSelection.scanInstalledPaths(catalogue, rootfs),
        )
    }
}
