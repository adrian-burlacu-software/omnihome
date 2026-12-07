package com.phoshdroid.app.agent

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure half of the working tone: the gating rule and the pulse waveform.
 *
 * The chat page calls `OmdroidVoice.setWorking(true)` while a turn streams and
 * `setWorking(false)` when it settles, stops or fails. Silence during a long turn is ambiguous,
 * so while the user waits a short, quiet pulse every [PERIOD_MS] says the agent is still going.
 *
 * The pulse must never sit under speech, never surprise a silent phone and never sound from a
 * background app, so [shouldPulse] is a plain function of the five facts that decide it. Nothing
 * in this file touches Android: the whole decision and the generated samples are unit-tested on
 * the JVM, and [WorkingToneOutput] is the only seam to the platform.
 */
object WorkingTone {
    /** Distance between pulse starts. */
    const val PERIOD_MS = 2_500L

    /** Length of one pulse: a tick rather than a note. */
    const val TONE_DURATION_MS = 60

    /** Pulse pitch, low and plain; inside the brief's 600-700 Hz band. */
    const val TONE_FREQUENCY_HZ = 660.0

    /** Pulse amplitude, at most this percentage of the media stream's full scale. */
    const val VOLUME_PERCENT = 8

    /** Raised-cosine ramp at each end, so a 60 ms burst does not click. */
    const val RAMP_MS = 5

    /** Sample rate of [pulseSamples]. */
    const val SAMPLE_RATE = 48_000

    /** The one decision: may the pulse sound right now? */
    fun shouldPulse(inputs: WorkingToneInputs): Boolean =
        inputs.working &&
            !inputs.speaking &&
            inputs.foreground &&
            inputs.ringerMode == RingerMode.NORMAL &&
            inputs.musicVolume > 0

    /**
     * One pulse as 16-bit mono PCM at [sampleRate]: a [TONE_FREQUENCY_HZ] sine,
     * [TONE_DURATION_MS] long, peaking at [VOLUME_PERCENT] of full scale with both ends ramped to
     * zero. Deterministic and Android-free, so the waveform is asserted without a device.
     */
    fun pulseSamples(sampleRate: Int = SAMPLE_RATE): ShortArray {
        require(sampleRate > 0) { "sampleRate must be positive" }
        val count = sampleRate * TONE_DURATION_MS / 1000
        val ramp = (sampleRate * RAMP_MS / 1000).coerceAtLeast(1)
        val amplitude = Short.MAX_VALUE * (VOLUME_PERCENT / 100.0)
        return ShortArray(count) { index ->
            val edge = minOf(index, count - 1 - index)
            val envelope = if (edge < ramp) 0.5 - 0.5 * cos(PI * edge / ramp) else 1.0
            val value = amplitude * envelope * sin(2.0 * PI * TONE_FREQUENCY_HZ * index / sampleRate)
            value.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }
}

/** Ringer modes the gate distinguishes, mirrored from AudioManager so [WorkingTone] stays pure. */
enum class RingerMode { SILENT, VIBRATE, NORMAL }

/** Everything [WorkingTone.shouldPulse] needs to know, gathered by the bridge. */
data class WorkingToneInputs(
    val working: Boolean,
    val speaking: Boolean,
    val ringerMode: RingerMode,
    val musicVolume: Int,
    val foreground: Boolean,
)

/** The platform seam: emit one pulse, and go quiet and release the output. */
interface WorkingToneOutput {
    /** Plays one [WorkingTone.TONE_DURATION_MS] pulse. Never takes audio focus. */
    fun playPulse()

    /** Silences an in-flight pulse and releases whatever the platform opened. */
    fun stop()
}
