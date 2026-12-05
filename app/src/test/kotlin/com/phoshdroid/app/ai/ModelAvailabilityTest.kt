package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ModelAvailabilityTest {
    @TempDir
    lateinit var rootfs: File

    private fun modelDir(path: String): File = File(rootfs, "${ModelSelection.MODELS_RELATIVE_DIR}/$path").apply { mkdirs() }

    private fun writeBytes(
        file: File,
        size: Long,
    ) {
        file.outputStream().use { it.write(ByteArray(size.toInt())) }
    }

    @Test
    fun `a llama_cpp entry is not available until every shard is on disk at its exact size`() {
        val entry = LlamaCppFixtures.entry()
        val catalogue = ModelCatalogue(1, listOf(entry))
        val dir = modelDir(entry.path)
        assertEquals(emptySet<String>(), ModelSelection.scanInstalledPaths(catalogue, rootfs), "empty directory")

        writeBytes(File(dir, "Qwen4-Test-00001-of-00002.gguf"), 1_000L)
        assertFalse(ModelSelection.isInstalled(entry, dir), "second shard missing")

        writeBytes(File(dir, "Qwen4-Test-00002-of-00002.gguf"), 499L)
        assertFalse(ModelSelection.isInstalled(entry, dir), "second shard one byte short")

        writeBytes(File(dir, "Qwen4-Test-00002-of-00002.gguf"), 500L)
        assertTrue(ModelSelection.isInstalled(entry, dir))
        assertEquals(setOf(entry.path), ModelSelection.scanInstalledPaths(catalogue, rootfs))
    }

    @Test
    fun `a TensorFold entry keeps the directory rule`() {
        val entry = LlamaCppFixtures.tensorFoldEntry()
        modelDir(entry.path)
        assertEquals(setOf(entry.path), ModelSelection.scanInstalledPaths(ModelCatalogue(1, listOf(entry)), rootfs))
    }

    @Test
    fun `an unavailable llama_cpp entry cannot become the selection`() {
        val gguf = LlamaCppFixtures.entry()
        val tf = LlamaCppFixtures.tensorFoldEntry()
        modelDir(gguf.path)
        modelDir(tf.path)
        val installed = ModelSelection.scanInstalledPaths(ModelCatalogue(1, listOf(gguf, tf)), rootfs)
        val result = ModelSelection.resolveSelection(listOf(gguf, tf), installed, savedPath = gguf.path)
        assertTrue(result is ModelSelectionResult.Selected)
        result as ModelSelectionResult.Selected
        assertEquals(tf, result.model)
        assertTrue(result.fellBackFromMissing)
    }

    @Test
    fun `the picker hides llama_cpp entries on a 16 KiB kernel and keeps them on 4 KiB`() {
        val models = listOf(LlamaCppFixtures.tensorFoldEntry(), LlamaCppFixtures.entry())
        assertEquals(models, PageSizeGuard.runnableModels(models, 4096L))
        assertEquals(listOf(models[0]), PageSizeGuard.runnableModels(models, 16_384L))
        assertEquals(listOf(models[0]), PageSizeGuard.runnableModels(models, -1L))
    }
}
