package com.phoshdroid.app.ime

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CursorFocusSettleTest {
    private val field = TextFocus.parse("1 0 0")

    @Test
    fun `a field only the cursor reports waits to settle`() {
        assertEquals(CursorFocusSettle.CURSOR_ONLY_MS, CursorFocusSettle.delayMs(TextFocusState(cursor = field)))
    }

    @Test
    fun `text-input, accessibility and combined answers wait out a blip`() {
        assertEquals(CursorFocusSettle.FIELD_MS, CursorFocusSettle.delayMs(TextFocusState(inputMethod = field)))
        assertEquals(CursorFocusSettle.FIELD_MS, CursorFocusSettle.delayMs(TextFocusState(accessibility = field)))
        assertEquals(CursorFocusSettle.FIELD_MS, CursorFocusSettle.delayMs(TextFocusState(inputMethod = field, cursor = field)))
    }

    @Test
    fun `no field acts at once`() {
        assertEquals(0L, CursorFocusSettle.delayMs(TextFocusState.NONE))
    }
}
