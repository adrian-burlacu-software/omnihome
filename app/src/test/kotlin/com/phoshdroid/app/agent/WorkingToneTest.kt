package com.phoshdroid.app.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class WorkingToneTest {
    private val allowed =
        WorkingToneInputs(
            working = true,
            speaking = false,
            ringerMode = RingerMode.NORMAL,
            musicVolume = 7,
            foreground = true,
        )

    @Test
    fun `allows the pulse while a turn works in the foreground with sound on`() {
        assertTrue(WorkingTone.shouldPulse(allowed))
    }

    @Test
    fun `blocks the pulse until the page reports a working turn`() {
        assertFalse(WorkingTone.shouldPulse(allowed.copy(working = false)))
    }

    @Test
    fun `blocks the pulse while the answer is being spoken`() {
        assertFalse(WorkingTone.shouldPulse(allowed.copy(speaking = true)))
    }

    @Test
    fun `blocks the pulse outside the foreground`() {
        assertFalse(WorkingTone.shouldPulse(allowed.copy(foreground = false)))
    }

    @Test
    fun `blocks the pulse in silent and vibrate ringer modes`() {
        assertFalse(WorkingTone.shouldPulse(allowed.copy(ringerMode = RingerMode.SILENT)))
        assertFalse(WorkingTone.shouldPulse(allowed.copy(ringerMode = RingerMode.VIBRATE)))
    }

    @Test
    fun `blocks the pulse at zero media volume`() {
        assertFalse(WorkingTone.shouldPulse(allowed.copy(musicVolume = 0)))
        assertTrue(WorkingTone.shouldPulse(allowed.copy(musicVolume = 1)))
    }

    @Test
    fun `every single stop condition is enough to silence the pulse`() {
        val blocked =
            listOf(
                allowed.copy(working = false),
                allowed.copy(speaking = true),
                allowed.copy(foreground = false),
                allowed.copy(ringerMode = RingerMode.SILENT),
                allowed.copy(ringerMode = RingerMode.VIBRATE),
                allowed.copy(musicVolume = 0),
            )
        blocked.forEach { inputs ->
            assertFalse(WorkingTone.shouldPulse(inputs), "must be silent for $inputs")
        }
    }

    @Test
    fun `keeps the cadence inside the brief's bands`() {
        assertEquals(2_500L, WorkingTone.PERIOD_MS)
        assertTrue(WorkingTone.TONE_DURATION_MS in 50..80, "tone ${WorkingTone.TONE_DURATION_MS} ms")
        assertTrue(
            WorkingTone.TONE_FREQUENCY_HZ in 600.0..700.0,
            "tone ${WorkingTone.TONE_FREQUENCY_HZ} Hz",
        )
        assertTrue(WorkingTone.VOLUME_PERCENT in 1..8, "volume ${WorkingTone.VOLUME_PERCENT}%")
    }

    @Test
    fun `renders a sixty millisecond pulse at the chosen sample rate`() {
        val samples = WorkingTone.pulseSamples(WorkingTone.SAMPLE_RATE)
        assertEquals(WorkingTone.SAMPLE_RATE * WorkingTone.TONE_DURATION_MS / 1000, samples.size)
    }

    @Test
    fun `peaks at the chosen amplitude of full scale`() {
        val samples = WorkingTone.pulseSamples()
        val peak = samples.maxOf { abs(it.toInt()) }
        val ceiling = (Short.MAX_VALUE * (WorkingTone.VOLUME_PERCENT / 100.0)).roundToInt()
        assertTrue(peak <= ceiling, "peak $peak is above the ${ceiling} ceiling")
        assertTrue(peak >= ceiling / 2, "peak $peak is too quiet to be recognisable")
    }

    @Test
    fun `carries the chosen frequency`() {
        val samples = WorkingTone.pulseSamples()
        val rising = samples.indices.count { index -> index > 0 && samples[index - 1] < 0 && samples[index] >= 0 }
        val expected = WorkingTone.TONE_FREQUENCY_HZ * WorkingTone.TONE_DURATION_MS / 1000.0
        assertTrue(abs(rising - expected) <= 1.0, "$rising rising crossings, expected about $expected")
    }

    @Test
    fun `ramps both ends so the pulse cannot click`() {
        val samples = WorkingTone.pulseSamples()
        assertEquals(0, samples.first().toInt())
        assertEquals(0, samples.last().toInt())
        assertTrue(samples.take(10).maxOf { abs(it.toInt()) } < 100, "pulse attacks too fast")
        assertTrue(samples.takeLast(10).maxOf { abs(it.toInt()) } < 100, "pulse decays too fast")
    }
}
