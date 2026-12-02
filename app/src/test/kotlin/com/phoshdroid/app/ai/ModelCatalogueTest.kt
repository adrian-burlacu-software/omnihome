package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.File

class ModelCatalogueTest {
    private val bundledCatalogueFile: File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/assets/models.json") }
            .first { it.isFile }

    @Test
    fun `parses the bundled models_json asset with the expected Qwen3_5 catalogue`() {
        val catalogue = bundledCatalogueFile.inputStream().use(ModelCatalogue::parse)

        assertEquals(1, catalogue.version)
        assertEquals(2, catalogue.models.size)

        val qwen2b = catalogue.models[0]
        assertEquals("qwen35-2b-mlx4", qwen2b.id)
        assertEquals("Qwen3.5-2B", qwen2b.name)
        assertEquals("qwen35_hybrid", qwen2b.arch)
        assertEquals(1.4, qwen2b.weightsGib, 0.0001)
        assertEquals("Qwen3.5-2B-MLX-4bit", qwen2b.path)
        assertEquals(ModelEntry.STATUS_EXPECTED, qwen2b.status)
        assertEquals("Apache-2.0", qwen2b.licence)

        val qwen9b = catalogue.models[1]
        assertEquals("qwen35-9b-mlx4", qwen9b.id)
        assertEquals("Qwen3.5-9B", qwen9b.name)
        assertEquals("qwen35_hybrid", qwen9b.arch)
        assertEquals(5.57, qwen9b.weightsGib, 0.0001)
        assertEquals("Qwen3.5-9B-MLX-4bit", qwen9b.path)
        assertEquals(ModelEntry.STATUS_VERIFIED_ADRENO_840, qwen9b.status)
        assertEquals("Apache-2.0", qwen9b.licence)

        assertEquals(qwen2b, catalogue.defaultModel())
        assertEquals(qwen9b, catalogue.byId("qwen35-9b-mlx4"))
        assertEquals(qwen9b, catalogue.byPath("Qwen3.5-9B-MLX-4bit"))
        assertNull(catalogue.byId("missing"))
        assertEquals(
            listOf("qwen35-9b-mlx4"),
            catalogue.models.filter { it.status == ModelEntry.STATUS_VERIFIED_ADRENO_840 }.map { it.id },
        )
    }

    @Test
    fun `maps catalogue statuses to readable picker labels`() {
        val base =
            ModelEntry(
                id = "m",
                name = "M",
                arch = "a",
                weightsGib = 1.0,
                path = "M-4bit",
                status = ModelEntry.STATUS_VERIFIED_ADRENO_840,
                licence = "Apache-2.0",
            )
        assertEquals("Verified on Adreno 840", base.statusLabel())
        assertEquals("Expected", base.copy(status = ModelEntry.STATUS_EXPECTED).statusLabel())
        assertEquals("Untested", base.copy(status = ModelEntry.STATUS_UNTESTED).statusLabel())
        assertEquals("custom-tag", base.copy(status = "custom-tag").statusLabel())
    }

    @Test
    fun `rejects an unsupported catalogue version`() {
        val json = """{"version": 2, "models": []}"""
        assertThrows(IllegalArgumentException::class.java) { ModelCatalogue.parse(json) }
    }

    @Test
    fun `rejects entries with missing required fields`() {
        val missingLicence =
            """{"version": 1, "models": [{"id":"a","name":"A","arch":"q","weights_gib":1.0,"path":"A","status":"expected"}]}"""
        assertThrows(IllegalArgumentException::class.java) { ModelCatalogue.parse(missingLicence) }
    }

    @Test
    fun `rejects duplicate model ids`() {
        val duplicate =
            """
            {
              "version": 1,
              "models": [
                {"id":"dup","name":"A","arch":"q","weights_gib":1.0,"path":"A","status":"expected","licence":"MIT"},
                {"id":"dup","name":"B","arch":"q","weights_gib":2.0,"path":"B","status":"expected","licence":"MIT"}
              ]
            }
            """.trimIndent()
        assertThrows(IllegalArgumentException::class.java) { ModelCatalogue.parse(duplicate) }
    }

    @Test
    fun `rejects path traversal or directory separators in model path`() {
        for (badPath in listOf("../escape", "sub/dir", "..", ".", "a\\b")) {
            val escaped = badPath.replace("\\", "\\\\")
            val json =
                """{"version": 1, "models": [{"id":"a","name":"A","arch":"q","weights_gib":1.0,"path":"$escaped","status":"expected","licence":"MIT"}]}"""
            assertThrows(IllegalArgumentException::class.java, { ModelCatalogue.parse(json) }, "path=$badPath")
        }
    }

    @Test
    fun `rejects zero or negative model weight size`() {
        val zero =
            """{"version": 1, "models": [{"id":"a","name":"A","arch":"q","weights_gib":0,"path":"A","status":"expected","licence":"MIT"}]}"""
        val negative =
            """{"version": 1, "models": [{"id":"a","name":"A","arch":"q","weights_gib":-1.2,"path":"A","status":"expected","licence":"MIT"}]}"""
        assertThrows(IllegalArgumentException::class.java) { ModelCatalogue.parse(zero) }
        assertThrows(IllegalArgumentException::class.java) { ModelCatalogue.parse(negative) }
    }

    @Test
    fun `rejects malformed JSON`() {
        assertThrows(IllegalArgumentException::class.java) { ModelCatalogue.parse("{not-json") }
        assertThrows(IllegalArgumentException::class.java) { ModelCatalogue.parse("[]") }
        assertThrows(IllegalArgumentException::class.java) { ModelCatalogue.parse("""{"version":1,"models":[]} trailing""") }
    }
}
