package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ModelSelectionTest {
    @TempDir
    lateinit var rootfs: File

    private val model2b =
        ModelEntry(
            id = "qwen35-2b-mlx4",
            name = "Qwen3.5-2B",
            arch = "qwen35_hybrid",
            weightsGib = 1.4,
            path = "Qwen3.5-2B-MLX-4bit",
            status = ModelEntry.STATUS_EXPECTED,
            licence = "Apache-2.0",
        )

    private val model9b =
        ModelEntry(
            id = "qwen35-9b-mlx4",
            name = "Qwen3.5-9B",
            arch = "qwen35_hybrid",
            weightsGib = 5.57,
            path = "Qwen3.5-9B-MLX-4bit",
            status = ModelEntry.STATUS_VERIFIED_ADRENO_840,
            licence = "Apache-2.0",
        )

    private val models = listOf(model2b, model9b)

    @Test
    fun `defaults to the first installed model when earlier catalogue entries are absent`() {
        val result =
            ModelSelection.resolveSelection(
                models = models,
                installedPaths = setOf(model9b.path),
            )

        val selected = assertInstanceOf(ModelSelectionResult.Selected::class.java, result)
        assertEquals(model9b, selected.model)
        assertFalse(selected.fellBackFromMissing)
    }

    @Test
    fun `defaults to the first catalogue model when multiple models are installed`() {
        val result =
            ModelSelection.resolveSelection(
                models = models,
                installedPaths = setOf(model2b.path, model9b.path),
            )

        val selected = assertInstanceOf(ModelSelectionResult.Selected::class.java, result)
        assertEquals(model2b, selected.model)
        assertFalse(selected.fellBackFromMissing)
    }

    @Test
    fun `keeps the saved ai-model selection when that model is installed`() {
        val result =
            ModelSelection.resolveSelection(
                models = models,
                installedPaths = setOf(model2b.path, model9b.path),
                savedPath = model9b.path,
            )

        val selected = assertInstanceOf(ModelSelectionResult.Selected::class.java, result)
        assertEquals(model9b, selected.model)
        assertFalse(selected.fellBackFromMissing)
    }

    @Test
    fun `falls back to the first installed model when saved ai-model is missing on disk`() {
        val result =
            ModelSelection.resolveSelection(
                models = models,
                installedPaths = setOf(model9b.path),
                savedPath = model2b.path,
            )

        val selected = assertInstanceOf(ModelSelectionResult.Selected::class.java, result)
        assertEquals(model9b, selected.model)
        assertTrue(selected.fellBackFromMissing)
    }

    @Test
    fun `falls back to the first installed model when saved preference id is missing on disk`() {
        val result =
            ModelSelection.resolveSelection(
                models = models,
                installedPaths = setOf(model9b.path),
                savedPath = null,
                savedId = model2b.id,
            )

        val selected = assertInstanceOf(ModelSelectionResult.Selected::class.java, result)
        assertEquals(model9b, selected.model)
        assertTrue(selected.fellBackFromMissing)
    }

    @Test
    fun `blocks selection with a clear models directory and size message when none is installed`() {
        val result =
            ModelSelection.resolveSelection(
                models = models,
                installedPaths = emptySet(),
                savedPath = model9b.path,
            )

        val none = assertInstanceOf(ModelSelectionResult.NoneInstalled::class.java, result)
        assertTrue(none.message.contains("~/models"))
        assertTrue(none.message.contains("1.40 GiB"))
        assertTrue(none.message.contains("5.57 GiB"))
        assertTrue(none.message.contains("Qwen3.5-2B"))
        assertTrue(none.message.contains("Qwen3.5-9B"))
    }

    @Test
    fun `scans guest home omarchy models for installed checkpoint directories only`() {
        val catalogue = ModelCatalogue(version = 1, models = models)

        // Missing models dir -> empty set
        assertEquals(emptySet<String>(), ModelSelection.scanInstalledPaths(catalogue, rootfs))

        val modelsDir = File(rootfs, ModelSelection.MODELS_RELATIVE_DIR).apply { mkdirs() }
        // Plain file with the 2B name must not count as an installed directory
        File(modelsDir, model2b.path).writeText("not-a-directory")
        // Real directory for 9B counts
        File(modelsDir, model9b.path).mkdirs()

        assertEquals(setOf(model9b.path), ModelSelection.scanInstalledPaths(catalogue, rootfs))
    }
}
