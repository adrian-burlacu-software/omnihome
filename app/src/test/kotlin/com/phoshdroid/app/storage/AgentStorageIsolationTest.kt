package com.phoshdroid.app.storage

import com.phoshdroid.app.ai.InferenceBackend
import com.phoshdroid.app.ai.LlamaCppSpec
import com.phoshdroid.app.ai.LlamaServerLaunch
import com.phoshdroid.app.ai.ModelCatalogue
import com.phoshdroid.app.ai.ModelDownloadPlan
import com.phoshdroid.app.ai.ModelDownloadResult
import com.phoshdroid.app.ai.ModelDownloadSpec
import com.phoshdroid.app.ai.ModelDownloader
import com.phoshdroid.app.ai.ModelEntry
import com.phoshdroid.app.ai.ModelFileSpec
import com.phoshdroid.app.ai.ModelSelection
import com.phoshdroid.app.ai.MoePagerSpec
import com.phoshdroid.app.ai.ThreadPlan
import com.phoshdroid.app.launch.GuestRootUpdate
import com.phoshdroid.app.proot.ProotCommandBuilder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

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

        val expectedModelsBind = "${File(filesDir, "models/agent").path}:/home/omarchy/models"
        val expectedStateBind = "${File(filesDir, "agent-state").path}:/home/omarchy/.local/share/tensorfold"

        // Defensive guard: if prepareStorage is skipped before migration, an empty external models
        // tree must not shadow legacy in-rootfs weights.
        val unmigratedCmd = builder.buildHeadlessCommand(prepareStorage = false)
        assertFalse(
            unmigratedCmd.contains(expectedModelsBind),
            "empty external models tree must not shadow legacy in-rootfs weights when unmigrated",
        )

        // Default headless launch migrates both chats/prefs and legacy in-rootfs models once
        // (atomic rename), locks filesDir/models/agent read-only, and binds both directories.
        val headlessCmd = builder.buildHeadlessCommand()
        assertTrue(headlessCmd.contains(expectedModelsBind), "headless must bind models dir after atomic migration")
        assertTrue(headlessCmd.contains(expectedStateBind), "headless must bind agent-state dir")
        assertTrue(File(filesDir, "models/agent").isDirectory)
        assertTrue(AgentModelsLock.isReadOnly(File(filesDir, "models/agent")))

        assertTrue(File(filesDir, "agent-state/chats/abc123.json").isFile)
        assertTrue(File(filesDir, "agent-state/ui-prefs.json").isFile)
        assertTrue(File(filesDir, AgentStorageLayout.STATE_MIGRATION_MARKER_RELATIVE).isFile)
        assertFalse(legacyWeight.exists(), "legacy in-rootfs model must be atomically moved to external dir")
        assertEquals(
            "legacy-weights",
            File(filesDir, "models/agent/Qwen3.5-9B-MLX-4bit/weights.bin").readText(),
        )
        assertTrue(File(filesDir, AgentStorageLayout.MODELS_MIGRATION_MARKER_RELATIVE).isFile)
        val report = assertNotNull(builder.lastHeadlessStorageReport).let { builder.lastHeadlessStorageReport!! }
        val migrated = assertInstanceOf(ModelsMigrationOutcome.Migrated::class.java, report.modelsMigration)
        assertEquals(listOf("Qwen3.5-9B-MLX-4bit"), migrated.movedEntries)
        assertTrue(report.modelsLockedReadOnly)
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

    // ---- Real-device fix-forward: atomic migration + external listing + launch args ----------

    @Test
    fun `ensureModelsMigrated moves real multi-shard Qwen4 layout into pre-locked empty external dir and listing follows external dir`() {
        val (filesDir, _, rootfs) = appFixture()
        val layout = AgentStorageLayout(filesDir)

        // Exact device state after booting an older build: filesDir/models/agent already exists
        // empty and locked 0555, migration marker is absent, and legacy weights sit in rootfs.
        AgentModelsLock.lockReadOnly(layout.modelsDir)
        assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir))
        assertFalse(layout.modelsMigrationMarker.exists())

        val qwenDirName = "Qwen4-35B-A3B-UD-IQ2_XXS-GGUF"
        val shard1Bytes = ByteArray(16_384) { (it and 0xff).toByte() }
        val shard2Bytes = ByteArray(8_192) { ((it * 7) and 0xff).toByte() }
        val legacyShard1 =
            File(rootfs, "home/omarchy/models/$qwenDirName/Qwen4-35B-00001-of-00002.gguf").apply {
                parentFile!!.mkdirs()
                writeBytes(shard1Bytes)
            }
        val legacyShard2 =
            File(rootfs, "home/omarchy/models/$qwenDirName/Qwen4-35B-00002-of-00002.gguf").apply {
                parentFile!!.mkdirs()
                writeBytes(shard2Bytes)
            }

        val qwen4 =
            ModelEntry(
                id = "qwen4-35b-a3b-iq2xxs",
                name = "Qwen4-35B-A3B",
                arch = "qwen4_moe",
                weightsGib = 21.79,
                path = qwenDirName,
                status = ModelEntry.STATUS_VERIFIED_ADRENO_840,
                licence = "Apache-2.0",
                backend = InferenceBackend.LLAMACPP,
                download =
                    ModelDownloadSpec(
                        repo = "unsloth/Qwen4-35B-A3B-GGUF",
                        revision = "0".repeat(40),
                        files =
                            listOf(
                                ModelFileSpec("Qwen4-35B-00001-of-00002.gguf", shard1Bytes.size.toLong(), null),
                                ModelFileSpec("Qwen4-35B-00002-of-00002.gguf", shard2Bytes.size.toLong(), null),
                            ),
                    ),
                llamaCpp =
                    LlamaCppSpec(
                        modelFile = "Qwen4-35B-00001-of-00002.gguf",
                        context = 4096,
                        ubatch = 64,
                        residentGib = 6.0,
                        pager = MoePagerSpec(pool = 4096, bias = 0.5, readers = 2, overlap = true),
                    ),
            )
        val catalogue = ModelCatalogue(version = 1, models = listOf(qwen4))

        // Before migration, filesDir/models/agent is empty & unmigrated so modelsAreExternalized is false.
        assertFalse(layout.modelsAreExternalized())
        assertEquals(File(rootfs, "home/omarchy/models"), ModelSelection.resolveModelsDir(rootfs))

        val logs = mutableListOf<String>()
        val outcome = AgentStorage.ensureModelsMigrated(rootfs) { logs += it }
        val migrated = assertInstanceOf(ModelsMigrationOutcome.Migrated::class.java, outcome)
        assertEquals(listOf(qwenDirName), migrated.movedEntries)
        assertEquals((shard1Bytes.size + shard2Bytes.size).toLong(), migrated.totalBytes)
        assertEquals(outcome, AgentStorage.lastModelsMigrationOutcome)
        assertTrue(logs.any { it.contains(qwenDirName) && it.contains(layout.modelsDir.path) })

        // Atomic move emptied legacy location, populated external dir, locked RO, wrote marker.
        assertFalse(legacyShard1.exists())
        assertFalse(legacyShard2.exists())
        assertTrue(layout.modelsMigrationMarker.isFile)
        assertTrue(layout.modelsAreExternalized())
        assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir))
        assertArrayEquals(
            shard1Bytes,
            File(layout.modelsDir, "$qwenDirName/Qwen4-35B-00001-of-00002.gguf").readBytes(),
        )
        assertArrayEquals(
            shard2Bytes,
            File(layout.modelsDir, "$qwenDirName/Qwen4-35B-00002-of-00002.gguf").readBytes(),
        )

        // Listing, download-plan paths, headless bind, and launch args all agree on the externalized model.
        assertEquals(layout.modelsDir, ModelSelection.resolveModelsDir(rootfs))
        assertEquals(setOf(qwenDirName), ModelSelection.scanInstalledPaths(catalogue, rootfs))
        assertEquals(emptySet<String>(), ModelSelection.scanLegacyRootfsPaths(catalogue, rootfs))
        assertEquals(layout.modelsDir, ModelDownloadPlan.modelsRootDir(rootfs))
        assertEquals(File(layout.modelsDir, qwenDirName), ModelDownloadPlan.modelFinalDir(rootfs, qwenDirName))
        assertEquals(
            File(layout.modelsDir, ".staging/$qwenDirName"),
            ModelDownloadPlan.modelStagingDir(rootfs, qwenDirName),
        )
        val builder = ProotCommandBuilder("/native", File(filesDir, "usr").path, "omarchy")
        assertTrue(
            builder.buildHeadlessCommand().contains("${layout.modelsDir.path}:${AgentStorageLayout.GUEST_MODELS_PATH}"),
            "headless session must bind migrated external models dir",
        )
        val launch = LlamaServerLaunch.build(qwen4, 18080, ThreadPlan(threads = 4))
        assertEquals(
            "${AgentStorageLayout.GUEST_MODELS_PATH}/$qwenDirName/Qwen4-35B-00001-of-00002.gguf",
            launch.args[launch.args.indexOf("-m") + 1],
        )

        // Second invocation is idempotent and skips cleanly.
        assertInstanceOf(
            ModelsMigrationOutcome.SkippedAlreadyMigrated::class.java,
            AgentStorage.ensureModelsMigrated(rootfs),
        )
    }

    // ---- Externalized ModelDownloader + .part resume + RO lock + delete/discard --------------

    @Test
    fun `ModelDownloader writes to external dir with part resume, restores read-only lock, and delete and discard honor lock`() {
        val (filesDir, _, rootfs) = appFixture()
        val layout = AgentStorageLayout(filesDir)

        // Pre-populate an installed sibling model and lock filesDir/models/agent read-only.
        val siblingPath = "Sibling-Model"
        val siblingFile = writeFile(layout.modelsDir, "$siblingPath/weights.bin", "sibling-untouched")
        AgentModelsLock.lockReadOnly(layout.modelsDir)
        assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir))

        val payload = ByteArray(256 * 1024) { ((it * 17 + 3) and 0xff).toByte() }
        val sha256 =
            MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        val model =
            ModelEntry(
                id = "ext-dl-test",
                name = "Ext-Download-Test",
                arch = "qwen35_hybrid",
                weightsGib = 0.25,
                path = "Ext-Download-Model",
                status = ModelEntry.STATUS_EXPECTED,
                licence = "Apache-2.0",
                download =
                    ModelDownloadSpec(
                        repo = "org/ext-test",
                        revision = "a".repeat(40),
                        files = listOf(ModelFileSpec("model.safetensors", payload.size.toLong(), sha256)),
                    ),
            )
        val catalogue = ModelCatalogue(version = 1, models = listOf(model, sampleModel(id = "sib", name = "Sib", path = siblingPath)))

        val rangeHeadersSeen = mutableListOf<String?>()
        val srv = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val serverThread =
            Thread(
                {
                    while (!srv.isClosed) {
                        val socket =
                            try {
                                srv.accept()
                            } catch (_: SocketException) {
                                break
                            } catch (_: Exception) {
                                break
                            }
                        try {
                            socket.use { s ->
                                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                                reader.readLine() ?: return@use
                                val headers = LinkedHashMap<String, String>()
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    val idx = line.indexOf(':')
                                    if (idx > 0) {
                                        headers[line.substring(0, idx).trim().lowercase(Locale.US)] =
                                            line.substring(idx + 1).trim()
                                    }
                                }
                                val range = headers["range"]
                                rangeHeadersSeen += range
                                val offset =
                                    range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                                val slice = payload.copyOfRange(offset, payload.size)
                                val status = if (offset > 0) 206 else 200
                                val out = s.getOutputStream()
                                val respHeaders =
                                    buildString {
                                        append("HTTP/1.1 ").append(status).append(" OK\r\n")
                                        append("Content-Length: ").append(slice.size).append("\r\n")
                                        if (offset > 0) {
                                            append("Content-Range: bytes ")
                                                .append(offset)
                                                .append('-')
                                                .append(payload.size - 1)
                                                .append('/')
                                                .append(payload.size)
                                                .append("\r\n")
                                        }
                                        append("Connection: close\r\n\r\n")
                                    }
                                out.write(respHeaders.toByteArray(Charsets.ISO_8859_1))
                                out.write(slice)
                                out.flush()
                            }
                        } catch (_: Exception) {
                        }
                    }
                },
                "AgentStorageDownloadTestHttp",
            )
        serverThread.start()
        try {
            val baseUrl = "http://127.0.0.1:${srv.localPort}"

            // 1. Cancel mid-download: .part lands under filesDir/models/agent/.staging, root stays locked RO.
            val cancelFlag = AtomicBoolean(false)
            var fakeClock = 0L
            val cancelledResult =
                ModelDownloader(
                    baseUrl = baseUrl,
                    sleepFn = {},
                    clockMs = {
                        fakeClock += 250L
                        fakeClock
                    },
                ).downloadAndInstall(
                    model = model,
                    rootfsDir = rootfs,
                    cancelled = cancelFlag,
                    onProgress = { progress ->
                        if (progress.downloadedBytes in 1L until payload.size.toLong()) {
                            cancelFlag.set(true)
                        }
                    },
                )
            assertEquals(ModelDownloadResult.Cancelled, cancelledResult)
            val stagedBytes = ModelDownloadPlan.scanStagedBytes(model, rootfs)
            assertTrue(stagedBytes in 1L until payload.size.toLong(), "expected partial bytes in external .staging (got $stagedBytes)")
            assertTrue(File(layout.modelsDir, ".staging/${model.path}/model.safetensors.part").isFile)
            assertFalse(File(rootfs, "home/omarchy/models").exists(), "download must never write inside rootfs")
            assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir), "models dir must remain locked RO after cancel")
            assertEquals(setOf(siblingPath), ModelSelection.scanInstalledPaths(catalogue, rootfs))

            // 2. Resume download: sends Range header, installs into filesDir/models/agent, restores RO lock.
            val installedResult =
                ModelDownloader(baseUrl = baseUrl, sleepFn = {}).downloadAndInstall(
                    model = model,
                    rootfsDir = rootfs,
                    cancelled = AtomicBoolean(false),
                )
            val installed = assertInstanceOf(ModelDownloadResult.Installed::class.java, installedResult)
            val expectedFinalDir = File(layout.modelsDir, model.path)
            assertEquals(expectedFinalDir, installed.finalDir)
            assertTrue(rangeHeadersSeen.any { it != null && it.startsWith("bytes=") }, "expected HTTP Range resume")
            assertArrayEquals(payload, File(expectedFinalDir, "model.safetensors").readBytes())
            assertFalse(File(layout.modelsDir, ".staging").exists(), "empty .staging must be removed after install")
            assertFalse(File(rootfs, "home/omarchy/models").exists())
            assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir), "models dir must be locked RO after install")
            assertEquals(
                "r-xr-xr-x",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(expectedFinalDir.toPath())),
            )
            assertEquals(
                "r--r--r--",
                PosixFilePermissions.toString(
                    Files.getPosixFilePermissions(File(expectedFinalDir, "model.safetensors").toPath()),
                ),
            )
            assertEquals(setOf(siblingPath, model.path), ModelSelection.scanInstalledPaths(catalogue, rootfs))

            // 3. Delete installed model on a locked external dir succeeds and restores RO lock.
            assertTrue(ModelDownloadPlan.deleteInstalledModel(rootfs, model.path))
            assertFalse(expectedFinalDir.exists())
            assertEquals("sibling-untouched", siblingFile.readText())
            assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir), "models dir must stay locked RO after delete")
            assertEquals(setOf(siblingPath), ModelSelection.scanInstalledPaths(catalogue, rootfs))

            // 4. Discard partial staging on a locked external dir cleans up .staging and restores RO lock.
            AgentModelsLock.withWritable(layout.modelsDir) {
                writeFile(layout.modelsDir, ".staging/${model.path}/model.safetensors.part", "partial")
            }
            assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir))
            assertTrue(ModelDownloadPlan.scanStagedBytes(model, rootfs) > 0L)
            assertTrue(ModelDownloadPlan.discardStagedModel(rootfs, model.path))
            assertEquals(0L, ModelDownloadPlan.scanStagedBytes(model, rootfs))
            assertFalse(File(layout.modelsDir, ".staging").exists())
            assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir), "models dir must stay locked RO after discard")

            // 5. Fresh install (empty filesDir/models/agent, no marker, no legacy models) still
            //    downloads directly into filesDir/models/agent, enables externalization, and locks RO.
            assertTrue(ModelDownloadPlan.deleteInstalledModel(rootfs, siblingPath))
            assertFalse(layout.modelsMigrationMarker.exists())
            assertFalse(layout.modelsAreExternalized())
            assertEquals(layout.modelsDir, ModelDownloadPlan.modelsRootDir(rootfs))
            val freshResult =
                ModelDownloader(baseUrl = baseUrl, sleepFn = {}).downloadAndInstall(
                    model = model,
                    rootfsDir = rootfs,
                    cancelled = AtomicBoolean(false),
                )
            val freshInstalled = assertInstanceOf(ModelDownloadResult.Installed::class.java, freshResult)
            assertEquals(expectedFinalDir, freshInstalled.finalDir)
            assertTrue(layout.modelsAreExternalized())
            assertTrue(AgentModelsLock.isReadOnly(layout.modelsDir))
            assertEquals(setOf(model.path), ModelSelection.scanInstalledPaths(catalogue, rootfs))
            assertFalse(File(rootfs, "home/omarchy/models").exists())
        } finally {
            runCatching { srv.close() }
            serverThread.join(1_000)
        }
    }

    // ---- Desktop variant verification on a synthetic full app layout -------------------------

    @Test
    fun `desktop variant is completely unchanged on a full synthetic app layout`() {
        val (filesDir, prefixDir, rootfs) = appFixture()
        writeFile(rootfs, ".extraction_complete", "versionCode=45\nasset=rootfs.bin\n")
        val desktopDoc = writeFile(rootfs, "home/omarchy/Documents/report.md", "desktop-doc")
        val desktopUi = writeFile(rootfs, "home/omarchy/.config/omdroid/ui", "desktop\n")
        val desktopUserModel = writeFile(rootfs, "home/omarchy/models/user-notes.txt", "desktop-user-file")

        val builder =
            ProotCommandBuilder(
                nativeLibDir = "/native",
                prefixDir = prefixDir.path,
                distroName = "omarchy",
            )

        val loginCmd = builder.buildLoginCommand("/etc/phoshdroid/start.sh", bindSdcard = true)
        val brokerCmd = builder.buildRootBrokerCommand(bindSdcard = true)
        val env = builder.buildEnvironment(1920, 1080, 2, 60_000, bindSdcard = true)

        for (cmd in listOf(loginCmd, brokerCmd)) {
            assertFalse(cmd.any { it.endsWith(":/home/omarchy/models") }, "desktop/broker must not bind agent models")
            assertFalse(
                cmd.any { it.endsWith(":/home/omarchy/.local/share/tensorfold") },
                "desktop/broker must not bind agent-state",
            )
            assertFalse(cmd.any { it.contains("models/agent") })
            assertFalse(cmd.any { it.contains("agent-state") })
        }
        assertNull(builder.lastHeadlessStorageReport)
        assertEquals("/home/omarchy", env["HOME"])
        assertEquals("wayland", env["XDG_SESSION_TYPE"])

        // Desktop launch creates neither externalized agent dir nor any migration marker.
        assertFalse(File(filesDir, "models").exists())
        assertFalse(File(filesDir, "agent-state").exists())
        assertFalse(File(filesDir, AgentStorageLayout.STATE_MIGRATION_MARKER_RELATIVE).exists())

        // Desktop home files (including any file inside home/omarchy/models) stay untouched and
        // resolvable through GuestTree (the document provider backing desktop Files).
        assertEquals("desktop-doc", desktopDoc.readText())
        assertEquals("desktop\n", desktopUi.readText())
        assertEquals("desktop-user-file", desktopUserModel.readText())
        val tree = GuestTree(rootfs)
        assertEquals(desktopDoc, tree.resolve("Documents/report.md"))
        assertEquals(desktopUserModel, tree.resolve("models/user-notes.txt"))
    }
}
