package com.phoshdroid.app.agent

import java.util.Locale

/** Metadata for one installed Android text-to-speech engine. */
data class TtsEngineInfo(
    val packageName: String,
    val label: String,
    val isSystemDefault: Boolean = false,
) {
    /** Human-readable name for the UI, falling back to [packageName] when the label is blank. */
    val displayLabel: String
        get() = label.trim().ifEmpty { packageName }
}

/**
 * Coarse quality tier corresponding to `android.speech.tts.Voice.QUALITY_*`.
 *
 * Anything at or below [NORMAL] (300) is considered poor quality — typically concatenative or
 * robotic synthesis where the user should be told honestly and offered system TTS settings.
 */
enum class VoiceQualityTier(
    val minScore: Int,
    val label: String,
) {
    VERY_HIGH(VoiceRanking.QUALITY_VERY_HIGH, "Very high"),
    HIGH(VoiceRanking.QUALITY_HIGH, "High"),
    NORMAL(VoiceRanking.QUALITY_NORMAL, "Normal"),
    LOW(VoiceRanking.QUALITY_LOW, "Low"),
    VERY_LOW(VoiceRanking.QUALITY_VERY_LOW, "Very low"),
    UNKNOWN(0, "Unknown"),
    ;

    val isPoor: Boolean
        get() = this == NORMAL || this == LOW || this == VERY_LOW || this == UNKNOWN

    companion object {
        fun fromScore(quality: Int): VoiceQualityTier =
            when {
                quality >= VoiceRanking.QUALITY_VERY_HIGH -> VERY_HIGH
                quality >= VoiceRanking.QUALITY_HIGH -> HIGH
                quality >= VoiceRanking.QUALITY_NORMAL -> NORMAL
                quality >= VoiceRanking.QUALITY_LOW -> LOW
                quality > 0 -> VERY_LOW
                else -> UNKNOWN
            }
    }
}

/** How closely a voice's locale matches the requested locale. */
enum class LocaleMatch(val rank: Int) {
    NONE(0),
    LANGUAGE_ONLY(1),
    EXACT(2),
}

/**
 * Pure JVM snapshot of an `android.speech.tts.Voice`, decoupled from Android framework classes so
 * ranking rules can be unit-tested on the host JVM.
 */
data class VoiceCandidate(
    val name: String,
    val locale: Locale,
    val quality: Int,
    val latency: Int,
    val requiresNetwork: Boolean,
    val notInstalled: Boolean = false,
    val isEngineDefault: Boolean = false,
) {
    val qualityTier: VoiceQualityTier
        get() = VoiceQualityTier.fromScore(quality)
}

/** Inputs to [VoiceRanking.rankVoices]. */
data class VoiceRankingPolicy(
    val targetLocale: Locale,
    val isOnline: Boolean,
    val allowNetworkVoices: Boolean = false,
)

/** Persisted user selection: automatic ranking or a specific engine + voice pair. */
sealed class VoiceChoice {
    data object Auto : VoiceChoice()

    data class Manual(
        val enginePackage: String,
        val voiceName: String,
    ) : VoiceChoice()
}

/**
 * Pure engine-selection and voice-ranking rules for Omdroid Agent speech output.
 *
 * Engine order:
 * 1. An explicit user override ([preferredEnginePackage]), if installed.
 * 2. Google Speech Services (`com.google.android.tts`) when present — its high-quality voices are
 *    markedly more natural than OEM defaults such as `com.samsung.SMT`.
 * 3. The device's system default engine.
 * 4. Any remaining installed engines in deterministic package order.
 *
 * Voice order (after rejecting uninstalled voices and language mismatches):
 * 1. When offline or network voices are not allowed: local voices strictly beat network voices.
 * 2. Quality descending: `VERY_HIGH` (500) > `HIGH` (400) > `NORMAL` (300) > `LOW` (200) > `VERY_LOW` (100).
 * 3. When online and the user allowed network voices: network voices beat local voices within the
 *    same quality tier.
 * 4. Latency ascending (lower is faster): `VERY_LOW` (100) > `LOW` (200) > `NORMAL` (300) >
 *    `HIGH` (400) > `VERY_HIGH` (500).
 * 5. Locale match: language + region > language only.
 * 6. Engine default voice, then voice name ascending (deterministic tie-breaker).
 */
object VoiceRanking {
    const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
    const val SAMSUNG_TTS_PACKAGE = "com.samsung.SMT"

