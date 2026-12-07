package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TensorFoldMastheadTest {
    @Test
    fun `clock prints a zero-padded 24-hour time`() {
        assertEquals("21:04", TensorFoldMasthead.clock(21, 4))
        assertEquals("09:05", TensorFoldMasthead.clock(9, 5))
        assertEquals("00:00", TensorFoldMasthead.clock(0, 0))
        assertEquals("23:59", TensorFoldMasthead.clock(23, 59))
    }

    @Test
    fun `clock refuses values a wall clock cannot show`() {
        assertThrows(IllegalArgumentException::class.java) { TensorFoldMasthead.clock(24, 0) }
        assertThrows(IllegalArgumentException::class.java) { TensorFoldMasthead.clock(-1, 0) }
        assertThrows(IllegalArgumentException::class.java) { TensorFoldMasthead.clock(12, 60) }
    }

    @Test
    fun `startStopState maps stopped, starting and running onto single-word statuses and mono glyphs`() {
        val stoppedReady =
            TensorFoldMasthead.startStopState(startInProgress = false, headlessRunning = false, canStart = true)
        assertEquals(TensorFoldSessionStatus.STOPPED, stoppedReady.status)
        assertEquals("▶", stoppedReady.glyph)
        assertTrue(stoppedReady.enabled)
        assertFalse(stoppedReady.busy)
        assertFalse(stoppedReady.isStopAction)

        val stoppedNoModel =
            TensorFoldMasthead.startStopState(startInProgress = false, headlessRunning = false, canStart = false)
        assertEquals(TensorFoldSessionStatus.STOPPED, stoppedNoModel.status)
        assertEquals("▶", stoppedNoModel.glyph)
        assertFalse(stoppedNoModel.enabled)
        assertFalse(stoppedNoModel.busy)
        assertFalse(stoppedNoModel.isStopAction)

        val starting =
            TensorFoldMasthead.startStopState(startInProgress = true, headlessRunning = false, canStart = true)
        assertEquals(TensorFoldSessionStatus.STARTING, starting.status)
        assertEquals("▶", starting.glyph)
        assertFalse(starting.enabled)
        assertTrue(starting.busy)
        assertFalse(starting.isStopAction)

        val running =
            TensorFoldMasthead.startStopState(startInProgress = false, headlessRunning = true, canStart = false)
        assertEquals(TensorFoldSessionStatus.RUNNING, running.status)
        assertEquals("■", running.glyph)
        assertTrue(running.enabled)
        assertFalse(running.busy)
        assertTrue(running.isStopAction)
    }

    @Test
    fun `every session status label is a single word, never a sentence`() {
        assertEquals(
            setOf("STOPPED", "STARTING", "RUNNING"),
            TensorFoldSessionStatus.entries.map { it.label }.toSet(),
        )
        for (status in TensorFoldSessionStatus.entries) {
            assertTrue(
                Regex("^[A-Z]+$").matches(status.label),
                "Status label must be a single word, got `${status.label}`",
            )
        }
    }
}
