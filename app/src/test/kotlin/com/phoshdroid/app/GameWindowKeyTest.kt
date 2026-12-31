package com.phoshdroid.app

import android.view.InputDevice
import android.view.KeyEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GameWindowKeyTest {
    @Test fun `a focused game keeps pad presses and releases when the surface loses child focus`() {
        val frames = mutableListOf<SteamPadFrame>()
        val pad = SteamPadInput { frames.add(it) }
        fun send(key: Int, down: Boolean) = routeWindowKey(
            windowActive = true,
            surfaceFocused = false,
            focusedKey = { error("Keyboard path requires child focus") },
            controllerOnly = { pad.button(1, InputDevice.SOURCE_GAMEPAD, true, key, down, 0, false) },
        )
        assertTrue(send(KeyEvent.KEYCODE_BUTTON_A, true))
        assertTrue(send(KeyEvent.KEYCODE_BUTTON_A, false))
        assertFalse(send(KeyEvent.KEYCODE_BACK, true))
        assertEquals(listOf(SteamPadFrame(buttons = 0x1000), SteamPadFrame()), frames)
    }

    @Test fun `a dialog blocks the game and focused keyboard events keep their original handler`() {
        for (focused in listOf(false, true)) {
            assertFalse(routeWindowKey(false, focused, { error("Unexpected key") }, { error("Unexpected pad") }))
        }
        assertTrue(routeWindowKey(true, true, { true }, { error("Duplicate dispatch") }))
        assertFalse(routeWindowKey(true, true, { false }, { error("Duplicate dispatch") }))
    }
}