    // Mirror android.speech.tts.Voice constants without importing android.*.
    const val QUALITY_VERY_LOW = 100
    const val QUALITY_LOW = 200
    const val QUALITY_NORMAL = 300
    const val QUALITY_HIGH = 400
    const val QUALITY_VERY_HIGH = 500

    const val LATENCY_VERY_LOW = 100
    const val LATENCY_LOW = 200
    const val LATENCY_NORMAL = 300
    const val LATENCY_HIGH = 400
    const val LATENCY_VERY_HIGH = 500

    /** Slightly measured speech rate (within 0.95–1.0) so multi-sentence replies do not rush. */
    const val DEFAULT_SPEECH_RATE = 0.96f

    /** Natural formant pitch — shifting neural voices away from 1.0 introduces vocoder artefacts. */
    const val DEFAULT_PITCH = 1.0f

    /** Silent lead-in before the first chunk of a turn so audio-HAL wake never clips syllable 1. */
    const val LEAD_IN_SILENCE_MS = 150L

    /** Brief breath pause before subsequent `QUEUE_ADD` chunks so sentences never run together. */
    const val INTER_CHUNK_SILENCE_MS = 120L

    /** Fixed two-sentence sample spoken from the VOICE sheet so lead-in and pause are both audible. */
    const val SAMPLE_SENTENCE =
        "Hello. This is how your local assistant will sound when reading replies aloud."

    /**
     * Orders installed TTS engines from most preferred to least preferred for startup and fallback.
     */
    fun rankEngines(
        engines: List<TtsEngineInfo>,
        preferredEnginePackage: String? = null,
    ): List<TtsEngineInfo> {
        val preferred = preferredEnginePackage?.trim()?.takeIf { it.isNotEmpty() }
        val deduped = LinkedHashMap<String, TtsEngineInfo>()
        for (engine in engines) {
            val pkg = engine.packageName.trim()
            if (pkg.isEmpty()) continue
            val existing = deduped[pkg]
            deduped[pkg] =
                if (existing == null) {
                    engine.copy(packageName = pkg)
                } else {
                    existing.copy(
                        label = existing.label.ifBlank { engine.label },
                        isSystemDefault = existing.isSystemDefault || engine.isSystemDefault,
                    )
                }
        }
        return deduped.values.sortedWith(
            Comparator { a, b ->
                val tierCmp = enginePriority(a, preferred).compareTo(enginePriority(b, preferred))
                if (tierCmp != 0) return@Comparator tierCmp
                a.packageName.compareTo(b.packageName)
            },
        )
    }

    private fun enginePriority(
        engine: TtsEngineInfo,
        preferred: String?,
    ): Int =
        when {
            preferred != null && engine.packageName == preferred -> 0
            engine.packageName == GOOGLE_TTS_PACKAGE -> 1
            engine.isSystemDefault -> 2
            else -> 3
        }

    /** Computes whether [voiceLocale] matches [targetLocale] by language+region, language, or not at all. */
    fun localeMatch(
        voiceLocale: Locale,
        targetLocale: Locale,
    ): LocaleMatch {
        val voiceLang = canonicalLanguage(voiceLocale)
        val targetLang = canonicalLanguage(targetLocale)
        if (voiceLang.isEmpty() || targetLang.isEmpty() || voiceLang != targetLang) {
            return LocaleMatch.NONE
        }
        val voiceCountry = voiceLocale.country.trim()
        val targetCountry = targetLocale.country.trim()
        return if (targetCountry.isNotEmpty() && voiceCountry.equals(targetCountry, ignoreCase = true)) {
            LocaleMatch.EXACT
        } else {
            LocaleMatch.LANGUAGE_ONLY
        }
    }

    /**
     * Ranks usable voices for [policy]. Voices marked [VoiceCandidate.notInstalled] or whose
     * language does not match [VoiceRankingPolicy.targetLocale] are excluded.
     */
    fun rankVoices(
        voices: List<VoiceCandidate>,
        policy: VoiceRankingPolicy,
    ): List<VoiceCandidate> {
        val preferNetwork = policy.isOnline && policy.allowNetworkVoices
        return voices
            .asSequence()
            .filter { !it.notInstalled && it.name.isNotBlank() }
            .filter { localeMatch(it.locale, policy.targetLocale) != LocaleMatch.NONE }
            .sortedWith(voiceComparator(policy.targetLocale, preferNetwork))
            .toList()
    }

    /** Returns the highest-ranked voice for [policy], or `null` when the caller should degrade to default. */
    fun selectBestVoice(
        voices: List<VoiceCandidate>,
        policy: VoiceRankingPolicy,
    ): VoiceCandidate? = rankVoices(voices, policy).firstOrNull()

