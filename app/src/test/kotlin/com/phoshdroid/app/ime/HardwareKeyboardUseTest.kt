package com.phoshdroid.app.ime

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The "only when needed" half of the keyboard rule: a hardware keyboard counts while it is being
 * typed on, not while it is merely attached.
 */
class HardwareKeyboardUseTest {
    private val now = 1_000_000L
    private val qwerty = 2
    private val noKeys = HardwareKeyboardUse.KEYBOARD_NOKEYS

    private fun inUse(
        keyboard: Int = qwerty,
        lastKeyDownMs: Long = 0,
        nowMs: Long = now,
        recentMs: Long = HardwareKeyboardUse.RECENT_MS,
    ) = HardwareKeyboardUse.inUse(keyboard, lastKeyDownMs, nowMs, recentMs)

    @Test
    fun `a phone with no keyboard attached and nothing typed leaves the soft keyboard alone`() {
        assertFalse(inUse(keyboard = noKeys))
    }

    @Test
    fun `a keyboard that just typed is in use`() {
        assertTrue(inUse(lastKeyDownMs = now - 1_000))
    }

    @Test
    fun `a key on the edge of the window still counts`() {
        assertTrue(inUse(lastKeyDownMs = now - HardwareKeyboardUse.RECENT_MS))
    }

    @Test
    fun `a key one millisecond outside the window does not count`() {
        assertFalse(inUse(lastKeyDownMs = now - HardwareKeyboardUse.RECENT_MS - 1))
    }

    @Test
    fun `a connected keyboard that has not typed this session is a stale pairing, not use`() {
        assertFalse(inUse(lastKeyDownMs = 0))
    }

    @Test
    fun `a pogo keyboard the configuration does not report counts once it types`() {
        assertTrue(inUse(keyboard = noKeys, lastKeyDownMs = now - 100))
    }

    @Test
    fun `a reading from a clock that went backwards counts as recent`() {
        assertTrue(inUse(lastKeyDownMs = now + 5_000))
    }
}
