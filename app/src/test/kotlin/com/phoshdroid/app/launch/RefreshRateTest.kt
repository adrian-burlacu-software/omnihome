package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RefreshRateTest {

    @Test
    fun `auto matches 120 Hz panel on 8 GB+ Adreno device`() {
        assertEquals(
            120_000,
            RefreshRate.resolve(RefreshRate.AUTO, displayRefreshHz = 120f, gpu = GpuMode.KGSL, lowMemory = false),
        )
    }

    @Test
    fun `auto matches 60 Hz and 90 Hz panels on Adreno device`() {
        assertEquals(
            60_000,
            RefreshRate.resolve(RefreshRate.AUTO, displayRefreshHz = 60.0f, gpu = GpuMode.KGSL, lowMemory = false),
        )
        assertEquals(
            90_000,
            RefreshRate.resolve(RefreshRate.AUTO, displayRefreshHz = 90.0f, gpu = GpuMode.KGSL, lowMemory = false),
        )
    }

    @Test
    fun `auto caps 90 and 120 Hz panels at 60 Hz in software GPU mode`() {
        assertEquals(
            60_000,
            RefreshRate.resolve(RefreshRate.AUTO, displayRefreshHz = 120f, gpu = GpuMode.SOFTWARE, lowMemory = false),
        )
        assertEquals(
            60_000,
            RefreshRate.resolve(RefreshRate.AUTO, displayRefreshHz = 90f, gpu = GpuMode.SOFTWARE, lowMemory = false),
        )
    }

    @Test
    fun `auto caps 90 and 120 Hz panels at 60 Hz on 4-6 GB budget Snapdragon`() {
        assertEquals(
            60_000,
            RefreshRate.resolve(RefreshRate.AUTO, displayRefreshHz = 120f, gpu = GpuMode.KGSL, lowMemory = true),
        )
        assertEquals(
            60_000,
            RefreshRate.resolve(RefreshRate.AUTO, displayRefreshHz = 90f, gpu = GpuMode.KGSL, lowMemory = true),
        )
    }

    @Test
    fun `explicit user setting overrides caps in every mode`() {
        assertEquals(
            120_000,
            RefreshRate.resolve("120000", displayRefreshHz = 60f, gpu = GpuMode.SOFTWARE, lowMemory = true),
        )
        assertEquals(
            30_000,
            RefreshRate.resolve("30000", displayRefreshHz = 120f, gpu = GpuMode.KGSL, lowMemory = false),
        )
    }

    @Test
    fun `unreadable panel refresh defaults safely to 60 Hz`() {
        assertEquals(
            60_000,
            RefreshRate.resolve(RefreshRate.AUTO, displayRefreshHz = 0f, gpu = GpuMode.KGSL, lowMemory = false),
        )
        assertEquals(
            60_000,
            RefreshRate.resolve(null, displayRefreshHz = Float.NaN, gpu = GpuMode.KGSL, lowMemory = false),
        )
    }

    @Test
    fun `garbage stored values normalise back to auto`() {
        assertEquals(RefreshRate.AUTO, RefreshRate.normalise("fast"))
        assertEquals(RefreshRate.AUTO, RefreshRate.normalise("500"))
        assertEquals("60000", RefreshRate.normalise(" 60000 "))
    }
}
