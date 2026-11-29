package com.phoshdroid.app.ime

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The keyboard-follows-focus rule: one test per row of its table, plus the exception. */
class ImeFocusRuleTest {
    private val field = TextFocus.parse("1 text text")
    private val noField = TextFocus.NONE

    private fun decide(
        focus: TextFocus = field,
        enabled: Boolean = true,
        hardwareKeyboard: Boolean = false,
        docked: Boolean = false,
        withHardwareKeyboard: Boolean = false,
    ) = ImeFocusRule.decide(focus, enabled, hardwareKeyboard, docked, withHardwareKeyboard)

    @Test
    fun `a text field takes focus on a phone and the keyboard comes up`() {
        assertEquals(ImeAction.SHOW, decide())
    }

    @Test
    fun `leaving the text field takes the keyboard away`() {
        assertEquals(ImeAction.HIDE, decide(focus = noField))
    }

    @Test
    fun `the preference turns the whole mechanism off in both directions`() {
        assertEquals(ImeAction.LEAVE, decide(enabled = false))
        assertEquals(ImeAction.LEAVE, decide(focus = noField, enabled = false))
    }

    @Test
    fun `a docked session is left alone in both directions`() {
        assertEquals(ImeAction.LEAVE, decide(docked = true))
        assertEquals(ImeAction.LEAVE, decide(focus = noField, docked = true))
    }

    @Test
    fun `a hardware keyboard keeps the soft keyboard down`() {
        assertEquals(ImeAction.HIDE, decide(hardwareKeyboard = true))
    }

    @Test
    fun `the external-connected preference lets a hardware keyboard keep the soft one`() {
        assertEquals(ImeAction.SHOW, decide(hardwareKeyboard = true, withHardwareKeyboard = true))
    }

    @Test
    fun `losing focus hides the keyboard even with a hardware keyboard attached`() {
        assertEquals(ImeAction.HIDE, decide(focus = noField, hardwareKeyboard = true))
        assertEquals(
            ImeAction.HIDE,
            decide(focus = noField, hardwareKeyboard = true, withHardwareKeyboard = true),
        )
    }
}
