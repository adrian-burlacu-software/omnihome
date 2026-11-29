package com.phoshdroid.app.ime

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The guest's text-focus state file, record by record. */
class TextFocusTest {
    @Test
    fun `a focused text field carries its hint and purpose`() {
        val focus = TextFocus.parse("1 text text\n")
        assertEquals(true, focus.field)
        assertEquals("text", focus.hint)
        assertEquals("text", focus.purpose)
    }

    @Test
    fun `a bare focused record is still a focused text field`() {
        val focus = TextFocus.parse("1")
        assertEquals(true, focus.field)
        assertEquals("", focus.hint)
        assertEquals("", focus.purpose)
    }

    @Test
    fun `a lost-focus record puts the keyboard away whatever else it says`() {
        assertEquals(TextFocus.NONE, TextFocus.parse("0"))
        assertEquals(TextFocus.NONE, TextFocus.parse("0 text text\n"))
    }

    @Test
    fun `an unreadable record means no text field`() {
        assertEquals(TextFocus.NONE, TextFocus.parse(null))
        assertEquals(TextFocus.NONE, TextFocus.parse(""))
        assertEquals(TextFocus.NONE, TextFocus.parse("   \n"))
        assertEquals(TextFocus.NONE, TextFocus.parse("yes please"))
        assertEquals(TextFocus.NONE, TextFocus.parse("2 text text"))
        assertEquals(TextFocus.NONE, TextFocus.parse("1text text"))
    }

    @Test
    fun `surrounding whitespace and extra columns do not change the record`() {
        val focus = TextFocus.parse("  1  password  text  extra\n")
        assertEquals(true, focus.field)
        assertEquals("password", focus.hint)
        assertEquals("text", focus.purpose)
    }
}
