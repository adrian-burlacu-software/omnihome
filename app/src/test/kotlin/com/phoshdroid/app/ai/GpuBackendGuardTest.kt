package com.phoshdroid.app.ai

import com.phoshdroid.app.launch.GpuMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GpuBackendGuardTest {
    @Test
    fun `allows TensorFold when Adreno KGSL is active`() {
        assertEquals(
            GpuBackendDecision.Allowed,
            GpuBackendGuard.decide(InferenceBackend.TENSORFOLD, GpuMode.KGSL, "Qwen3.5-9B"),
        )
    }

    @Test
    fun `refuses TensorFold on non-Adreno software GPU with a clear explanation`() {
        val decision = GpuBackendGuard.decide(InferenceBackend.TENSORFOLD, GpuMode.SOFTWARE, "Qwen3.5-9B")
        assertTrue(decision is GpuBackendDecision.Refused)
        val msg = (decision as GpuBackendDecision.Refused).message
        assertTrue(msg.contains("Qwen3.5-9B"), msg)
        assertTrue(msg.contains("Adreno"), msg)
        assertTrue(msg.contains("llama.cpp"), msg)
    }

    @Test
    fun `allows llama_cpp CPU backend regardless of GPU mode`() {
        assertEquals(
            GpuBackendDecision.Allowed,
            GpuBackendGuard.decide(InferenceBackend.LLAMACPP, GpuMode.SOFTWARE, "Qwen4-35B-A3B"),
        )
        assertEquals(
            GpuBackendDecision.Allowed,
            GpuBackendGuard.decide(InferenceBackend.LLAMACPP, GpuMode.KGSL, "Qwen4-35B-A3B"),
        )
    }

    @Test
    fun `filters catalogue to CPU models on non-Adreno devices`() {
        val tf = ModelEntry(
            id = "qwen35-9b",
            name = "Qwen3.5-9B",
            arch = "qwen35_hybrid",
            weightsGib = 5.57,
            path = "Qwen3.5-9B",
            status = "verified-adreno840",
            licence = "Apache-2.0",
            backend = InferenceBackend.TENSORFOLD,
        )
        val llama = ModelEntry(
            id = "qwen4-35b",
            name = "Qwen4-35B",
            arch = "qwen4exp",
            weightsGib = 21.79,
            path = "Qwen4-35B",
            status = "untested",
            licence = "Apache-2.0",
            backend = InferenceBackend.LLAMACPP,
        )
        assertEquals(listOf(llama), GpuBackendGuard.runnableModels(listOf(tf, llama), GpuMode.SOFTWARE))
        assertEquals(listOf(tf, llama), GpuBackendGuard.runnableModels(listOf(tf, llama), GpuMode.KGSL))
    }
}
