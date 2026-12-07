package com.phoshdroid.app.agent

import java.util.ArrayDeque

/** Discovery status of one TTS engine's voice list for the VOICE picker sheet. */
enum class EngineProbeStatus {
    LOADING,
    READY,
    FAILED,
}

/** One installed engine and the voices we have discovered on it so far. */
data class EngineCatalogEntry(
    val engine: TtsEngineInfo,
    val voices: List<VoiceCandidate> = emptyList(),
    val status: EngineProbeStatus = EngineProbeStatus.LOADING,
)

/**
 * Immutable snapshot of native TTS state consumed by the control panel's VOICE row and sheet.
 * Pure Kotlin so panel display rules can be unit-tested on the JVM.
 */
data class VoiceSnapshot(
    val choice: VoiceChoice = VoiceChoice.Auto,
    val allowNetworkVoices: Boolean = false,
    val systemDefaultEngine: String? = null,
    val activeEngine: TtsEngineInfo? = null,
    val activeVoice: VoiceCandidate? = null,
    val bestAvailableVoice: VoiceCandidate? = null,
    val engines: List<EngineCatalogEntry> = emptyList(),
    val ttsReady: Boolean = false,
    val ttsFailed: Boolean = false,
    val degradationLog: List<String> = emptyList(),
    val lastDegradation: String? = null,
) {
    val activeQualityTier: VoiceQualityTier
        get() = activeVoice?.qualityTier ?: VoiceQualityTier.UNKNOWN

    val bestQualityTier: VoiceQualityTier
        get() = (bestAvailableVoice ?: activeVoice)?.qualityTier ?: VoiceQualityTier.UNKNOWN

    /**
     * True once TTS initialisation has finished (or failed) and the best available voice is
     * `Voice.QUALITY_NORMAL` (300) or lower — or no usable voice exists at all.
     */
    val isPoorQuality: Boolean
        get() =
            ttsFailed ||
                (ttsReady && VoiceRanking.isPoorQuality(bestAvailableVoice ?: activeVoice))
}

/** Bounded ring buffer of voice selection and degradation messages for the panel log. */
class VoiceLogBuffer(
    private val maxEntries: Int = 20,
) {
    private val entries = ArrayDeque<String>(maxEntries)
    var lastDegradation: String? = null
        private set

    fun recordInfo(message: String) {
        append(message)
    }

    fun recordDegradation(message: String) {
        lastDegradation = message
        append(message)
    }

    fun clearDegradation() {
        lastDegradation = null
    }

    fun snapshot(): List<String> = entries.toList()

    private fun append(message: String) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        if (entries.size >= maxEntries) entries.removeFirst()
        entries.addLast(clean)
    }
}