    /**
     * Voices to present in the native VOICE sheet for one engine: installed voices matching the
     * device language first (ranked best-first), falling back to English or all installed voices
     * when the engine has nothing for the device locale.
     */
    fun selectVoicesForDisplay(
        voices: List<VoiceCandidate>,
        policy: VoiceRankingPolicy,
        showAllLanguages: Boolean = false,
    ): List<VoiceCandidate> {
        val installed = voices.filter { !it.notInstalled && it.name.isNotBlank() }
        if (installed.isEmpty()) return emptyList()

        val matched = rankVoices(installed, policy)
        if (!showAllLanguages) {
            if (matched.isNotEmpty()) return matched
            if (canonicalLanguage(policy.targetLocale) != "en") {
                val english = rankVoices(installed, policy.copy(targetLocale = Locale.US))
                if (english.isNotEmpty()) return english
            }
            return installed.sortedWith(fallbackDisplayComparator())
        }

        val matchedNames = matched.mapTo(HashSet()) { it.name }
        val others =
            installed
                .filter { it.name !in matchedNames }
                .sortedWith(fallbackDisplayComparator())
        return matched + others
    }

    /** True when the voice is missing or at/below `Voice.QUALITY_NORMAL` (300). */
    fun isPoorQuality(voice: VoiceCandidate?): Boolean = voice == null || voice.qualityTier.isPoor

    /** Short metadata line for the VOICE sheet, e.g. `en-US · Local`. */
    fun formatVoiceMeta(candidate: VoiceCandidate): String {
        val localeTag = candidate.locale.toLanguageTag().ifBlank { candidate.locale.toString() }
        val locality = if (candidate.requiresNetwork) "Network" else "Local"
        return buildString {
            append(localeTag)
            append(" · ")
            append(locality)
            if (candidate.isEngineDefault) append(" · Engine default")
        }
    }

    private fun voiceComparator(
        targetLocale: Locale,
        preferNetwork: Boolean,
    ): Comparator<VoiceCandidate> =
        Comparator { a, b ->
            // Offline or network voices disallowed: local voices strictly precede network voices.
            if (!preferNetwork && a.requiresNetwork != b.requiresNetwork) {
                return@Comparator if (!a.requiresNetwork) -1 else 1
            }
            // Quality descending: VERY_HIGH (500) > HIGH (400) > NORMAL (300) > LOW (200) > VERY_LOW (100).
            val qualityCmp = b.quality.compareTo(a.quality)
            if (qualityCmp != 0) return@Comparator qualityCmp
            // Online with user opt-in: prefer network voices within the same quality tier.
            if (preferNetwork && a.requiresNetwork != b.requiresNetwork) {
                return@Comparator if (a.requiresNetwork) -1 else 1
            }
            // Latency ascending: lower value means faster response (NORMAL 300 beats VERY_HIGH 500).
            val latencyCmp = normalizeLatency(a.latency).compareTo(normalizeLatency(b.latency))
            if (latencyCmp != 0) return@Comparator latencyCmp
            // Locale match: language+region beats language-only.
            val localeCmp =
                localeMatch(b.locale, targetLocale).rank
                    .compareTo(localeMatch(a.locale, targetLocale).rank)
            if (localeCmp != 0) return@Comparator localeCmp
            // Engine default breaks ties before deterministic alphabetical order.
            if (a.isEngineDefault != b.isEngineDefault) {
                return@Comparator if (a.isEngineDefault) -1 else 1
            }
            a.name.compareTo(b.name)
        }

    private fun fallbackDisplayComparator(): Comparator<VoiceCandidate> =
        Comparator { a, b ->
            val localeCmp = a.locale.toLanguageTag().compareTo(b.locale.toLanguageTag())
            if (localeCmp != 0) return@Comparator localeCmp
            val qualityCmp = b.quality.compareTo(a.quality)
            if (qualityCmp != 0) return@Comparator qualityCmp
            val latencyCmp = normalizeLatency(a.latency).compareTo(normalizeLatency(b.latency))
            if (latencyCmp != 0) return@Comparator latencyCmp
            a.name.compareTo(b.name)
        }

    private fun normalizeLatency(latency: Int): Int = if (latency > 0) latency else Int.MAX_VALUE

    private fun canonicalLanguage(locale: Locale): String =
        when (val lang = locale.language.trim().lowercase(Locale.ROOT)) {
            "iw" -> "he"
            "in" -> "id"
            "ji" -> "yi"
            else -> lang
        }
}
