package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PageSizeGuardTest {
    @Test
    fun `allows llama_cpp on 4 KiB pages`() {
        assertEquals(PageSizeDecision.Allowed, PageSizeGuard.decide(InferenceBackend.LLAMACPP, 4096L))
    }

    @Test
    fun `refuses llama_cpp on 16 KiB pages with a plain explanation`() {
        val decision = PageSizeGuard.decide(InferenceBackend.LLAMACPP, 16_384L, "Qwen4-35B-A3B (llama.cpp)")
        assertTrue(decision is PageSizeDecision.Refused)
        val message = (decision as PageSizeDecision.Refused).message
        assertTrue(message.startsWith("Qwen4-35B-A3B (llama.cpp) cannot run on this phone"), message)
        assertTrue(message.contains("16 KiB memory pages"), message)
        assertTrue(message.contains("only works with 4 KiB pages"), message)
        assertTrue(message.contains("TensorFold models are not affected"), message)
    }

    @Test
    fun `refuses llama_cpp on any other page size and when the size is unreadable`() {
        for (size in listOf(8_192L, 65_536L, 0L, -1L)) {
            assertTrue(PageSizeGuard.decide(InferenceBackend.LLAMACPP, size) is PageSizeDecision.Refused, "page size $size")
        }
        val unreadable = PageSizeGuard.decide(InferenceBackend.LLAMACPP, -1L) as PageSizeDecision.Refused
        assertTrue(unreadable.message.contains("could not be read"), unreadable.message)
    }

    @Test
    fun `never refuses TensorFold, which does not use the pager`() {
        for (size in listOf(4096L, 16_384L, 65_536L, -1L)) {
            assertEquals(PageSizeDecision.Allowed, PageSizeGuard.decide(InferenceBackend.TENSORFOLD, size))
        }
    }
}
