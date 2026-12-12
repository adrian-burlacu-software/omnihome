package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeviceMemoryTest {

    @Test
    fun `4 GB device classifies as tight and low memory`() {
        val tier = DeviceMemory.classify(totalBytes = 3_800_000_000L, androidLowRam = false)
        assertTrue(tier.tightMemory)
        assertTrue(tier.lowMemory)
    }

    @Test
    fun `6 GB device classifies as low memory but not tight`() {
        val tier = DeviceMemory.classify(totalBytes = 5_800_000_000L, androidLowRam = false)
        assertFalse(tier.tightMemory)
        assertTrue(tier.lowMemory)
    }

    @Test
    fun `8 GB and 12 GB devices classify as neither low nor tight`() {
        val eightGb = DeviceMemory.classify(totalBytes = 7_800_000_000L, androidLowRam = false)
        val twelveGb = DeviceMemory.classify(totalBytes = 11_400_000_000L, androidLowRam = false)
        assertFalse(eightGb.lowMemory)
        assertFalse(eightGb.tightMemory)
        assertFalse(twelveGb.lowMemory)
        assertFalse(twelveGb.tightMemory)
    }

    @Test
    fun `Android isLowRamDevice flag forces tight and low memory regardless of totalBytes`() {
        val tier = DeviceMemory.classify(totalBytes = 0L, androidLowRam = true)
        assertTrue(tier.tightMemory)
        assertTrue(tier.lowMemory)
    }

    @Test
    fun `unreadable totalBytes without isLowRamDevice stays conservative`() {
        val tier = DeviceMemory.classify(totalBytes = 0L, androidLowRam = false)
        assertFalse(tier.lowMemory)
        assertFalse(tier.tightMemory)
    }
}
