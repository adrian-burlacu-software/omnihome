package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SoftwareResolutionTest {
    @Test
    fun `software never halves, whatever is asked`() {
        for (pref in listOf(SoftwareResolution.PREF_AUTO, SoftwareResolution.PREF_HALF, SoftwareResolution.PREF_NATIVE)) {
            assertFalse(SoftwareResolution.shouldScaleHalf(GpuMode.SOFTWARE, 2, false, pref, tightMemory = true), pref)
        }
        assertEquals(2, SoftwareResolution.forSession(GpuMode.SOFTWARE, 2, false).guestScale)
    }

    @Test
    fun `a GPU stays native on auto with enough RAM`() {
        assertFalse(SoftwareResolution.shouldScaleHalf(GpuMode.KGSL, 2, false))
        assertFalse(SoftwareResolution.shouldScaleHalf(GpuMode.XCLIPSE, 2, false))
    }

    @Test
    fun `auto halves a GPU on tight-memory devices`() {
        assertTrue(SoftwareResolution.shouldScaleHalf(GpuMode.KGSL, 2, false, SoftwareResolution.PREF_AUTO, tightMemory = true))
    }

    @Test
    fun `half preference halves a GPU and runs the guest at 1`() {
        val session = SoftwareResolution.forSession(GpuMode.XCLIPSE, 2, false, SoftwareResolution.PREF_HALF)
        assertTrue(session.halfResolution)
        assertEquals(1, session.guestScale)
    }

    @Test
    fun `native preference keeps full size on tight RAM`() {
        assertFalse(SoftwareResolution.shouldScaleHalf(GpuMode.KGSL, 2, false, SoftwareResolution.PREF_NATIVE, tightMemory = true))
    }

    @Test
    fun `docked and scale-1 sessions remain native even with half preference`() {
        assertFalse(SoftwareResolution.shouldScaleHalf(GpuMode.KGSL, 2, true, SoftwareResolution.PREF_HALF, tightMemory = true))
        assertFalse(SoftwareResolution.shouldScaleHalf(GpuMode.KGSL, 1, false, SoftwareResolution.PREF_HALF, tightMemory = true))
        assertEquals(2, SoftwareResolution.forSession(GpuMode.KGSL, 2, true, SoftwareResolution.PREF_HALF).guestScale)
    }

    @Test
    fun `the predicted output halves each axis, an odd side losing the half pixel`() {
        assertEquals(XGeometry(1600, 985, 0), SoftwareResolution.halved(XGeometry(3201, 1971, 0)))
        assertEquals(XGeometry(1600, 1068, 7), SoftwareResolution.halved(XGeometry(3200, 2136, 7)))
    }
}
