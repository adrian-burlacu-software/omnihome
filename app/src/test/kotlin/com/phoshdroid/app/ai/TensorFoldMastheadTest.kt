package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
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
}
