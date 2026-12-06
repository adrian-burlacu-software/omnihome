package com.phoshdroid.app.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VoiceEventsTest {
    @Test
    fun `builds every documented partial event`() {
        assertEquals(
            "{\"type\":\"partial\",\"text\":\"hello\"}",
            VoiceEvents.partial("hello"),
        )
    }

    @Test
    fun `builds every documented final event`() {
        assertEquals(
            "{\"type\":\"final\",\"text\":\"hello there\"}",
            VoiceEvents.final("hello there"),
        )
    }

    @Test
    fun `builds an error event with a numeric code`() {
        assertEquals(
            "{\"type\":\"error\",\"code\":7,\"message\":\"No speech recognised\"}",
            VoiceEvents.error(7, "No speech recognised"),
        )
    }

    @Test
    fun `builds the bodyless lifecycle events`() {
        assertEquals("{\"type\":\"end\"}", VoiceEvents.end())
        assertEquals("{\"type\":\"speakStart\"}", VoiceEvents.speakStart())
        assertEquals("{\"type\":\"speakDone\"}", VoiceEvents.speakDone())
    }

    @Test
    fun `escapes quotes, backslashes and controls in text`() {
        val payload = VoiceEvents.partial("say \"hi\"\\\n\tthere\u0001")
        assertEquals(
            "{\"type\":\"partial\",\"text\":\"say \\\"hi\\\"\\\\\\n\\tthere\\u0001\"}",
            payload,
        )
    }

    @Test
    fun `keeps non-ascii text readable`() {
        assertTrue(VoiceEvents.final("héllo 世界 🙂").contains("héllo 世界 🙂"))
    }

    @Test
    fun `escapes javascript line separators`() {
        assertTrue(VoiceEvents.partial("a\u2028b").contains("a\\u2028b"))
    }

    @Test
    fun `wraps a payload as one quoted javascript argument`() {
        val call = VoiceEvents.invocation(VoiceEvents.end())
        assertEquals("window.__omdroidVoiceEmit(\"{\\\"type\\\":\\\"end\\\"}\")", call)
    }
}
