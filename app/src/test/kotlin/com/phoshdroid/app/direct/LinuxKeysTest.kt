package com.phoshdroid.app.direct

import android.view.KeyEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LinuxKeysTest {
    @Test
    fun `a hardware keyboard's scan code is used as it is`() {
        assertEquals(30, LinuxKeys.code(KeyEvent.KEYCODE_Q, 30))
    }

    @Test
    fun `virtual keys map to Linux key codes`() {
        assertEquals(30, LinuxKeys.code(KeyEvent.KEYCODE_A, 0)) // KEY_A
        assertEquals(44, LinuxKeys.code(KeyEvent.KEYCODE_Z, 0)) // KEY_Z
        assertEquals(11, LinuxKeys.code(KeyEvent.KEYCODE_0, 0)) // KEY_0
        assertEquals(2, LinuxKeys.code(KeyEvent.KEYCODE_1, 0)) // KEY_1
        assertEquals(28, LinuxKeys.code(KeyEvent.KEYCODE_ENTER, 0)) // KEY_ENTER
        assertEquals(14, LinuxKeys.code(KeyEvent.KEYCODE_DEL, 0)) // KEY_BACKSPACE
        assertEquals(111, LinuxKeys.code(KeyEvent.KEYCODE_FORWARD_DEL, 0)) // KEY_DELETE
        assertEquals(103, LinuxKeys.code(KeyEvent.KEYCODE_DPAD_UP, 0)) // KEY_UP
        assertEquals(68, LinuxKeys.code(KeyEvent.KEYCODE_F10, 0)) // KEY_F10
        assertEquals(88, LinuxKeys.code(KeyEvent.KEYCODE_F12, 0)) // KEY_F12
        assertEquals(125, LinuxKeys.code(KeyEvent.KEYCODE_META_LEFT, 0)) // KEY_LEFTMETA
    }

    @Test
    fun `keys without a Linux code are left to Android`() {
        assertEquals(0, LinuxKeys.code(KeyEvent.KEYCODE_CAMERA, 0))
    }
}
