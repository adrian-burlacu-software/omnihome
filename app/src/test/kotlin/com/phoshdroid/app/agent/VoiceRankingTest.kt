package com.phoshdroid.app.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class VoiceRankingTest {
    private val usOnlineNoNet =
        VoiceRankingPolicy(targetLocale = Locale.US, isOnline = true, allowNetworkVoices = false)
    private val usOnlineAllowNet =
        VoiceRankingPolicy(targetLocale = Locale.US, isOnline = true, allowNetworkVoices = true)
    private val usOffline =
        VoiceRankingPolicy(targetLocale = Locale.US, isOnline = false, allowNetworkVoices = true)

    private fun voice(
        name: String,
        locale: Locale = Locale.US,
        quality: Int = VoiceRanking.QUALITY_HIGH,
        latency: Int = VoiceRanking.LATENCY_NORMAL,
        requiresNetwork: Boolean = false,
        notInstalled: Boolean = false,
        isEngineDefault: Boolean = false,
    ) = VoiceCandidate(
        name = name,
        locale = locale,
        quality = quality,
        latency = latency,
        requiresNetwork = requiresNetwork,
        notInstalled = notInstalled,
        isEngineDefault = isEngineDefault,
    )

    @Test
    fun `VeryHigh quality beats Normal, High beats Normal, and Normal beats Low`() {
        val candidates =
            listOf(
                voice("low", quality = VoiceRanking.QUALITY_LOW),
                voice("normal", quality = VoiceRanking.QUALITY_NORMAL),
                voice("very-high", quality = VoiceRanking.QUALITY_VERY_HIGH),
                voice("high", quality = VoiceRanking.QUALITY_HIGH),
            )

        val ranked = VoiceRanking.rankVoices(candidates, usOnlineNoNet)

        assertEquals(listOf("very-high", "high", "normal", "low"), ranked.map { it.name })
        assertEquals("very-high", VoiceRanking.selectBestVoice(candidates, usOnlineNoNet)?.name)
    }

    @Test
    fun `offline prefers local voice even when network voice claims higher quality`() {
        val candidates =
            listOf(
                voice("net-very-high", quality = VoiceRanking.QUALITY_VERY_HIGH, requiresNetwork = true),
                voice("local-normal", quality = VoiceRanking.QUALITY_NORMAL, requiresNetwork = false),
                voice("local-high", quality = VoiceRanking.QUALITY_HIGH, requiresNetwork = false),
            )

        val ranked = VoiceRanking.rankVoices(candidates, usOffline)

        assertEquals(listOf("local-high", "local-normal", "net-very-high"), ranked.map { it.name })
        assertEquals("local-high", VoiceRanking.selectBestVoice(candidates, usOffline)?.name)
    }

    @Test
    fun `online without user permission keeps local voices ahead of network voices`() {
        val candidates =
            listOf(
                voice("net-very-high", quality = VoiceRanking.QUALITY_VERY_HIGH, requiresNetwork = true),
                voice("local-high", quality = VoiceRanking.QUALITY_HIGH, requiresNetwork = false),
            )

        assertEquals("local-high", VoiceRanking.selectBestVoice(candidates, usOnlineNoNet)?.name)
    }

    @Test
    fun `online with user permission prefers network voice within the same quality tier`() {
        val candidates =
            listOf(
                voice(
                    "local-high",
                    quality = VoiceRanking.QUALITY_HIGH,
                    latency = VoiceRanking.LATENCY_NORMAL,
                    requiresNetwork = false,
                ),
                voice(
                    "net-high",
                    quality = VoiceRanking.QUALITY_HIGH,
                    latency = VoiceRanking.LATENCY_HIGH,
                    requiresNetwork = true,
                ),
            )

        val ranked = VoiceRanking.rankVoices(candidates, usOnlineAllowNet)

        assertEquals(listOf("net-high", "local-high"), ranked.map { it.name })
    }

    @Test
    fun `online with user permission still prefers higher quality over network status`() {
        val candidates =
            listOf(
                voice("net-normal", quality = VoiceRanking.QUALITY_NORMAL, requiresNetwork = true),
                voice("local-very-high", quality = VoiceRanking.QUALITY_VERY_HIGH, requiresNetwork = false),
            )

        assertEquals("local-very-high", VoiceRanking.selectBestVoice(candidates, usOnlineAllowNet)?.name)
    }

    @Test
    fun `lower latency beats LATENCY_VERY_HIGH within the same quality tier`() {
        val candidates =
            listOf(
                voice("slowest", latency = VoiceRanking.LATENCY_VERY_HIGH),
                voice("missing-latency", latency = 0),
                voice("normal", latency = VoiceRanking.LATENCY_NORMAL),
                voice("very-low", latency = VoiceRanking.LATENCY_VERY_LOW),
            )

        val ranked = VoiceRanking.rankVoices(candidates, usOnlineNoNet)

        assertEquals(listOf("very-low", "normal", "slowest", "missing-latency"), ranked.map { it.name })
    }

    @Test
    fun `exact language and region match beats language-only match`() {
        val candidates =
            listOf(
                voice("en-gb", locale = Locale.UK),
                voice("en-au", locale = Locale.forLanguageTag("en-AU")),
                voice("en-us", locale = Locale.US),
            )

        val ranked = VoiceRanking.rankVoices(candidates, usOnlineNoNet)

        assertEquals("en-us", ranked.first().name)
        assertEquals(3, ranked.size)
    }

    @Test
    fun `locale mismatch is rejected and degrades to default`() {
        val candidates =
            listOf(
                voice("fr", locale = Locale.FRANCE, quality = VoiceRanking.QUALITY_VERY_HIGH),
                voice("de", locale = Locale.GERMANY, quality = VoiceRanking.QUALITY_VERY_HIGH),
                voice("ja", locale = Locale.JAPAN, quality = VoiceRanking.QUALITY_VERY_HIGH),
            )

        assertEquals(emptyList<VoiceCandidate>(), VoiceRanking.rankVoices(candidates, usOnlineNoNet))
        assertNull(VoiceRanking.selectBestVoice(candidates, usOnlineNoNet))
    }

    @Test
    fun `empty voice list degrades to default`() {
        assertEquals(emptyList<VoiceCandidate>(), VoiceRanking.rankVoices(emptyList(), usOnlineNoNet))
        assertNull(VoiceRanking.selectBestVoice(emptyList(), usOnlineNoNet))
    }

    @Test
    fun `voices marked notInstalled are excluded`() {
        val candidates =
            listOf(
                voice("uninstalled-vh", quality = VoiceRanking.QUALITY_VERY_HIGH, notInstalled = true),
                voice("installed-high", quality = VoiceRanking.QUALITY_HIGH, notInstalled = false),
            )

        val ranked = VoiceRanking.rankVoices(candidates, usOnlineNoNet)

        assertEquals(listOf("installed-high"), ranked.map { it.name })
    }

    @Test
    fun `engine default breaks exact ties before alphabetical order`() {
        val candidates =
            listOf(
                voice("en-us-x-aaa-local", isEngineDefault = false),
                voice("en-us-x-sfg-local", isEngineDefault = true),
            )

        assertEquals("en-us-x-sfg-local", VoiceRanking.selectBestVoice(candidates, usOnlineNoNet)?.name)
    }

    @Test
    fun `legacy Java language codes match modern BCP-47 locales`() {
        assertEquals(
            LocaleMatch.EXACT,
            VoiceRanking.localeMatch(Locale.forLanguageTag("iw-IL"), Locale.forLanguageTag("he-IL")),
        )
        assertEquals(
            LocaleMatch.EXACT,
            VoiceRanking.localeMatch(Locale.forLanguageTag("in-ID"), Locale.forLanguageTag("id-ID")),
        )
    }

    @Test
    fun `engine ranking prefers Google TTS over Samsung system default`() {
        val engines =
            listOf(
                TtsEngineInfo(VoiceRanking.SAMSUNG_TTS_PACKAGE, "Samsung text-to-speech engine", isSystemDefault = true),
                TtsEngineInfo("org.example.tts", "Other TTS", isSystemDefault = false),
                TtsEngineInfo(VoiceRanking.GOOGLE_TTS_PACKAGE, "Speech Recognition & Synthesis from Google", isSystemDefault = false),
            )

        val ranked = VoiceRanking.rankEngines(engines)

        assertEquals(
            listOf(
                VoiceRanking.GOOGLE_TTS_PACKAGE,
                VoiceRanking.SAMSUNG_TTS_PACKAGE,
                "org.example.tts",
            ),
            ranked.map { it.packageName },
        )
    }

    @Test
    fun `engine ranking honours an explicit user override first and keeps fallbacks behind it`() {
        val engines =
            listOf(
                TtsEngineInfo(VoiceRanking.SAMSUNG_TTS_PACKAGE, "Samsung TTS", isSystemDefault = true),
                TtsEngineInfo(VoiceRanking.GOOGLE_TTS_PACKAGE, "Google TTS", isSystemDefault = false),
                TtsEngineInfo("org.example.tts", "Other TTS", isSystemDefault = false),
            )

        val ranked = VoiceRanking.rankEngines(engines, preferredEnginePackage = "org.example.tts")

        assertEquals(
            listOf(
                "org.example.tts",
                VoiceRanking.GOOGLE_TTS_PACKAGE,
                VoiceRanking.SAMSUNG_TTS_PACKAGE,
            ),
            ranked.map { it.packageName },
        )
    }

    @Test
    fun `engine ranking falls back to system default when Google TTS is absent and handles empty list`() {
        val engines =
            listOf(
                TtsEngineInfo("com.alpha.tts", "Alpha", isSystemDefault = false),
                TtsEngineInfo(VoiceRanking.SAMSUNG_TTS_PACKAGE, "Samsung", isSystemDefault = true),
            )

        assertEquals(
            listOf(VoiceRanking.SAMSUNG_TTS_PACKAGE, "com.alpha.tts"),
            VoiceRanking.rankEngines(engines).map { it.packageName },
        )
        assertEquals(emptyList<TtsEngineInfo>(), VoiceRanking.rankEngines(emptyList()))
    }

    @Test
    fun `poor quality flags Normal, Low, VeryLow and null while High and VeryHigh pass`() {
        assertFalse(VoiceRanking.isPoorQuality(voice("vh", quality = VoiceRanking.QUALITY_VERY_HIGH)))
        assertFalse(VoiceRanking.isPoorQuality(voice("hi", quality = VoiceRanking.QUALITY_HIGH)))
        assertTrue(VoiceRanking.isPoorQuality(voice("norm", quality = VoiceRanking.QUALITY_NORMAL)))
        assertTrue(VoiceRanking.isPoorQuality(voice("low", quality = VoiceRanking.QUALITY_LOW)))
        assertTrue(VoiceRanking.isPoorQuality(voice("vlow", quality = VoiceRanking.QUALITY_VERY_LOW)))
        assertTrue(VoiceRanking.isPoorQuality(null))
    }

    @Test
    fun `display voice selection falls back when the engine has no voices for the device locale`() {
        val policy = VoiceRankingPolicy(targetLocale = Locale.forLanguageTag("fi-FI"), isOnline = true)
        val voices =
            listOf(
                voice("en-us", locale = Locale.US, quality = VoiceRanking.QUALITY_HIGH),
                voice("de-de", locale = Locale.GERMANY, quality = VoiceRanking.QUALITY_VERY_HIGH),
            )

        val displayed = VoiceRanking.selectVoicesForDisplay(voices, policy, showAllLanguages = false)
        assertEquals(listOf("en-us"), displayed.map { it.name })

        val allDisplayed = VoiceRanking.selectVoicesForDisplay(voices, policy, showAllLanguages = true)
        assertEquals(2, allDisplayed.size)
    }

    @Test
    fun `prosody defaults stay inside the natural rate and pitch envelope`() {
        assertTrue(VoiceRanking.DEFAULT_SPEECH_RATE in 0.95f..1.0f)
        assertEquals(1.0f, VoiceRanking.DEFAULT_PITCH)
        assertTrue(VoiceRanking.LEAD_IN_SILENCE_MS > 0L)
        assertTrue(VoiceRanking.INTER_CHUNK_SILENCE_MS > 0L)
    }
}
