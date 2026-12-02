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

    @Test
    fun `allows launch when available memory exceeds weights plus 1_5 GiB headroom`() {
        val eightGib = 8L * RamGate.BYTES_PER_GIB
        val result = RamGate.check(availMemBytes = eightGib, model = qwen9b)

        val allowed = assertInstanceOf(RamCheckResult.Allowed::class.java, result)
        assertEquals(8.0, allowed.availableGib, 0.001)
        assertEquals(7.07, allowed.requiredGib, 0.001)
    }

    @Test
    fun `allows launch at the exact threshold boundary`() {
        val exact = RamGate.requiredBytes(qwen9b.weightsGib)
        val result = RamGate.check(availMemBytes = exact, model = qwen9b)

        assertInstanceOf(RamCheckResult.Allowed::class.java, result)
    }

    @Test
    fun `refuses launch one byte below weights plus 1_5 GiB headroom`() {
        val justShort = RamGate.requiredBytes(qwen9b.weightsGib) - 1L
        val result = RamGate.check(availMemBytes = justShort, model = qwen9b)

        val refused = assertInstanceOf(RamCheckResult.Refused::class.java, result)
        assertTrue(refused.message.contains("Qwen3.5-9B"))
        assertTrue(refused.message.contains("7.07 GiB"))
        assertTrue(refused.message.contains("5.57 GiB"))
        assertTrue(refused.message.contains("1.5 GiB"))
    }

    @Test
    fun `refuses Qwen3_5-9B on 6 GiB free RAM with a readable message`() {
        val sixGib = 6L * RamGate.BYTES_PER_GIB
        val result = RamGate.check(availMemBytes = sixGib, model = qwen9b)

        val refused = assertInstanceOf(RamCheckResult.Refused::class.java, result)
        assertEquals(6.0, refused.availableGib, 0.001)
        assertEquals(7.07, refused.requiredGib, 0.001)
        assertTrue(refused.message.contains("Not enough free RAM"))
        assertTrue(refused.message.contains("6.00 GiB"))
    }

    @Test
    fun `allows Qwen3_5-2B on 3 GiB free RAM`() {
        val threeGib = 3L * RamGate.BYTES_PER_GIB
        val result = RamGate.check(availMemBytes = threeGib, model = qwen2b)

        val allowed = assertInstanceOf(RamCheckResult.Allowed::class.java, result)
        assertEquals(2.9, allowed.requiredGib, 0.001)
    }

    @Test
    fun `clamps negative available memory to zero GiB and refuses`() {
        val result = RamGate.check(availMemBytes = -1024L, weightsGib = 1.4, modelName = null)

        val refused = assertInstanceOf(RamCheckResult.Refused::class.java, result)
        assertEquals(0.0, refused.availableGib, 0.001)
        assertTrue(refused.message.contains("this model"))
        assertTrue(refused.message.contains("0.00 GiB"))
    }

    @Test
    fun `rejects negative or non-finite weights`() {
        assertThrows(IllegalArgumentException::class.java) {
            RamGate.check(availMemBytes = 8L * RamGate.BYTES_PER_GIB, weightsGib = -0.1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RamGate.check(availMemBytes = 8L * RamGate.BYTES_PER_GIB, weightsGib = Double.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RamGate.check(availMemBytes = 8L * RamGate.BYTES_PER_GIB, weightsGib = Double.POSITIVE_INFINITY)
        }
    }
}
