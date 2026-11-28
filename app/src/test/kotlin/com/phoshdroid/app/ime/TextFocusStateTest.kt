package com.phoshdroid.app.ime

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The two-source text-focus state: the guest writes one record from the Wayland text-input sensor
 * and one from the AT-SPI watcher, and the keyboard rule acts on the combination.
 *
 * One test per case the brief names — a11y only, im only, both, neither — plus the transition that
 * matters: one source deactivating while the other still holds the field must not hide the
 * keyboard, and only the last one deactivating does.
 */
class TextFocusStateTest {
    private val field = TextFocus.parse("1 0 0")
    private val passwordField = TextFocus.parse("1 192 8")
    private val noField = TextFocus.NONE

    /** The rule as the host calls it: the combined record decides, never one file on its own. */
    private fun decide(
        state: TextFocusState,
        enabled: Boolean = true,
        hardwareKeyboard: Boolean = false,
        docked: Boolean = false,
    ) = ImeFocusRule.decide(state.focus, enabled, hardwareKeyboard, docked)

    @Test
    fun `the accessibility record alone activates focus and names its source`() {
        val state = TextFocusState(inputMethod = noField, accessibility = field)
        assertEquals(true, state.field)
        assertEquals(TextFocusSource.ACCESSIBILITY, state.source)
        assertEquals(ImeAction.SHOW, decide(state))
    }

    @Test
    fun `the text-input record alone activates focus and names its source`() {
        val state = TextFocusState(inputMethod = field, accessibility = noField)
        assertEquals(true, state.field)
        assertEquals(TextFocusSource.INPUT_METHOD, state.source)
        assertEquals(ImeAction.SHOW, decide(state))
    }

    @Test
    fun `both records active report the accessibility record and both as the source`() {
        val state = TextFocusState(inputMethod = field, accessibility = passwordField)
        assertEquals(true, state.field)
        assertEquals(TextFocusSource.BOTH, state.source)
        // The a11y record carries the role-derived purpose, so it is the more specific answer.
        assertEquals("192", state.hint)
        assertEquals("8", state.purpose)
        assertEquals(ImeAction.SHOW, decide(state))
    }

    @Test
    fun `neither record active hides the keyboard`() {
        val state = TextFocusState.NONE
        assertEquals(false, state.field)
        assertEquals(TextFocusSource.NONE, state.source)
        assertEquals(ImeAction.HIDE, decide(state))
    }

    @Test
    fun `the text-input record deactivating while accessibility stays active does not hide`() {
        val wasBoth = TextFocusState(inputMethod = field, accessibility = field)
        val afterImLost = TextFocusState(inputMethod = noField, accessibility = field)
        assertEquals(ImeAction.SHOW, decide(wasBoth))
        assertEquals(true, afterImLost.field)
        assertEquals(TextFocusSource.ACCESSIBILITY, afterImLost.source)
        assertEquals(ImeAction.SHOW, decide(afterImLost))
    }

    @Test
    fun `the accessibility record deactivating while text input stays active does not hide`() {
        val wasBoth = TextFocusState(inputMethod = field, accessibility = field)
        val afterA11yLost = TextFocusState(inputMethod = field, accessibility = noField)
        assertEquals(ImeAction.SHOW, decide(wasBoth))
        assertEquals(true, afterA11yLost.field)
        assertEquals(TextFocusSource.INPUT_METHOD, afterA11yLost.source)
        assertEquals(ImeAction.SHOW, decide(afterA11yLost))
    }

    @Test
    fun `the last active source deactivating hides`() {
        val both = TextFocusState(inputMethod = field, accessibility = field)
        val oneLeft = TextFocusState(inputMethod = noField, accessibility = field)
        val none = TextFocusState.NONE
        assertEquals(ImeAction.SHOW, decide(both))
        assertEquals(ImeAction.SHOW, decide(oneLeft))
        assertEquals(ImeAction.HIDE, decide(none))
    }

    @Test
    fun `an unreadable or missing accessibility file leaves the text-input answer intact`() {
        // The watcher parses a missing file to NONE; that must never mask the other source.
        val state = TextFocusState(inputMethod = passwordField, accessibility = TextFocus.NONE)
        assertEquals(true, state.field)
        assertEquals("192", state.hint)
        assertEquals("8", state.purpose)
        assertEquals(ImeAction.SHOW, decide(state))
    }

    @Test
    fun `the accessibility record parses with the unchanged host parser`() {
        // The a11y watcher writes the same shape as the sensor, so TextFocus.parse needs no change.
        val password = TextFocus.parse("1 192 8\n")
        assertEquals(true, password.field)
        assertEquals("192", password.hint)
        assertEquals("8", password.purpose)
        val terminal = TextFocus.parse("1 0 13\n")
        assertEquals("13", terminal.purpose)
        assertEquals(false, TextFocus.parse("0\n").field)
        assertEquals(false, TextFocus.parse("").field)
    }
}
