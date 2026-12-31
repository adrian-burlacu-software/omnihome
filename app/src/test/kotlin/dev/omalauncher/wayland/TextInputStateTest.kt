package dev.omalauncher.wayland

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TextInputStateTest {
    private val input = TextInputState()

    @Test fun `a committed field can request the keyboard without a cursor`() {
        input.enable()
        assertNull(input.field)
        assertTrue(input.commit())
        assertTrue(checkNotNull(input.field).acceptsTap(452f))
        assertFalse(input.commit())
    }

    @Test fun `Write and Text Editor accept taps below the first line of an empty document`() {
        for ((y, height) in listOf(42 to 26, 16 to 16)) {
            input.enable()
            input.cursor(y, height)
            input.content(519, 0)
            assertTrue(input.commit())
            assertTrue(checkNotNull(input.field).acceptsTap(445f))
        }
    }

    @Test fun `Foot accepts taps anywhere in the terminal and moving its cursor does not raise a dismissed keyboard`() {
        input.enable()
        input.content(0, 13)
        input.cursor(14, 17)
        assertTrue(input.commit())
        val prompt = checkNotNull(input.field)
        assertTrue(prompt.terminal)
        assertTrue(prompt.acceptsTap(21f))
        assertTrue(prompt.acceptsTap(130f))
        assertTrue(prompt.acceptsTap(950f))
        input.cursor(125, 17)
        assertFalse(input.commit())
        assertTrue(checkNotNull(input.field).acceptsTap(130f))
    }

    @Test fun `single-line non-terminal fields only accept taps near the active line`() {
        input.enable()
        input.content(0, 0)
        input.cursor(40, 20)
        assertTrue(input.commit())
        val field = checkNotNull(input.field)
        assertFalse(field.terminal)
        assertTrue(field.acceptsTap(35f))
        assertTrue(field.acceptsTap(50f))
        assertFalse(field.acceptsTap(200f))
        assertTrue(field.shouldShowKeyboard(waitForTap = false, pointerDown = false, autoShowTerminal = false, tapped = false, tapY = null))
        assertTrue(field.shouldShowKeyboard(waitForTap = false, pointerDown = false, autoShowTerminal = false, tapped = true, tapY = 50f))
        assertFalse(field.shouldShowKeyboard(waitForTap = false, pointerDown = false, autoShowTerminal = false, tapped = true, tapY = 200f))
    }

    @Test fun `interactive Foot opens the keyboard automatically while display-only Foot tools wait for any tap`() {
        val terminal = TextField(hint = 0, purpose = 13, cursorY = 14, cursorHeight = 17)
        assertTrue(terminal.shouldShowKeyboard(waitForTap = false, pointerDown = false, autoShowTerminal = true, tapped = false, tapY = null))
        assertFalse(terminal.shouldShowKeyboard(waitForTap = false, pointerDown = false, autoShowTerminal = false, tapped = false, tapY = null))
        assertTrue(terminal.shouldShowKeyboard(waitForTap = false, pointerDown = false, autoShowTerminal = false, tapped = true, tapY = 600f))
        assertTrue(terminal.shouldShowKeyboard(waitForTap = false, pointerDown = false, autoShowTerminal = true, tapped = true, tapY = 600f))
        assertTrue(terminal.shouldShowKeyboard(waitForTap = false, pointerDown = false, autoShowTerminal = false, tapped = true, tapY = null))
        assertFalse(terminal.shouldShowKeyboard(waitForTap = true, pointerDown = false, autoShowTerminal = true, tapped = false, tapY = null))
        assertFalse(terminal.shouldShowKeyboard(waitForTap = false, pointerDown = true, autoShowTerminal = true, tapped = true, tapY = 20f))
    }

    @Test fun `enable without an intervening disable replaces the old field and hints`() {
        input.enable()
        input.content(0, 13)
        input.cursor(20, 10)
        input.commit()
        input.enable()
        assertTrue(checkNotNull(input.field).terminal)
        assertTrue(input.commit())
        assertEquals(TextField(), input.field)
    }

    @Test fun `disable is double buffered and a stray cursor cannot revive a field`() {
        input.enable()
        input.commit()
        input.disable()
        assertEquals(TextField(), input.field)
        assertTrue(input.commit())
        assertNull(input.field)
        input.cursor(14, 17)
        assertFalse(input.commit())
        assertNull(input.field)
    }

    @Test fun `leaving the window discards current and pending state`() {
        input.enable()
        input.commit()
        input.enable()
        input.cursor(42, 26)
        input.reset()
        assertNull(input.field)
        assertFalse(input.commit())
        assertNull(input.field)
    }

    @Test fun `cancelled enable and empty commits from Files are silent`() {
        input.enable()
        input.disable()
        assertFalse(input.commit())
        assertFalse(input.commit())
        assertNull(input.field)
    }
}
