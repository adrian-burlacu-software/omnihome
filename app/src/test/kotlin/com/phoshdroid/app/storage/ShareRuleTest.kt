package com.phoshdroid.app.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShareRuleTest {

    @Test
    fun `the desktop offers all files access only while it is missing and sharing is wanted`() {
        assertTrue(ShareRule.offerAllFilesAccess(null, allFilesGranted = false))
        assertTrue(ShareRule.offerAllFilesAccess("on", allFilesGranted = false))
        assertTrue(ShareRule.offerAllFilesAccess("auto", allFilesGranted = false))
        assertFalse(ShareRule.offerAllFilesAccess("off", allFilesGranted = false))
        assertFalse(ShareRule.offerAllFilesAccess("on", allFilesGranted = true))
        assertFalse(ShareRule.offerAllFilesAccess("auto", allFilesGranted = true))
    }

    @Test
    fun `auto follows the grant`() {
        assertEquals("auto", ShareRule.normalise("auto"))
        assertTrue(ShareRule.resolve("auto", allFilesGranted = true))
        assertFalse(ShareRule.resolve("auto", allFilesGranted = false))
    }

    @Test
    fun `an unset or unknown preference defaults to on`() {
        assertEquals("on", ShareRule.normalise(null))
        assertEquals("on", ShareRule.normalise("nonsense"))
        assertTrue(ShareRule.resolve(null, allFilesGranted = true))
        assertTrue(ShareRule.resolve(null, allFilesGranted = false))
        assertTrue(ShareRule.resolve("nonsense", allFilesGranted = false))
    }

    @Test
    fun `an explicit choice wins over the grant`() {
        assertEquals("on", ShareRule.normalise("on"))
        assertEquals("off", ShareRule.normalise("off"))
        assertTrue(ShareRule.resolve("on", allFilesGranted = true))
        assertTrue(ShareRule.resolve("on", allFilesGranted = false))
        assertFalse(ShareRule.resolve("off", allFilesGranted = true))
        assertFalse(ShareRule.resolve("off", allFilesGranted = false))
    }

    @Test
    fun `the old boolean switch becomes an explicit mode and absent defaults to on`() {
        assertEquals("on", ShareRule.modeFor(null, legacy = true))
        assertEquals("off", ShareRule.modeFor(null, legacy = false))
        assertEquals("on", ShareRule.modeFor(null, legacy = null))
        assertNull(ShareRule.fromLegacy(null))
    }

    @Test
    fun `a stored tri-state keeps its value and beats the old switch`() {
        assertEquals("auto", ShareRule.modeFor("auto", legacy = null))
        assertEquals("auto", ShareRule.modeFor("auto", legacy = true))
        assertEquals("auto", ShareRule.modeFor("auto", legacy = false))
        assertEquals("off", ShareRule.modeFor("off", legacy = true))
    }
}
