package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppearanceTest {
    @Test
    fun `an unset or unknown choice follows the phone`() {
        assertEquals(Appearance.SYSTEM, Appearance.parse(null))
        assertEquals(Appearance.SYSTEM, Appearance.parse(""))
        assertEquals(Appearance.SYSTEM, Appearance.parse("sepia"))
    }

    @Test
    fun `the stored values parse to their choices`() {
        assertEquals(Appearance.SYSTEM, Appearance.parse("system"))
        assertEquals(Appearance.LIGHT, Appearance.parse("light"))
        assertEquals(Appearance.DARK, Appearance.parse("dark"))
    }

    @Test
    fun `the system choice follows the phone in both directions`() {
        assertTrue(resolveNight(Appearance.SYSTEM, systemNight = true))
        assertFalse(resolveNight(Appearance.SYSTEM, systemNight = false))
    }

    @Test
    fun `an explicit choice ignores the phone`() {
        assertFalse(resolveNight(Appearance.LIGHT, systemNight = true))
        assertTrue(resolveNight(Appearance.DARK, systemNight = false))
    }
}
