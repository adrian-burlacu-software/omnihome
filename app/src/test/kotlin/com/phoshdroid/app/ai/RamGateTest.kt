package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RamGateTest {
    private val qwen2b =
        ModelEntry(
            id = "qwen35-2b-mlx4",
            name = "Qwen3.5-2B",
            arch = "qwen35_hybrid",
            weightsGib = 1.4,
            path = "Qwen3.5-2B-MLX-4bit",
            status = ModelEntry.STATUS_EXPECTED,
            licence = "Apache-2.0",
        )

    private val qwen9b =
        ModelEntry(
            id = "qwen35-9b-mlx4",
            name = "Qwen3.5-9B",
            arch = "qwen35_hybrid",
            weightsGib = 5.57,
            path = "Qwen3.5-9B-MLX-4bit",
            status = ModelEntry.STATUS_VERIFIED_ADRENO_840,
            licence = "Apache-2.0",
        )

    private val model27b =
        ModelEntry(
            id = "qwen-27b-mlx4",
            name = "Qwen-27B",
            arch = "dense",
            weightsGib = 15.5,
            path = "Qwen-27B-MLX-4bit",
            status = ModelEntry.STATUS_UNTESTED,
            licence = "Apache-2.0",
        )

    private fun gib(value: Double): Long = (value * RamGate.BYTES_PER_GIB).toLong()

    @Test
    fun `proceeds when available memory exceeds weights plus 1_5 GiB headroom`() {
        val result = RamGate.check(availMemBytes = gib(8.0), totalMemBytes = gib(12.0), model = qwen9b)

        val proceed = assertInstanceOf(RamCheckResult.Proceed::class.java, result)
        assertEquals(8.0, proceed.availableGib, 0.001)
        assertEquals(12.0, proceed.totalGib, 0.001)
        assertEquals(7.07, proceed.requiredAvailableGib, 0.001)
    }

    @Test
    fun `proceeds at the exact available-memory headroom boundary`() {
        val exact = RamGate.requiredBytes(qwen9b.weightsGib)
        val result = RamGate.check(availMemBytes = exact, totalMemBytes = gib(12.0), model = qwen9b)

        assertInstanceOf(RamCheckResult.Proceed::class.java, result)
    }

    @Test
    fun `proceeds with warning on verified Fold numbers 5_57 GiB weights 4_9 GiB available and 12 GiB total`() {
        val result = RamGate.check(availMemBytes = gib(4.9), totalMemBytes = gib(12.0), model = qwen9b)

        val warning = assertInstanceOf(RamCheckResult.ProceedWithWarning::class.java, result)
        assertEquals(4.9, warning.availableGib, 0.01)
        assertEquals(12.0, warning.totalGib, 0.01)
        assertEquals(7.07, warning.requiredAvailableGib, 0.001)
        assertTrue(warning.message.contains("Qwen3.5-9B"))
        assertTrue(warning.message.contains("4.90 GiB"))
        assertTrue(warning.message.contains("5.57 GiB"))
        assertTrue(warning.message.contains("12.00 GiB"))
        assertTrue(warning.message.contains("evicting"))
    }

    @Test
    fun `proceeds with warning at 6_3 GiB available on 12 GiB total for Qwen3_5-9B`() {
        val result = RamGate.check(availMemBytes = gib(6.3), totalMemBytes = gib(12.0), model = qwen9b)

        val warning = assertInstanceOf(RamCheckResult.ProceedWithWarning::class.java, result)
        assertEquals(6.3, warning.availableGib, 0.01)
        assertTrue(warning.message.contains("6.30 GiB"))
    }

    @Test
    fun `proceeds with warning at the exact 75 percent total-memory boundary`() {
        // 5.5 + 0.5 == 6.0 == 8.0 * 0.75, while avail 4.0 < 5.5 + 1.5
        val result =
            RamGate.check(
                availMemBytes = gib(4.0),
                totalMemBytes = gib(8.0),
                weightsGib = 5.5,
                modelName = "BoundaryModel",
            )

        assertInstanceOf(RamCheckResult.ProceedWithWarning::class.java, result)
    }

    @Test
    fun `blocks a 27B-class model on a 12 GiB device naming weights and total RAM`() {
        val result = RamGate.check(availMemBytes = gib(8.0), totalMemBytes = gib(12.0), model = model27b)

        val block = assertInstanceOf(RamCheckResult.Block::class.java, result)
        assertEquals(12.0, block.totalGib, 0.001)
        assertEquals(9.0, block.maxDeviceBudgetGib, 0.001)
        assertTrue(block.message.contains("Qwen-27B"))
        assertTrue(block.message.contains("15.50 GiB"))
        assertTrue(block.message.contains("12.00 GiB"))
    }

    @Test
    fun `blocks Qwen3_5-9B on an 8 GiB device where weights plus 0_5 GiB exceed 75 percent of total`() {
        // 5.57 + 0.5 = 6.07 > 8.0 * 0.75 = 6.0
        val result = RamGate.check(availMemBytes = gib(6.0), totalMemBytes = gib(8.0), model = qwen9b)

        val block = assertInstanceOf(RamCheckResult.Block::class.java, result)
        assertTrue(block.message.contains("5.57 GiB"))
        assertTrue(block.message.contains("8.00 GiB"))
    }

    @Test
    fun `proceeds for Qwen3_5-2B on 3 GiB available and 8 GiB total RAM`() {
        val result = RamGate.check(availMemBytes = gib(3.0), totalMemBytes = gib(8.0), model = qwen2b)

        val proceed = assertInstanceOf(RamCheckResult.Proceed::class.java, result)
        assertEquals(2.9, proceed.requiredAvailableGib, 0.001)
    }

    @Test
    fun `clamps negative memory values to zero and blocks with generic subject when name is omitted`() {
        val result = RamGate.check(availMemBytes = -1024L, totalMemBytes = -1024L, weightsGib = 1.4, modelName = null)

        val block = assertInstanceOf(RamCheckResult.Block::class.java, result)
        assertEquals(0.0, block.availableGib, 0.001)
        assertEquals(0.0, block.totalGib, 0.001)
        assertTrue(block.message.contains("this model"))
        assertTrue(block.message.contains("0.00 GiB"))
    }

    @Test
    fun `rejects negative or non-finite weights`() {
        assertThrows(IllegalArgumentException::class.java) {
            RamGate.check(availMemBytes = gib(8.0), totalMemBytes = gib(12.0), weightsGib = -0.1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RamGate.check(availMemBytes = gib(8.0), totalMemBytes = gib(12.0), weightsGib = Double.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RamGate.check(availMemBytes = gib(8.0), totalMemBytes = gib(12.0), weightsGib = Double.POSITIVE_INFINITY)
        }
    }

    @Test
    fun `a paged model asks for its resident footprint, not its file size`() {
        val paged = LlamaCppFixtures.entry()

        assertEquals(4.5, paged.ramGib, 1e-9)
        assertEquals(6.0, RamGate.requiredGibFor(paged), 1e-9)

        // The regression this pins: the model row derived its requirement from weights_gib and claimed
        // 21.79 + 1.5 = 23.29 GiB of free RAM for a model the start gate launches in 6.00 GiB, so the
        // row contradicted the low-RAM dialog on the same screen.
        assertTrue(RamGate.requiredGibFor(paged) < RamGate.requiredGib(paged.weightsGib))
    }

    @Test
    fun `a dense model asks for its weights plus headroom`() {
        assertEquals(5.57, qwen9b.ramGib, 1e-9)
        assertEquals(7.07, RamGate.requiredGibFor(qwen9b), 1e-9)
    }
}
