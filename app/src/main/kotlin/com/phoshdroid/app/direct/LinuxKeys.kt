package com.phoshdroid.app.direct

import android.view.KeyEvent

/**
 * Omnihome: Android key codes to Linux input key codes (linux/input-event-codes.h), for keys that
 * come without a scan code (virtual keys). A hardware keyboard's own scan code is used as it is.
 */
object LinuxKeys {
    private val map: Map<Int, Int> =
        buildMap {
            val letters = intArrayOf(30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38, 50, 49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44)
            for (i in 0 until 26) put(KeyEvent.KEYCODE_A + i, letters[i])
            put(KeyEvent.KEYCODE_0, 11)
            for (i in 1..9) put(KeyEvent.KEYCODE_0 + i, 1 + i)
            put(KeyEvent.KEYCODE_ESCAPE, 1)
            put(KeyEvent.KEYCODE_MINUS, 12)
            put(KeyEvent.KEYCODE_EQUALS, 13)
            put(KeyEvent.KEYCODE_DEL, 14)
            put(KeyEvent.KEYCODE_TAB, 15)
            put(KeyEvent.KEYCODE_LEFT_BRACKET, 26)
            put(KeyEvent.KEYCODE_RIGHT_BRACKET, 27)
            put(KeyEvent.KEYCODE_ENTER, 28)
            put(KeyEvent.KEYCODE_CTRL_LEFT, 29)
            put(KeyEvent.KEYCODE_SEMICOLON, 39)
            put(KeyEvent.KEYCODE_APOSTROPHE, 40)
            put(KeyEvent.KEYCODE_GRAVE, 41)
            put(KeyEvent.KEYCODE_SHIFT_LEFT, 42)
            put(KeyEvent.KEYCODE_BACKSLASH, 43)
            put(KeyEvent.KEYCODE_COMMA, 51)
            put(KeyEvent.KEYCODE_PERIOD, 52)
            put(KeyEvent.KEYCODE_SLASH, 53)
            put(KeyEvent.KEYCODE_SHIFT_RIGHT, 54)
            put(KeyEvent.KEYCODE_ALT_LEFT, 56)
            put(KeyEvent.KEYCODE_SPACE, 57)
            put(KeyEvent.KEYCODE_CAPS_LOCK, 58)
            for (i in 0 until 10) put(KeyEvent.KEYCODE_F1 + i, 59 + i)
            put(KeyEvent.KEYCODE_F11, 87)
            put(KeyEvent.KEYCODE_F12, 88)
            put(KeyEvent.KEYCODE_CTRL_RIGHT, 97)
            put(KeyEvent.KEYCODE_ALT_RIGHT, 100)
            put(KeyEvent.KEYCODE_MOVE_HOME, 102)
            put(KeyEvent.KEYCODE_DPAD_UP, 103)
            put(KeyEvent.KEYCODE_PAGE_UP, 104)
            put(KeyEvent.KEYCODE_DPAD_LEFT, 105)
            put(KeyEvent.KEYCODE_DPAD_RIGHT, 106)
            put(KeyEvent.KEYCODE_MOVE_END, 107)
            put(KeyEvent.KEYCODE_DPAD_DOWN, 108)
            put(KeyEvent.KEYCODE_PAGE_DOWN, 109)
            put(KeyEvent.KEYCODE_INSERT, 110)
            put(KeyEvent.KEYCODE_FORWARD_DEL, 111)
            put(KeyEvent.KEYCODE_META_LEFT, 125)
            put(KeyEvent.KEYCODE_META_RIGHT, 126)
        }

    /** The Linux key code for [event], or 0 when it has none. */
    fun code(event: KeyEvent): Int = code(event.keyCode, event.scanCode)

    fun code(
        keyCode: Int,
        scanCode: Int,
    ): Int = if (scanCode > 0) scanCode else map[keyCode] ?: 0
}
