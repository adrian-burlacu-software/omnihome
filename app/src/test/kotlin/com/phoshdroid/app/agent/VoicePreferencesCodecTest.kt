package com.phoshdroid.app.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class VoicePreferencesCodecTest {
    @Test
    fun `missing or auto mode decodes to Auto`() {
        assertEquals(VoiceChoice.Auto, VoicePreferencesCodec.decode(null, null, null))
        assertEquals(VoiceChoice.Auto, VoicePreferencesCodec.decode("auto", "com.google.android.tts", "en-us-x-tpf-local"))
        assertEquals(VoiceChoice.Auto, VoicePreferencesCodec.decode("unknown", "com.google.android.tts", "en-us-x-tpf-local"))
    }

    @Test
    fun `manual mode with engine and voice decodes to Manual`() {
        assertEquals(
            VoiceChoice.Manual("com.google.android.tts", "en-us-x-tpf-local"),
            VoicePreferencesCodec.decode("manual", " com.google.android.tts ", " en-us-x-tpf-local "),
        )
    }

    @Test
    fun `incomplete manual preference degrades safely to Auto`() {
        assertEquals(VoiceChoice.Auto, VoicePreferencesCodec.decode("manual", null, "en-us-x-tpf-local"))
        assertEquals(VoiceChoice.Auto, VoicePreferencesCodec.decode("manual", "com.google.android.tts", "  "))
        assertEquals(VoiceChoice.Auto, VoicePreferencesCodec.decode("manual", "", ""))
    }

    @Test
    fun `VoiceSnapshot flags poor quality only once TTS is ready or has failed`() {
        val initial = VoiceSnapshot(ttsReady = false, ttsFailed = false)
        assertFalse(initial.isPoorQuality)

        val failed = VoiceSnapshot(ttsReady = false, ttsFailed = true)
        assertTrue(failed.isPoorQuality)

        val normalOnly =
            VoiceSnapshot(
                ttsReady = true,
                bestAvailableVoice =
                    VoiceCandidate(
                        name = "eng-USA-f00",
                        locale = Locale.US,
                        quality = VoiceRanking.QUALITY_NORMAL,
                        latency = VoiceRanking.LATENCY_NORMAL,
                        requiresNetwork = false,
                    ),
            )
        assertTrue(normalOnly.isPoorQuality)

        val highAvailable =
            VoiceSnapshot(
                ttsReady = true,
                bestAvailableVoice =
                    VoiceCandidate(
                        name = "en-us-x-tpf-local",
                        locale = Locale.US,
                        quality = VoiceRanking.QUALITY_HIGH,
                        latency = VoiceRanking.LATENCY_NORMAL,
                        requiresNetwork = false,
                    ),
            )
        assertFalse(highAvailable.isPoorQuality)
    }

    @Test
    fun `VoiceLogBuffer caps entries and tracks last degradation`() {
        val log = VoiceLogBuffer(maxEntries = 3)
        assertNull(log.lastDegradation)

        log.recordInfo("one")
        log.recordDegradation("degraded to samsung")
        log.recordInfo("three")
        log.recordInfo("four")

        assertEquals(listOf("degraded to samsung", "three", "four"), log.snapshot())
        assertEquals("degraded to samsung", log.lastDegradation)
    }
}
